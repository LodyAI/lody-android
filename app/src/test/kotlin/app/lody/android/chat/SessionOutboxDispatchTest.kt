package app.lody.android.chat

import android.net.Uri
import app.lody.android.auth.Workspace
import app.lody.android.catalog.CatalogState
import app.lody.android.catalog.ConnectionPhase
import app.lody.android.home.AppPreferences
import app.lody.android.runtime.CreationCapability
import app.lody.android.runtime.CreationConfigOption
import app.lody.android.runtime.MessageAttachment
import app.lody.android.runtime.MessageQuoteCard
import app.lody.android.runtime.QueuedAttachment
import app.lody.android.runtime.QueuedQuote
import app.lody.android.runtime.QueuedMessage
import app.lody.android.runtime.RoleSend
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.SendTextRequest
import app.lody.android.runtime.TurnRunConfig
import app.lody.android.runtime.sendResult
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SessionOutboxDispatchTest {
    private val testScope = RuntimeScope("account", "workspace")

    private class MemoryStorage : OutboxStorage {
        private val entries = mutableMapOf<String, String>()
        override fun readAll(): Map<String, String> = entries.toMap()
        override fun write(key: String, value: String) { entries[key] = value }
        override fun remove(key: String) { entries.remove(key) }
        override fun clear() { entries.clear() }
    }

    private fun attachmentRecord(turnId: String): SessionOutbox.Record {
        val attachment = PendingAttachment(
            id = "att-1",
            uri = Uri.parse("file:///tmp/photo.png"),
            name = "photo.png",
            mime = "image/png",
            size = 128L,
            image = true,
        )
        return SessionOutbox.Record(
            scope = testScope,
            sessionId = "s1",
            turnId = turnId,
            text = "see photo",
            shownText = "see photo",
            shownReferences = emptyList(),
            quotes = emptyList(),
            files = listOf(attachment),
            previews = listOf(attachment.preview()),
            at = "2026-01-01T00:00:00Z",
            machineId = "m1",
            cliType = "builtin",
            agentType = "claude",
            resume = null,
            role = RoleSend.Inherit,
            agentConfigId = null,
            persist = true,
        )
    }

    private fun codexPlanCapability() = CreationCapability(
        machineId = "machine-1",
        cliType = "builtin",
        agentType = "codex",
        models = emptyList(),
        modes = emptyList(),
        efforts = emptyMap(),
        switches = listOf(
            CreationConfigOption(
                id = "collaboration_mode",
                category = "collaboration_mode",
                type = "select",
                currentValue = "plan",
                options = listOf("default", "plan"),
                name = "Mode",
            ),
        ),
    )

    @Test
    fun executePlanReachesTheOwnerAfterPreparation() = runTest {
        val target = CodexPlanTarget("a-1", "p-1", "turn-1")
        val command = """{"sessionId":"s1","machineId":"m1","userId":"account","workspaceId":"workspace","operationId":"dispatch:execute","command":{"action":"dispatch","inputId":"execute","historyBackend":"loro","body":{"task":"Execute the plan","acpSessionConfig":{"prompt":"Execute the plan"}}}}"""
        val config = SessionComposerConfigState().buildSendConfig(
            TurnRunConfig(configOptionValues = mapOf("collaboration_mode" to "plan")), codexPlanCapability(), executePlan = true,
        )
        val draft = attachmentRecord("execute").copy(
            plan = target, text = "Execute the plan", shownText = "Execute the plan", files = emptyList(), previews = emptyList(),
            agentType = "codex", resume = "resume-1", agentConfigId = "agent-config-1", switchAgent = true,
            queuedAtSubmit = false, runConfig = config, role = RoleSend.Role("role-1"), mcpServerIds = listOf("mcp-1"),
        )
        for (outcome in listOf("accepted", "uploaded", "queued", "not_sent", "unknown")) {
            val store = MemoryStorage()
            val result = CompletableDeferred<String>()
            val submitted = mutableListOf<SendTextRequest>()
            val holders = ChatDecisionHolders(testScope).apply { codexPlanTarget = target }
            fun open() = SessionOutbox(
                store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)), MutableStateFlow(CatalogState()),
                turnQuota = { _, _ -> null }, upload = { _, _, _ -> error("no files") },
                send = { scope, request ->
                    assertEquals(testScope, scope)
                    if (outcome == "queued") {
                        submitted += request
                        RuntimeResult.Sent(result.await())
                    } else if (request.ownedRequest == null) {
                        RuntimeResult.Sent("prepared", ownedRequest = command, revisionId = savedRevision)
                    } else {
                        val saved = JSONObject(store.readAll().values.single()).getJSONObject("input")
                        assertEquals(command, saved.getString("ownedRequest"))
                        assertEquals(command, request.ownedRequest)
                        assertEquals(savedRevision, request.ownedRevision)
                        submitted += request
                        RuntimeResult.Sent(result.await())
                    }
                },
            )
            val outbox = open()
            outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
            fun actions() = buildCodexPlanDecisionActions(
                holders, true, outbox.state.value.values.toList(),
                submit = { plan -> assertTrue(outbox.submit(draft.copy(plan = plan))) },
                retry = { id -> outbox.retry(testScope, "s1", id) },
            )
            actions().onExecute()
            assertFalse(outbox.submit(draft.copy(turnId = "second-tap")))
            val pending = actions()
            assertTrue(pending.state!!.pending)
            assertFalse(pending.state.enabled)
            assertFalse(pending.state.discussEnabled)
            pending.onDiscuss()
            assertNull(holders.dismissedPlan)
            val request = submitted.single()
            assertEquals("s1", request.sessionId)
            assertEquals("execute", request.turnId)
            assertEquals("Execute the plan", request.text)
            assertEquals("m1", request.machineId)
            assertEquals("builtin", request.cliType)
            assertEquals("codex", request.agentType)
            assertEquals("resume-1", request.resume)
            assertEquals("agent-config-1", request.agentConfigId)
            assertTrue(request.switchAgent)
            assertFalse(request.queue)
            assertFalse(request.guide)
            assertEquals(RoleSend.Role("role-1"), request.role)
            assertEquals(listOf("mcp-1"), request.mcpServerIds)
            assertEquals("default", request.runConfig.configOptionValues["collaboration_mode"])
            result.complete(outcome)
            val row = outbox.record(testScope, "s1")!!
            when (outcome) {
                "not_sent" -> {
                    assertEquals("failed", actions().state?.phase)
                    assertTrue(actions().state!!.enabled)
                    assertTrue(actions().state!!.discussEnabled)
                    actions().onExecute()
                    assertEquals(listOf(request, request), submitted)
                    assertEquals("execute", outbox.state.value.values.single().turnId)
                }
                "unknown" -> {
                    val restored = open().record(testScope, "s1")!!
                    assertEquals(target, restored.plan)
                    assertEquals(row.ownedRequest, restored.ownedRequest)
                    val reopened = ChatDecisionHolders(testScope).apply { codexPlanTarget = target }
                    fun decision() = buildCodexPlanDecisionActions(
                        reopened, reopened.codexPlanTarget != null, listOf(restored),
                        submit = { error("already submitted") }, retry = { error("unconfirmed") },
                    )
                    assertEquals("unknown", decision().state?.phase)
                    assertFalse(decision().state!!.enabled)
                    decision().onExecute()
                    reopened.codexPlanTarget = null
                    assertTrue(decision().state!!.discussEnabled)
                    reopened.answeredTurnIds = setOf("another-input")
                    assertEquals("unknown", decision().state?.phase)
                    reopened.answeredTurnIds = setOf("execute")
                    assertNull(decision().state)
                    reopened.answeredTurnIds = emptySet()
                    decision().onDiscuss()
                    assertNull(decision().state)
                    reopened.codexPlanTarget = target.copy(turnId = "next-turn")
                    assertTrue(decision().state!!.enabled)
                }
                else -> assertNull(actions().state)
            }
        }
    }

    private val sourceRevision = "qr1:" + "a".repeat(64)
    private val savedRevision = "qr1:" + "b".repeat(64)
    private val photo = """{"type":"image","imageId":"new","mimeType":"image/png","sizeBytes":128}"""
    private fun editedInput(): SessionOutbox.Record {
        val selected = attachmentRecord("edit-operation")
        val ref = """{"editId":"kept:1","type":"file","fileName":"report","fileId":"kept","mimeType":"text/plain","sizeBytes":10,"encryption":{"parts":["kept"]}}"""
        val command = JSONObject().put("sessionId", "s1").put("action", "save").put("itemId", sourceRevision)
            .put("queueOperationId", selected.turnId).put("text", selected.text)
            .put("retainedIds", org.json.JSONArray().put("kept:1"))
            .put("quotes", org.json.JSONArray().put(JSONObject().put("id", "quote").put("text", "excerpt").put("comment", "detail")))
        return selected.copy(
            edit = SessionOutbox.QueueEdit("queued", sourceRevision, command.toString(), listOf(ref)),
            phase = "editing", role = RoleSend.Role("writer"),
            previews = listOf(MessageAttachment("report", false)) + selected.previews,
            quotes = listOf(MessageQuoteCard("quote", "excerpt", "detail")),
        )
    }

    @Test
    fun admissionBlocksReconnectAndAStaleCommitCannotClearANewDraftOrResurrectADeletedSession() = runTest {
        for (action in listOf("decline", "edit", "logout", "delete", "commit")) {
            val store = MemoryStorage()
            val gate = CompletableDeferred<Boolean>()
            val storage = object : OutboxStorage by store {
                override suspend fun checkpoint(key: String, value: String): Boolean {
                    val committed = gate.await()
                    store.write(key, value) // Even a failed commit can update the prefs cache.
                    return committed
                }
            }
            val box = SessionOutbox(
                storage, CoroutineScope(UnconfinedTestDispatcher(testScheduler)), MutableStateFlow(CatalogState()),
                turnQuota = { _, _ -> null },
                upload = { _, _, _ -> throw AssertionError("text only") },
                send = { _, req ->
                    assertEquals("commit", action)
                    assertEquals("see photo", req.text)
                    RuntimeResult.Sent("accepted")
                },
            )
            val draft = attachmentRecord("admission").copy(previews = emptyList(), files = emptyList())
            var composer = draft.text
            var sent = false
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { box.userSends.collect { sent = true } }
            assertTrue(box.submit(draft, draftStillEditable = { composer == draft.text }) { composer = "" })
            box.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
            assertEquals(Delivery.Sending, box.record(testScope, "s1")!!.delivery(true))
            assertEquals(draft.text, composer)
            assertFalse(box.submit(draft.copy(turnId = "double-tap")))
            assertFalse(sent)
            when (action) {
                "edit" -> composer = "new text"
                "logout" -> box.clear()
                "delete" -> box.dismiss(testScope, setOf("s1"))
            }
            gate.complete(action !in setOf("decline", "edit"))
            assertEquals(action == "commit", sent)
            when (action) {
                "commit" -> {
                    assertEquals("sent", box.record(testScope, "s1")?.phase)
                    assertEquals("", composer)
                }
                "edit" -> {
                    assertEquals("new text", composer)
                    assertEquals("failed", box.record(testScope, "s1")?.phase)
                    assertEquals(draft.text, box.record(testScope, "s1")?.text)
                }
                else -> {
                    assertTrue(store.readAll().isEmpty())
                    assertTrue(box.state.value.isEmpty())
                    assertEquals(draft.text, composer)
                }
            }
        }
    }

    @Test
    fun webViewPreparationSurvivesRestartAsTheSameRustRepairRequest() = runTest {
        val samples = JSONObject(File(System.getProperty("runtime.inputEvents")).readText()).getJSONArray("preparations")
        val backends = mutableSetOf<String>()
        val enqueues = mutableMapOf<String, String>()
        for (index in 0 until samples.length()) {
            val wire = samples.getJSONObject(index)
            val reply = wire.getJSONObject("reply")
            val backend = wire.getString("historyBackend")
            val route = wire.getJSONObject("scope")
            val scope = RuntimeScope(route.getString("userId"), route.getString("workspaceId"))
            val id = route.getString("sessionId")
            val text = wire.getString("text")
            val target = if (wire.has("target")) wire.getString("target") else null
            val queued = target == null
            val expected = if (queued) reply.getString("ownedRevision") else wire.getString("expected")
            val draft = attachmentRecord(wire.getString("inputId")).copy(
                scope = scope, sessionId = id, text = text, shownText = text, machineId = route.getString("machineId"),
                guide = !queued, queuedAtSubmit = queued, steerTarget = target, previews = emptyList(), files = emptyList(),
            )
            val store = MemoryStorage()
            fun open() = SessionOutbox(
                store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)), MutableStateFlow(CatalogState()),
                turnQuota = { _, _ -> null }, upload = { _, _, _ -> emptyList() },
                send = { _, req ->
                    if (req.ownedRequest == null) reply.sendResult(reply.getString("state"), null) else {
                        assertEquals(expected, req.ownedRevision)
                        assertEquals(reply.getString("ownedRequest"), req.ownedRequest)
                        assertEquals(queued, req.queue)
                        if (queued) enqueues[backend] = expected else backends += backend
                        throw java.io.IOException("lost owner response")
                    }
                },
            )
            val box = open()
            box.setForeground(scope, id, SessionOutbox.Foreground(live = true))
            assertTrue(box.submit(draft))
            val row = open().record(scope, id)!!
            assertEquals("unknown", row.phase)
            assertEquals(text, row.shownText)
            val probe = row.inspection()
            assertEquals(expected, probe.ownedRevision)
            assertEquals(reply.getString("ownedRequest"), probe.ownedRequest)
            val command = JSONObject(probe.ownedRequest!!).getJSONObject("command")
            assertEquals(if (queued) "enqueue" else "dispatch", command.getString("action"))
            if (!queued) assertEquals(backend, command.getString("historyBackend"))
            assertFalse(probe.pendingOffer)
            assertEquals(target, probe.steerTarget)
            assertEquals(draft.turnId, probe.inputId)
        }
        assertEquals(setOf("loro", "roost"), backends)
        assertEquals(backends, enqueues.keys)
        assertEquals(2, enqueues.values.toSet().size)
    }

    @Test
    fun lostOfferKeepsItsOriginalFilesAcrossRelaunchUntilInspectionAndLandingAgree() = runTest {
        val command = """{"workspaceId":"workspace","sessionId":"s1","userId":"account","machineId":"m1","operationId":"enqueue:queued","command":{"action":"enqueue","inputId":"queued","body":{"task":"see photo","acpSessionConfig":{"prompt":"see photo","chainDepth":0}}}}"""
        for (prepared in listOf(false, true)) {
            val store = MemoryStorage()
            fun open() = SessionOutbox(
                store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)), MutableStateFlow(CatalogState()),
                turnQuota = { _, _ -> null }, upload = { _, _, _ -> listOf(JSONObject(photo)) },
                send = { _, req ->
                    assertTrue(req.queue)
                    val snapshot = JSONObject(store.readAll().values.single())
                    assertEquals(if (req.ownedRequest == null) "offer" else "enqueue", snapshot.getString("binding"))
                    val row = snapshot.getJSONObject("input")
                    assertEquals("sending", row.getString("phase"))
                    assertEquals("new", row.getJSONArray("attachmentBlocks").getJSONObject(0).getString("imageId"))
                    if (!prepared) throw java.io.IOException("legacy offer interrupted")
                    if (req.ownedRequest == null) RuntimeResult.Sent("prepared", ownedRequest = command, revisionId = savedRevision)
                    else {
                        assertEquals(command, row.getString("ownedRequest"))
                        assertEquals(command, req.ownedRequest)
                        assertEquals(savedRevision, req.ownedRevision)
                        RuntimeResult.Sent("queued", revisionId = sourceRevision)
                    }
                },
            )
            val first = open()
            first.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
            assertTrue(first.submit(attachmentRecord("queued").copy(queuedAtSubmit = true)))
            val restored = open()
            val row = restored.record(testScope, "s1")!!
            assertEquals("unknown", row.phase)
            assertEquals(!prepared, row.pendingOffer)
            assertEquals(!prepared, row.inspection().pendingOffer)
            if (prepared) {
                assertEquals(command, row.inspection().ownedRequest)
                assertEquals(savedRevision, row.inspection().ownedRevision)
                assertFalse(restored.reconcile(testScope, "s1", "queued", "accepted"))
                assertFalse(restored.reconcile(testScope, "s1", "queued", "queued"))
                assertFalse(restored.reconcile(testScope, "s1", "queued", "queued", sourceRevision))
            }
            assertFalse(row.blocksInput)
            assertEquals("new", row.attachmentBlocks.single().getString("imageId"))
            restored.acknowledge(testScope, "s1", setOf("queued"), transcriptLoaded = true)
            assertEquals("unknown", restored.record(testScope, "s1")?.phase)
            assertTrue(restored.reconcile(testScope, "s1", "queued", "queued", savedRevision))
            val saved = QueuedMessage(savedRevision, "queued", "see photo", "see photo", "see photo",
                attachments = listOf(QueuedAttachment("new", "image", imageId = "new")),
                userId = testScope.accountId, revision = savedRevision.removePrefix("qr1:"))
            suspend fun observe(item: QueuedMessage) = restored.acknowledge(testScope, "s1", setOf("queued"),
                transcriptLoaded = true, visible = SessionInputLandings(queued = listOf(item)))
            observe(saved.copy(cid = sourceRevision, revision = sourceRevision.removePrefix("qr1:")))
            assertEquals("see photo", restored.record(testScope, "s1")?.text)
            observe(saved.copy(attachments = emptyList()))
            observe(saved.copy(attachments = listOf(saved.attachments.single().copy(imageId = "other"))))
            assertEquals("see photo", open().record(testScope, "s1")?.text)
            observe(saved)
            val landed = open()
            assertNull(landed.record(testScope, "s1"))
            assertEquals("new", landed.recentInputs(testScope, "s1").single().attachmentBlocks.single().getString("imageId"))
        }
    }

    @Test
    fun enqueueRequiresDurableDraftAndCompleteUploadedSelectionBeforeTheFirstCall() = runTest {
        for (refuseDraft in listOf(true, false)) {
            val store = MemoryStorage()
            val storage = object : OutboxStorage by store {
                override suspend fun checkpoint(key: String, value: String): Boolean {
                    if (refuseDraft || value.contains("imageId")) return false
                    return store.checkpoint(key, value)
                }
            }
            val box = SessionOutbox(
                storage, CoroutineScope(UnconfinedTestDispatcher(testScheduler)), MutableStateFlow(CatalogState()),
                turnQuota = { _, _ -> null },
                upload = { _, _, files ->
                    assertFalse("no upload before the draft is durable", refuseDraft)
                    assertEquals("photo.png", files.single().name)
                    listOf(JSONObject(photo))
                },
                send = { _, _ -> throw AssertionError("no queue offer before exact local checkpoint") },
            )
            box.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
            assertTrue(box.submit(attachmentRecord("enqueue").copy(queuedAtSubmit = true)))
            val kept = box.record(testScope, "s1")!!
            assertEquals("failed", kept.phase)
            assertEquals("storage_quota_exceeded", kept.reason)
            assertEquals("see photo", kept.text)
            assertEquals("photo.png", kept.files.single().name)
            assertEquals(if (refuseDraft) 0 else 1, kept.attachmentBlocks.size)
        }
    }

    @Test
    fun editHasTwoDurableBoundariesAndNeitherFailureCanPublishOrSendPartialContent() = runTest {
        for (afterUpload in listOf(false, true)) {
            val store = MemoryStorage()
            val disk = object : OutboxStorage by store {
                override suspend fun checkpoint(key: String, value: String): Boolean {
                    val body = JSONObject(value).getJSONObject("input")
                    if (body.has("attachmentBlocks") == afterUpload) return false
                    write(key, value)
                    return true
                }
            }
            val tasks = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            val draft = editedInput()
            var composer = draft.text
            val outbox = SessionOutbox(
                disk, tasks, MutableStateFlow(CatalogState()), turnQuota = { _, _ -> null },
                upload = { _, _, _ ->
                    val saved = JSONObject(store.readAll().values.single()).getJSONObject("input")
                    assertEquals(sourceRevision, saved.getJSONObject("edit").getString("cid"))
                    assertEquals("photo.png", saved.getJSONArray("files").getJSONObject(0).getString("name"))
                    listOf(JSONObject(photo))
                },
                send = { _, _ -> throw AssertionError("no regular send") },
            )
            val result = outbox.saveQueuedEdit(draft, { composer = "" }) { throw AssertionError("no mutation") }
            assertEquals("storage_quota_exceeded", result.reason)
            if (!afterUpload) {
                assertEquals(draft.text, composer)
                assertTrue(store.readAll().isEmpty())
            } else {
                assertEquals("", composer)
                val kept = outbox.state.value.values.single()
                assertEquals("failed", kept.phase)
                assertEquals(draft.files.single().uri, kept.files.single().uri)
                assertTrue(kept.edit?.readyBlocks(kept) == null)
                assertFalse(outbox.sendEditAsNew(kept))
                assertEquals(setOf("/tmp/photo.png"), outbox.referencedImports())
            }
        }
    }

    @Test
    fun lostEditReplyReopensWithBothFilesAndRequiresExplicitNewInput() = runTest {
        val storage = MemoryStorage()
        val tasks = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val sent = mutableListOf<SendTextRequest>()
        fun open() = SessionOutbox(
            storage, tasks, MutableStateFlow(CatalogState()), turnQuota = { _, _ -> null },
            upload = { _, _, _ -> listOf(JSONObject(photo)) },
            send = { _, request -> sent += request; RuntimeResult.Sent("accepted") },
            inspectInput = { _, _ -> throw AssertionError("a saved edit is not a transfer or dispatch") },
        )
        val draft = editedInput()
        open().saveQueuedEdit(draft, {}) { command ->
            val recovery = open().state.value.values.single()
            assertEquals("unknown", recovery.phase)
            assertEquals("edit-operation", command.getString("queueOperationId"))
            assertEquals("new", recovery.attachmentBlocks.single().getString("imageId"))
            assertEquals("new", command.getJSONArray("attachmentBlocks").getJSONObject(0).getString("imageId"))
            RuntimeResult.QueueManaged("unknown")
        }
        val restored = open()
        restored.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true))
        restored.retry(testScope, "s1", draft.turnId)
        restored.acknowledge(testScope, "s1", setOf("queued", draft.turnId), transcriptLoaded = true)
        val pending = restored.state.value.values.single()
        assertEquals("unknown", pending.phase)
        assertTrue(sent.isEmpty())
        assertTrue(restored.sendEditAsNew(pending))
        assertFalse(restored.sendEditAsNew(pending))
        val next = sent.single()
        assertTrue(next.turnId !in setOf("queued", draft.turnId))
        assertEquals(draft.text, next.text)
        assertEquals(draft.quotes, next.quotes)
        assertEquals(draft.role, next.role)
        assertEquals(2, next.attachments.size)
        assertEquals("kept", next.attachments[0].getJSONObject("encryption").getJSONArray("parts").getString(0))
        assertFalse(next.attachments[0].has("editId"))
        assertEquals("new", next.attachments[1].getString("imageId"))
    }

    @Test
    fun interruptedEditUploadsOnlyOnExplicitResendAndForgettingItWinsWhileUploading() = runTest {
        for (forget in listOf(false, true)) {
            val disk = MemoryStorage()
            val tasks = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            val original = editedInput()
            val sent = mutableListOf<SendTextRequest>()
            val uploading = CompletableDeferred<Unit>()
            val proceed = CompletableDeferred<Unit>()
            fun open(interrupted: Boolean) = SessionOutbox(
                disk, tasks, MutableStateFlow(CatalogState()), turnQuota = { _, _ -> null },
                upload = { _, _, files ->
                    if (interrupted) null else {
                        assertEquals(original.files.single().uri, files.single().uri)
                        uploading.complete(Unit)
                        proceed.await()
                        listOf(JSONObject(photo))
                    }
                },
                send = { _, request -> sent += request; RuntimeResult.Sent("accepted") },
            )
            open(true).saveQueuedEdit(original, {}) { throw AssertionError("incomplete upload") }
            val restored = open(false)
            val guide = SessionOutbox.Foreground(live = true, streaming = true, steerable = true,
                queuedBehavior = AppPreferences.GUIDE, activeTurnId = "assistant-A")
            restored.setForeground(testScope, "s1", guide)
            val edit = restored.state.value.values.single()
            assertEquals("failed", edit.phase)
            assertFalse(uploading.isCompleted)
            val action = launch { assertEquals(!forget, restored.sendEditAsNew(edit)) }
            uploading.await()
            restored.setForeground(testScope, "s1", guide.copy(activeTurnId = "assistant-B"))
            if (forget) restored.forget(testScope, "s1", edit.turnId)
            proceed.complete(Unit)
            action.join()
            if (forget) {
                assertTrue(sent.isEmpty())
                assertTrue(disk.readAll().isEmpty())
            } else {
                assertTrue(sent.single().guide)
                assertEquals("assistant-A", sent.single().steerTarget)
                assertEquals("kept", sent.single().attachments.first().getString("fileId"))
                assertEquals("new", sent.single().attachments.last().getString("imageId"))
                assertEquals("sent", restored.state.value.values.single().phase)
            }
        }
    }

    @Test
    fun queueEditHandoffNeedsTheNewRevisionAndAuthorAcrossReopen() = runTest {
        for (receipt in listOf("ok", "gone", "missing-revision")) {
            val storage = MemoryStorage()
            val tasks = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
            fun open() = SessionOutbox(
                storage, tasks, MutableStateFlow(CatalogState()), turnQuota = { _, _ -> null },
                upload = { _, _, _ -> listOf(JSONObject(photo)) },
                send = { _, _ -> throw AssertionError("cannot submit on behalf of the user") },
            )
            open().saveQueuedEdit(editedInput(), {}) {
                if (receipt == "gone") RuntimeResult.QueueManaged("gone")
                else RuntimeResult.QueueManaged("ok", revisionId = savedRevision.takeIf { receipt == "ok" })
            }
            val restored = open()
            val saved = QueuedMessage(savedRevision, "queued", "see photo", "see photo", "see photo",
                quotes = listOf(QueuedQuote("quote", "excerpt", "detail")),
                attachments = listOf(QueuedAttachment("1", "file", fileId = "kept"), QueuedAttachment("2", "image", imageId = "new")),
                userId = testScope.accountId, revision = savedRevision.removePrefix("qr1:"))
            suspend fun observe(row: QueuedMessage) = restored.acknowledge(testScope, "s1", setOf("queued"),
                transcriptLoaded = true, visible = SessionInputLandings(queued = listOf(row)))
            observe(saved.copy(cid = sourceRevision, revision = sourceRevision.removePrefix("qr1:")))
            observe(saved.copy(userId = "other"))
            observe(saved.copy(quotes = listOf(saved.quotes.single().copy(text = "other"))))
            observe(saved.copy(attachments = saved.attachments.reversed()))
            restored.forgetQueued(testScope, "s1", "queued", sourceRevision)
            assertEquals("see photo", restored.state.value.values.single().text)
            observe(saved)
            if (receipt == "ok") {
                val reopened = open()
                assertTrue(reopened.state.value.isEmpty())
                val cached = reopened.recentInputs(testScope, "s1").single()
                assertEquals("queued", cached.turnId)
                assertEquals("excerpt", cached.quotes.single().snapshot)
                assertEquals(2, cached.attachmentBlocks.size)
                val resend = saved.copy(paused = true)
                reopened.moveQueuedInput(testScope, "s1", "m1", resend, true) { "rejected" }
                val retry = open()
                assertEquals("queued", retry.recentInputs(testScope, "s1").single().turnId)
                retry.moveQueuedInput(testScope, "s1", "m1", resend, true) { "unknown" }
                val moved = open()
                assertTrue(moved.recentInputs(testScope, "s1").isEmpty())
                assertEquals("queue-resend:queued", moved.record(testScope, "s1")?.turnId)
            } else assertEquals(if (receipt == "gone") "failed" else "unknown", restored.state.value.values.single().phase)
        }
    }

    @Test
    fun reconnectWakesTheRecordedMachineBeforeDispatchingTheWaitingTurnOnce() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace")))
        val events = mutableListOf<String>()
        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> error("text only") },
            send = { _, request ->
                events += "send:${request.turnId}"
                RuntimeResult.Sent("accepted")
            },
            onExplicitMachineSend = { scope, machine ->
                assertEquals(testScope, scope)
                events += "wake:$machine"
            },
        )
        assertTrue(outbox.submit(attachmentRecord("waiting").copy(files = emptyList(), previews = emptyList())))
        assertEquals("waiting", outbox.record(testScope, "s1")?.phase)
        events.clear() // A wake requested before reconnect could not reach the cloud.
        catalog.value = catalog.value.copy(phase = ConnectionPhase.LIVE)
        catalog.value = catalog.value.copy(phase = ConnectionPhase.DISCONNECTED)
        catalog.value = catalog.value.copy(phase = ConnectionPhase.LIVE)
        assertEquals(listOf("wake:m1", "send:waiting"), events)
        assertEquals("sent", outbox.record(testScope, "s1")?.phase)
    }

    @Test
    fun dispatchedScrollsMatchPostUploadQueueDecisionWhenForegroundFlipsDuringUpload() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE))
        var uploadGate = CompletableDeferred<List<JSONObject>>()
        val requests = mutableListOf<SendTextRequest>()
        val dispatched = mutableListOf<SessionOutbox.Dispatched>()

        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> uploadGate.await() },
            send = { _, req ->
                requests += req
                RuntimeResult.Sent("accepted")
            },
            sleep = { },
        )
        backgroundScope.launch(dispatcher) {
            outbox.dispatches.collect { dispatched += it }
        }

        // Case 1: busy/QUEUE at submit -> idle by the time attachment upload finishes -> direct send + scrolls.
        outbox.setForeground(
            testScope,
            "s1",
            SessionOutbox.Foreground(live = true, busy = true, streaming = true, steerable = true, queuedBehavior = AppPreferences.QUEUE),
        )
        assertTrue(outbox.submit(attachmentRecord("busy-to-idle")))
        assertTrue(dispatched.isEmpty())
        outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true, busy = false, streaming = false))
        uploadGate.complete(listOf(JSONObject(photo)))

        assertEquals(1, requests.size)
        assertFalse(requests[0].queue)
        assertEquals(listOf(SessionOutbox.Dispatched(testScope, "s1", "busy-to-idle", guide = false, queue = false)), dispatched)
        assertTrue(dispatched[0].scrollsToLatest)
        outbox.forget(testScope, "s1", "busy-to-idle")

        // Case 2: idle at submit -> busy/QUEUE by the time attachment upload finishes -> queued + no scroll.
        uploadGate = CompletableDeferred()
        assertTrue(outbox.submit(attachmentRecord("idle-to-busy")))
        assertEquals(1, dispatched.size)
        outbox.setForeground(
            testScope,
            "s1",
            SessionOutbox.Foreground(live = true, busy = true, streaming = true, steerable = true, queuedBehavior = AppPreferences.QUEUE),
        )
        uploadGate.complete(listOf(JSONObject(photo)))

        assertEquals(2, requests.size)
        assertTrue(requests[1].queue)
        assertEquals(SessionOutbox.Dispatched(testScope, "s1", "idle-to-busy", guide = false, queue = true), dispatched[1])
        assertFalse(dispatched[1].scrollsToLatest)
        outbox.forget(testScope, "s1", "idle-to-busy")

        // Case 3: failed upload emits no Dispatched event.
        uploadGate = CompletableDeferred()
        outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true, busy = false, streaming = false))
        assertTrue(outbox.submit(attachmentRecord("upload-fails")))
        uploadGate.completeExceptionally(RuntimeException("network error"))

        assertEquals(2, requests.size)
        assertEquals(2, dispatched.size)
        assertEquals("failed", outbox.record(testScope, "s1")?.phase)
    }
}
