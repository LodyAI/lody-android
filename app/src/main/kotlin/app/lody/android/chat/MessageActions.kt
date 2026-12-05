package app.lody.android.chat

import app.lody.android.designsystem.LodyButton as Button
import app.lody.android.designsystem.LodyIconButton as IconButton
import app.lody.android.designsystem.LodyTextButton as TextButton

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.*
import app.lody.android.runtime.*
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal fun messageWorkSeconds(message: SessionMessage): Long? {
    if (message.streaming) return null
    val start = message.timestamp?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: message.startedAt ?: return null
    val end = message.endedAt ?: return null
    if (end < start) return null
    return ((end - start - message.permissionWaitMs.coerceAtLeast(0)).coerceAtLeast(0)) / 1000
}

/** Maps a runtime `forkSession` rejection `reason` to localized fallback copy (never asking to refresh). */
internal fun forkUnavailableMessageRes(reason: String?): Int = when (reason) {
    "unsupported_provider" -> R.string.message_fork_unsupported_provider
    "archived" -> R.string.message_fork_archived
    "read_only" -> R.string.message_fork_read_only
    "not_ready" -> R.string.message_fork_syncing
    else -> R.string.message_fork_turn_unavailable
}

internal sealed interface ForkSheetPhase {
    data object Loading : ForkSheetPhase
    data object Ready : ForkSheetPhase
    data object Forking : ForkSheetPhase
    data class Fallback(val messageRes: Int) : ForkSheetPhase
}

data class MessageActionState(
    val editable: String? = null,
    val edit: (String) -> Unit = {},
    val info: (String) -> Unit = {},
    val fork: (String) -> Unit = {},
)

@Composable
internal fun MessageActionButton(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(LodySize.controlLg)) {
        Icon(icon, label, modifier = Modifier.size(LodyIconSize.sm), tint = if (enabled) LodyTheme.colors.iconSecondary else LodyTheme.colors.iconTertiary)
    }
}

@Composable
internal fun MessageCopyButton(text: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(text) { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1600); copied = false } }
    MessageActionButton(if (copied) LodyIcons.Check else LodyIcons.Copy, stringResource(if (copied) R.string.message_copied else R.string.message_copy), text.isNotBlank()) {
        clipboard.setText(AnnotatedString(text)); copied = true
    }
}

