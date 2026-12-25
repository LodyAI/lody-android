package app.lody.android.chat

import app.lody.android.ConfirmedActions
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

internal fun parseIsoEpochMs(timestamp: String?): Long? =
    timestamp?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

internal fun messageStartEpochMs(message: SessionMessage): Long? =
    parseIsoEpochMs(message.timestamp) ?: message.startedAt

internal data class AcceptedPendingReply(
    val turnId: String,
    val startedAtMs: Long,
    val acceptedAtMs: Long? = null,
    val sawBusy: Boolean = false,
)

internal data class PendingReplyTiming(
    val turnId: String,
    val startedAtMs: Long,
    val windowAnchorMs: Long,
)

private const val PendingReplyWindowMs = 30_000L

/** Single source of truth for anchoring the 30s optimistic working window (prefers `acceptedAtMs`, falls back to `startedAtMs`). */
internal fun optimisticWorkingAnchorMs(acceptedAtMs: Long?, startedAtMs: Long?): Long? =
    acceptedAtMs?.takeIf { it > 0L } ?: startedAtMs?.takeIf { it > 0L }

internal fun pendingReplyRemainingMs(startMs: Long?, nowMs: Long): Long {
    if (startMs == null || startMs <= 0 || startMs > nowMs) return 0
    return (PendingReplyWindowMs - (nowMs - startMs)).coerceAtLeast(0)
}

private val PendingReplyTerminalUserStatuses = setOf(
    "failed", "canceled", "completed", "done", "not_sent", "delivery_unknown", "queued",
)

private fun hasFailureAtOrAfterIndex(messages: List<SessionMessage>, userIndex: Int): Boolean =
    (userIndex until messages.size).any { i ->
        messages[i].notices.any { it is SystemNotice.Failure }
    }

private fun SessionOutbox.Record?.activeAccepted(): SessionOutbox.Record? =
    this?.takeIf { it.creation == null && it.phase == "sent" && it.rpcAccepted == true && !it.guide }

/**
 * Start clock and expiration anchor for a non-guide send already accepted by the daemon
 * (`rpcAccepted == true`) before the server's first unfinished assistant entry arrives
 * (iOS `ChatTranscript`). Returns `null` once a matching reply, failure for this turn,
 * guide delivery notice, or newer turn supersedes it.
 */
internal fun pendingReplyTiming(
    messages: List<SessionMessage>,
    outbox: SessionOutbox.Record?,
    accepted: AcceptedPendingReply?,
    hasFailure: Boolean = false,
): PendingReplyTiming? {
    if (hasFailure) return null
    val activeOutbox = outbox.activeAccepted()
    val turnId: String
    val fallbackStartMs: Long?
    val resolvedAcceptedAtMs: Long?
    when {
        activeOutbox != null -> {
            turnId = activeOutbox.turnId
            fallbackStartMs = parseIsoEpochMs(activeOutbox.at)
            resolvedAcceptedAtMs = activeOutbox.acceptedAtMs
                ?: accepted?.takeIf { it.turnId == activeOutbox.turnId }?.acceptedAtMs
                ?: fallbackStartMs
        }
        accepted != null -> {
            turnId = accepted.turnId
            fallbackStartMs = accepted.startedAtMs
            resolvedAcceptedAtMs = accepted.acceptedAtMs ?: fallbackStartMs
        }
        else -> return null
    }
    var precedingUserId: String? = null
    for (message in messages) {
        when (message.role) {
            "user" -> precedingUserId = message.id
            "assistant" -> {
                val target = message.userTurnId?.takeIf { it.isNotBlank() } ?: precedingUserId
                if (target == turnId) return null
            }
        }
    }
    val userIndex = messages.indexOfFirst { it.role == "user" && it.id == turnId }
    if (userIndex >= 0) {
        val user = messages[userIndex]
        if (user.status in PendingReplyTerminalUserStatuses || user.guideDelivery != null) return null
        if (((userIndex + 1) until messages.size).any { messages[it].role == "user" && messages[it].status != "queued" }) {
            return null
        }
        if (hasFailureAtOrAfterIndex(messages, userIndex)) return null
        val startMs = messageStartEpochMs(user) ?: fallbackStartMs ?: return null
        val anchorMs = optimisticWorkingAnchorMs(resolvedAcceptedAtMs, startMs) ?: startMs
        return PendingReplyTiming(turnId = turnId, startedAtMs = startMs, windowAnchorMs = anchorMs)
    }
    val startMs = fallbackStartMs ?: return null
    val anchorMs = optimisticWorkingAnchorMs(resolvedAcceptedAtMs, startMs) ?: startMs
    return PendingReplyTiming(turnId = turnId, startedAtMs = startMs, windowAnchorMs = anchorMs)
}

