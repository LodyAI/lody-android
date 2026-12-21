package app.lody.android.diagnostics

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.TextFieldValue
import app.lody.android.chat.ChatComposer
import app.lody.android.chat.ChatQueueRowItem
import app.lody.android.chat.ChatQueueSheet
import app.lody.android.chat.ComposerRunConfigStash
import app.lody.android.chat.DescribedQueuedRunConfig
import app.lody.android.chat.QueueEditState
import app.lody.android.chat.QueueRowAction
import app.lody.android.chat.QueuedMessageDetailsSheet
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.QueuedAttachment
import app.lody.android.runtime.QueuedMessage
import app.lody.android.runtime.QueuedRunConfig

/** Real composer animation without requiring a connected session or writing account data. */
class ComposerMotionProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val mentions = intent.getBooleanExtra("mentions", false)
        val queue = intent.getBooleanExtra("queue", false)
        val queueMode = intent.getStringExtra("mode").orEmpty()
        setContent {
            LodyTheme {
                var prompt by remember { mutableStateOf(TextFieldValue(if (mentions) "@session:fixture-session @role:fixture-role " else "")) }
                var queuedItems by remember {
                    mutableStateOf(
                        if (!queue) emptyList() else listOf(
                            QueuedMessage(
                                cid = "cid:1@preview:Map",
                                id = "queue-1",
                                task = "Update the retry timeout metrics and export the summary table",
                                displayText = "Update the retry timeout metrics and export the summary table",
                                editText = "Update the retry timeout metrics and export the summary table",
                                attachments = listOf(QueuedAttachment(editId = "kept:0", type = "file", fileName = "metrics-report.csv", fileId = "file-1")),
                                userId = "u1",
                                userName = "Leon",
                                timestamp = "2026-11-29T08:30:00Z",
                                paused = false,
                                isEditing = queueMode == "edit",
                                canSteer = true,
                                runConfig = QueuedRunConfig(modelId = "claude-sonnet-4.5", modeId = "plan", effort = "high", agentRoleId = "reviewer", agentRoleName = "Reviewer", configOptionValues = mapOf("plan" to true)),
                            ),
                            QueuedMessage(
                                cid = "cid:2@preview:Map",
                                id = "queue-2",
                                task = "Run the iOS and Android contract verification suite before merging",
                                displayText = "Run the iOS and Android contract verification suite before merging",
                                editText = "Run the iOS and Android contract verification suite before merging",
                                userId = "u2",
                                userName = "Ada Lovelace",
                                timestamp = "2026-11-29T08:32:00Z",
                                paused = false,
                                canSteer = true,
                            ),
                            QueuedMessage(
                                cid = "cid:3@preview:Map",
                                id = "queue-3",
                                task = "Draft release notes highlighting queued message editing and reordering",
                                displayText = "Draft release notes highlighting queued message editing and reordering",
                                editText = "Draft release notes highlighting queued message editing and reordering",
                                userId = "u1",
                                userName = "Leon",
                                timestamp = "2026-11-29T08:35:00Z",
                                paused = true,
                                canSteer = true,
                                runConfig = QueuedRunConfig(modelId = "claude-opus-4.5", modeId = "auto", effort = "medium"),
                            ),
                        ),
                    )
                }
                var queueEdit by remember {
                    mutableStateOf(
                        if (queue && queueMode == "edit") {
                            val first = queuedItems.first()
                            prompt = TextFieldValue(first.editText, androidx.compose.ui.text.TextRange(first.editText.length))
                            QueueEditState(
                                cid = first.cid,
                                id = first.id,
                                position = 1,
                                keptAttachments = first.attachments,
                                original = first,
                                stashedPrompt = TextFieldValue("Check the release checklist"),
                                stashedAttachments = emptyList(),
                                stashedQuotes = emptyList(),
                                stashedRunConfig = ComposerRunConfigStash(),
                                initialModelId = "claude-sonnet-4.5",
                                initialEffort = "high",
                                initialModeId = "plan",
                                initialOptionValues = mapOf("plan" to true),
                                initialRoleId = "reviewer",
                            )
                        } else null,
                    )
                }
                var inspecting by remember { mutableStateOf(if (queue && queueMode == "details") queuedItems.firstOrNull() else null) }
                Surface(color = LodyTheme.colors.bgBase) {
                    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding(), verticalArrangement = Arrangement.Bottom) {
                        if (mentions) {
                            val body = "Please review @Fix sign-in with 🧪 Reviewer and @src/auth/login.ts."
                            val ranges = listOf("@Fix sign-in", "🧪 Reviewer", "@src/auth/login.ts").map { label ->
                                val start = body.indexOf(label)
                                app.lody.android.runtime.MessageReference(start, start + label.length)
                            }
                            app.lody.android.chat.ChatTranscript(listOf(app.lody.android.chat.ChatEntry.User("mentions", body, app.lody.android.chat.TurnIdentity("You"), references = ranges)), Modifier.weight(1f))
                        } else if (queue) {
                            app.lody.android.chat.ChatTranscript(
                                listOf(
                                    app.lody.android.chat.ChatEntry.User("q-user", "Refactor the message queue sync pipeline and verify CRDT ordering.", app.lody.android.chat.TurnIdentity("Leon", time = "16:40")),
                                    app.lody.android.chat.ChatEntry.Assistant.prose("q-reply", app.lody.android.chat.MarkdownBlocks(listOf("Analyzing the Loro MovableList move semantics and verifying edit lease behavior across clients…"), streaming = true), app.lody.android.chat.TurnIdentity("Claude Code · Sonnet 4.5", time = "16:40")),
                                ),
                                Modifier.weight(1f),
                            )
                            ChatQueueSheet(
                                items = queuedItems.map { item ->
                                    ChatQueueRowItem(
                                        cid = item.cid,
                                        id = item.id,
                                        text = item.task,
                                        displayText = item.displayText,
                                        attachments = item.attachments.map { it.displayName },
                                        paused = item.paused,
                                        isEditing = item.isEditing,
                                        canSteer = item.canSteer,
                                        source = item,
                                    )
                                },
                                canMutate = true,
                                running = true,
                                canSteerNow = true,
                                nativeSteerAvailable = true,
                                editingCid = queueEdit?.cid,
                                onAction = { action ->
                                    when (action) {
                                        is QueueRowAction.Details -> inspecting = action.item
                                        is QueueRowAction.Remove -> queuedItems = queuedItems.filterNot { it.cid == action.item.cid }
                                        is QueueRowAction.Edit -> {
                                            val item = action.item
                                            val stashed = prompt
                                            queuedItems = queuedItems.map { it.copy(isEditing = it.cid == item.cid) }
                                            prompt = TextFieldValue(item.editText, androidx.compose.ui.text.TextRange(item.editText.length))
                                            queueEdit = QueueEditState(item.cid, item.id, action.position, item.attachments, item, stashedPrompt = stashed, stashedAttachments = emptyList(), stashedQuotes = emptyList(), stashedRunConfig = ComposerRunConfigStash(), initialModelId = null, initialEffort = null, initialModeId = null, initialOptionValues = emptyMap(), initialRoleId = null)
                                        }
                                        else -> Unit
                                    }
                                },
                            )
                        }

                        ChatComposer(
                            prompt = prompt, onPromptChange = { prompt = app.lody.android.chat.MentionPresentation.edit(prompt, it) },
                            referencePresentation = app.lody.android.chat.MentionPresentation(listOf(
                                app.lody.android.runtime.MentionCandidate("fixture-session", "Fix sign-in", "session", insertText = "@session:fixture-session"),
                                app.lody.android.runtime.MentionCandidate("fixture-role", "Reviewer", "role", insertText = "@role:fixture-role", emoji = "🧪"),
                            ), LodyTheme.colors.accentOnSubtle, LodyTheme.colors.accentSubtle), onFocusChange = {}, enabled = true,
                            agentCliType = "builtin", agentType = if (queue) "claude" else "codex", roleEmoji = if (queueEdit != null) "🧪" else null, roleName = if (queueEdit != null) "Reviewer" else null,
                            agentName = if (queue) "Claude Code" else "Codex", face = if (queue) listOf("Claude Sonnet 4.5", "High") else listOf("6.1 Sol", "Medium"), mode = if (queueEdit != null) "plan" else null, modeLabel = if (queueEdit != null) "Plan" else null,
                            plan = false, fast = false, onRunConfig = {}, stoppable = queue && queueEdit == null, stopping = false,
                            attachments = emptyList(), onPickPhotos = {}, onPickFiles = {}, onRemoveAttachment = {},
                            onSend = {}, onStop = {},
                            queueEdit = queueEdit,
                            queueDeleteEnabled = true,
                            onDeleteQueueEdit = { edit ->
                                queuedItems = queuedItems.filterNot { it.cid == edit.cid }
                                queueEdit = null
                                prompt = edit.stashedPrompt
                            },
                            onCancelQueueEdit = {
                                val edit = queueEdit
                                queuedItems = queuedItems.map { it.copy(isEditing = false) }
                                queueEdit = null
                                prompt = edit?.stashedPrompt ?: TextFieldValue("")
                            },
                            onRemoveKeptAttachment = { editId -> queueEdit = queueEdit?.let { it.copy(keptAttachments = it.keptAttachments.filterNot { a -> a.editId == editId }) } },
                            onSaveQueueEdit = {
                                val edit = queueEdit ?: return@ChatComposer
                                queuedItems = queuedItems.map { if (it.cid == edit.cid) it.copy(task = prompt.text, displayText = prompt.text, editText = prompt.text, attachments = edit.keptAttachments, isEditing = false) else it }
                                queueEdit = null
                                prompt = TextFieldValue("")
                            },
                        )
                    }
                    inspecting?.let { item ->
                        QueuedMessageDetailsSheet(
                            item = item,
                            senderName = item.userName,
                            summary = DescribedQueuedRunConfig(
                                agentLabel = "Claude Code",
                                roleName = item.runConfig?.agentRoleName,
                                modelLabel = if (item.runConfig?.modelId == "claude-opus-4.5") "Claude Opus 4.5" else "Claude Sonnet 4.5",
                                reasoningLabel = item.runConfig?.effort?.replaceFirstChar { it.uppercase() },
                                modeLabel = if (item.runConfig?.modeId == "plan") "Plan" else "Auto",
                                planOn = item.runConfig?.modeId == "plan",
                                fastOn = false,
                            ),
                            editDisabled = false,
                            onDismiss = { inspecting = null },
                            onEdit = { inspecting = null },
                        )
                    }
                }
            }
        }
    }
}
