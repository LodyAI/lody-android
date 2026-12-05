package app.lody.android.chat

import app.lody.android.designsystem.LodyButton as Button
import app.lody.android.designsystem.LodyIconButton as IconButton
import app.lody.android.designsystem.LodyTextButton as TextButton

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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

/** Exhaustive mapping from [ForkRejectReason] to localized fallback copy (never asking to refresh). */
private fun forkUnavailableMessageRes(reason: ForkRejectReason): Int = when (reason) {
    ForkRejectReason.UnsupportedProvider -> R.string.message_fork_unsupported_provider
    ForkRejectReason.Archived -> R.string.message_fork_archived
    ForkRejectReason.ReadOnly -> R.string.message_fork_read_only
    ForkRejectReason.NotReady -> R.string.message_fork_syncing
    ForkRejectReason.TurnUnavailable -> R.string.message_fork_turn_unavailable
}

/**
 * Single state machine for the Fork bottom sheet.
 *
 * - `Loading` and `Forking` cannot enter copy mode.
 * - `Fallback` carries no `targetSessionId` and has no path back to `Ready`/`Forking`, structurally
 *   preventing uncertain-fork replays.
 * - Each open mints a fresh `targetSessionId`, so exact-instance checks (`forkSheet == expected`)
 *   fence stale reads and copies even across rapid close/reopen of the same turn.
 */
private sealed interface ForkSheetState {
    val turnId: String