internal fun pendingReplyStartEpochMs(
    messages: List<SessionMessage>,
    outbox: SessionOutbox.Record?,
    accepted: AcceptedPendingReply?,
    hasFailure: Boolean = false,
): Long? = pendingReplyTiming(messages, outbox, accepted, hasFailure)?.startedAtMs

/**
 * Returns the streaming assistant turn ID that should remain `working = true` even while
 * `snapshot.liveStatus == null`, because it corresponds to an unexpired, RPC-accepted
 * non-guide local send. Preserves `#310` anti-zombie behavior when no local receipt matches or
 * the 30s window has expired.
 */
internal fun optimisticLiveAssistantTurnId(
    messages: List<SessionMessage>,
    runningTurnId: String?,
    hasLiveStatus: Boolean,
    outbox: SessionOutbox.Record?,
    accepted: AcceptedPendingReply?,
    replyExpired: Boolean,
): String? {
    if (runningTurnId == null) return null
    if (hasLiveStatus) return runningTurnId
    if (replyExpired) return null
    val activeOutbox = outbox.activeAccepted()
    val turnId = activeOutbox?.turnId ?: accepted?.turnId ?: return null
    val userIndex = messages.indexOfFirst { it.role == "user" && it.id == turnId }
    if (userIndex >= 0) {
        val user = messages[userIndex]
        if (user.status in PendingReplyTerminalUserStatuses || user.guideDelivery != null) return null
        if (((userIndex + 1) until messages.size).any { messages[it].role == "user" && messages[it].status != "queued" }) {
            return null
        }
        if (hasFailureAtOrAfterIndex(messages, userIndex)) return null
    }
    var precedingUserId: String? = null
    for (message in messages) {
        when (message.role) {
            "user" -> precedingUserId = message.id
            "assistant" -> {
                val target = message.userTurnId?.takeIf { it.isNotBlank() } ?: precedingUserId
                if (message.id == runningTurnId && message.streaming && target == turnId) {
                    return runningTurnId
                }
            }
        }
    }
    return null
}

/**
 * Resolves the 30s expiration window anchor for an active RPC-accepted send across both the
 * pre-assistant phase (`session#live-status`) and the streaming-assistant phase before
 * presence arrives, keeping the same anchor so the countdown never resets on assistant arrival.
 */
internal fun pendingReplyWindowAnchorMs(
    messages: List<SessionMessage>,
    runningTurnId: String?,
    outbox: SessionOutbox.Record?,
    accepted: AcceptedPendingReply?,
): Long? {
    pendingReplyTiming(messages, outbox, accepted)?.let { return it.windowAnchorMs }
    if (optimisticLiveAssistantTurnId(
            messages = messages,
            runningTurnId = runningTurnId,
            hasLiveStatus = false,
            outbox = outbox,
            accepted = accepted,
            replyExpired = false,
        ) == null
    ) {
        return null
    }
    val activeOutbox = outbox.activeAccepted()
    return when {
        activeOutbox != null -> optimisticWorkingAnchorMs(
            activeOutbox.acceptedAtMs ?: accepted?.takeIf { it.turnId == activeOutbox.turnId }?.acceptedAtMs,
            parseIsoEpochMs(activeOutbox.at) ?: accepted?.startedAtMs,
        )
        accepted != null -> optimisticWorkingAnchorMs(accepted.acceptedAtMs, accepted.startedAtMs)
        else -> null
    }
}

internal fun pairedTurnStartEpochMs(messages: List<SessionMessage>, index: Int): Long? {
    val message = messages.getOrNull(index) ?: return null
    if (message.role != "assistant") return messageStartEpochMs(message)
    val explicitUserTurnId = message.userTurnId?.takeIf { it.isNotBlank() }
    val duplicateExplicit = explicitUserTurnId != null && (0 until index).any {
        messages[it].role == "assistant" && messages[it].userTurnId == explicitUserTurnId
    }
    val pairedUser = when {
        explicitUserTurnId != null && !duplicateExplicit ->
            messages.firstOrNull { it.role == "user" && it.id == explicitUserTurnId }
        explicitUserTurnId != null -> null
        else -> {
            val userIndex = (index - 1 downTo 0).firstOrNull { messages[it].role == "user" }
            if (userIndex != null && ((userIndex + 1) until index).none { messages[it].role == "assistant" }) {
                messages[userIndex]
            } else {
                null
            }
        }
    }
    return pairedUser?.let(::messageStartEpochMs) ?: messageStartEpochMs(message)
}

