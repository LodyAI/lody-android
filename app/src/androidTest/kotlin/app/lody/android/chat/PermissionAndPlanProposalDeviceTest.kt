package app.lody.android.chat

import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lody.android.designsystem.LodyTheme
import app.lody.android.diagnostics.CreateSessionProbeActivity
import app.lody.android.runtime.PermissionOption
import app.lody.android.runtime.PromptDiffLine
import app.lody.android.runtime.ProposalInspection
import app.lody.android.runtime.QuestionMeta
import app.lody.android.runtime.RuntimeEvent
import app.lody.android.runtime.RuntimeProtocol
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.ScheduleRule
import app.lody.android.runtime.SessionMessage
import app.lody.android.runtime.StepBlock
import app.lody.android.runtime.StepDetail
import app.lody.android.runtime.ToolPermission
import app.lody.android.runtime.TurnItem
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real Compose instrumentation coverage for the Android permission / ask-user-question sheet,
 * the Codex idle `proposed_plan` decision footer and assistant-carried `system_notice` proposals.
 */
@RunWith(AndroidJUnit4::class)
class PermissionAndPlanProposalDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val ui get() = instrumentation.uiAutomation
    private val scope = RuntimeScope("test-account", "test-workspace")

    private data class RespondCall(
        val entryId: String,
        val itemId: String,
        val requestId: String,
        val optionId: String,
        val answers: Map<String, Any>?,
    )

    @Before fun enableInteractiveWindows() {
        // Leave UiAutomation service info untouched; mutating it enables the client node cache and
        // makes accessibility snapshots stale across Compose state changes.
        // The jellyfish loading indicator is an endless frame animation that keeps the main thread
        // busy forever; freezing animations lets ActivityScenario close without hanging.
        ui.executeShellCommand("settings put global animator_duration_scale 0").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
    }

    @After fun restoreAnimationScale() {
        ui.executeShellCommand("settings delete global animator_duration_scale").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
    }

    private fun forceComposeAccessibility(view: android.view.View) {
        if (view.javaClass.name == "androidx.compose.ui.platform.AndroidComposeView") {
            runCatching {
                val method = view.javaClass.getMethod("forceAccessibilityForTesting", Boolean::class.javaPrimitiveType)
                method.invoke(view, true)
            }
        }
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) forceComposeAccessibility(view.getChildAt(index))
        }
    }

    private fun collect(root: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> {
        val found = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) {
            found += node
            for (index in 0 until node.childCount) node.getChild(index)?.let(::visit)
        }
        root?.let(::visit)
        return found
    }

    private fun allNodes(): List<AccessibilityNodeInfo> = collect(ui.rootInActiveWindow)

    private fun nodeLabels(node: AccessibilityNodeInfo): List<String> =
        listOfNotNull(node.text?.toString(), node.contentDescription?.toString())

    private fun visibleLabels(): String = allNodes()
        .flatMap(::nodeLabels)
        .filter { it.isNotBlank() }
        .distinct()
        .joinToString(" | ") { if (it.length > 80) it.take(80) + "…" else it }

    private fun waitForLabel(label: String, substring: Boolean = false, timeoutMs: Long = 10_000): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            allNodes().firstOrNull { node ->
                nodeLabels(node).any { if (substring) it.contains(label) else it == label }
            }?.let { return it }
            SystemClock.sleep(50)
        }
        throw AssertionError("Missing label '$label'. Visible: ${visibleLabels()}")
    }

    private fun waitForNode(description: String, timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (predicate()) return
            SystemClock.sleep(50)
        }
        throw AssertionError("Timed out waiting for $description. Visible: ${visibleLabels()}")
    }

    private fun hasLabel(label: String, substring: Boolean = false): Boolean = allNodes().any { node ->
        nodeLabels(node).any { if (substring) it.contains(label) else it == label }
    }

    private fun selected(label: String, substring: Boolean = false): Boolean = allNodes().filter { node ->
        nodeLabels(node).any { if (substring) it.contains(label) else it == label }
    }.map(::clickableAncestor).any { node ->
        node.isChecked || node.isSelected || node.stateDescription?.toString() == "Selected"
    }

    private fun assertSheetCloseAtEnd(title: String) {
        val closeRect = android.graphics.Rect().also { clickable("Close").getBoundsInScreen(it) }
        val titleRect = android.graphics.Rect().also { waitForLabel(title).getBoundsInScreen(it) }
        val screenWidth = instrumentation.targetContext.resources.displayMetrics.widthPixels
        assertTrue(
            "Sheet close must sit on the right: close=$closeRect screenWidth=$screenWidth",
            closeRect.centerX() > screenWidth * 3 / 4,
        )
        assertTrue(
            "Centred sheet title must not overlap the right close: title=$titleRect close=$closeRect",
            titleRect.right <= closeRect.left,
        )
        assertTrue(
            "Sheet title stays centred: title=$titleRect screenWidth=$screenWidth",
            kotlin.math.abs(titleRect.centerX() - screenWidth / 2) <= 3,
        )
    }

    private fun clickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        var current: AccessibilityNodeInfo? = node
        while (current != null && !current.isClickable) current = current.parent
        return current ?: node
    }

    private fun clickable(label: String, index: Int = 0, substring: Boolean = false): AccessibilityNodeInfo {
        waitForLabel(label, substring)
        val matches = allNodes().filter { node ->
            nodeLabels(node).any { if (substring) it.contains(label) else it == label }
        }.map(::clickableAncestor)
        return matches.getOrNull(index) ?: throw AssertionError("No clickable '$label' at $index. Visible: ${visibleLabels()}")
    }

    private fun tapBounds(rect: android.graphics.Rect) {
        val x = rect.centerX()
        val y = rect.centerY()
        ui.executeShellCommand("input tap $x $y").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
        instrumentation.waitForIdleSync()
        SystemClock.sleep(250)
    }

    private fun click(label: String, index: Int = 0, substring: Boolean = false) {
        val target = clickable(label, index, substring)
        val rect = android.graphics.Rect().also { target.getBoundsInScreen(it) }
        // Compose merged semantics rows (radio/checkbox options, plan header) do not always honor
        // the accessibility ACTION_CLICK; tap their on-screen bounds as a user would.
        if (rect.width() > 0 && rect.height() > 0) {
            tapBounds(rect)
        } else {
            assertTrue("Click failed for '$label'", target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            instrumentation.waitForIdleSync()
            SystemClock.sleep(200)
        }
    }

    private fun setField(placeholder: String, value: String) {
        waitForLabel(placeholder)
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < deadline) {
            val fields = allNodes().filter { candidate ->
                candidate.isEditable || candidate.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
            }
            val target = fields.firstOrNull { candidate ->
                nodeLabels(candidate).any { it.contains(placeholder) }
            } ?: fields.firstOrNull()
            if (target != null) {
                val canSetText = target.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
                if (canSetText) {
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
                    }
                    target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                } else {
                    // Fallback for a field whose semantics expose focus but not SetText.
                    val rect = android.graphics.Rect().also { target.getBoundsInScreen(it) }
                    if (rect.width() > 0 && rect.height() > 0) tapBounds(rect)
                    else target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    SystemClock.sleep(250)
                    ui.executeShellCommand("input text ${value.replace(" ", "%s")}").use {
                        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
                    }
                }
                instrumentation.waitForIdleSync()
                SystemClock.sleep(200)
                // The field's contentDescription keeps the placeholder text, so verify the value
                // itself (masked secret input reports non-blank glyphs instead of the raw value).
                if (fieldApplied(placeholder, value)) return
            }
            SystemClock.sleep(150)
        }
        throw AssertionError("Could not set '$placeholder' to '$value'. Visible: ${visibleLabels()}")
    }

    private fun fieldApplied(placeholder: String, value: String): Boolean = allNodes().any { node ->
        val text = node.text?.toString().orEmpty()
        nodeLabels(node).any { it.contains(value) } ||
            (node.isEditable && text.isNotBlank() && text != placeholder)
    }

    private fun capture(name: String) {
        val bitmap = ui.takeScreenshot() ?: return
        val directory = instrumentation.targetContext.getExternalFilesDir("permission-plan-proposal") ?: return
        directory.mkdirs()
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int = 400) {
        ui.executeShellCommand("input swipe $x1 $y1 $x2 $y2 $durationMs").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
        instrumentation.waitForIdleSync()
        SystemClock.sleep(400)
    }

    private fun assistantEntry(
        message: SessionMessage,
        finished: Boolean = !message.streaming,
        worked: String = "",
        who: String = "Codex",
    ): ChatEntry.Assistant {
        val prose = message.items.mapNotNull { item ->
            val text = when (item) {
                is TurnItem.Text -> item.text
                is TurnItem.Thought -> item.text
                is TurnItem.ProposedPlan -> item.markdown
                is TurnItem.Tool -> item.plan
                else -> null
            } ?: return@mapNotNull null
            item.id to MarkdownBlocks(listOf(text), streaming = false)
        }.toMap()
        return ChatEntry.Assistant(
            id = message.id,
            layout = TurnLayout.build(message.id, message.items, finished = finished),
            prose = prose,
            who = TurnIdentity(who),
            worked = worked,
            working = message.streaming,
        )
    }

    @Composable
    private fun PermissionFixture(
        holders: ChatDecisionHolders,
        messages: List<SessionMessage>,
        entries: List<ChatEntry>,
        controlReady: Boolean = true,
        awaitingUserSince: Long? = null,
        loadDetail: (suspend (entryId: String, itemId: String) -> StepDetail)? = null,
        respond: PermissionResponder? = null,
    ) {
        LaunchedEffect(messages) { holders.updateFromMessages(messages) }
        Box(Modifier.fillMaxSize()) {
            CompositionLocalProvider(
                LocalAnsweredPermissionIds provides holders.permissionGate.answeredRequestIds,
                LocalOnPermissionAnswered provides { reqId ->
                    val gate = holders.permissionGate
                    holders.permissionGate = if (gate.open && holders.pendingPermissionTarget?.requestId == reqId) {
                        gate.closed(answeredRequestId = reqId)
                    } else {
                        gate.markAnswered(reqId)
                    }
                },
            ) {
                ChatTranscript(entries, Modifier.fillMaxSize(), respondPermission = respond)
            }
        }
        PermissionSheetHost(
            scope = scope,
            sessionId = "session-1",
            tabClosed = false,
            selectingForShare = false,
            controlReady = controlReady,
            holders = holders,
            confirmed = app.lody.android.rememberConfirmedActions(androidx.compose.runtime.remember { androidx.compose.material3.SnackbarHostState() }),
            awaitingUserSince = awaitingUserSince,
            loadDetail = loadDetail ?: { _, _ -> StepDetail(emptyList()) },
            respond = respond,
        )
    }

    // ---------------------------------------------------------------- 1. PermissionSheet

    @Test fun thinkPermissionWithQuestionRendersInTranscriptAndAutoOpensGlassSheet() {
        val meta = QuestionMeta(
            allowCustomAnswer = false,
            questions = listOf(
                QuestionMeta.Question(
                    id = "scope",
                    header = "Scope",
                    question = "Which module?",
                    options = listOf(QuestionMeta.Option("Android", description = "Kotlin app", preview = "app/src/main")),
                    multiSelect = false,
                ),
            ),
        )
        val tool = TurnItem.Tool(
            id = "q-1",
            kind = "think",
            title = "Clarify target",
            status = "pending",
            awaitingPermission = true,
            permission = ToolPermission(
                requestId = "req-think",
                pending = true,
                options = listOf(PermissionOption("allow", "Submit answers", "allow_once")),
                question = true,
                questions = meta,
            ),
        )
        val message = SessionMessage(
            id = "a-think",
            role = "assistant",
            text = "",
            streaming = false,
            items = listOf(TurnItem.Text("ans", "One question before I continue."), tool),
        )
        val layout = TurnLayout.build(message.id, message.items, finished = false)
        val group = layout.blocks.filterIsInstance<TurnLayout.Activity>().firstOrNull { block ->
            block.items.any { (it as? TurnItem.Tool)?.id == "q-1" }
        }
        assertNotNull("A think step carrying a pending permission must survive TurnLayout", group)
        assertTrue("Pending permission group stays open (attention)", group!!.attention)
        assertTrue("Pending permission group stays visible", group in layout.visible)
        val holders = ChatDecisionHolders(scope)
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        PermissionFixture(
                            holders = holders,
                            messages = listOf(message),
                            entries = listOf(assistantEntry(message, finished = false)),
                            respond = { _, _, _, _, _ -> "accepted" },
                        )
                    }
                }
            }
            // The step reaches the conversation and auto-opens the Glass question sheet.
            waitForLabel("Questions")
            waitForLabel("Which module?")
            waitForLabel("Android", substring = true)
            waitForLabel("Choose one answer")
            assertSheetCloseAtEnd("Questions")
            capture("01-think-question-sheet")
            assertTrue("Opening a question sheet must not auto-open a plan sheet", !hasLabel("Permission Request"))
            click("Close")
            waitForNode("question sheet dismissed") { !hasLabel("Questions") }
            // Once the modal sheet is dismissed the step itself is rendered inline in the transcript.
            waitForLabel("Clarify target", substring = true)
            waitForLabel("Awaiting approval")
            waitForLabel("Which module?")
            capture("01b-think-transcript-inline")
            SystemClock.sleep(300)
            assertFalse("Dismissed question sheet must not reopen", hasLabel("Questions"))
        }
    }

    @Test fun inlineQuestionFreeTextFieldUsesGlassFormStyleAndSubmits() {
        val meta = QuestionMeta(
            allowCustomAnswer = true,
            questions = listOf(
                QuestionMeta.Question(
                    id = "scope",
                    header = "Scope",
                    question = "Where should it go?",
                    options = listOf(
                        QuestionMeta.Option("Android", description = "Kotlin app"),
                        QuestionMeta.Option("Kotlin", description = "Shared module"),
                    ),
                    multiSelect = false,
                ),
            ),
        )
        val tool = TurnItem.Tool(
            id = "q-inline",
            kind = "think",
            title = "Clarify target",
            status = "pending",
            awaitingPermission = true,
            permission = ToolPermission(
                requestId = "req-inline",
                pending = true,
                options = listOf(
                    PermissionOption("q-allow", "Submit answers", "allow_once"),
                    PermissionOption("q-decline", "Decline", "reject_once"),
                ),
                question = true,
                questions = meta,
            ),
        )
        val message = SessionMessage(
            id = "a-inline",
            role = "assistant",
            text = "",
            streaming = false,
            items = listOf(tool),
        )
        val calls = mutableListOf<RespondCall>()
        val respond: PermissionResponder = { entryId, itemId, requestId, optionId, answers ->
            calls += RespondCall(entryId, itemId, requestId, optionId, answers)
            "accepted"
        }
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        // Inline card only (no PermissionSheetHost): the free-text field must be
                        // usable directly inside the transcript card.
                        ChatTranscript(
                            listOf(assistantEntry(message, finished = false)),
                            Modifier.fillMaxSize(),
                            respondPermission = respond,
                        )
                    }
                }
            }
            waitForLabel("Where should it go?")
            waitForLabel("Other…")
            waitForLabel("Android", substring = true)
            waitForLabel("Kotlin", substring = true)
            assertTrue("Inline form has no inline text field", allNodes().none { it.isEditable })
            capture("17-inline-question-form")
            // The Other… row opens the shared Glass answer dialog instead of an inline field.
            click("Other…")
            waitForLabel("Scope")
            waitForLabel("Where should it go?")
            waitForLabel("Done")
            waitForLabel("Cancel")
            val cancelRect = android.graphics.Rect().also { clickable("Cancel").getBoundsInScreen(it) }
            val doneRect = android.graphics.Rect().also { clickable("Done").getBoundsInScreen(it) }
            assertTrue("Cancel must sit left of Done: cancel=$cancelRect done=$doneRect", cancelRect.right <= doneRect.left)
            assertTrue(
                "Cancel and Done must share the row equally: cancel=$cancelRect done=$doneRect",
                kotlin.math.abs(cancelRect.width() - doneRect.width()) <= 1,
            )
            setField("Other…", "Inline note")
            capture("18-question-custom-dialog")
            click("Done")
            waitForNode("custom dialog closed") { !hasLabel("Done") }
            waitForNode("entered custom answer is the row title") { hasLabel("Inline note") }
            waitForNode("custom row selected") { selected("Inline note") }
            waitForNode("Submit enabled after inline answer") { clickable("Submit answers").isEnabled }
            capture("17-inline-question-custom-row")
            click("Submit answers")
            waitForNode("inline respond callback") { calls.size == 1 }
            assertEquals(RespondCall("a-inline", "q-inline", "req-inline", "q-allow", mapOf("scope" to "Inline note")), calls.single())
        }
    }

    @Test fun pendingPermissionSheetShowsSubjectOptionsAndSendsExactResponse() {
        val tool = TurnItem.Tool(
            id = "cmd-1",
            kind = "execute",
            title = "Run command",
            status = "pending",
            path = "build/tmp",
            awaitingPermission = true,
            hasDetail = true,
            permission = ToolPermission(
                requestId = "req-cmd-1",
                pending = true,
                options = listOf(
                    PermissionOption("allow-once", "Allow once", "allow_once"),
                    PermissionOption("allow-always", "Always allow", "allow_always"),
                    PermissionOption("reject", "Deny", "reject_once"),
                ),
            ),
        )
        val message = SessionMessage(
            id = "a-perm",
            role = "assistant",
            text = "",
            streaming = false,
            items = listOf(tool),
        )
        val calls = mutableListOf<RespondCall>()
        val respond: PermissionResponder = { entryId, itemId, requestId, optionId, answers ->
            calls += RespondCall(entryId, itemId, requestId, optionId, answers)
            "accepted"
        }
        val detail = StepDetail(listOf(StepBlock.Command("rm -rf build/tmp", "/workspace/project")))
        val holders = ChatDecisionHolders(scope)
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        PermissionFixture(
                            holders = holders,
                            messages = listOf(message),
                            entries = listOf(assistantEntry(message, finished = false)),
                            loadDetail = { entryId, itemId ->
                                assertEquals("a-perm", entryId)
                                assertEquals("cmd-1", itemId)
                                detail
                            },
                            respond = respond,
                        )
                    }
                }
            }
            waitForLabel("Permission Request")
            waitForLabel("Run command")
            waitForLabel("\$ rm -rf build/tmp")
            waitForLabel("/workspace/project")
            waitForLabel("Allow once")
            waitForLabel("Always allow")
            waitForLabel("Deny")
            assertSheetCloseAtEnd("Permission Request")
            capture("02-permission-sheet")
            click("Allow once")
            waitForNode("respond callback") { calls.size == 1 }
            assertEquals(
                RespondCall("a-perm", "cmd-1", "req-cmd-1", "allow-once", null),
                calls.single(),
            )
            // answered closes the sheet; the inline card shares the answered-request state.
            waitForNode("sheet closed") { !hasLabel("Permission Request") }
            waitForLabel("Permission Approved")
            SystemClock.sleep(400)
            assertFalse("Answered request must not reopen", hasLabel("Permission Request"))
            scenario.onActivity { assertFalse(holders.permissionGate.open) }
            capture("03-permission-answered-inline")
        }
    }

    @Test fun askUserQuestionSheetCoversSingleMultiCustomSecretAndStepNavigation() {
        val meta = QuestionMeta(
            allowCustomAnswer = false,
            questions = listOf(
                QuestionMeta.Question(
                    id = "scope",
                    header = "Scope",
                    question = "Which module?",
                    options = listOf(
                        QuestionMeta.Option("Android", description = "Kotlin app", preview = "app/src/main"),
                        QuestionMeta.Option("iOS"),
                    ),
                    multiSelect = false,
                ),
                QuestionMeta.Question(
                    id = "checks",
                    header = "Checks",
                    question = "Which checks?",
                    options = listOf(QuestionMeta.Option("Tests"), QuestionMeta.Option("Lint")),
                    multiSelect = true,
                    allowCustomAnswer = true,
                ),
                QuestionMeta.Question(
                    id = "summary",
                    header = "Summary",
                    question = "Describe the change",
                    options = emptyList(),
                    multiSelect = false,
                ),
                QuestionMeta.Question(
                    id = "token",
                    header = "Token",
                    question = "API token",
                    options = emptyList(),
                    multiSelect = false,
                    isSecret = true,
                ),
            ),
        )
        val tool = TurnItem.Tool(
            id = "q-1",
            kind = "think",
            title = "Gather requirements",
            status = "pending",
            awaitingPermission = true,
            permission = ToolPermission(
                requestId = "req-q",
                pending = true,
                options = listOf(
                    PermissionOption("q-allow", "Submit answers", "allow_once"),
                    PermissionOption("q-decline", "Decline", "reject_once"),
                ),
                question = true,
                questions = meta,
            ),
        )
        val message = SessionMessage(
            id = "a-q",
            role = "assistant",
            text = "",
            streaming = false,
            items = listOf(tool),
        )
        val calls = mutableListOf<RespondCall>()
        val respond: PermissionResponder = { entryId, itemId, requestId, optionId, answers ->
            calls += RespondCall(entryId, itemId, requestId, optionId, answers)
            "accepted"
        }
        val holders = ChatDecisionHolders(scope)
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        PermissionFixture(
                            holders = holders,
                            messages = listOf(message),
                            entries = listOf(assistantEntry(message, finished = false)),
                            respond = respond,
                        )
                    }
                }
            }
            waitForLabel("Questions")
            // Step 1: single choice; the clickable row shows a trailing checkmark (selected).
            waitForLabel("Which module?")
            assertSheetCloseAtEnd("Questions")
            waitForLabel("app/src/main", substring = true)
            waitForLabel("Decline")
            assertFalse("Next must be disabled with an unanswered page", clickable("Next").isEnabled)
            click("Android", substring = true)
            waitForNode("Android row selected with checkmark") { selected("Android", substring = true) }
            waitForNode("Next enabled after single choice") { clickable("Next").isEnabled }
            capture("04-question-single")
            click("Next")

            // Step 2: multi-select rows plus the custom answer row/dialog; accepting text replaces
            // the choices and choosing a choice clears the custom text.
            waitForLabel("Which checks?")
            waitForLabel("Choose one or more answers")
            click("Other…")
            waitForLabel("Checks")
            waitForLabel("Which checks?")
            waitForLabel("Done")
            waitForLabel("Cancel")
            setField("Other…", "  Custom note  ")
            click("Done")
            waitForNode("custom dialog closed") { !hasLabel("Done") }
            waitForNode("trimmed custom answer is the row title") { hasLabel("Custom note") }
            waitForNode("custom row selected") { selected("Custom note") }
            waitForNode("custom text enables Next") { clickable("Next").isEnabled }
            click("Tests")
            waitForNode("choosing an option clears the custom text") { !hasLabel("Custom note") && !selected("Other…") }
            waitForNode("Tests row selected") { selected("Tests") }
            click("Lint")
            waitForNode("multi-select rows selected") { selected("Tests") && selected("Lint") }
            click("Tests")
            waitForNode("clicking a selected multi row deselects it") { !selected("Tests") && selected("Lint") }
            click("Tests")
            waitForNode("re-selecting restores both") { selected("Tests") && selected("Lint") }
            assertTrue("Next enabled for multi-select", clickable("Next").isEnabled)
            capture("05-question-multi")
            click("Next")

            // Step 3: free-text question uses the `Your answer` row and the Glass dialog.
            waitForLabel("Describe the change")
            waitForLabel("Type your answer")
            click("Your answer")
            waitForLabel("Summary")
            waitForLabel("Describe the change")
            setField("Your answer", "Fix the sheet")
            click("Done")
            waitForNode("entered free text is the row title") { hasLabel("Fix the sheet") && selected("Fix the sheet") }
            waitForNode("typed text enables Next") { clickable("Next").isEnabled }
            click("Next")

            // Step 4: secret free text; the dialog masks input and the row shows the mask, not the
            // plaintext, while the submitted answers carry the plaintext.
            waitForLabel("API token")
            waitForLabel("Submit answers")
            click("Your answer")
            waitForLabel("Token")
            waitForLabel("API token")
            setField("Your answer", "s3cr3t")
            waitForNode("secret field does not expose plaintext") {
                allNodes().none { node -> nodeLabels(node).any { it.contains("s3cr3t") } }
            }
            capture("06-question-secret-dialog")
            click("Done")
            waitForNode("secret dialog closed") { !hasLabel("Done") }
            waitForNode("secret row shows mask and checkmark") { hasLabel("••••••••") && selected("••••••••") }
            assertFalse("Secret row must not leak plaintext", hasLabel("s3cr3t", substring = true))
            waitForNode("secret answer enables Submit") { clickable("Submit answers").isEnabled }
            capture("06-question-secret")
            click("Submit answers")

            waitForNode("respond callback") { calls.size == 1 }
            val call = calls.single()
            assertEquals("a-q", call.entryId)
            assertEquals("q-1", call.itemId)
            assertEquals("req-q", call.requestId)
            assertEquals("q-allow", call.optionId)
            assertEquals("Android", call.answers?.get("scope"))
            assertEquals(setOf("Tests", "Lint"), (call.answers?.get("checks") as List<*>).toSet())
            assertEquals("Fix the sheet", call.answers?.get("summary"))
            assertEquals("s3cr3t", call.answers?.get("token"))
            waitForNode("sheet closed after submit") { !hasLabel("Questions") }
            waitForLabel("Permission Approved")
        }
    }

    @Test fun switchModePlanApprovalStaysInlineAndDoesNotAutoOpenModalSheet() {
        val tool = TurnItem.Tool(
            id = "sw-1",
            kind = "switch_mode",
            title = "Approve plan",
            status = "pending",
            awaitingPermission = true,
            plan = "## Plan\n\n1. Ship the change",
            permission = ToolPermission(
                requestId = "req-plan",
                pending = true,
                options = listOf(
                    PermissionOption("approve", "Approve plan", "allow_once"),
                    PermissionOption("reject", "Reject", "reject_once"),
                ),
            ),
        )
        val message = SessionMessage(
            id = "a-switch",
            role = "assistant",
            text = "",
            streaming = false,
            items = listOf(tool),
        )
        assertEquals("switch_mode with a carried plan is an inline approval", true, PendingPermissionExtractor.first(listOf(message))?.showsPlan)
        val calls = mutableListOf<RespondCall>()
        val holders = ChatDecisionHolders(scope)
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        PermissionFixture(
                            holders = holders,
                            messages = listOf(message),
                            entries = listOf(assistantEntry(message, finished = true)),
                            respond = { entryId, itemId, requestId, optionId, answers ->
                                calls += RespondCall(entryId, itemId, requestId, optionId, answers)
                                "accepted"
                            },
                        )
                    }
                }
            }
            waitForLabel("Proposed Plan")
            waitForLabel("Ship the change", substring = true)
            waitForLabel("Approve plan")
            waitForLabel("Reject")
            SystemClock.sleep(600)
            assertFalse("Plan approval must stay inline, not open the modal sheet", hasLabel("Permission Request"))
            scenario.onActivity { assertFalse(holders.permissionGate.open) }
            capture("07-switch-mode-inline-plan")
            click("Approve plan")
            waitForNode("inline respond callback") { calls.size == 1 }
            assertEquals(RespondCall("a-switch", "sw-1", "req-plan", "approve", null), calls.single())
            waitForNode("Decline option disappears after answer") { !hasLabel("Reject") }
            assertFalse("Plan approval must still never open the modal sheet", hasLabel("Permission Request"))
        }
    }

    @Test fun dismissedRequestIdStaysSuppressedWhileANewRequestIdAutoOpens() {
        fun message(requestId: String, title: String) = SessionMessage(
            id = "a-dismiss",
            role = "assistant",
            text = "",
            streaming = false,
            items = listOf(
                TurnItem.Tool(
                    id = "cmd-$requestId",
                    kind = "execute",
                    title = title,
                    status = "pending",
                    awaitingPermission = true,
                    permission = ToolPermission(
                        requestId = requestId,
                        pending = true,
                        options = listOf(
                            PermissionOption("allow", "Allow once", "allow_once"),
                            PermissionOption("deny", "Deny", "reject_once"),
                        ),
                    ),
                ),
            ),
        )
        val messages = mutableStateOf(listOf(message("req-1", "Run command")))
        val holders = ChatDecisionHolders(scope)
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        val current = messages.value
                        PermissionFixture(
                            holders = holders,
                            messages = current,
                            entries = current.map { assistantEntry(it, finished = false) },
                            respond = { _, _, _, _, _ -> "accepted" },
                        )
                    }
                }
            }
            waitForLabel("Permission Request")
            click("Close")
            waitForNode("sheet dismissed") { !hasLabel("Permission Request") }
            scenario.onActivity {
                assertFalse(holders.permissionGate.open)
                assertTrue("req-1 recorded as dismissed", "req-1" in holders.permissionGate.dismissedRequestIds)
            }
            // Re-deliver the same requestId (even with a new title/target instance): stays suppressed.
            scenario.onActivity { messages.value = listOf(message("req-1", "Run command again")) }
            SystemClock.sleep(700)
            assertFalse("Dismissed requestId must not automatically reopen", hasLabel("Permission Request"))
            scenario.onActivity { assertFalse(holders.permissionGate.open) }
            // A new requestId auto-opens again.
            scenario.onActivity { messages.value = listOf(message("req-2", "Run another command")) }
            waitForLabel("Permission Request")
            waitForLabel("Run another command")
            scenario.onActivity {
                assertTrue(holders.permissionGate.open)
                assertTrue("New request opened automatically", holders.permissionGate.openedAutomatically)
                assertEquals("req-2", holders.pendingPermissionTarget?.requestId)
            }
            capture("08-new-request-reopened")
        }
    }

    @Test fun permissionSheetShowsWaitingStateBeforeControlReady() {
        val holders = ChatDecisionHolders(scope)
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        Box(Modifier.fillMaxSize()) {
                            PermissionSheetHost(
                                scope = scope,
                                sessionId = "session-wait",
                                tabClosed = false,
                                selectingForShare = false,
                                controlReady = false,
                                holders = holders,
                                confirmed = app.lody.android.rememberConfirmedActions(androidx.compose.runtime.remember { androidx.compose.material3.SnackbarHostState() }),
                                awaitingUserSince = 1_000L,
                                loadDetail = { _, _ -> StepDetail(emptyList()) },
                                respond = null,
                            )
                        }
                    }
                }
            }
            waitForLabel("Permission Request")
            waitForLabel("Waiting for your answer")
            capture("09-permission-waiting")
        }
    }

    // ---------------------------------------------------------------- 2. Codex proposed_plan decision

    private fun codexPlanMarkdown(): String = buildString {
        append("## Implementation plan\n\n")
        append("1. Add the decision extractor.\n")
        append("2. Parse the plan metadata.\n")
        append("3. Render the decision footer.\n")
        append("4. Keep the plan expanded.\n")
        append("5. Handle execute and discuss.\n")
        append("6. Show pending and failure states.\n")
        append("7. Fall back safely when delivery is unknown.\n")
        append("8. Finish with the marker: final-plan-step\n")
    }

    private fun codexPlanEntry(markdown: String = codexPlanMarkdown()): ChatEntry.Assistant {
        val plan = TurnItem.ProposedPlan(
            id = "p-1",
            markdown = markdown,
            streaming = false,
            status = "completed",
            isLatest = true,
            turnId = "turn-1",
        )
        val items = listOf(TurnItem.Text("ans", "Here is the plan I propose."), plan)
        return ChatEntry.Assistant(
            id = "a-plan",
            layout = TurnLayout.build("a-plan", items, finished = true),
            prose = mapOf(
                "ans" to MarkdownBlocks(listOf("Here is the plan I propose."), streaming = false),
                "p-1" to MarkdownBlocks(listOf(markdown), streaming = false),
            ),
            who = TurnIdentity("Codex"),
            working = false,
            agentType = "codex",
        )
    }

    @Test fun codexPlanDecisionFooterDrivesExecuteDiscussPendingFailedAndUnknown() {
        val state = mutableStateOf<CodexPlanDecisionUiState?>(
            CodexPlanDecisionUiState(
                entryId = "a-plan",
                itemId = "p-1",
                turnId = "turn-1",
                pending = false,
                enabled = true,
                phase = "",
                discussEnabled = true,
            ),
        )
        var executes = 0
        var discusses = 0
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        ChatTranscript(
                            listOf(codexPlanEntry()),
                            Modifier.fillMaxSize(),
                            codexPlanDecision = CodexPlanDecisionActions(
                                state = state.value,
                                onExecute = { executes++ },
                                onDiscuss = { discusses++ },
                            ),
                        )
                    }
                }
            }
            waitForLabel("Proposed Plan")
            waitForLabel("Execute")
            waitForLabel("Execute plan")
            waitForLabel("Continue discussing")
            scenario.onActivity { activity -> forceComposeAccessibility(activity.window.decorView) }
            // The decision footer keeps even a long plan fully open (defaultOpen).
            waitForNode("long plan expanded") {
                allNodes().any { it.stateDescription?.toString() == "Expanded" }
            }
            assertTrue("Long plan content is present", hasLabel("final-plan-step", substring = true))
            assertEquals("Execute plan", waitForLabel("Execute plan").contentDescription?.toString())
            val executeButton = clickable("Execute plan")
            assertTrue("Execute is enabled", executeButton.isEnabled)
            val discussButton = clickable("Continue discussing")
            assertTrue("Discuss is enabled", discussButton.isEnabled)
            val executeRect = android.graphics.Rect().also { executeButton.getBoundsInScreen(it) }
            val discussRect = android.graphics.Rect().also { discussButton.getBoundsInScreen(it) }
            val density = instrumentation.targetContext.resources.displayMetrics.density
            assertTrue(
                "Buttons are content-sized, not equal-weight: execute=$executeRect discuss=$discussRect",
                discussRect.width() > executeRect.width() + (16 * density).toInt(),
            )
            val discussText = waitForLabel("Continue discussing")
            val discussTextRect = android.graphics.Rect().also { discussText.getBoundsInScreen(it) }
            assertTrue(
                "Full discussion label fits inside its pill: text=$discussTextRect pill=$discussRect",
                discussTextRect.left >= discussRect.left && discussTextRect.right <= discussRect.right,
            )
            capture("10-codex-plan-decision")
            click("Execute plan")
            waitForNode("onExecute callback") { executes == 1 }

            scenario.onActivity {
                state.value = state.value!!.copy(pending = true, enabled = false, phase = "pending", discussEnabled = false)
            }
            SystemClock.sleep(800)
            capture("11-codex-plan-sending")
            // While sending, both decision buttons are disabled and the execute slot shows loading.
            waitForNode("two disabled decision buttons") {
                allNodes().count { it.isClickable && !it.isEnabled } >= 2
            }
            waitForNode("loading slot replaces the execute label") { hasLabel("Sending…") && !hasLabel("Execute") }
            val executeDuringPending = clickable("Sending…")
            assertFalse("Execute is disabled while sending", executeDuringPending.isEnabled)
            assertEquals("Execute plan", waitForLabel("Execute plan").contentDescription?.toString())
            assertFalse(
                "Disabled execute button must not fire again",
                executeDuringPending.performAction(AccessibilityNodeInfo.ACTION_CLICK),
            )
            val discussDuringPending = clickable("Continue discussing")
            assertFalse("Discuss is disabled while sending", discussDuringPending.isEnabled)
            assertFalse(
                "Disabled discuss button must not fire again",
                discussDuringPending.performAction(AccessibilityNodeInfo.ACTION_CLICK),
            )
            SystemClock.sleep(250)
            assertEquals("Disabled execute button must not fire again", 1, executes)
            assertEquals("Disabled discuss button must not fire again", 0, discusses)

            scenario.onActivity {
                state.value = state.value!!.copy(pending = false, enabled = true, phase = "failed", discussEnabled = true)
            }
            waitForLabel("The plan was not sent. Try again.")
            waitForLabel("Execute")
            waitForNode("Execute re-enabled after failure") { clickable("Execute plan").isEnabled }
            capture("12-codex-plan-failed")
            click("Continue discussing")
            waitForNode("onDiscuss callback") { discusses == 1 }

            scenario.onActivity {
                state.value = state.value!!.copy(pending = false, enabled = false, phase = "unknown", discussEnabled = true)
            }
            waitForLabel("Delivery is unconfirmed. Check the conversation before sending again.")
            assertFalse("Unknown outcome disables Execute", clickable("Execute plan").isEnabled)
            assertTrue("Unknown outcome keeps Continue discussing available", clickable("Continue discussing").isEnabled)
            capture("13-codex-plan-unknown")
            click("Continue discussing")
            waitForNode("onDiscuss callback from unknown") { discusses == 2 }

            scenario.onActivity { state.value = null }
            waitForNode("footer removed once state clears") { !hasLabel("Execute plan") && !hasLabel("Continue discussing") }
        }
    }

    @Test fun codexPlanDecisionOnlyOfferedForLatestCompletedIdlePlanAndHistoryPlanClamps() {
        val completed = TurnItem.ProposedPlan(
            id = "p-1",
            markdown = "## Plan\n\n1. Do the work",
            status = "completed",
            isLatest = true,
            turnId = "turn-1",
        )
        fun assistant(id: String, vararg items: TurnItem) =
            SessionMessage(id = id, role = "assistant", text = "", streaming = false, items = items.toList())
        assertNull(
            "Delta plan offers no decision",
            CodexPlanDecisionExtractor.latestCompleted(listOf(assistant("a-1", completed.copy(status = "delta", streaming = true)))),
        )
        assertNull(
            "Non-latest completed plan offers no decision",
            CodexPlanDecisionExtractor.latestCompleted(listOf(assistant("a-1", completed.copy(isLatest = false)))),
        )
        assertNull(
            "User turn after the plan consumes it",
            CodexPlanDecisionExtractor.latestCompleted(
                listOf(
                    assistant("a-1", completed),
                    SessionMessage(id = "u-1", role = "user", text = "Go on", streaming = false),
                ),
            ),
        )
        assertNull(
            "Turn with a switch_mode approval is not a Codex idle decision",
            CodexPlanDecisionExtractor.latestCompleted(
                listOf(
                    assistant(
                        "a-1",
                        completed,
                        TurnItem.Tool(
                            id = "sw",
                            kind = "switch_mode",
                            title = "Approve",
                            status = "pending",
                            permission = ToolPermission("req-sw", true, emptyList()),
                        ),
                    ),
                ),
            ),
        )
        val target = CodexPlanDecisionExtractor.latestCompleted(listOf(assistant("a-1", completed)))
        assertEquals(CodexPlanTarget("a-1", "p-1", "turn-1"), target)
        val holders = ChatDecisionHolders(scope)
        fun actions(enabled: Boolean) = buildCodexPlanDecisionActions(
            holders, enabled, emptyList(), submit = { error("unavailable") }, retry = { error("no failed input") },
        )
        holders.codexPlanTarget = target
        assertNull("Non-idle (disabled) offers no decision", actions(false).state)
        holders.codexPlanTarget = null
        val history = actions(true)
        assertNull("No target offers no decision", history.state)

        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        ChatTranscript(
                            listOf(codexPlanEntry()),
                            Modifier.fillMaxSize(),
                            codexPlanDecision = history,
                        )
                    }
                }
            }
            waitForLabel("Proposed Plan")
            // Without a decision footer a long history plan clamps at 240dp and starts collapsed.
            waitForNode("history plan collapsed") {
                allNodes().any { it.stateDescription?.toString() == "Collapsed" }
            }
            assertFalse("No Execute button without an offered decision", hasLabel("Execute plan"))
            assertFalse("No Discuss button without an offered decision", hasLabel("Continue discussing"))
            capture("14-plan-clamped-no-decision")
            // The header still toggles the history plan open.
            click("Proposed Plan")
            waitForNode("history plan expanded on tap") {
                allNodes().any { it.stateDescription?.toString() == "Expanded" }
            }
            assertTrue("Opened plan exposes its tail", hasLabel("final-plan-step", substring = true))
        }
    }

    // ---------------------------------------------------------------- 3. assistant system_notice proposal

    @Test fun assistantSystemNoticeProposalsParseRenderNeverFoldAndApply() {
        fun proposalItem(id: String, proposal: JSONObject) = JSONObject()
            .put("itemId", id)
            .put("type", "system_notice")
            .put("proposal", proposal)

        val items = JSONArray()
            .put(JSONObject().put("itemId", "th-1").put("type", "thought").put("text", "Working on proposals."))
            .put(JSONObject().put("itemId", "ans").put("type", "text").put("text", "Here is what I propose."))
            .put(
                proposalItem(
                    "notice-role",
                    JSONObject()
                        .put("kind", "agent_role")
                        .put("action", "create")
                        .put("requesterUserId", "me")
                        .put(
                            "fields",
                            JSONObject()
                                .put("name", "Release Notes")
                                .put("description", "Write concise release notes")
                                .put("promptPrefix", "Be brief."),
                        ),
                ),
            )
            .put(
                proposalItem(
                    "notice-schedule",
                    JSONObject()
                        .put("kind", "schedule")
                        .put("title", "Nightly check")
                        .put("prompt", "Run the checks and summarize.")
                        .put("rule", JSONObject().put("kind", "daily").put("hour", 9).put("minute", 0).put("timeZone", "UTC"))
                        .put("destination", "new_session"),
                ),
            )
            .put(
                proposalItem(
                    "notice-edit",
                    JSONObject()
                        .put("kind", "schedule_edit")
                        .put("title", "Daily review")
                        .put("scheduleId", "daily-review")
                        .put(
                            "patch",
                            JSONObject()
                                .put("title", "Morning review")
                                .put("prompt", "Summarize open tasks.\nPost with owners.")
                                .put("rule", JSONObject().put("kind", "weekdays").put("hour", 8).put("minute", 30)),
                        ),
                ),
            )
        val entryJson = JSONObject().put("id", "a-prop").put("role", "assistant").put("finished", true).put("items", items)
        val sessionJson = JSONObject()
            .put("v", 1)
            .put("sessionId", "s-prop")
            .put("status", "live")
            .put("entries", JSONArray().put(entryJson))
        val event = RuntimeProtocol.event(
            JSONObject()
                .put("type", "session")
                .put("sessionId", "s-prop")
                .put("session", sessionJson.toString()),
        ) as RuntimeEvent.SessionUpdated
        val message = event.snapshot.messages.single()
        assertEquals("assistant", message.role)
        val proposals = message.items.filterIsInstance<TurnItem.Proposal>()
        assertEquals(listOf("notice-role", "notice-schedule", "notice-edit"), proposals.map { it.id })
        assertTrue(proposals.all { it.proposal.entryId == "a-prop" })
        assertEquals("agent_role", proposals[0].proposal.kind)
        assertEquals("schedule", proposals[1].proposal.kind)
        assertEquals("schedule_edit", proposals[2].proposal.kind)
        assertEquals("Release Notes", proposals[0].proposal.fields.name)
        assertEquals("daily-review", proposals[2].proposal.scheduleId)

        val layout = TurnLayout.build("a-prop", message.items, finished = true)
        assertTrue("The turn folds its earlier thought behind the answer", layout.folded)
        val visibleKeys = layout.visible.map { it.key }
        assertTrue(
            "Answer and every proposal stay visible outside the fold: $visibleKeys",
            visibleKeys.containsAll(
                listOf(
                    "a-prop:content:ans",
                    "a-prop:content:notice-role",
                    "a-prop:content:notice-schedule",
                    "a-prop:content:notice-edit",
                ),
            ),
        )
        assertTrue("Thought activity is folded", layout.folding.any { it.key.startsWith("a-prop:activity:") })

        val entry = ChatEntry.Assistant(
            id = "a-prop",
            layout = layout,
            prose = mapOf(
                "th-1" to MarkdownBlocks(listOf("Working on proposals."), streaming = false),
                "ans" to MarkdownBlocks(listOf("Here is what I propose."), streaming = false),
            ),
            who = TurnIdentity("Codex"),
            worked = "Worked for 2s",
            working = false,
        )
        val decisions = mutableListOf<Pair<String, Boolean>>()
        val opened = mutableListOf<String>()
        val inspections = mutableListOf<String>()
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        ChatTranscript(
                            listOf(entry),
                            Modifier.fillMaxSize(),
                            meId = "me",
                            decideProposal = { card, accept -> decisions += card.itemId to accept },
                            inspectProposal = { card ->
                                inspections += card.itemId
                                ProposalInspection(
                                    state = "ready",
                                    isOwner = true,
                                    currentTitle = "Daily review",
                                    currentRule = ScheduleRule("daily", hour = 9, minute = 0, timeZone = "UTC"),
                                    timeZone = "UTC",
                                    promptDiff = listOf(
                                        PromptDiffLine("same", "Summarize open tasks."),
                                        PromptDiffLine("del", "Post in chat."),
                                        PromptDiffLine("add", "Post with owners."),
                                    ),
                                )
                            },
                            openSchedule = { opened += it },
                        )
                    }
                }
            }
            waitForLabel("Release Notes")
            waitForLabel("Write concise release notes")
            waitForLabel("Be brief.")
            waitForLabel("Create scheduled task?")
            waitForLabel("Nightly check")
            waitForLabel("Run the checks and summarize.")
            waitForLabel("Update this scheduled task?")
            waitForLabel("Morning review")
            waitForNode("edit inspection ran") { inspections.contains("notice-edit") }
            waitForLabel("+ Post with owners.", substring = true)
            waitForNode("Apply enabled for the ready edit") { clickable("Apply").isEnabled }
            capture("15-assistant-proposal-cards")

            click("Save")
            waitForNode("role Save") { decisions.contains("notice-role" to true) }
            click("Create")
            waitForNode("schedule Create") { decisions.contains("notice-schedule" to true) }
            click("Open")
            waitForNode("edit Open") { opened == listOf("daily-review") }
            click("Dismiss")
            waitForNode("Dismiss") { decisions.size == 3 }
            assertEquals("Dismiss sends reject", false, decisions.last().second)
            assertTrue("Dismiss targets one of the proposals", decisions.last().first in setOf("notice-role", "notice-schedule", "notice-edit"))
            click("Apply")
            waitForNode("edit Apply") { decisions.contains("notice-edit" to true) }
            assertEquals("Save/Create/Apply all accepted", 3, decisions.count { it.second })

            // The work folds behind "Worked for …", while the answer and every proposal stay
            // outside the fold: reaching the top shows the fold row and the answer, never the thought.
            var topVisible = false
            for (attempt in 0 until 4) {
                if (hasLabel("Worked for 2s") && hasLabel("Here is what I propose.") && hasLabel("Create Agent Role?")) {
                    topVisible = true
                    break
                }
                swipe(540, 500, 540, 1700, 350)
                SystemClock.sleep(350)
            }
            assertTrue("Top of the turn should be reachable by scrolling", topVisible)
            SystemClock.sleep(300)
            assertFalse("Folded thought is hidden until Worked row opens", hasLabel("Working on proposals.", substring = true))
            capture("16-assistant-proposal-folded-work")
        }
    }
}
