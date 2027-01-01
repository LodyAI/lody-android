package app.lody.android.chat

import app.lody.android.auth.Workspace
import app.lody.android.catalog.CatalogState
import app.lody.android.catalog.ConnectionPhase
import app.lody.android.home.AppPreferences
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.QueuedQuote
import app.lody.android.runtime.RoleSend
import app.lody.android.runtime.RuntimeEvent
import app.lody.android.runtime.RuntimeProtocol
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.SendTextRequest
import app.lody.android.runtime.SessionMessage
import app.lody.android.runtime.options
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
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

    private val proofRevision = "qr1:" + "a".repeat(64)
    private val prepared = """{"workspaceId":"workspace","sessionId":"s1","userId":"account","machineId":"m1","operationId":"dispatch:turn-1","command":{"action":"dispatch","inputId":"turn-1","historyBackend":"roost","expectedTurnId":"assistant-A","body":{"task":"hello","acpSessionConfig":{"prompt":"hello"}}}}"""

    @Test fun lostOwnerReplyReopensWithTheOriginalOperationAndRetainsBothDraftsUntilExactHandoff() = runTest {
        val storage = MemoryStorage()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val busy = SessionOutbox.Foreground(
            live = false, busy = true, streaming = true, steerable = true,
            queuedBehavior = AppPreferences.GUIDE, activeTurnId = "assistant-A",
        )
        val outbox = SessionOutbox(
            storage, CoroutineScope(dispatcher), MutableStateFlow(CatalogState()),
            turnQuota = { _, _ -> null }, upload = { _, _, _ -> emptyList() },
            send = { _, send ->
                assertTrue(send.guide)
                assertEquals("assistant-A", send.steerTarget)
                if (send.ownedRequest == null) RuntimeResult.Sent("prepared", ownedRequest = prepared, revisionId = proofRevision)
                else {
                    val persisted = org.json.JSONObject(storage.entries.values.single()).getJSONObject("input")
                    assertEquals(prepared, persisted.getString("ownedRequest"))
                    assertEquals(proofRevision, persisted.getString("inputRevision"))
                    assertEquals(prepared, send.ownedRequest)
                    assertEquals(proofRevision, send.ownedRevision)
                    throw java.io.IOException("lost response")
                }
            },
        )
        outbox.setForeground(testScope, "s1", busy)
        assertTrue(outbox.submit(record("waiting")))
        outbox.setForeground(testScope, "s1", busy.copy(live = true, activeTurnId = "assistant-B"))
        assertEquals("unknown", outbox.record(testScope, "s1")!!.phase)
        val restored = SessionOutbox(
            storage, CoroutineScope(dispatcher), MutableStateFlow(CatalogState()),
            turnQuota = { _, _ -> null }, upload = { _, _, _ -> emptyList() },
            send = { _, request ->
                assertEquals("turn-2", request.turnId)
                RuntimeResult.Sent("not_sent", "offline")
            },
            inspectInput = { scope, request ->
                assertEquals(testScope, scope)
                assertEquals(prepared, request.ownedRequest)
                assertEquals(proofRevision, request.ownedRevision)
                assertEquals("assistant-A", request.steerTarget)
                assertEquals("turn-1", request.inputId)
                RuntimeResult.PendingInputRetried("steer_confirming")
            },
        )
        restored.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        val confirmed = restored.record(testScope, "s1")!!
        assertEquals("confirming", confirmed.localGuideDelivery)
        assertNotEquals(Delivery.Seen, confirmed.delivery(true))
        assertTrue(restored.submit(record("waiting", "turn-2").copy(text = "second")))
        assertEquals("failed", restored.record(testScope, "s1")!!.phase)
        val id = confirmed.turnId
        val exact = SessionMessage(id, "user", "hello", false, userId = "account", inputRevision = proofRevision,
            inputTarget = "assistant-A", inputResult = "steer_confirming")
        suspend fun update(vararg users: SessionMessage) = restored.acknowledge(
            testScope, "s1", setOf(id), setOf(id), transcriptLoaded = true,
            visible = SessionInputLandings(users.toList()),
        )
        update()
        update(exact.copy(inputRevision = "qr1:" + "f".repeat(64)))
        update(exact.copy(inputTarget = "assistant-B"))
        update(exact.copy(inputResult = null))
        update(exact.copy(userId = "somebody-else"))
        assertEquals(setOf("hello", "second"), restored.state.value.values.map { it.text }.toSet())
        assertEquals(2, storage.entries.size)
        update(exact)
        assertEquals(SessionInputLandings.Match.InProgress, SessionInputLandings(listOf(exact)).match(confirmed))
        val landed = exact.copy(inputResult = "settled", status = "handled")
        update(landed.copy(text = "different"))
        update(landed.copy(inputTarget = null))
        update(landed.copy(status = "processing"))
        assertEquals(setOf("hello", "second"), restored.state.value.values.map { it.text }.toSet())
        assertEquals(2, storage.entries.size)
        update(landed)
        assertEquals("turn-2", restored.state.value.values.single().turnId)
        assertEquals("second", restored.record(testScope, "s1")?.text)
        assertEquals("hello", restored.recentInputs(testScope, "s1").single().text)
        assertFalse(storage.entries.values.any { it.contains("ownedRequest") })
    }

    @Test fun oldSessionSlotAndNewPendingOwnerSurviveAWriteDuringRollback() = runTest {
        val store = MemoryStorage()
        val tasks = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        fun open() = SessionOutbox(
            store, tasks, MutableStateFlow(CatalogState()),
            turnQuota = { _, _ -> null }, upload = { _, _, _ -> emptyList() },
            send = { _, request ->
                if (request.ownedRequest == null) RuntimeResult.Sent("prepared", ownedRequest = prepared, revisionId = proofRevision)
                else RuntimeResult.Sent("unknown")
            },
        )
        val first = open()
        first.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        assertTrue(first.submit(record("waiting", guide = true).copy(queuedAtSubmit = false, steerTarget = "assistant-A")))
        // The old reader requires a top-level accountId and the old writer always uses the session key.
        val pending = org.json.JSONObject(store.entries.values.single())
        assertTrue(pending.optString("accountId").isBlank())
        store.write(first.key(testScope, "s1"), """{"accountId":"account","workspaceId":"workspace","sessionId":"s1","turnId":"legacy","text":"later","at":"2026-01-02T00:00:00Z","machineId":"m1","cliType":"builtin","agentType":"claude","phase":"failed"}""")
        val reopened = open()
        assertEquals(setOf("hello", "later"), reopened.state.value.values.map { it.text }.toSet())
        val recovering = reopened.state.value.values.single { it.turnId == "turn-1" }
        assertEquals("unknown", recovering.phase)
        assertEquals(prepared, recovering.ownedRequest)
        assertEquals("assistant-A", recovering.steerTarget)
        assertEquals(proofRevision, recovering.inputRevision)
    }

    @Test fun ordinaryInputHasNoSteerTargetAndAnIncompleteCheckpointCannotBecomeALegacyRetry() = runTest {
        val store = MemoryStorage()
        val tasks = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val body = prepared.replace(""""expectedTurnId":"assistant-A",""", "")
        val outbox = SessionOutbox(
            store, tasks, MutableStateFlow(CatalogState()),
            turnQuota = { _, _ -> null }, upload = { _, _, _ -> emptyList() },
            send = { _, request ->
                assertFalse(request.guide)
                assertNull(request.steerTarget)
                if (request.ownedRequest == null) RuntimeResult.Sent("prepared", ownedRequest = body, revisionId = proofRevision)
                else {
                    assertEquals(body, request.ownedRequest)
                    assertEquals(proofRevision, request.ownedRevision)
                    assertEquals(proofRevision, org.json.JSONObject(store.entries.values.single()).getJSONObject("input").getString("inputRevision"))
                    RuntimeResult.Sent("accepted", rpcAccepted = true)
                }
            },
        )
        outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        assertTrue(outbox.submit(record("waiting")))
        assertEquals("sent", outbox.record(testScope, "s1")!!.phase)
        val damaged = org.json.JSONObject(store.entries.values.single())
        damaged.getJSONObject("input").remove("inputRevision")
        store.entries[store.entries.keys.single()] = damaged.toString()
        val restarted = SessionOutbox(
            store, tasks, MutableStateFlow(CatalogState()),
            turnQuota = { _, _ -> null }, upload = { _, _, _ -> emptyList() },
            send = { _, _ -> throw AssertionError("missing proof must never enter the legacy path") },
        )
        restarted.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        restarted.retry(testScope, "s1", "turn-1")
        val failed = restarted.record(testScope, "s1")!!
        assertEquals("invalid_input_owner", failed.reason)
        assertEquals("hello", failed.text)
        assertEquals("failed", failed.phase)
    }

    @Test fun checkpointRefusalOrWrongTargetKeepsLocalContentAndCannotCrossTheOwnerBoundary() = runTest {
        for (wrongTarget in listOf(false, true)) {
            val store = MemoryStorage()
            val storage = object : OutboxStorage by store {
                override suspend fun checkpoint(key: String, value: String): Boolean =
                    if (value.contains("ownedRequest")) wrongTarget else store.checkpoint(key, value)
            }
            val outbox = SessionOutbox(
                storage, CoroutineScope(UnconfinedTestDispatcher(testScheduler)), MutableStateFlow(CatalogState()),
                turnQuota = { _, _ -> null }, upload = { _, _, _ -> emptyList() },
                send = { _, request ->
                    assertNull("no durable preparation", request.ownedRequest)
                    val body = if (wrongTarget) prepared.replace("assistant-A", "assistant-B") else prepared
                    RuntimeResult.Sent("prepared", ownedRequest = body, revisionId = proofRevision)
                },
            )
            outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
            assertTrue(outbox.submit(record("waiting", guide = true).copy(queuedAtSubmit = false, steerTarget = "assistant-A")))
            val failed = outbox.record(testScope, "s1")!!
            assertEquals("failed", failed.phase)
            assertEquals(if (wrongTarget) "input_owner_changed" else "storage_quota_exceeded", failed.reason)
            assertEquals("hello", org.json.JSONObject(store.entries.values.single()).getJSONObject("input").getString("text"))
        }
    }

    @Test fun lostQueueSteerKeepsTheSourceAndDoesNotReissueTheMoveOnRestart() = runTest {
        val storage = MemoryStorage()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        fun box() = SessionOutbox(
            storage, CoroutineScope(dispatcher), MutableStateFlow(CatalogState()),
            turnQuota = { _, _ -> null }, upload = { _, _, _ -> emptyList() },
            send = { _, _ -> throw AssertionError("queue recovery cannot resend") },
        )
        val queued = app.lody.android.runtime.QueuedMessage(
            proofRevision, "input", "body", "body", "body", userId = testScope.accountId,
            paused = true, revision = proofRevision.removePrefix("qr1:"),
        )
        val first = box()
        val outcome = first.moveQueuedInput(testScope, "s1", "m1", queued, true, "assistant-A") { source ->
            val persisted = box().record(testScope, "s1")!!
            assertEquals(source, persisted.source)
            assertEquals("unknown", persisted.phase)
            assertEquals("queue-resend:input", persisted.turnId)
            "unknown"
        }
        assertEquals("unknown", outcome)
        val restored = box()
        val recovery = restored.record(testScope, "s1")!!.inspection()
        assertEquals(proofRevision, recovery.source!!.cid)
        assertEquals("assistant-A", recovery.steerTarget)
        assertEquals("input", recovery.source.id)
        assertFalse(restored.reconcile(testScope, "s1", recovery.inputId, "not_saved"))
        assertTrue(restored.reconcile(testScope, "s1", recovery.inputId, "steer_applied"))
        restored.acknowledge(testScope, "s1", setOf(recovery.inputId), transcriptLoaded = true)
        assertEquals(Delivery.Seen, restored.record(testScope, "s1")!!.delivery(true))
        val projected = SessionMessage(recovery.inputId, "user", "body", false, userId = testScope.accountId,
            inputRevision = proofRevision, inputResult = "steer_applied", inputTarget = recovery.steerTarget)
        suspend fun observe(entry: SessionMessage) = restored.acknowledge(testScope, "s1", setOf(recovery.inputId),
            visible = SessionInputLandings(listOf(entry)))
        observe(projected)
        assertEquals("body", box().record(testScope, "s1")?.text)
        observe(projected.copy(status = "handled", inputResult = "settled"))
        val reopened = box()
        assertNull(reopened.record(testScope, "s1"))
        assertEquals("body", reopened.recentInputs(testScope, "s1").single().text)
        assertTrue(reopened.recentInputs(testScope.copy(accountId = "other"), "s1").isEmpty())
        reopened.dismiss(testScope, setOf("s1"))
        assertTrue(storage.entries.isEmpty())
    }

    @Test fun competingQueueWinnersNeedACommittedDisplayCopyBeforeTheOutboxCanLetGo() = runTest {
        val disk = MemoryStorage()
        var full = false
        val storage = object : OutboxStorage by disk {
            override suspend fun checkpoint(key: String, value: String): Boolean =
                disk.checkpoint(key, value) && !full
        }
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        fun open() = SessionOutbox(
            storage, CoroutineScope(dispatcher), MutableStateFlow(CatalogState()),
            turnQuota = { _, _ -> null }, upload = { _, _, _ -> emptyList() },
            send = { _, _ -> throw AssertionError("a transferred input cannot dispatch") },
        )
        val item = app.lody.android.runtime.QueuedMessage(
            proofRevision, "input", "body", "body\n\nexcerpt\n\ncomment", "body",
            quotes = listOf(QueuedQuote("q1", "excerpt", "comment")), userId = testScope.accountId,
            revision = proofRevision.removePrefix("qr1:"),
        )
        val box = open()
        box.moveQueuedInput(testScope, "s1", "m1", item, true, "active") { "unknown" }
        assertTrue(box.reconcile(testScope, "s1", item.id, "accepted"))
        val frame = org.json.JSONObject().put("type", "session").put("sessionId", "s1").put("session", """
            {"v":1,"status":"live","entries":[{"id":"input","role":"user","status":"handled","userId":"account",
              "inputRevision":"$proofRevision","inputResult":"settled","items":[{"itemId":"i","type":"text",
                "text":"body\n\nexcerpt\n\ncomment","references":[{"kind":"message_quote","start":6,"end":13,"quote":"excerpt"}]}]}]}
        """)
        val ordinary = (RuntimeProtocol.event(frame) as RuntimeEvent.SessionUpdated).snapshot.messages.single()
        suspend fun land() = box.acknowledge(testScope, "s1", setOf(item.id),
            visible = SessionInputLandings(listOf(ordinary)))
        val partial = ordinary.copy(quotes = emptyList())
        box.acknowledge(testScope, "s1", setOf(item.id), visible = SessionInputLandings(listOf(partial)))
        assertEquals("excerpt", open().record(testScope, "s1")?.quotes?.single()?.snapshot)
        full = true
        land()
        assertEquals("active", open().record(testScope, "s1")?.steerTarget)
        assertTrue(box.recentInputs(testScope, "s1").isEmpty())
        full = false
        land()
        val restored = open()
        assertTrue(restored.state.value.isEmpty())
        val display = restored.recentInputs(testScope, "s1").single()
        assertEquals(ordinary.text to ordinary.quotes, MessageQuotes.compose(display.shownText, display.quotes))
        restored.clear()
        assertTrue(disk.entries.isEmpty())

        // A concurrent Steer can win against our ordinary Send on the same revision.
        val sender = open()
        sender.moveQueuedInput(testScope, "s1", "m1", item, true) { "unknown" }
        val steer = ordinary.copy(inputTarget = "active")
        suspend fun observe(message: SessionMessage) = sender.acknowledge(testScope, "s1", setOf(item.id),
            visible = SessionInputLandings(listOf(message)))
        observe(steer)
        assertEquals("unknown", open().record(testScope, "s1")?.phase)
        assertTrue(sender.reconcile(testScope, "s1", item.id, "settled"))
        observe(steer.copy(inputResult = "steer_applied", status = "processing"))
        observe(steer.copy(inputTarget = ""))
        observe(steer.copy(inputRevision = "qr1:" + "b".repeat(64)))
        observe(steer.copy(quotes = emptyList()))
        assertEquals("body", open().record(testScope, "s1")?.text)
        observe(steer)
        val after = open()
        assertNull(after.record(testScope, "s1"))
        assertEquals("excerpt", after.recentInputs(testScope, "s1").single().quotes.single().snapshot)
    }

    @Test fun anUnrelatedReceiptConsumesTheBackoffBudgetAndAQueuedReturnRestoresTheSourceIdentity() = runTest {
        val storage = MemoryStorage()
        val delays = mutableListOf<Long>()
        var probes = 0
        fun box() = SessionOutbox(
            storage, CoroutineScope(UnconfinedTestDispatcher(testScheduler)), MutableStateFlow(CatalogState()),
            turnQuota = { _, _ -> null }, upload = { _, _, _ -> emptyList() },
            send = { _, _ -> throw AssertionError("cannot reconstruct a transfer") },
            inspectInput = { _, req ->
                assertTrue(req.readOnly)
                check(++probes <= SessionOutbox.MAX_RECONCILE_ATTEMPTS)
                RuntimeResult.PendingInputRetried("accepted", "qr1:" + "b".repeat(64))
            },
            sleep = { delays += it },
        )
        val item = app.lody.android.runtime.QueuedMessage(
            proofRevision, "input", "body", "body", "body", userId = testScope.accountId,
            paused = true, revision = proofRevision.removePrefix("qr1:"),
        )
        val outbox = box()
        outbox.moveQueuedInput(testScope, "s1", "m1", item, true) { "unknown" }
        outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        assertEquals(SessionOutbox.RECONCILE_BACKOFF_MS.toList(), delays)
        val uncertain = outbox.record(testScope, "s1")!!
        assertEquals("unknown", uncertain.phase)
        assertFalse(outbox.reconcile(testScope, "s1", uncertain.turnId, "terminal"))
        assertTrue(outbox.reconcile(testScope, "s1", uncertain.turnId, "queued", proofRevision))
        val restored = box()
        val returned = restored.record(testScope, "s1")!!
        assertEquals(item.id, returned.turnId)
        assertEquals("queued", returned.phase)
        val newer = item.copy(cid = "qr1:" + "c".repeat(64), revision = "c".repeat(64))
        restored.acknowledge(testScope, "s1", setOf(item.id), visible = SessionInputLandings(queued = listOf(newer)))
        assertEquals(returned, restored.record(testScope, "s1"))
        restored.acknowledge(testScope, "s1", setOf(item.id), visible = SessionInputLandings(queued = listOf(item)))
        val saved = box()
        assertNull(saved.record(testScope, "s1"))
        assertEquals("body", saved.recentInputs(testScope, "s1").single().text)
        saved.forgetQueued(testScope, "s1", item.id, proofRevision)
        assertTrue(storage.entries.isEmpty())
    }

    @Test fun dismissalOrDiskFailureWhileSavingAMoveNeverSendsOrResurrectsTheItem() = runTest {
        for (dismiss in listOf(true, false)) {
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val disk = MemoryStorage()
            val storage = object : OutboxStorage by disk {
                override suspend fun checkpoint(key: String, value: String): Boolean {
                    started.complete(Unit)
                    finish.await()
                    write(key, value)
                    if (!dismiss) throw java.io.IOException("disk full")
                    return true
                }
            }
            val box = SessionOutbox(
                storage, CoroutineScope(UnconfinedTestDispatcher(testScheduler)), MutableStateFlow(CatalogState()),
                turnQuota = { _, _ -> null }, upload = { _, _, _ -> emptyList() },
                send = { _, _ -> throw AssertionError("cannot resend a move") },
            )
            val item = app.lody.android.runtime.QueuedMessage(
                proofRevision, "input", "body", "body", "body", userId = testScope.accountId,
                revision = proofRevision.removePrefix("qr1:"),
            )
            val operation = async {
                box.moveQueuedInput(testScope, "s1", "m1", item, true) {
                    throw AssertionError("cannot cross the owner boundary")
                }
            }
            started.await()
            if (dismiss) box.dismiss(testScope, setOf("s1"))
            finish.complete(Unit)
            assertEquals("rejected", operation.await())
            assertNull(box.record(testScope, "s1"))
            assertTrue(disk.entries.isEmpty())
        }
    }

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

    @Test fun aTargetedGuideKeepsItsRecoveryThroughAnEarlyReceiptWithoutBlockingNewInput() = runTest {
        val targeted = record("uploaded", guide = true).copy(steerTarget = "assistant-A")
        for (background in listOf(false, true)) {
            val probe = targeted.inspection(background).options()
            assertEquals("assistant-A", probe.getString("steerTarget"))
            assertTrue(probe.optBoolean("repairDispatch"))
            assertFalse(probe.optBoolean("readOnly"))
        }
        for (frozen in listOf(
            targeted.copy(steerTarget = null), targeted.copy(reason = "invalid_input_owner"),
            targeted.copy(ownedRequest = prepared, inputRevision = proofRevision),
        )) {
            assertFalse(frozen.inspection().options().has("repairDispatch"))
        }
        val storage = MemoryStorage()
        fun open() = SessionOutbox(
            storage, CoroutineScope(UnconfinedTestDispatcher(testScheduler)), MutableStateFlow(CatalogState()),
            turnQuota = { _, _ -> null }, upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("uploaded", awaitingGuide = true) },
            inspectInput = { _, probe ->
                assertTrue(probe.options().optBoolean("repairDispatch"))
                RuntimeResult.PendingInputRetried("steer_confirming")
            },
        )
        val sender = open()
        sender.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        assertTrue(sender.submit(targeted.copy(phase = "waiting", queuedAtSubmit = false)))
        sender.acknowledge(testScope, "s1", setOf(targeted.turnId), emptySet(), transcriptLoaded = true)
        val restored = open()
        val confirming = restored.record(testScope, "s1")!!
        assertTrue(confirming.needsReconcile)
        assertFalse(confirming.blocksInput)
        assertEquals("assistant-A", confirming.inspection().steerTarget)
        assertTrue(restored.reconcile(testScope, "s1", targeted.turnId, "steer_waiting"))
        val waiting = open().record(testScope, "s1")!!
        assertFalse(waiting.needsReconcile)
        assertEquals("waiting", waiting.localGuideDelivery)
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
        val savedKey = storage.entries.keys.single()
        storage.entries[savedKey] = storage.entries.getValue(savedKey).replace("\"phase\":\"waiting\"", "\"phase\":\"sending\"")

        val outbox = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, req -> sends += req; RuntimeResult.Sent("accepted", null) },
            inspectInput = { _, request ->
                reconciles += request.sessionId to request.inputId
                RuntimeResult.PendingInputRetried(outcome)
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
            inspectInput = { _, _ ->
                retryCalls++
                RuntimeResult.PendingInputRetried("settled")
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
            inspectInput = { _, _ ->
                retryCalls++
                RuntimeResult.PendingInputRetried("settled")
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

    @Test fun foregroundGuideAndQueueBehavior() {
        val idle = SessionOutbox.Foreground(live = true)
        assertFalse(idle.sendsAsGuide)
        assertFalse(idle.sendsAsQueue)

        val streamingGuide = SessionOutbox.Foreground(
            live = true,
            busy = true,
            streaming = true,
            steerable = true,
            queuedBehavior = AppPreferences.GUIDE,
        )
        assertTrue(streamingGuide.sendsAsGuide)
        assertFalse(streamingGuide.sendsAsQueue)

        val streamingQueue = SessionOutbox.Foreground(
            live = true,
            busy = true,
            streaming = true,
            steerable = true,
            queuedBehavior = AppPreferences.QUEUE,
        )
        assertFalse(streamingQueue.sendsAsGuide)
        assertTrue(streamingQueue.sendsAsQueue)

        val unsteerableGuide = SessionOutbox.Foreground(
            live = true,
            busy = true,
            streaming = true,
            steerable = false,
            queuedBehavior = AppPreferences.GUIDE,
        )
        assertFalse(unsteerableGuide.sendsAsGuide)
        assertTrue(unsteerableGuide.sendsAsQueue)

        val busyNotStreamingGuide = SessionOutbox.Foreground(
            live = true,
            busy = true,
            streaming = false,
            steerable = true,
            queuedBehavior = AppPreferences.GUIDE,
        )
        assertFalse(busyNotStreamingGuide.sendsAsGuide)
        assertTrue(busyNotStreamingGuide.sendsAsQueue)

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
        val key = storage.entries.keys.single()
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