internal fun messageWorkSeconds(message: SessionMessage, startOverrideMs: Long? = null): Long? {
    if (message.streaming) return null
    val start = startOverrideMs ?: messageStartEpochMs(message) ?: return null
    val end = message.endedAt ?: return null
    if (end < start) return null
    return ((end - start - message.permissionWaitMs.coerceAtLeast(0)).coerceAtLeast(0)) / 1000
}

internal fun liveWorkSeconds(
    startedAtMs: Long?,
    permissionWaitMs: Long = 0L,
    nowMs: Long = System.currentTimeMillis(),
): Long? {
    val start = startedAtMs ?: return null
    // A device clock behind the recorded start has no trustworthy duration (iOS `ChatWorkDuration`).
    if (nowMs < start) return null
    return ((nowMs - start - permissionWaitMs.coerceAtLeast(0)).coerceAtLeast(0)) / 1000
}

internal fun formatWorkDuration(
    seconds: Long,
    secondsFormat: String,
    minutesFormat: String,
    hoursFormat: String,
): String {
    val s = seconds.coerceAtLeast(0)
    return when {
        s < 60 -> String.format(secondsFormat, s)
        s < 3600 -> String.format(minutesFormat, s / 60, s % 60)
        else -> String.format(hoursFormat, s / 3600, (s % 3600) / 60, s % 60)
    }
}

/** Exhaustive mapping from [ForkRejectReason] to localized fallback copy (never asking to refresh). */
private fun forkUnavailableMessageRes(reason: ForkRejectReason): Int = when (reason) {
    ForkRejectReason.UnsupportedProvider -> R.string.message_fork_unsupported_provider
    ForkRejectReason.Archived -> R.string.message_fork_archived
    ForkRejectReason.ReadOnly -> R.string.message_fork_read_only
    ForkRejectReason.NotReady -> R.string.message_fork_syncing
    ForkRejectReason.WorktreeUnavailable -> R.string.message_fork_worktree_unavailable
    ForkRejectReason.WorktreeFailed -> R.string.message_fork_worktree_failed
    ForkRejectReason.TurnUnavailable -> R.string.message_fork_turn_unavailable
}

/**
 * Single state machine for the Fork bottom sheet.
 *
 * - `Loading`, `Forking`, and `ConfirmingDirtyWorktree` cannot enter copy mode.
 * - `Fallback` carries no `targetSessionId` and has no path back to `Ready`/`Forking`, structurally
 *   preventing uncertain-fork replays.
 * - Each open mints a fresh `targetSessionId`, so exact-instance checks (`forkSheet == expected`)
 *   fence stale reads and copies even across rapid close/reopen of the same turn.
 */
private sealed interface ForkSheetState {
    val turnId: String

    data class Loading(override val turnId: String, val targetSessionId: String) : ForkSheetState
    data class Ready(
        override val turnId: String,
        val targetSessionId: String,
        val worktreeAvailable: Boolean = false,
        val copying: Boolean = false,
    ) : ForkSheetState
    data class Forking(
        override val turnId: String,
        val targetSessionId: String,
        val destination: ForkDestination,
        val worktreeAvailable: Boolean,
    ) : ForkSheetState
    data class ConfirmingDirtyWorktree(
        override val turnId: String,
        val targetSessionId: String,
    ) : ForkSheetState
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

private class EditNotSent : Exception()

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
    onExplicitSend: (() -> Unit)? = null,
    confirmed: ConfirmedActions,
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
    val editAgain = stringResource(R.string.message_edit)
    // Text of an edit that did not go through; opening that message's editor again restores it.
    var unsentEdit by remember(sessionId) { mutableStateOf<Pair<String, String>?>(null) }

