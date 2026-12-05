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

    @Test fun dismissingADeletedSessionDropsItsPendingRecord() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storage = MemoryStorage()
        val outbox = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = MutableStateFlow(CatalogState()),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("unknown", null) },
        )
        outbox.submit(record("unknown"))
        assertNotNull(outbox.record(testScope, "s1"))

        outbox.dismiss(testScope, setOf("s1"))

        assertNull(outbox.record(testScope, "s1"))
        assertTrue(storage.entries.isEmpty())
        dispatcher.scheduler.advanceUntilIdle()
    }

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

        // Loro steer delivery_unknown turns settle cleanly once projected.
        val deliveryUnknown = settledTurnIds(listOf(pendingUser.copy(status = "delivery_unknown")))
        assertTrue(shouldAcknowledgeOutbox(record("uploaded"), setOf("turn-1"), deliveryUnknown))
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

    @Test fun definiteNotSentReasonsFailImmediatelyWithoutRetrying() = runTest {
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
                RuntimeResult.Sent("not_sent", "workspace_read_only")
            },
            sleep = { },
        )
        outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        outbox.submit(record("waiting", "read-only-turn"))

        assertEquals(1, sendCount)
        val finalRecord = outbox.record(testScope, "s1")
        assertNotNull(finalRecord)
        assertEquals("failed", finalRecord!!.phase)
        assertEquals("workspace_read_only", finalRecord.reason)
        assertFalse(finalRecord.blocksInput)

        // Deleting or forgetting removes failed records cleanly.
        outbox.forget(testScope, "s1", "read-only-turn")
        assertNull(outbox.record(testScope, "s1"))
    }

    @Test fun acceptedOutboxReflectsRpcDeliveryAndReconciledHandoffStaysSent() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storage = MemoryStorage()
        val catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE))
        var nextResult = RuntimeResult.Sent("accepted")
        val outbox = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> nextResult },
            sleep = { },
        )
        outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        outbox.submit(record("waiting", "rpc-acked"))
        val acked = outbox.record(testScope, "s1")!!
        assertEquals("sent", acked.phase)
        assertEquals(true, acked.rpcAccepted)
        assertEquals(Delivery.Seen, acked.delivery(sessionLive = true))
        outbox.forget(testScope, "s1", "rpc-acked")

        nextResult = RuntimeResult.Sent("accepted", rpcAccepted = false)
        outbox.submit(record("waiting", "offline-handoff"))
        val offline = outbox.record(testScope, "s1")!!
        assertEquals("sent", offline.phase)
        assertEquals(false, offline.rpcAccepted)
        assertEquals(Delivery.Sent, offline.delivery(sessionLive = true))

        val reconciled = reconcileOutboxRecord(record("unknown", "reconciled-turn"), "accepted")!!
        assertEquals(false, reconciled.rpcAccepted)
        assertEquals(Delivery.Sent, reconciled.delivery(sessionLive = true))
    }

    @Test fun restoredPreviewsKeepTheLocalPickImageForTheWaitingBubble() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storage = MemoryStorage()
        val preview = app.lody.android.runtime.MessageAttachment(
            "7502.jpg", image = true, localUri = "content://media/picker/0/7502",
        )
        fun outbox() = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = MutableStateFlow(CatalogState()),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("not_sent", null) },
        )
        outbox().submit(record("waiting", "waiting-turn").copy(previews = listOf(preview)))

        // A process restart restores the pending bubble with the picked bytes still addressable.
        assertEquals(listOf(preview), outbox().record(testScope, "s1")?.previews)
    }

    @Test fun transientCreationReadinessRejectionsRetryWithBoundedBackoffAndPermanentRejectionsFailImmediately() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE))
        val sleeps = mutableListOf<Long>()
        var attempts = 0
        var sends = 0
        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> sends++; RuntimeResult.Sent("accepted") },
            create = { _, req ->
                attempts++
                when (attempts) {
                    1 -> app.lody.android.runtime.CreationReceipt(req.sessionId, "rejected", "machine_not_ready")
                    2 -> app.lody.android.runtime.CreationReceipt(req.sessionId, "rejected", "connection_switched")
                    else -> app.lody.android.runtime.CreationReceipt(req.sessionId, "created")
                }
            },
            sleep = { ms -> sleeps += ms },
        )
        val request = app.lody.android.runtime.CreateRequest(
            sessionId = "s-retry", turnId = "t-retry", projectId = null, machineId = "m1",
            agentConfigId = "a1", text = "hello", branch = null, worktree = false,
            modelId = null, modeId = null, effort = null, cliType = "builtin", agentType = "codex",
        )
        outbox.submitCreation(testScope, request)
        assertEquals(3, attempts)
        assertEquals(listOf(500L, 1_500L), sleeps)
        assertEquals(1, sends)
        assertEquals("sent", outbox.record(testScope, "s-retry")?.phase)
        assertNull(outbox.record(testScope, "s-retry")?.creation)

        // Persistent metadata_not_ready exhausts the bounded retry budget and fails cleanly.
        val exhaustedSleeps = mutableListOf<Long>()
        var exhaustedAttempts = 0
        val failingOutbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("accepted") },
            create = { _, req ->
                exhaustedAttempts++
                app.lody.android.runtime.CreationReceipt(req.sessionId, "rejected", "metadata_not_ready")
            },
            sleep = { ms -> exhaustedSleeps += ms },
        )
        failingOutbox.submitCreation(testScope, request.copy(sessionId = "s-exhaust", turnId = "t-exhaust"))
        assertEquals(1 + SessionOutbox.MAX_CREATION_RETRIES, exhaustedAttempts)
        assertEquals(SessionOutbox.CREATION_RETRY_BACKOFF_MS.toList(), exhaustedSleeps)
        assertEquals("failed", failingOutbox.record(testScope, "s-exhaust")?.phase)
        assertEquals("metadata_not_ready", failingOutbox.record(testScope, "s-exhaust")?.reason)
        assertNotNull(failingOutbox.record(testScope, "s-exhaust")?.creation)

        // A permanent reason-less rejection fails immediately without automatic retry.
        val permanentSleeps = mutableListOf<Long>()
        var permanentAttempts = 0
        val permanentOutbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("accepted") },
            create = { _, req ->
                permanentAttempts++
                app.lody.android.runtime.CreationReceipt(req.sessionId, "rejected", null)
            },
            sleep = { ms -> permanentSleeps += ms },
        )
        permanentOutbox.submitCreation(testScope, request.copy(sessionId = "s-perm", turnId = "t-perm"))
        assertEquals(1, permanentAttempts)
        assertTrue(permanentSleeps.isEmpty())
        assertEquals("failed", permanentOutbox.record(testScope, "s-perm")?.phase)
    }
}
