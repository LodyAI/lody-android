package app.lody.android.chat

import app.lody.android.auth.Workspace
import app.lody.android.catalog.CatalogState
import app.lody.android.catalog.ConnectionPhase
import app.lody.android.runtime.RoleSend
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.SendTextRequest
import app.lody.android.runtime.SessionMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionOutboxTest {
    private val testScope = RuntimeScope("account", "workspace")

    private class MemoryStorage(initial: Map<String, String> = emptyMap()) : OutboxStorage {
        val entries = initial.toMutableMap()
        override fun readAll(): Map<String, String> = entries.toMap()
        override fun write(key: String, value: String) { entries[key] = value }
        override fun remove(key: String) { entries.remove(key) }
        override fun clear() { entries.clear() }
    }

    private fun record(phase: String, turnId: String = "turn-1") = SessionOutbox.Record(
        scope = testScope,
        sessionId = "s1",
        turnId = turnId,
        text = "hello",
        shownText = "hello",
        shownReferences = emptyList(),
        quotes = emptyList(),
        files = emptyList(),
        previews = emptyList(),
        at = "2026-01-01T00:00:00Z",
        machineId = "m1",
        cliType = "builtin",
        agentType = "claude",
        resume = null,
        modelId = null,
        modeId = null,
        effort = null,
        explicitChoice = false,
        role = RoleSend.Inherit,
        agentConfigId = null,
        configOptionValues = emptyMap(),
        persist = true,
        phase = phase,
    )

    @Test fun reconcileCoversEveryAuthoritativePendingInputState() {
        val unknown = record("unknown", "orig-id")
        assertTrue(unknown.blocksInput)
        assertEquals(Delivery.Unknown, unknown.delivery(sessionLive = true))

        assertNull(reconcileOutboxRecord(unknown, "settled"))

        val accepted = reconcileOutboxRecord(unknown, "accepted")!!
        assertEquals("sent", accepted.phase)
        assertFalse(accepted.blocksInput)
        assertEquals("orig-id", accepted.turnId)

        val queued = reconcileOutboxRecord(unknown, "queued")!!
        assertEquals("queued", queued.phase)
        assertFalse(queued.blocksInput)
        assertEquals("orig-id", queued.turnId)

        val notSaved = reconcileOutboxRecord(unknown, "not_saved")!!
        assertEquals("failed", notSaved.phase)
        assertEquals("not_saved", notSaved.reason)
        assertFalse(notSaved.blocksInput)
        assertEquals("orig-id", notSaved.turnId)

        val terminal = reconcileOutboxRecord(unknown, "terminal") { "fresh-uuid" }!!
        assertEquals("failed", terminal.phase)
        assertEquals("input_already_terminal", terminal.reason)
        assertFalse(terminal.blocksInput)
        assertEquals("fresh-uuid", terminal.turnId)

        val pending = reconcileOutboxRecord(unknown, "pending")!!
        assertEquals(unknown, pending)

        val uploaded = record("uploaded", "orig-id")
        assertTrue(uploaded.blocksInput)
        assertEquals(Delivery.Unknown, uploaded.delivery(sessionLive = true))
        assertEquals("sent", reconcileOutboxRecord(uploaded, "accepted")!!.phase)
    }

    @Test fun unconfirmedOutboxIsNotAcknowledgedByUnsettledPendingEntry() {
        val pendingUser = SessionMessage(id = "turn-1", role = "user", text = "hello", streaming = false, status = "pending")
        val settledEmpty = settledTurnIds(listOf(pendingUser))
        assertFalse("turn-1" in settledEmpty)

        // Confirmed sent/queued records clear once landed in the transcript.
        assertTrue(shouldAcknowledgeOutbox(record("sent"), setOf("turn-1"), settledEmpty))
        assertTrue(shouldAcknowledgeOutbox(record("queued"), setOf("turn-1"), settledEmpty))

        // Unconfirmed unknown/uploaded records must NOT be silently dropped by an unsettled pending or queued entry.
        assertFalse(shouldAcknowledgeOutbox(record("unknown"), setOf("turn-1"), settledEmpty))
        assertFalse(shouldAcknowledgeOutbox(record("uploaded"), setOf("turn-1"), settledEmpty))
        val queuedUnconfirmed = settledTurnIds(listOf(pendingUser.copy(status = "queued")))
        assertFalse("turn-1" in queuedUnconfirmed)
        assertFalse(shouldAcknowledgeOutbox(record("unknown"), setOf("turn-1"), queuedUnconfirmed))

        // Once the computer picks up the turn or replies, unconfirmed records acknowledge cleanly.
        val seen = settledTurnIds(listOf(pendingUser.copy(status = "seen")))
        assertTrue(shouldAcknowledgeOutbox(record("unknown"), setOf("turn-1"), seen))
        val replied = settledTurnIds(listOf(
            pendingUser,
            SessionMessage(id = "a1", role = "assistant", text = "reply", streaming = false),
        ))
        assertTrue(shouldAcknowledgeOutbox(record("uploaded"), setOf("turn-1", "a1"), replied))

        // Roost pendingRoostInputs takeover clears the outbox duplicate.
        val roostOwned = settledTurnIds(listOf(pendingUser.copy(status = "sending")))
        assertTrue(shouldAcknowledgeOutbox(record("uploaded"), setOf("turn-1"), roostOwned))
    }

    @Test fun automaticReconciliationRepairsUncertainOutboxWithinBoundedAttemptsWithoutReplayingSend() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storage = MemoryStorage()
        val catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE))
        val sends = mutableListOf<SendTextRequest>()
        val reconciles = mutableListOf<Pair<String, String>>()
        val sleeps = mutableListOf<Long>()
        var outcome = "pending"

        // Seed a restored sending -> unknown record on startup.
        val seeder = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = MutableStateFlow(CatalogState()),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("unknown", null) },
        )
        seeder.submit(record("waiting", "restored-turn"))
        val savedKey = seeder.key(testScope, "s1")
        storage.entries[savedKey] = storage.entries.getValue(savedKey).replace("\"phase\":\"waiting\"", "\"phase\":\"sending\"")

        val outbox = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, req -> sends += req; RuntimeResult.Sent("accepted", null) },
            retryPending = { _, sessionId, inputId ->
                reconciles += sessionId to inputId
                outcome
            },
            sleep = { ms -> sleeps += ms },
        )

        // Restored sending record becomes unknown and runs bounded automatic reconciliation without replaying send.
        assertEquals(SessionOutbox.MAX_RECONCILE_ATTEMPTS, reconciles.size)
        assertEquals(SessionOutbox.RECONCILE_BACKOFF_MS.toList(), sleeps)
        assertTrue(sends.isEmpty())
        assertEquals("unknown", outbox.record(testScope, "s1")?.phase)

        // Reconnect resets the reconciliation budget and transitions queued outcome cleanly, then acknowledges via landed queued IDs.
        outcome = "queued"
        outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = false))
        outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        assertEquals(SessionOutbox.MAX_RECONCILE_ATTEMPTS + 1, reconciles.size)
        assertTrue(sends.isEmpty())
        assertEquals("queued", outbox.record(testScope, "s1")?.phase)
        assertFalse(outbox.record(testScope, "s1")!!.blocksInput)

        outbox.acknowledge(testScope, "s1", landedTurnIds = setOf("restored-turn"), settledTurnIds = emptySet())
        assertNull(outbox.record(testScope, "s1"))
    }

    @Test fun previousInputPendingIsBoundedAndUnlocksComposerInsteadOfSpinningForever() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storage = MemoryStorage()
        val catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE))
        var sendCount = 0
        val outbox = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ ->
                sendCount++
                RuntimeResult.Sent("not_sent", "previous_input_pending")
            },
            sleep = { },
        )
        outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        outbox.submit(record("waiting", "wedged-turn"))

        assertEquals(SessionOutbox.MAX_PREVIOUS_INPUT_WAITS + 1, sendCount)
        val finalRecord = outbox.record(testScope, "s1")
        assertNotNull(finalRecord)
        assertEquals("failed", finalRecord!!.phase)
        assertEquals("previous_input_pending", finalRecord.reason)
        assertFalse(finalRecord.blocksInput)

        // Deleting or forgetting removes queued/failed records cleanly.
        outbox.forget(testScope, "s1", "wedged-turn")
        assertNull(outbox.record(testScope, "s1"))
    }
}