    fun loadEdit(id: String) {
        if (editBusy) return
        editReady = false; editOutcome = ""; editBusy = true; editing = id
        tasks.launch {
            try {
                val result = repository.messageAction(scope, "edit", editPayload(id))
                editReady = result.optString("state") == "ready"
                if (editReady) { draft = unsentEdit?.takeIf { it.first == id }?.second ?: result.optString("text"); originals = result.optJSONArray("attachments") ?: JSONArray() }
                else editOutcome = failed
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { editOutcome = failed }
            finally { editBusy = false }
        }
    }

    val resources = androidx.compose.ui.platform.LocalResources.current
    // Fork state
    var forkSheet by remember(sessionId) { mutableStateOf<ForkSheetState?>(null) }

    fun openFork(id: String) {
        if (forkSheet is ForkSheetState.Forking) return
        val loading = ForkSheetState.Loading(turnId = id, targetSessionId = UUID.randomUUID().toString())
        forkSheet = loading
        tasks.launch {
            val next = try {
                when (val result = repository.forkSession(scope, sessionId, id)) {
                    is ForkSessionResult.Ready -> ForkSheetState.Ready(
                        turnId = id,
                        targetSessionId = loading.targetSessionId,
                        worktreeAvailable = result.worktreeAvailable,
                    )
                    is ForkSessionResult.Rejected -> ForkSheetState.Fallback(id, forkUnavailableMessageRes(result.reason))
                    ForkSessionResult.Created,
                    is ForkSessionResult.ConfirmationRequired,
                    ForkSessionResult.Unknown -> ForkSheetState.Fallback(id, R.string.message_fork_turn_unavailable)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ForkSheetState.Fallback(id, R.string.message_fork_syncing)
            }
            if (forkSheet == loading) forkSheet = next
        }
    }

    fun sendFork(destination: ForkDestination, acknowledgeDirtySource: Boolean) {
        val sending = if (acknowledgeDirtySource) {
            val confirming = forkSheet as? ForkSheetState.ConfirmingDirtyWorktree ?: return
            ForkSheetState.Forking(
                turnId = confirming.turnId,
                targetSessionId = confirming.targetSessionId,
                destination = ForkDestination.NewWorktree,
                worktreeAvailable = true,
            )
        } else {
            val ready = forkSheet as? ForkSheetState.Ready ?: return
            if (ready.copying) return
            if (destination == ForkDestination.NewWorktree && !ready.worktreeAvailable) return
            ForkSheetState.Forking(
                turnId = ready.turnId,
                targetSessionId = ready.targetSessionId,
                destination = destination,
                worktreeAvailable = ready.worktreeAvailable,
            )
        }
        forkSheet = sending
        tasks.launch {
            val outcome = try {
                repository.forkSession(
                    scope = scope,
                    sourceSessionId = sessionId,
                    sourceTurnId = sending.turnId,
                    targetSessionId = sending.targetSessionId,
                    destination = destination,
                    acknowledgeDirtySource = acknowledgeDirtySource,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ForkSessionResult.Unknown
            }
            if (forkSheet != sending) {
                // The sheet was closed meanwhile: the new conversation is in the list, a failure still has to be said.
                val message = when (outcome) {
                    ForkSessionResult.Created -> return@launch
                    is ForkSessionResult.ConfirmationRequired -> R.string.message_fork_worktree_failed
                    is ForkSessionResult.Rejected -> forkUnavailableMessageRes(outcome.reason)
                    is ForkSessionResult.Ready, ForkSessionResult.Unknown -> R.string.message_unknown
                }
                confirmed.report(resources.getString(message))
                return@launch
            }
            when (outcome) {
                ForkSessionResult.Created -> {
                    forkSheet = null
                    onOpen(sending.targetSessionId)
                }
                is ForkSessionResult.ConfirmationRequired -> {
                    forkSheet = if (!acknowledgeDirtySource && destination == ForkDestination.NewWorktree) {
                        ForkSheetState.ConfirmingDirtyWorktree(sending.turnId, sending.targetSessionId)
                    } else {
                        ForkSheetState.Fallback(sending.turnId, R.string.message_fork_worktree_failed)
                    }
                }
                is ForkSessionResult.Rejected -> {
                    forkSheet = ForkSheetState.Fallback(sending.turnId, forkUnavailableMessageRes(outcome.reason))
                }
                is ForkSessionResult.Ready, ForkSessionResult.Unknown -> {
                    forkSheet = ForkSheetState.Fallback(sending.turnId, R.string.message_unknown)
                }
            }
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
            onDismissRequest = { editing = null },
            title = { Text(stringResource(R.string.message_edit)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
                    if (editBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (editReady) {
                        OutlinedTextField(draft, { if (it.length <= 32000) draft = it }, enabled = !editBusy, minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth())
                        if (originals.length() > 0) Text(stringResource(R.string.message_keep_attachments, originals.length()), style = LodyTheme.typography.footnote)
                    }
                    if (editOutcome.isNotEmpty()) Text(editOutcome, color = LodyTheme.colors.textSecondary)
                }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.message_close)) } },
            confirmButton = {
                TextButton(
                    enabled = editReady && !editBusy && (draft.isNotBlank() || originals.length() > 0),
                    onClick = {
                        onExplicitSend?.invoke()
                        val text = draft
                        val request = editPayload(active)
                            .put("action", "send")
                            .put("id", UUID.randomUUID().toString())
                            .put("text", text)
                            .put("retainedIds", JSONArray((0 until originals.length()).map { originals.getJSONObject(it).getString("editId") }))
                        editing = null
                        unsentEdit = null
                        confirmed.run(
                            failure = { if (it is EditNotSent) failed else unknown },
                            // Reads the message again before anything can be sent, so a send that did land is never repeated.
                            action = editAgain,
                            onAction = { loadEdit(active) },
                            onFailure = { unsentEdit = active to text },
                        ) {
                            val result = repository.messageAction(scope, "edit", request).optString("state")
                            if (result in setOf("not_sent", "rejected")) throw EditNotSent()
                            if (result != "accepted") error("edit outcome unknown")
                        }
                    },
                ) { Text(stringResource(R.string.message_save_resend)) }
            },
        )
    }

    forkSheet?.let { current ->
        ForkMessageSheet(
            state = current,
            onDismiss = { forkSheet = null },
            onForkToNewTab = { sendFork(ForkDestination.Shared, acknowledgeDirtySource = false) },
            onForkToNewWorktree = { sendFork(ForkDestination.NewWorktree, acknowledgeDirtySource = false) },
            onConfirmDirtyWorktree = { sendFork(ForkDestination.NewWorktree, acknowledgeDirtySource = true) },
            onCancelDirtyWorktree = {
                val confirming = forkSheet as? ForkSheetState.ConfirmingDirtyWorktree ?: return@ForkMessageSheet
                forkSheet = ForkSheetState.Ready(
                    turnId = confirming.turnId,
                    targetSessionId = confirming.targetSessionId,
                    worktreeAvailable = true,
                )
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
    onForkToNewWorktree: () -> Unit,
    onConfirmDirtyWorktree: () -> Unit,
    onCancelDirtyWorktree: () -> Unit,
    onCopyContextMarkdown: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
                    val forkingDestination = (state as? ForkSheetState.Forking)?.destination
                    val worktreeAvailable = when (state) {
                        is ForkSheetState.Ready -> state.worktreeAvailable
                        is ForkSheetState.Forking -> state.worktreeAvailable
                    }
                    val copying = (state as? ForkSheetState.Ready)?.copying == true
                    val dividerInset = LodySpacing.md + LodySize.sectionHeader + LodySpacing.md
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(LodyRadius.lg))
                            .background(colors.bgRaised),
                    ) {
                        ForkSheetOptionRow(
                            icon = LodyIcons.Folder,
                            title = stringResource(R.string.message_fork_new_tab),
                            subtitle = stringResource(R.string.message_fork_explanation),
                            enabled = !forking && !copying,
                            busy = forking && forkingDestination == ForkDestination.Shared,
                            onClick = onForkToNewTab,
                        )
                        if (worktreeAvailable) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = dividerInset),
                                thickness = 0.5.dp,
                                color = colors.borderSubtle,
                            )
                            ForkSheetOptionRow(
                                icon = LodyIcons.Branch,
                                title = stringResource(R.string.message_fork_new_worktree),
                                subtitle = stringResource(R.string.message_fork_new_worktree_hint),
                                enabled = !forking && !copying,
                                busy = forking && forkingDestination == ForkDestination.NewWorktree,
                                onClick = onForkToNewWorktree,
                            )
                        }
                        HorizontalDivider(
                            modifier = Modifier.padding(start = dividerInset),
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

                is ForkSheetState.ConfirmingDirtyWorktree -> {
                    Text(
                        text = stringResource(R.string.message_fork_dirty_title),
                        style = type.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.textPrimary,
                    )
                    Text(
                        text = stringResource(R.string.message_fork_dirty_description),
                        style = type.body,
                        color = colors.textSecondary,
                    )
                    Button(
                        onClick = onConfirmDirtyWorktree,
                        modifier = Modifier.fillMaxWidth().heightIn(min = LodySize.controlLg),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentSolid,
                            contentColor = colors.textOnAccent,
                            disabledContainerColor = colors.fillDisabled,
                            disabledContentColor = colors.textDisabled,
                        ),
                    ) {
                        Text(
                            text = stringResource(R.string.message_fork_dirty_confirm),
                            style = type.body.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                    Button(
                        onClick = onCancelDirtyWorktree,
                        modifier = Modifier.fillMaxWidth().heightIn(min = LodySize.controlMd),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.bgRaised,
                            contentColor = colors.textPrimary,
                        ),
                    ) {
                        Text(
                            text = stringResource(R.string.message_fork_cancel),
                            style = type.body.copy(fontWeight = FontWeight.Medium),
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