/** Reads eligibility from the current replica; mutations are never replayed after uncertain delivery. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberMessageActions(
    repository: ChatRepository, scope: RuntimeScope, sessionId: String, messages: List<SessionMessage>,
    enabled: Boolean, onOpen: (String) -> Unit,
    onCopyContextMarkdown: suspend (String) -> Boolean = { false },
): MessageActionState {
    val tasks = rememberCoroutineScope()
    val latest = messages.lastOrNull { it.role == "user" }
    var editable by remember(sessionId) { mutableStateOf<String?>(null) }
    fun editPayload(id: String) = JSONObject().put("action", "read").put("sessionId", sessionId).put("expectedUserTurnId", id)
    LaunchedEffect(sessionId, latest, enabled, messages.lastOrNull()?.streaming) {
        editable = null
        if (enabled && latest != null) {
            try { if (repository.messageAction(scope, "edit", editPayload(latest.id)).optString("state") == "ready") editable = latest.id }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
        }
    }
    var info by remember(sessionId) { mutableStateOf<String?>(null) }

    // Edit state
    var editing by remember(sessionId) { mutableStateOf<String?>(null) }
    var draft by remember(sessionId) { mutableStateOf("") }
    var originals by remember(sessionId) { mutableStateOf(JSONArray()) }
    var editBusy by remember(sessionId) { mutableStateOf(false) }
    var editReady by remember(sessionId) { mutableStateOf(false) }
    var editOutcome by remember(sessionId) { mutableStateOf("") }
    val failed = stringResource(R.string.message_unavailable)
    val unknown = stringResource(R.string.message_unknown)

    fun loadEdit(id: String) {
        if (editBusy) return
        editReady = false; editOutcome = ""; editBusy = true; editing = id
        tasks.launch {
            try {
                val result = repository.messageAction(scope, "edit", editPayload(id))
                editReady = result.optString("state") == "ready"
                if (editReady) { draft = result.optString("text"); originals = result.optJSONArray("attachments") ?: JSONArray() }
                else editOutcome = failed
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { editOutcome = failed }
            finally { editBusy = false }
        }
    }

    // Fork state
    var forking by remember(sessionId) { mutableStateOf<String?>(null) }
    var forkTarget by remember(sessionId) { mutableStateOf("") }
    var forkPhase by remember(sessionId) { mutableStateOf<ForkSheetPhase>(ForkSheetPhase.Loading) }
    var forkAttempted by remember(sessionId) { mutableStateOf(false) }
    var copyingContext by remember(sessionId) { mutableStateOf(false) }

    fun openFork(id: String) {
        if (forkPhase == ForkSheetPhase.Forking) return
        forking = id
        forkTarget = UUID.randomUUID().toString()
        forkPhase = ForkSheetPhase.Loading
        forkAttempted = false
        copyingContext = false
        tasks.launch {
            try {
                val payload = JSONObject().put("action", "read").put("sourceSessionId", sessionId).put("sourceTurnId", id)
                val result = repository.messageAction(scope, "fork", payload)
                if (forking != id) return@launch
                forkPhase = if (result.optString("state") == "ready") {
                    ForkSheetPhase.Ready
                } else {
                    ForkSheetPhase.Fallback(forkUnavailableMessageRes(result.optString("reason").takeIf { it.isNotEmpty() }))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (forking == id) forkPhase = ForkSheetPhase.Fallback(R.string.message_fork_syncing)
            }
        }
    }

    info?.let { id ->
        val message = messages.firstOrNull { it.id == id }
        ModalBottomSheet(onDismissRequest = { info = null }, containerColor = LodyTheme.colors.bgBase) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(LodySpacing.lg), verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
                Text(stringResource(R.string.message_info), style = LodyTheme.typography.headline)
                val labels = mapOf("modelId" to R.string.message_model, "name" to R.string.message_model, "thoughtLevel" to R.string.message_reasoning, "modeId" to R.string.message_mode, "inputTokens" to R.string.message_input_tokens, "outputTokens" to R.string.message_output_tokens, "reasoningOutputTokens" to R.string.message_reasoning_tokens, "cacheReadInputTokens" to R.string.message_cache_read, "cacheCreationInputTokens" to R.string.message_cache_write)
                val metadata = message?.metadata.orEmpty().filterKeys { it != "modelId" || message?.metadata?.containsKey("name") != true }
                if (metadata.isEmpty()) Text(stringResource(R.string.message_no_info), color = LodyTheme.colors.textSecondary)
                metadata.forEach { (key, value) -> labels[key]?.let { label ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(label), modifier = Modifier.weight(1f), color = LodyTheme.colors.textSecondary)
                        Text(value, modifier = Modifier.weight(1f), style = LodyTheme.typography.body)
                    }
                } }
                Spacer(Modifier.height(LodySpacing.xl))
            }
        }
    }

    editing?.let { active ->
        AlertDialog(
            onDismissRequest = { if (!editBusy) editing = null },
            title = { Text(stringResource(R.string.message_edit)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
                    if (editBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (editReady) {
                        OutlinedTextField(draft, { if (it.length <= 32000) draft = it }, enabled = !editBusy && editOutcome != unknown, minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth())
                        if (originals.length() > 0) Text(stringResource(R.string.message_keep_attachments, originals.length()), style = LodyTheme.typography.footnote)
                    }
                    if (editOutcome.isNotEmpty()) Text(editOutcome, color = LodyTheme.colors.textSecondary)
                }
            },
            dismissButton = { TextButton(onClick = { editing = null }, enabled = !editBusy) { Text(stringResource(R.string.message_close)) } },
            confirmButton = {
                TextButton(
                    enabled = editReady && !editBusy && editOutcome != unknown && (draft.isNotBlank() || originals.length() > 0),
                    onClick = {
                        editBusy = true
                        val request = editPayload(active)
                            .put("action", "send")
                            .put("id", UUID.randomUUID().toString())
                            .put("text", draft)
                            .put("retainedIds", JSONArray((0 until originals.length()).map { originals.getJSONObject(it).getString("editId") }))
                        tasks.launch {
                            try {
                                val result = repository.messageAction(scope, "edit", request).optString("state")
                                if (result == "accepted") {
                                    editing = null
                                } else {
                                    editOutcome = if (result in setOf("not_sent", "rejected")) failed else unknown
                                    editReady = false
                                }
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { editOutcome = unknown; editReady = false }
                            finally { editBusy = false }
                        }
                    },
                ) { Text(stringResource(R.string.message_save_resend)) }
            },
        )
    }

    forking?.let { activeTurnId ->
        val sendingFork = forkPhase == ForkSheetPhase.Forking
        ForkMessageSheet(
            phase = forkPhase,
            copying = copyingContext,
            onDismiss = { if (!sendingFork) forking = null },
            onForkToNewTab = {
                if (forkAttempted || copyingContext || forkPhase != ForkSheetPhase.Ready) return@ForkMessageSheet
                forkAttempted = true
                forkPhase = ForkSheetPhase.Forking
                val target = forkTarget
                val request = JSONObject()
                    .put("action", "send")
                    .put("sourceSessionId", sessionId)
                    .put("sourceTurnId", activeTurnId)
                    .put("targetSessionId", target)
                tasks.launch {
                    try {
                        val response = repository.messageAction(scope, "fork", request)
                        val state = response.optString("state")
                        if (state == "created") {
                            forking = null
                            onOpen(target)
                        } else if (state == "rejected") {
                            forkPhase = ForkSheetPhase.Fallback(forkUnavailableMessageRes(response.optString("reason").takeIf { it.isNotEmpty() }))
                        } else {
                            forkPhase = ForkSheetPhase.Fallback(R.string.message_unknown)
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) {
                        forkPhase = ForkSheetPhase.Fallback(R.string.message_unknown)
                    }
                }
            },
            onCopyContextMarkdown = {
                if (copyingContext || sendingFork) return@ForkMessageSheet
                copyingContext = true
                tasks.launch {
                    try {
                        val copied = onCopyContextMarkdown(activeTurnId)
                        if (copied && forking == activeTurnId) forking = null
                    } finally {
                        copyingContext = false
                    }
                }
            },
        )
    }

    return MessageActionState(editable, { loadEdit(it) }, { info = it }, { openFork(it) })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ForkMessageSheet(
    phase: ForkSheetPhase,
    copying: Boolean,
    onDismiss: () -> Unit,
    onForkToNewTab: () -> Unit,
    onCopyContextMarkdown: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target -> phase != ForkSheetPhase.Forking || target != SheetValue.Hidden },
    )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.bgBase,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = LodySpacing.lg)
                .padding(bottom = LodySpacing.xl),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
        ) {
            Text(stringResource(R.string.message_fork), style = type.headline, color = colors.textPrimary)

            when (phase) {
                ForkSheetPhase.Loading -> {
                    Box(
                        Modifier.fillMaxWidth().padding(vertical = LodySpacing.xl),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.5.dp,
                            color = colors.iconSecondary,
                        )
                    }
                }

                ForkSheetPhase.Ready, ForkSheetPhase.Forking -> {
                    val forking = phase == ForkSheetPhase.Forking
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(LodyRadius.lg))
                            .background(colors.bgRaised),
                    ) {
                        ForkSheetOptionRow(
                            icon = LodyIcons.Branch,
                            title = stringResource(R.string.message_fork_new_tab),
                            subtitle = stringResource(R.string.message_fork_explanation),
                            enabled = !forking && !copying,
                            busy = forking,
                            onClick = onForkToNewTab,
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 64.dp),
                            thickness = 0.5.dp,
                            color = colors.borderSubtle,
                        )
                        ForkSheetOptionRow(
                            icon = LodyIcons.Copy,
                            title = stringResource(R.string.message_fork_copy_context),
                            subtitle = stringResource(R.string.message_fork_copy_context_hint),
                            enabled = !forking && !copying,
                            busy = copying,
                            onClick = onCopyContextMarkdown,
                        )
                    }
                }

                is ForkSheetPhase.Fallback -> {
                    Text(
                        text = stringResource(phase.messageRes),
                        style = type.body,
                        color = colors.textSecondary,
                    )
                    Button(
                        onClick = onCopyContextMarkdown,
                        enabled = !copying,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentSolid,
                            contentColor = colors.textOnAccent,
                            disabledContainerColor = colors.accentSolid.copy(alpha = 0.55f),
                            disabledContentColor = colors.textOnAccent.copy(alpha = 0.7f),
                        ),
                    ) {
                        if (copying) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.textOnAccent,
                            )
                        } else {
                            Icon(
                                LodyIcons.Copy,
                                contentDescription = null,
                                modifier = Modifier.size(LodyIconSize.sm),
                            )
                        }
                        Spacer(Modifier.width(LodySpacing.sm))
                        Text(
                            text = stringResource(R.string.message_fork_copy_context),
                            style = type.body.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                    Text(
                        text = stringResource(R.string.message_fork_copy_context_hint),
                        style = type.footnote,
                        color = colors.textTertiary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun ForkSheetOptionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled || busy) 1f else 0.55f)
            .padding(horizontal = LodySpacing.md, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Box(
            Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.fillSecondary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = colors.iconPrimary, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = type.body.copy(fontWeight = FontWeight.SemiBold), color = colors.textPrimary)
            Text(subtitle, style = type.footnote, color = colors.textSecondary)
        }
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = colors.iconSecondary,
            )
        } else {
            Icon(
                LodyMenuIcons.ChevronRight,
                contentDescription = null,
                tint = colors.iconTertiary,
                modifier = Modifier.size(LodyIconSize.sm),
            )
        }
    }
}