    data class Loading(override val turnId: String, val targetSessionId: String) : ForkSheetState
    data class Ready(override val turnId: String, val targetSessionId: String, val copying: Boolean = false) : ForkSheetState
    data class Forking(override val turnId: String, val targetSessionId: String) : ForkSheetState
    data class Fallback(override val turnId: String, val messageRes: Int, val copying: Boolean = false) : ForkSheetState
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
    repository: ChatRepository,
    scope: RuntimeScope,
    sessionId: String,
    latestUserTurnId: String?,
    lastMessageStreaming: Boolean?,
    findMessage: (String) -> SessionMessage?,
    enabled: Boolean,
    onOpen: (String) -> Unit,
    onCopyContextMarkdown: suspend (String) -> Boolean = { false },
): MessageActionState {
    val tasks = rememberCoroutineScope()
    var editable by remember(sessionId) { mutableStateOf<String?>(null) }
    fun editPayload(id: String) = JSONObject().put("action", "read").put("sessionId", sessionId).put("expectedUserTurnId", id)
    LaunchedEffect(sessionId, latestUserTurnId, enabled, lastMessageStreaming) {
        editable = null
        if (enabled && latestUserTurnId != null) {
            try { if (repository.messageAction(scope, "edit", editPayload(latestUserTurnId)).optString("state") == "ready") editable = latestUserTurnId }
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
    var forkSheet by remember(sessionId) { mutableStateOf<ForkSheetState?>(null) }

    fun openFork(id: String) {
        if (forkSheet is ForkSheetState.Forking) return
        val loading = ForkSheetState.Loading(turnId = id, targetSessionId = UUID.randomUUID().toString())
        forkSheet = loading
        tasks.launch {
            val next = try {
                when (val result = repository.forkSession(scope, sessionId, id)) {
                    ForkSessionResult.Ready -> ForkSheetState.Ready(id, loading.targetSessionId)
                    is ForkSessionResult.Rejected -> ForkSheetState.Fallback(id, forkUnavailableMessageRes(result.reason))
                    ForkSessionResult.Created, ForkSessionResult.Unknown -> ForkSheetState.Fallback(id, R.string.message_fork_turn_unavailable)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ForkSheetState.Fallback(id, R.string.message_fork_syncing)
            }
            if (forkSheet == loading) forkSheet = next
        }
    }

    info?.let { id ->
        val message = findMessage(id)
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

    forkSheet?.let { current ->
        ForkMessageSheet(
            state = current,
            onDismiss = { if (forkSheet !is ForkSheetState.Forking) forkSheet = null },
            onForkToNewTab = {
                val ready = forkSheet as? ForkSheetState.Ready ?: return@ForkMessageSheet
                if (ready.copying) return@ForkMessageSheet
                val sending = ForkSheetState.Forking(ready.turnId, ready.targetSessionId)
                forkSheet = sending
                tasks.launch {
                    val outcome = try {
                        repository.forkSession(scope, sessionId, sending.turnId, sending.targetSessionId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        ForkSessionResult.Unknown
                    }
                    if (forkSheet != sending) return@launch
                    when (outcome) {
                        ForkSessionResult.Created -> {
                            forkSheet = null
                            onOpen(sending.targetSessionId)
                        }
                        is ForkSessionResult.Rejected -> {
                            forkSheet = ForkSheetState.Fallback(sending.turnId, forkUnavailableMessageRes(outcome.reason))
                        }
                        ForkSessionResult.Ready, ForkSessionResult.Unknown -> {
                            forkSheet = ForkSheetState.Fallback(sending.turnId, R.string.message_unknown)
                        }
                    }
                }
            },
            onCopyContextMarkdown = {
                val previous = forkSheet
                val copyingState = when (previous) {
                    is ForkSheetState.Ready -> if (previous.copying) return@ForkMessageSheet else previous.copy(copying = true)
                    is ForkSheetState.Fallback -> if (previous.copying) return@ForkMessageSheet else previous.copy(copying = true)
                    else -> return@ForkMessageSheet
                }
                forkSheet = copyingState
                tasks.launch {
                    val copied = onCopyContextMarkdown(copyingState.turnId)
                    if (forkSheet == copyingState) forkSheet = if (copied) null else previous
                }
            },
        )
    }

    return MessageActionState(editable, { loadEdit(it) }, { info = it }, { openFork(it) })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ForkMessageSheet(
    state: ForkSheetState,
    onDismiss: () -> Unit,
    onForkToNewTab: () -> Unit,
    onCopyContextMarkdown: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val isForking by rememberUpdatedState(state is ForkSheetState.Forking)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target -> !isForking || target != SheetValue.Hidden },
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

            when (state) {
                is ForkSheetState.Loading -> {
                    Box(
                        Modifier.fillMaxWidth().padding(vertical = LodySpacing.xl),
                        contentAlignment = Alignment.Center,
                    ) {
                        LodyLoadingIndicator(
                            modifier = Modifier.size(LodyIconSize.lg),
                            color = colors.iconSecondary,
                        )
                    }
                }

                is ForkSheetState.Ready, is ForkSheetState.Forking -> {
                    val forking = state is ForkSheetState.Forking
                    val copying = (state as? ForkSheetState.Ready)?.copying == true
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
                            modifier = Modifier.padding(start = LodySpacing.md + LodySize.sectionHeader + LodySpacing.md),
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

                is ForkSheetState.Fallback -> {
                    Text(
                        text = stringResource(state.messageRes),
                        style = type.body,
                        color = colors.textSecondary,
                    )
                    Button(
                        onClick = onCopyContextMarkdown,
                        enabled = !state.copying,
                        modifier = Modifier.fillMaxWidth().heightIn(min = LodySize.controlLg),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentSolid,
                            contentColor = colors.textOnAccent,
                            disabledContainerColor = colors.fillDisabled,
                            disabledContentColor = colors.textDisabled,
                        ),
                    ) {
                        if (state.copying) {
                            LodyLoadingIndicator(
                                modifier = Modifier.size(LodyIconSize.sm),
                                color = colors.textDisabled,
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
            .heightIn(min = LodySize.listRowTwoLine)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled || busy) 1f else LodyOpacity.muted)
            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Box(
            Modifier
                .size(LodySize.sectionHeader)
                .clip(RoundedCornerShape(LodyRadius.md))
                .background(colors.fillSecondary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.sm))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs)) {
            Text(title, style = type.body.copy(fontWeight = FontWeight.SemiBold), color = colors.textPrimary)
            Text(subtitle, style = type.footnote, color = colors.textSecondary)
        }
        if (busy) {
            LodyLoadingIndicator(
                modifier = Modifier.size(LodyIconSize.sm),
                color = colors.iconSecondary,
            )
        } else {
            Icon(
                LodyIcons.Forward,
                contentDescription = null,
                tint = colors.iconTertiary,
                modifier = Modifier.size(LodyIconSize.sm),
            )
        }
    }
}
