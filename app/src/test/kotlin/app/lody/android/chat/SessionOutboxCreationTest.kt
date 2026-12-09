package app.lody.android.chat

import app.lody.android.auth.Workspace
import app.lody.android.catalog.CatalogState
import app.lody.android.catalog.ConnectionPhase
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.CreateRequest
import app.lody.android.runtime.CreationReceipt
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.SendTextRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** The new chat's first turn as an outbox record (iOS `createSession` + `sendSessionTurn`). */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionOutboxCreationTest {
    private val testScope = RuntimeScope("account", "workspace")

    private class MemoryStorage : OutboxStorage {
        val entries = mutableMapOf<String, String>()
        override fun readAll(): Map<String, String> = entries.toMap()
        override fun write(key: String, value: String) { entries[key] = value }
        override fun remove(key: String) { entries.remove(key) }
        override fun clear() { entries.clear() }
    }

    private fun createRequest(sessionId: String = "s1", turnId: String = "turn-1") = CreateRequest(
        sessionId = sessionId,
        turnId = turnId,
        projectId = "m1:project",
        machineId = "m1",
        agentConfigId = "agent",
        text = "hello",
        branch = "main",
        worktree = true,
        modelId = "model",
        modeId = "auto",
        effort = "high",
        displayText = "hello",
        title = "hello",
        cliType = "builtin",
        agentType = "claude",
        reasoningEffortConfigId = "reasoning_effort",
        mcpServerIds = listOf("mcp"),
    )

    private fun catalog(sessions: List<CatalogSession> = emptyList()) = MutableStateFlow(
        CatalogState(
            workspace = Workspace("workspace", "Workspace"),
            phase = ConnectionPhase.LIVE,
            snapshot = CatalogSnapshot(1, emptyList(), sessions, listOf("m1")),
        ),
    )

    private fun SessionOutbox.creationRecord() = record(testScope, "s1")

    @Test fun aCreationCreatesTheSessionThenSendsTheSameFirstTurnOnce() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val creates = mutableListOf<CreateRequest>()
        val sends = mutableListOf<SendTextRequest>()
        val blocks = listOf(JSONObject().put("type", "image").put("imageId", "i1").put("mimeType", "image/png").put("sizeBytes", 3))
        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = catalog(),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, request -> sends += request; RuntimeResult.Sent("accepted", null) },
            create = { _, request -> creates += request; CreationReceipt(request.sessionId, "created") },
            sleep = { },
        )
        outbox.submitCreation(testScope, createRequest().copy(attachments = blocks))

        assertEquals(1, creates.size)
        assertEquals("s1", creates.single().sessionId)
        assertEquals("turn-1", creates.single().turnId)
        assertEquals("main", creates.single().branch)
        assertTrue(creates.single().worktree)
        assertEquals(1, sends.size)
        assertEquals("turn-1", sends.single().turnId)
        assertEquals(blocks, sends.single().attachments)
        assertEquals("builtin", sends.single().cliType)
        assertEquals("claude", sends.single().agentType)
        assertEquals("reasoning_effort", sends.single().runConfig.reasoningEffortConfigId)
        assertEquals("m1:project", sends.single().projectMcpKey)

        val record = outbox.creationRecord()!!
        assertEquals("sent", record.phase)
        // The runtime answered `created`: the creation is dropped and the session stays projected.
        assertNull(record.creation)
        assertEquals("s1", record.session?.id)
        // Home keeps the optimistic row until the catalog lists the real session.
        assertEquals("hello", record.optimisticSession!!.title)
    }

    @Test fun aCreatedSessionAdoptsTheServersSnapshotAndDropsItsCreation() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storage = MemoryStorage()
        val server = CatalogSession("s1", "m1", "m1:project", "server title", "idle", false, false, "now", cliType = "builtin", agentType = "claude")
        fun outbox() = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = catalog(),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("accepted", null) },
            create = { _, request -> CreationReceipt(request.sessionId, "created", session = server) },
            sleep = { },
        )
        outbox().submitCreation(testScope, createRequest())

        // The server's session replaces the draft for Home; the create write is forgotten.
        val record = outbox().creationRecord()!!
        assertNull(record.creation)
        assertEquals(server, record.session)
        assertEquals("server title", record.optimisticSession!!.title)

        // It survives a restart until the catalog lists the session.
        val restored = outbox().creationRecord()!!
        assertNull(restored.creation)
        assertEquals("s1", restored.session?.id)
        assertEquals("server title", restored.session?.title)
        assertEquals("m1:project", restored.projectMcpKey)
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test fun anUncertainCreationWaitsForTheCatalogAndNeverReplaysItself() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val creates = mutableListOf<CreateRequest>()
        val sends = mutableListOf<SendTextRequest>()
        val state = catalog()
        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = state,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, request -> sends += request; RuntimeResult.Sent("accepted", null) },
            create = { _, request -> creates += request; CreationReceipt(request.sessionId, "unknown") },
            sleep = { },
        )
        outbox.submitCreation(testScope, createRequest())

        assertEquals(1, creates.size)
        assertTrue(sends.isEmpty())
        val unknown = outbox.creationRecord()!!
        assertEquals("unknown", unknown.phase)
        assertNotNull(unknown.optimisticSession)

        // The session the creation actually wrote appears in the catalog: it becomes a first turn.
        state.value = state.value.copy(
            snapshot = state.value.snapshot!!.copy(sessions = listOf(CatalogSession("s1", "m1", "m1:project", "hello", "idle", false, false, "now"))),
        )
        // Home's catalog projector is what tells the outbox; it must schedule the promotion itself.
        outbox.cataloged(testScope, setOf("s1"))

        assertEquals("The creation itself is never replayed automatically", 1, creates.size)
        assertEquals(1, sends.size)
        assertEquals("turn-1", sends.single().turnId)
        val promoted = outbox.creationRecord()!!
        assertEquals("sent", promoted.phase)
        // The catalog's own session replaces the draft snapshot; the creation is gone.
        assertNull(promoted.creation)
        assertEquals("s1", promoted.session?.id)
        assertTrue(promoted.cataloged)
    }

    @Test fun aCreationStartsWhileItsDraftTabIsNotObserved() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        var creates = 0
        var sends = 0
        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = catalog(),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> sends++; RuntimeResult.Sent("accepted", null) },
            create = { _, request -> creates++; CreationReceipt(request.sessionId, "created") },
            sleep = { },
        )
        // A draft Tab defers transcript observation, so its foreground epoch stays non-live.
        outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = false))
        outbox.submitCreation(testScope, createRequest())

        assertEquals(1, creates)
        assertEquals(1, sends)
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test fun aRejectedCreationFailsWithoutSending() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        var sends = 0
        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = catalog(),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> sends++; RuntimeResult.Sent("accepted", null) },
            create = { _, request -> CreationReceipt(request.sessionId, "rejected", "free_session_limit_reached") },
            sleep = { },
        )
        outbox.submitCreation(testScope, createRequest())

        val record = outbox.creationRecord()!!
        assertEquals("failed", record.phase)
        assertEquals("free_session_limit_reached", record.reason)
        assertEquals(0, sends)
    }

    @Test fun aReaderRetryCreatesAgainButTheRecordNeverReplaysOnItsOwn() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        var creates = 0
        var outcome = "unknown"
        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = catalog(),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("accepted", null) },
            create = { _, request -> creates++; CreationReceipt(request.sessionId, outcome) },
            sleep = { },
        )
        outbox.submitCreation(testScope, createRequest())
        assertEquals(1, creates)

        outcome = "created"
        outbox.retryCreation(testScope, "s1", "turn-1")
        assertEquals(2, creates)
        assertEquals("sent", outbox.creationRecord()!!.phase)
        assertNull(outbox.creationRecord()!!.creation)
    }

    @Test fun aCreatedFirstTurnSettlesOnceTheTranscriptLoadsEvenWhenItExcludesIt() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = catalog(),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("accepted", null) },
            create = { _, request -> CreationReceipt(request.sessionId, "created") },
            sleep = { },
        )
        outbox.submitCreation(testScope, createRequest())
        val sent = outbox.creationRecord()!!
        assertEquals("sent", sent.phase)

        // A bare receipt is not enough: the conversation's transcript must have loaded.
        outbox.acknowledge(testScope, "s1", emptySet(), emptySet(), transcriptLoaded = false)
        assertNotNull(outbox.creationRecord())
        outbox.acknowledge(testScope, "s1", emptySet(), emptySet(), transcriptLoaded = true)
        assertNull(outbox.creationRecord())
    }

    @Test fun aCatalogedCreationStaysCatalogedAcrossRestart() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storage = MemoryStorage()
        fun outbox() = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = catalog(),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("accepted", null) },
            create = { _, request -> CreationReceipt(request.sessionId, "created") },
            sleep = { },
        )
        val first = outbox()
        first.submitCreation(testScope, createRequest())
        first.cataloged(testScope, setOf("s1"))
        assertTrue(first.creationRecord()!!.cataloged)

        // A restart must not project the optimistic Home row again.
        assertTrue(outbox().creationRecord()!!.cataloged)
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test fun deletingTheSessionDropsItsPendingCreation() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storage = MemoryStorage()
        val outbox = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = catalog(),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("unknown", null) },
            create = { _, request -> CreationReceipt(request.sessionId, "unknown") },
            sleep = { },
        )
        outbox.submitCreation(testScope, createRequest())
        assertNotNull(outbox.creationRecord())

        outbox.dismiss(testScope, setOf("s1"))

        assertNull(outbox.creationRecord())
        assertTrue(storage.entries.isEmpty())
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test fun aRefusedFirstTurnAfterTheSessionWasCreatedIsAnOrdinaryFailure() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = catalog(),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("not_sent", "storage_quota_exceeded") },
            create = { _, request -> CreationReceipt(request.sessionId, "created") },
            sleep = { },
        )
        outbox.submitCreation(testScope, createRequest())

        val record = outbox.creationRecord()!!
        assertEquals("failed", record.phase)
        // The session exists: its refused first turn must not lock the composer or menus.
        assertNull(record.creation)
        assertNotNull(record.session)
        assertFalse(creationPending(record))
        assertFalse(record.blocksInput)
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test fun aCreationWhoseWriteWasRefusedStaysPending() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = catalog(),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("accepted", null) },
            create = { _, request -> CreationReceipt(request.sessionId, "rejected", "agent_unavailable") },
            sleep = { },
        )
        outbox.submitCreation(testScope, createRequest())

        val record = outbox.creationRecord()!!
        assertEquals("failed", record.phase)
        assertNotNull(record.creation)
        // Nothing exists yet, so the page stays in its creation state.
        assertTrue(creationPending(record))
    }

    @Test fun anOrdinaryTurnIsNotACreation() {
        assertFalse(creationPending(null))
    }

    @Test fun aPersistedCreationKeepsItsAttachmentsAcrossRestart() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storage = MemoryStorage()
        val blocks = listOf(JSONObject().put("type", "file").put("name", "notes.txt").put("fileId", "f1"))
        val first = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = catalog(),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("unknown", null) },
            create = { _, request -> CreationReceipt(request.sessionId, "unknown") },
            sleep = { },
        )
        first.submitCreation(testScope, createRequest().copy(attachments = blocks))
        assertTrue(storage.entries.values.single().contains("\"creation\""))

        val restored = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = catalog(),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("accepted", null) },
            create = { _, request -> CreationReceipt(request.sessionId, "created") },
            sleep = { },
        )
        val record = restored.creationRecord()!!
        assertEquals("unknown", record.phase)
        assertNotNull(record.creation)
        assertEquals(blocks.map { it.toString() }, record.attachmentBlocks.map { it.toString() })
        assertEquals("hello", record.optimisticSession!!.title)
        dispatcher.scheduler.advanceUntilIdle()
    }
}
