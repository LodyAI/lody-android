package app.lody.android.chat

import app.lody.android.auth.Workspace
import app.lody.android.catalog.CatalogState
import app.lody.android.catalog.ConnectionPhase
import app.lody.android.home.AppPreferences
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.RoleSend
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.SendTextRequest
import app.lody.android.runtime.SessionMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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

    private fun record(phase: String, turnId: String = "turn-1", guide: Boolean = false) = SessionOutbox.Record(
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
        role = RoleSend.Inherit,
        agentConfigId = null,
        persist = true,
        phase = phase,
        guide = guide,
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

    @Test fun aGuideTurnIsDeliveredWithoutBlockingOrReconciling() {
        // A guide is consumed by the running turn instead of becoming a pending input, so an
        // `uploaded` answer already proves delivery and the next send must not wait on it.
        val guided = record("uploaded", "guide-id", guide = true)
        assertFalse(guided.needsReconcile)
        assertFalse(guided.blocksInput)
        assertEquals(Delivery.Sent, guided.delivery(sessionLive = true))
        assertEquals(guided, reconcileOutboxRecord(guided, "settled"))
        assertEquals(guided, reconcileOutboxRecord(guided, "not_saved"))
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

    @Test fun explicitAssistantUserTurnIdSettlesReferencedUserTurn() {
        val targetedUser = SessionMessage(id = "turn-1", role = "user", text = "first", streaming = false, status = "pending")
        val interveningUser = SessionMessage(id = "turn-2", role = "user", text = "second", streaming = false, status = "pending")
        val reply = SessionMessage(id = "a1", role = "assistant", text = "reply", streaming = false, userTurnId = "turn-1")
        val settled = settledTurnIds(listOf(targetedUser, interveningUser, reply))
        assertTrue("turn-1" in settled)
        assertFalse("turn-2" in settled)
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

    @Test fun guideUploadPersistsWithoutBlockingInputOrReconciling() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storage = MemoryStorage()
        val catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE))
        val sentRequests = mutableListOf<SendTextRequest>()
        var retryCalls = 0
        val outbox = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, req ->
                sentRequests += req
                RuntimeResult.Sent("uploaded")
            },
            retryPending = { _, _, _ ->
                retryCalls++
                "settled"
            },
            sleep = { },
        )
        val fg = SessionOutbox.Foreground(
            live = true,
            streaming = true,
            steerable = true,
            queuedBehavior = AppPreferences.GUIDE,
        )
        outbox.setForeground(testScope, "s1", fg)
        outbox.submit(record("waiting", "guide-turn-1"))

        assertEquals(1, sentRequests.size)
        assertTrue(sentRequests.single().guide)
        assertFalse(sentRequests.single().queue)

        val stored = outbox.record(testScope, "s1")!!
        assertEquals("uploaded", stored.phase)
        assertTrue(stored.guide)
        assertFalse(stored.blocksInput)
        assertEquals(Delivery.Sent, stored.delivery(sessionLive = true))
        assertEquals(0, retryCalls)

        val restored = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, req ->
                sentRequests += req
                RuntimeResult.Sent("accepted")
            },
            retryPending = { _, _, _ ->
                retryCalls++
                "settled"
            },
            sleep = { },
        )
        restored.setForeground(testScope, "s1", fg)
        val reloaded = restored.record(testScope, "s1")!!
        assertEquals("uploaded", reloaded.phase)
        assertTrue(reloaded.guide)
        assertFalse(reloaded.blocksInput)
        assertEquals(0, retryCalls)
        assertEquals(1, sentRequests.size)
    }

    @Test fun foregroundGuideQueueAndScrollBehavior() {
        val idle = SessionOutbox.Foreground(live = true)
        assertFalse(idle.sendsAsGuide)
        assertFalse(idle.sendsAsQueue)
        assertTrue(idle.scrollsToLatestOnSend)

        val streamingGuide = SessionOutbox.Foreground(
            live = true,
            busy = true,
            streaming = true,
            steerable = true,
            queuedBehavior = AppPreferences.GUIDE,
        )
        assertTrue(streamingGuide.sendsAsGuide)
        assertFalse(streamingGuide.sendsAsQueue)
        assertTrue(streamingGuide.scrollsToLatestOnSend)

        val streamingQueue = SessionOutbox.Foreground(
            live = true,
            busy = true,
            streaming = true,
            steerable = true,
            queuedBehavior = AppPreferences.QUEUE,
        )
        assertFalse(streamingQueue.sendsAsGuide)
        assertTrue(streamingQueue.sendsAsQueue)
        assertFalse(streamingQueue.scrollsToLatestOnSend)

        val unsteerableGuide = SessionOutbox.Foreground(
            live = true,
            busy = true,
            streaming = true,
            steerable = false,
            queuedBehavior = AppPreferences.GUIDE,
        )
        assertFalse(unsteerableGuide.sendsAsGuide)
        assertTrue(unsteerableGuide.sendsAsQueue)
        assertFalse(unsteerableGuide.scrollsToLatestOnSend)

        val busyNotStreamingGuide = SessionOutbox.Foreground(
            live = true,
            busy = true,
            streaming = false,
            steerable = true,
            queuedBehavior = AppPreferences.GUIDE,
        )
        assertFalse(busyNotStreamingGuide.sendsAsGuide)
        assertTrue(busyNotStreamingGuide.sendsAsQueue)
        assertFalse(busyNotStreamingGuide.scrollsToLatestOnSend)

        // Busy (either initializing turn or non-empty queue) before streaming always queues rather than guiding.
        val busyNotStreamingQueue = SessionOutbox.Foreground(
            live = true,
            busy = true,
            streaming = false,
            steerable = true,
            queuedBehavior = AppPreferences.QUEUE,
        )
        assertFalse(busyNotStreamingQueue.sendsAsGuide)
        assertTrue(busyNotStreamingQueue.sendsAsQueue)
        assertFalse(busyNotStreamingQueue.scrollsToLatestOnSend)
    }

    @Test fun submitUsesForegroundGuideAndQueueDecisionsAndRejectsWhenBlocked() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE))
        val requests = mutableListOf<SendTextRequest>()
        val dispatched = mutableListOf<SessionOutbox.Dispatched>()
        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, req ->
                requests += req
                RuntimeResult.Sent("accepted")
            },
            sleep = { },
        )
        backgroundScope.launch(dispatcher) {
            outbox.dispatches.collect { dispatched += it }
        }

        outbox.setForeground(
            testScope,
            "s1",
            SessionOutbox.Foreground(
                live = true,
                busy = true,
                streaming = true,
                steerable = true,
                queuedBehavior = AppPreferences.GUIDE,
            ),
        )
        assertTrue(outbox.submit(record("waiting", "guide-turn")))
        assertEquals(1, requests.size)
        assertTrue(requests[0].guide)
        assertFalse(requests[0].queue)
        assertEquals(
            SessionOutbox.Dispatched(testScope, "s1", "guide-turn", guide = true, queue = false),
            dispatched[0],
        )
        assertTrue(dispatched[0].scrollsToLatest)
        outbox.forget(testScope, "s1", "guide-turn")

        outbox.setForeground(
            testScope,
            "s1",
            SessionOutbox.Foreground(
                live = true,
                busy = true,
                streaming = true,
                steerable = true,
                queuedBehavior = AppPreferences.QUEUE,
            ),
        )
        assertTrue(outbox.submit(record("waiting", "queue-turn")))
        assertEquals(2, requests.size)
        assertFalse(requests[1].guide)
        assertTrue(requests[1].queue)
        assertEquals(
            SessionOutbox.Dispatched(testScope, "s1", "queue-turn", guide = false, queue = true),
            dispatched[1],
        )
        assertFalse(dispatched[1].scrollsToLatest)

        // Blocked unconfirmed outbox records refuse fresh submits cleanly.
        assertTrue(outbox.submit(record("waiting", "unconfirmed-turn")))
        outbox.forget(testScope, "s1", "unconfirmed-turn")
        val unknownOutbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("unknown") },
            sleep = { },
        )
        assertTrue(unknownOutbox.submit(record("waiting", "blocking-turn")))
        assertFalse(unknownOutbox.submit(record("waiting", "second-turn")))
    }

    @Test fun anAcceptedTurnOutsideTheWindowSettlesOnceTheTranscriptLoads() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE)),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("accepted") },
            sleep = { },
        )
        outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        outbox.submit(record("waiting", "old-turn"))
        assertEquals("sent", outbox.record(testScope, "s1")!!.phase)

        // The bounded window no longer carries the turn; loading this conversation still settles
        // the accepted echo instead of leaving it at the transcript's tail forever.
        outbox.acknowledge(testScope, "s1", emptySet(), emptySet(), transcriptLoaded = false)
        assertNotNull(outbox.record(testScope, "s1"))
        outbox.acknowledge(testScope, "s1", emptySet(), emptySet(), transcriptLoaded = true)
        assertNull(outbox.record(testScope, "s1"))
    }

    @Test fun aQueuedTurnStaysVisibleUntilTheRuntimeReportsIt() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE)),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("queued") },
            sleep = { },
        )
        outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        // Submitted long ago (the helper's `at` is old) but queued just now: the grace starts at
        // the runtime's `queued` answer, not at submit.
        outbox.submit(record("waiting", "queued-turn"))
        assertEquals("queued", outbox.record(testScope, "s1")!!.phase)

        // A fresh queued turn is not in the transcript yet, so loading it must not hide the only
        // visible copy; the record clears once the runtime reports the turn id.
        outbox.acknowledge(testScope, "s1", emptySet(), emptySet(), transcriptLoaded = true)
        assertNotNull(outbox.record(testScope, "s1"))
        outbox.acknowledge(testScope, "s1", setOf("queued-turn"), transcriptLoaded = true)
        assertNull(outbox.record(testScope, "s1"))
    }

    @Test fun aQueuedTurnDispatchedWhileOfflineSettlesOnceTheTranscriptLoads() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE)),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("queued") },
            sleep = { },
        )
        outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        // Queued long ago: another device may have dispatched it and pushed the window past it.
        outbox.submit(record("waiting", "offline-queued-turn").copy(queuedAt = "2026-01-01T00:00:00Z"))
        assertEquals("queued", outbox.record(testScope, "s1")!!.phase)

        outbox.acknowledge(testScope, "s1", emptySet(), emptySet(), transcriptLoaded = true)
        assertNull(outbox.record(testScope, "s1"))
    }

    @Test fun aCreatedSessionsQueuedFirstTurnSettlesOnceTheTranscriptLoads() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE)),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("queued") },
            sleep = { },
        )
        outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        // The creation answered `created`: its session is adopted and the record is an ordinary
        // first turn. A queued first turn keeps the earlier transcript-loaded settlement rule.
        val created = record("waiting", "created-queued-turn").copy(
            session = CatalogSession(
                id = "s1", machineId = "m1", projectId = "p1", title = "New chat",
                status = "idle", archived = false, pinned = false, createdAt = "2026-01-01T00:00:00Z",
            ),
        )
        outbox.submit(created)
        assertEquals("queued", outbox.record(testScope, "s1")!!.phase)

        outbox.acknowledge(testScope, "s1", emptySet(), emptySet(), transcriptLoaded = true)
        assertNull(outbox.record(testScope, "s1"))
    }

    @Test fun anUncertainTurnStaysActionableAfterTheTranscriptLoads() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE)),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("unknown") },
            sleep = { },
        )
        outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        outbox.submit(record("waiting", "uncertain-turn"))
        assertEquals("unknown", outbox.record(testScope, "s1")!!.phase)

        outbox.acknowledge(testScope, "s1", emptySet(), emptySet(), transcriptLoaded = true)
        assertNotNull(outbox.record(testScope, "s1"))
        outbox.acknowledge(testScope, "s1", emptySet(), setOf("uncertain-turn"), transcriptLoaded = true)
        assertNull(outbox.record(testScope, "s1"))
    }

    @Test fun persistedRunConfigRoundTripsFieldUpdatesAndDecodesLegacyRecords() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storage = MemoryStorage()
        fun outbox() = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = MutableStateFlow(CatalogState()),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("not_sent", null) },
        )
        val expected = app.lody.android.runtime.TurnRunConfig(
            model = app.lody.android.runtime.FieldUpdate.Set("gpt-5-mini"),
            effort = app.lody.android.runtime.FieldUpdate.Clear,
            modeId = "read-only",
            reasoningEffortConfigId = "reasoning_effort",
            configOptionValues = mapOf("verbosity" to "concise", "web_search" to true),
        )
        outbox().submit(record("waiting", "rc-turn").copy(runConfig = expected))
        assertEquals(expected, outbox().record(testScope, "s1")?.runConfig)

        // Legacy persisted record with explicitChoice=false must decode as pure inherit (no overrides)
        // and null acceptedAtMs for backward compatibility.
        val key = outbox().key(testScope, "s1")
        storage.entries[key] = """{"accountId":"account","workspaceId":"workspace","sessionId":"s1","turnId":"legacy-turn","text":"hi","at":"2026-01-01T00:00:00Z","machineId":"m1","cliType":"builtin","agentType":"claude","modelId":"stale","effort":"low","explicitChoice":false,"phase":"waiting"}"""
        val legacyRecord = outbox().record(testScope, "s1")
        assertEquals(app.lody.android.runtime.TurnRunConfig(), legacyRecord?.runConfig)
        assertNull(legacyRecord?.acceptedAtMs)
    }

    @Test fun rpcAcceptedSendPersistsAcceptedAtMsAndClearsOnRetryAndReconcile() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storage = MemoryStorage()
        val catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE))
        var nextSendResult = RuntimeResult.Sent("accepted", rpcAccepted = true)
        fun outbox() = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> nextSendResult },
            sleep = { },
        )
        val instance = outbox()
        var sends = 0
        backgroundScope.launch(dispatcher) { instance.userSends.collect { sends++ } }
        instance.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        instance.submit(record("waiting", "accepted-turn"))
        assertEquals(1, sends)
        val saved = instance.record(testScope, "s1")!!
        assertEquals("sent", saved.phase)
        assertEquals(true, saved.rpcAccepted)
        assertNotNull(saved.acceptedAtMs)
        assertEquals(saved.acceptedAtMs, outbox().record(testScope, "s1")?.acceptedAtMs)

        // Reconcile transitions clear acceptedAtMs.
        val withAnchor = saved.copy(phase = "unknown")
        assertNull(reconcileOutboxRecord(withAnchor, "accepted")!!.acceptedAtMs)
        assertNull(reconcileOutboxRecord(withAnchor, "queued")!!.acceptedAtMs)
        assertNull(reconcileOutboxRecord(withAnchor, "not_saved")!!.acceptedAtMs)
        assertNull(reconcileOutboxRecord(withAnchor, "terminal") { "fresh-id" }!!.acceptedAtMs)

        // Failure followed by retry() clears acceptedAtMs; a subsequent non-accepted send keeps it null.
        val failedOutbox = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> nextSendResult },
            sleep = { },
        )
        val key = failedOutbox.key(testScope, "s1")
        // Seed a failed record that still had a stale acceptedAtMs in storage.
        storage.write(key, org.json.JSONObject(storage.entries[key]!!).put("phase", "failed").toString())
        val reloadedFailed = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> nextSendResult },
            sleep = { },
        )
        assertNotNull(reloadedFailed.record(testScope, "s1")?.acceptedAtMs)
        nextSendResult = RuntimeResult.Sent("not_sent", reason = "network_error")
        reloadedFailed.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        var retrySends = 0
        backgroundScope.launch(dispatcher) { reloadedFailed.userSends.collect { retrySends++ } }
        reloadedFailed.retry(testScope, "s1", "accepted-turn")
        assertEquals("a retry is not a new message", 0, retrySends)
        val retriedFailed = reloadedFailed.record(testScope, "s1")!!
        assertEquals("failed", retriedFailed.phase)
        assertNull(retriedFailed.acceptedAtMs)
    }

    @Test fun quotaFailureMapsOnlyWorkspaceLimitsAndCheckoutPending() {
        assertNull(quotaFailure("free_session_turn_limit_reached"))
        assertNotNull(quotaFailure("free_session_limit_reached"))
        assertNotNull(quotaFailure("workspace_payment_required"))
    }
}
