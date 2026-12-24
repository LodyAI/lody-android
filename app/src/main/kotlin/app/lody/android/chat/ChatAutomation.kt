package app.lody.android.chat

import android.content.Context
import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LodyFormActionRow
import app.lody.android.designsystem.LodyFormDivider
import app.lody.android.designsystem.LodyFormSection
import app.lody.android.designsystem.LodyGlassButtonRole
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodyGlassFormSheet
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.ProviderUsage
import app.lody.android.runtime.AutoDeliverMergeMethod
import app.lody.android.runtime.AutoDeliveryState
import app.lody.android.runtime.AutomationAutoDeliverOptions
import app.lody.android.runtime.AutomationSettings
import app.lody.android.runtime.AutomationWait
import app.lody.android.runtime.CatalogAutoDelivery
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.SessionAutomationCommand
import app.lody.android.runtime.SessionAutomationReply
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.DateFormat
import java.util.Date

enum class AutomationNoteTone { Calm, Active, Attention }

sealed interface AutomationNoteKind {
    data class AutoDelivery(val status: CatalogAutoDelivery) : AutomationNoteKind
    data class Continuation(val wait: AutomationWait, val statusUnavailable: Boolean) : AutomationNoteKind
}

enum class AutomationNoteIcon { Moon, Sun, Alert, Clock, Send, Check }

data class AutomationNoteItem(
    val id: String,
    val kind: AutomationNoteKind,
    val tone: AutomationNoteTone,
    val icon: AutomationNoteIcon,
    val title: String,
    val detail: String,
    val nextCheckAtMs: Long? = null,
    val canCancel: Boolean = false,
    val isStoppedNudge: Boolean = false,
)

data class AutoDeliveryPullRequestOption(
    val url: String,
    val label: String,
)

/**
 * Pure JVM-testable descriptor for a visible continuation wait before string resolution.
 */
data class AutomationWaitSpec(
    val tone: AutomationNoteTone,
    val icon: AutomationNoteIcon,
    val customTitle: String?,
    @param:StringRes val detailRes: Int,
    val nextCheckAtMs: Long?,
    val canCancel: Boolean,
    val isStoppedNudge: Boolean,
)

/**
 * Owns remote automation polling, countdown ticking, and serialized mutations for one open
 * conversation (Android counterpart to iOS `SessionAutomationStore` and Web `useLocalSessionContinuation`).
 *
 * Invariants:
 * - **Generation fencing**: every `(scope, sessionId, supported)` transition increments `generation`,
 *   cancels active poll/tick jobs, and resets `inFlightMutations = 0; busy = false`, ensuring late
 *   responses from a previous session can never overwrite state or leak `busy = true`. Its confirmed
 *   writes still run and still report a failure, since no sheet is left waiting for them.
 * - **Poll/mutation fencing**: every mutation bumps `settingsEpoch` so an in-flight `GetSettings`
 *   poll started before a `Configure` write cannot overwrite the freshly written settings.
 * - **Isolated countdown clock**: 10-second `clockMs` ticks publish to a dedicated `StateFlow<Long>`
 *   read only by leaf waiting chips / detail sheets, never recomposing `ChatScreen`.
 * - **Serialized mutations**: writes (`configure`, `cancelWait`, `resumeCollaboration`) execute
 *   strictly in FIFO order under `mutationMutex` with an `inFlightMutations` counter; failures
 *   report a localized error resource via `onError` and trigger a fresh read without auto-replay.
 */
internal class SessionAutomationController(
    private val scope: CoroutineScope,
    private val call: suspend (RuntimeScope, String, SessionAutomationCommand) -> SessionAutomationReply,
    private val resumeCollaborationCall: suspend (RuntimeScope, String) -> Unit,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val onError: (Int) -> Unit = {},
    /** Owns confirmed writes: their sheet has closed, so leaving the conversation must not cancel them. */
    private val writes: CoroutineScope = scope,
) {
    data class Target(
        val runtimeScope: RuntimeScope,
        val sessionId: String,
    )

    data class State(
        val waits: List<AutomationWait> = emptyList(),
        val settings: AutomationSettings? = null,
        val listError: Boolean = false,
        val settingsUnavailable: Boolean = false,
        val busy: Boolean = false,
    ) {
        fun canAutoDeliverFromBar(supported: Boolean, readOnly: Boolean): Boolean =
            supported &&
                !readOnly &&
                !settingsUnavailable &&
                settings != null &&
                settings.autoDeliverEnabled != true
    }

    private enum class DeliveryKey {
        None,
        Active,
        Merged;

        companion object {
            fun of(autoDelivery: CatalogAutoDelivery?): DeliveryKey = when {
                autoDelivery == null -> None
                autoDelivery.state.isMerged -> Merged
                else -> Active
            }
        }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _clockMs = MutableStateFlow(nowMs())
    val clockMs: StateFlow<Long> = _clockMs.asStateFlow()

    private var target: Target? = null
    private var foreground = false
    private var settingsLoaded = false
    /** What the computer last reported, for a choice that fails to go back to. */
    private var confirmedSettings: AutomationSettings? = null
    private var generation = 0L
    private var settingsEpoch = 0L
    private var inFlightMutations = 0
    private var lastDeliveryKey = DeliveryKey.None
    private var pollJob: Job? = null
    private var tickJob: Job? = null
    private val mutationMutex = Mutex()

    fun sync(
        runtimeScope: RuntimeScope,
        sessionId: String,
        supported: Boolean,
        autoDelivery: CatalogAutoDelivery?,
    ) {
        val nextTarget = if (supported) Target(runtimeScope, sessionId) else null
        val deliveryKey = DeliveryKey.of(autoDelivery)
        val deliveryChanged = deliveryKey != lastDeliveryKey
        lastDeliveryKey = deliveryKey

        val targetChanged = nextTarget != target
        target = nextTarget

        if (targetChanged) {
            generation++
            settingsEpoch++
            cancelTimers()
            settingsLoaded = false
            confirmedSettings = null
            inFlightMutations = 0
            _state.value = State()
            _clockMs.value = nowMs()
        }

        if (nextTarget == null || !foreground) {
            cancelTimers()
            return
        }

        if (targetChanged || deliveryChanged) {
            refreshNow(includeSettings = true)
        }
    }

    fun setForeground(active: Boolean) {
        if (foreground == active) return
        foreground = active
        if (!active) {
            cancelTimers()
            return
        }
        if (target != null) {
            refreshNow(includeSettings = true)
        }
    }

    fun refreshNow(includeSettings: Boolean = true) {
        val currentTarget = target ?: return
        if (!foreground) return
        pollJob?.cancel()
        val currentGen = generation
        pollJob = scope.launch {
            runPollLoop(currentTarget, currentGen, initialIncludeSettings = includeSettings)
        }
    }

    fun close() {
        foreground = false
        generation++
        cancelTimers()
    }

    fun configure(patch: AutomationSettings, onSuccess: (() -> Unit)? = null) {
        if (target == null) return
        // The choice shows at once; the computer's reply confirms it, and a failure puts the old one back.
        _state.value = _state.value.copy(settings = _state.value.settings?.with(patch))
        settingsEpoch++
        runSerializedMutation(
            refreshAfterSuccess = false,
            errorRes = R.string.automation_continuation_settings_unknown,
            markFailure = { if (inFlightMutations <= 1) it.copy(settings = confirmedSettings, settingsUnavailable = true) else it },
            onSuccess = onSuccess,
        ) { currentTarget ->
            val reply = call(currentTarget.runtimeScope, currentTarget.sessionId, SessionAutomationCommand.Configure(patch))
            if (!reply.ok) return@runSerializedMutation false
            if (target != currentTarget) return@runSerializedMutation true
            settingsEpoch++
            // A later choice is still queued; its own reply settles what is shown.
            reply.settings?.let { updated ->
                settingsLoaded = true
                confirmedSettings = updated
                if (inFlightMutations <= 1) _state.value = _state.value.copy(settings = updated, settingsUnavailable = false)
            }
            true
        }
    }

    fun setAutoDeliver(options: AutomationAutoDeliverOptions?, onSuccess: (() -> Unit)? = null) {
        val patch = if (options != null) {
            AutomationSettings(autoDeliverEnabled = true, autoDeliver = options)
        } else {
            AutomationSettings(autoDeliverEnabled = false)
        }
        configure(patch, onSuccess = onSuccess)
    }

    fun cancelWait(waitId: String, onSuccess: (() -> Unit)? = null) {
        runSerializedMutation(
            refreshAfterSuccess = true,
            errorRes = R.string.automation_continuation_cancel_unknown,
            markFailure = { it.copy(listError = true) },
            onSuccess = onSuccess,
        ) { currentTarget ->
            call(currentTarget.runtimeScope, currentTarget.sessionId, SessionAutomationCommand.Cancel(waitId)).ok
        }
    }

    fun resumeCollaboration(onSuccess: (() -> Unit)? = null) {
        runSerializedMutation(
            refreshAfterSuccess = true,
            errorRes = R.string.session_relations_control_failed,
            markFailure = { it },
            onSuccess = onSuccess,
        ) { currentTarget ->
            resumeCollaborationCall(currentTarget.runtimeScope, currentTarget.sessionId)
            true
        }
    }

    private fun runSerializedMutation(
        refreshAfterSuccess: Boolean,
        @StringRes errorRes: Int,
        markFailure: (State) -> State,
        onSuccess: (() -> Unit)?,
        operation: suspend (Target) -> Boolean,
    ) {
        val currentTarget = target ?: return
        val currentGen = generation
        inFlightMutations++
        _state.value = _state.value.copy(busy = true)

        writes.launch {
            var succeeded = false
            try {
                mutationMutex.withLock {
                    // A queued write still goes to the conversation it was confirmed in.
                    try {
                        val ok = operation(currentTarget)
                        val shown = generation == currentGen && target == currentTarget
                        if (ok) {
                            succeeded = true
                            if (shown) onSuccess?.invoke()
                        } else {
                            if (shown) _state.value = markFailure(_state.value)
                            onError(errorRes)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        if (generation == currentGen && target == currentTarget) _state.value = markFailure(_state.value)
                        onError(errorRes)
                    }
                }
            } finally {
                if (generation == currentGen && target == currentTarget) {
                    inFlightMutations = (inFlightMutations - 1).coerceAtLeast(0)
                    if (inFlightMutations == 0) {
                        _state.value = _state.value.copy(busy = false)
                    }
                    if (!succeeded || refreshAfterSuccess) {
                        refreshNow(includeSettings = true)
                    }
                }
            }
        }
    }

    private suspend fun runPollLoop(currentTarget: Target, currentGen: Long, initialIncludeSettings: Boolean) {
        var includeSettings = initialIncludeSettings
        while (generation == currentGen && target == currentTarget && foreground) {
            val fetchSettings = includeSettings || !settingsLoaded
            val epochAtStart = settingsEpoch
            val (listReply, settingsReply) = coroutineScope {
                val listDeferred = async {
                    try {
                        call(currentTarget.runtimeScope, currentTarget.sessionId, SessionAutomationCommand.ListWaits)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
                val settingsDeferred = if (fetchSettings) {
                    async {
                        try {
                            call(currentTarget.runtimeScope, currentTarget.sessionId, SessionAutomationCommand.GetSettings)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    }
                } else {
                    null
                }
                listDeferred.await() to settingsDeferred?.await()
            }

            if (generation != currentGen || target != currentTarget || !foreground) return

            val loadedWaits = listReply?.takeIf { it.ok }?.waits
            val loadedSettings = if (fetchSettings) settingsReply?.takeIf { it.ok }?.settings else null
            val settingsFresh = settingsEpoch == epochAtStart && inFlightMutations == 0

            var next = _state.value
            next = if (loadedWaits != null) {
                next.copy(waits = loadedWaits, listError = false)
            } else {
                next.copy(listError = true)
            }
            if (fetchSettings && settingsFresh) {
                next = if (loadedSettings != null) {
                    settingsLoaded = true
                    confirmedSettings = loadedSettings
                    next.copy(settings = loadedSettings, settingsUnavailable = false)
                } else {
                    next.copy(settingsUnavailable = true)
                }
            }
            _state.value = next
            _clockMs.value = nowMs()
            updateTicker(currentTarget, currentGen)

            val settingsFailed = fetchSettings && settingsFresh && loadedSettings == null
            if (loadedWaits == null || settingsFailed) {
                includeSettings = settingsFailed || !settingsLoaded
                sleep(ERROR_RETRY_DELAY_MS)
                continue
            }

            val activeWaits = loadedWaits.filter { it.isPollingActive }
            if (activeWaits.isEmpty()) return

            val now = nowMs()
            val soonestMs = activeWaits.minOf { (it.nextCheckAt - now).coerceAtLeast(0L) }.coerceAtMost(MAX_POLL_DELAY_MS)
            val pollDelayMs = (soonestMs + POLL_LEAD_BUFFER_MS).coerceIn(MIN_POLL_DELAY_MS, MAX_POLL_DELAY_MS)
            includeSettings = false
            sleep(pollDelayMs)
        }
    }

    private fun updateTicker(currentTarget: Target, currentGen: Long) {
        val hasWaiting = _state.value.waits.any { it.isPollingActive }
        if (!foreground || !hasWaiting) {
            tickJob?.cancel()
            tickJob = null
            return
        }
        if (tickJob?.isActive == true) return
        tickJob = scope.launch {
            while (generation == currentGen && target == currentTarget && foreground) {
                sleep(CLOCK_TICK_MS)
                if (generation != currentGen || target != currentTarget || !foreground) break
                _clockMs.value = nowMs()
            }
            tickJob = null
        }
    }

    private fun cancelTimers() {
        pollJob?.cancel()
        pollJob = null
        tickJob?.cancel()
        tickJob = null
    }

    companion object {
        const val ERROR_RETRY_DELAY_MS = 15_000L
        const val MIN_POLL_DELAY_MS = 30_000L
        const val MAX_POLL_DELAY_MS = 60_000L
        const val POLL_LEAD_BUFFER_MS = 2_000L
        const val CLOCK_TICK_MS = 10_000L
    }
}

private fun AutomationSettings.with(patch: AutomationSettings) = AutomationSettings(
    recoverCapacity = patch.recoverCapacity ?: recoverCapacity,
    archiveAfterMerge = patch.archiveAfterMerge ?: archiveAfterMerge,
    compactWhenIdleEnabled = patch.compactWhenIdleEnabled ?: compactWhenIdleEnabled,
    compactWhenIdle = patch.compactWhenIdle ?: compactWhenIdle,
    autoDeliverEnabled = patch.autoDeliverEnabled ?: autoDeliverEnabled,
    autoDeliver = patch.autoDeliver ?: autoDeliver,
)

object AutomationPresentation {
    private const val NOW_SOON_MS = 5_000L
    private const val MINUTE_MS = 60_000L
    private const val HOUR_MS = 60L * MINUTE_MS
    private const val DAY_MS = 24L * HOUR_MS

    private val GL_MR = Regex("/([^/]+/[^/]+)/-/merge_requests/(\\d+)", RegexOption.IGNORE_CASE)

    val defaultAutoDeliverOptions = AutomationAutoDeliverOptions(
        fixCi = true,
        resolveConflicts = true,
        merge = true,
        mergeMethod = AutoDeliverMergeMethod.Auto,
    )

    private enum class WaitPhase {
        Waiting,
        Matched,
        Failed,
        Expired,
        Cancelled,
        Unknown;

        companion object {
            fun classify(state: String, contState: String?): WaitPhase {
                val normalized = if (state == "checking") "waiting" else state
                return when {
                    normalized == "matched" && contState == "failed" -> Failed
                    normalized == "matched" && (contState == "cancelled" || contState == "superseded") -> Cancelled
                    normalized == "waiting" -> Waiting
                    normalized == "matched" -> Matched
                    normalized == "failed" -> Failed
                    normalized == "expired" -> Expired
                    normalized == "cancelled" -> Cancelled
                    else -> Unknown
                }
            }
        }
    }

    fun shortPrLabel(url: String): String {
        PullRequestLink.parse(url)?.let { return "${it.repository}#${it.number}" }
        GL_MR.find(url)?.let { return "${it.groupValues[1]}!${it.groupValues[2]}" }
        return url
    }

    fun openPullRequestOptions(session: CatalogSession?): List<AutoDeliveryPullRequestOption> {
        val prs = session?.projectRun?.takeIf { it.members.isNotEmpty() }?.pullRequests
            ?: session?.pullRequests.orEmpty()
        return prs.asSequence()
            .filter { it.status == "open" || it.status == "draft" }
            .map { pr ->
                val url = pr.url ?: PullRequestLink(pr.repository, pr.number).url
                AutoDeliveryPullRequestOption(url = url, label = shortPrLabel(url))
            }
            .distinctBy { it.url }
            .toList()
    }

    fun isQuotaRecoverySupported(session: CatalogSession?, agentUsage: Map<String, ProviderUsage>): Boolean {
        if (session == null) return false
        if (session.agentType == "codex") return true
        val configId = session.agentConfigId?.takeIf { it.isNotBlank() } ?: return false
        val config = agentUsage[session.machineId]?.configs?.firstOrNull {
            it.id == configId && it.provider == session.agentType
        } ?: return false
        return config.eligible && config.rateLimitsAvailable
    }

    @StringRes
    fun autoDeliveryBlockReasonRes(blockReason: String): Int? = when (blockReason) {
        "permission_denied" -> R.string.automation_auto_delivery_block_permission_denied
        "permission_unconfirmed" -> R.string.automation_auto_delivery_block_permission_unconfirmed
        "target_permission_revoked" -> R.string.automation_auto_delivery_block_target_permission_revoked
        "target_permission_unconfirmed" -> R.string.automation_auto_delivery_block_target_permission_unconfirmed
        "owner_unavailable" -> R.string.automation_auto_delivery_block_owner_unavailable
        "target_owner_unavailable" -> R.string.automation_auto_delivery_block_target_owner_unavailable
        "target_unavailable" -> R.string.automation_auto_delivery_block_target_unavailable
        "target_archived" -> R.string.automation_auto_delivery_block_target_archived
        "execution_release_unconfirmed" -> R.string.automation_auto_delivery_block_execution_release_unconfirmed
        "adapter_unavailable" -> R.string.automation_auto_delivery_block_adapter_unavailable
        else -> null
    }

    fun autoDeliveryStallReasonText(context: Context, status: CatalogAutoDelivery): String {
        val reason = status.reason ?: "request_failed"
        if (reason == "request_blocked") {
            val block = status.blockReason
            if (!block.isNullOrBlank()) {
                val res = autoDeliveryBlockReasonRes(block)
                if (res != null) return context.getString(res)
                return "${context.getString(R.string.automation_auto_delivery_reason_request_blocked)} ($block)"
            }
            return context.getString(R.string.automation_auto_delivery_reason_request_blocked)
        }
        val res = when (reason) {
            "ci_failed" -> R.string.automation_auto_delivery_reason_ci_failed
            "ci_limit" -> R.string.automation_auto_delivery_reason_ci_limit
            "conflicts" -> R.string.automation_auto_delivery_reason_conflicts
            "conflict_limit" -> R.string.automation_auto_delivery_reason_conflict_limit
            "no_new_commit" -> R.string.automation_auto_delivery_reason_no_new_commit
            "merge_blocked" -> R.string.automation_auto_delivery_reason_merge_blocked
            "merge_behind" -> R.string.automation_auto_delivery_reason_merge_behind
            "merge_failed" -> R.string.automation_auto_delivery_reason_merge_failed
            "pr_closed" -> R.string.automation_auto_delivery_reason_pr_closed
            "pr_draft" -> R.string.automation_auto_delivery_reason_pr_draft
            "pr_not_created" -> R.string.automation_auto_delivery_reason_pr_not_created
            "multiple_prs" -> R.string.automation_auto_delivery_reason_multiple_prs
            "workspace_unpushed" -> R.string.automation_auto_delivery_reason_workspace_unpushed
            "stopped" -> R.string.automation_auto_delivery_reason_stopped
            "request_failed" -> R.string.automation_auto_delivery_reason_request_failed
            else -> null
        }
        return if (res != null) context.getString(res) else reason
    }

    fun autoDeliveryStatusLabel(context: Context, status: CatalogAutoDelivery): String = when (status.state) {
        AutoDeliveryState.Pr -> context.getString(R.string.automation_auto_delivery_state_pr)
        AutoDeliveryState.Ci -> context.getString(R.string.automation_auto_delivery_state_ci)
        AutoDeliveryState.Fix -> context.getString(R.string.automation_auto_delivery_state_fix, status.attempt ?: 1)
        AutoDeliveryState.Conflict -> context.getString(R.string.automation_auto_delivery_state_conflict, status.attempt ?: 1)
        AutoDeliveryState.Merge -> context.getString(R.string.automation_auto_delivery_state_merge)
        AutoDeliveryState.Ready -> context.getString(R.string.automation_auto_delivery_state_ready)
        AutoDeliveryState.Merged -> context.getString(R.string.automation_auto_delivery_state_merged)
        AutoDeliveryState.Stalled -> context.getString(R.string.automation_auto_delivery_state_stalled, autoDeliveryStallReasonText(context, status))
    }

    fun autoDeliveryNote(context: Context, status: CatalogAutoDelivery): AutomationNoteItem {
        val baseTitle = context.getString(R.string.automation_auto_delivery_title)
        val title = if ((status.prTotal ?: 0) > 1) "$baseTitle (${status.prIndex ?: 1}/${status.prTotal})" else baseTitle
        val tone = when {
            status.state.isStalled -> AutomationNoteTone.Attention
            status.state.isActiveWork -> AutomationNoteTone.Active
            else -> AutomationNoteTone.Calm
        }
        val icon = when (status.state) {
            AutoDeliveryState.Stalled -> AutomationNoteIcon.Alert
            AutoDeliveryState.Merged -> AutomationNoteIcon.Check
            else -> AutomationNoteIcon.Send
        }
        return AutomationNoteItem(
            id = "auto-delivery",
            kind = AutomationNoteKind.AutoDelivery(status),
            tone = tone,
            icon = icon,
            title = title,
            detail = autoDeliveryStatusLabel(context, status),
            canCancel = !status.state.isMerged,
            isStoppedNudge = status.isStoppedNudge,
        )
    }

    fun nextCheckText(context: Context, atMs: Long, nowMs: Long): String {
        val remaining = atMs - nowMs
        if (remaining <= NOW_SOON_MS) return context.getString(R.string.automation_continuation_soon)
        if (remaining < DAY_MS) {
            val minResolution = when {
                remaining < MINUTE_MS -> DateUtils.SECOND_IN_MILLIS
                remaining < HOUR_MS -> DateUtils.MINUTE_IN_MILLIS
                else -> DateUtils.HOUR_IN_MILLIS
            }
            return DateUtils.getRelativeTimeSpanString(atMs, nowMs, minResolution, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
        }
        return formatAbsoluteDate(atMs)
    }

    fun formatAbsoluteDate(ms: Long): String =
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms))

    /** Pure state-machine classifier for a wait row (testable on JVM without Android `Context`). */
    fun describeWaitSpec(wait: AutomationWait, statusUnavailable: Boolean): AutomationWaitSpec? {
        val contState = wait.continuation?.state
        val phase = WaitPhase.classify(wait.state, contState)
        if (phase == WaitPhase.Expired || phase == WaitPhase.Cancelled) return null
        if (phase == WaitPhase.Matched && contState == "settled") return null

        val isStoppedBlock = contState == "blocked" && wait.continuation?.reason == "target_stopped"
        val tone: AutomationNoteTone
        val baseDetailRes: Int
        val nextCheckAtMs: Long?
        val canCancel: Boolean

        when (phase) {
            WaitPhase.Failed -> {
                tone = AutomationNoteTone.Attention
                baseDetailRes = R.string.automation_continuation_detail_failed
                nextCheckAtMs = null
                canCancel = true
            }
            WaitPhase.Unknown -> {
                tone = AutomationNoteTone.Calm
                baseDetailRes = R.string.automation_continuation_detail_source_unknown
                nextCheckAtMs = null
                canCancel = true
            }
            WaitPhase.Waiting -> {
                tone = AutomationNoteTone.Calm
                baseDetailRes = R.string.automation_continuation_detail_waiting
                nextCheckAtMs = wait.nextCheckAt
                canCancel = true
            }
            WaitPhase.Matched -> {
                nextCheckAtMs = null
                when {
                    isStoppedBlock -> {
                        tone = AutomationNoteTone.Attention
                        baseDetailRes = R.string.automation_continuation_detail_blocked_stopped
                        canCancel = true
                    }
                    statusUnavailable -> {
                        tone = AutomationNoteTone.Attention
                        baseDetailRes = R.string.automation_continuation_detail_blocked_unavailable
                        canCancel = true
                    }
                    contState == "running" -> {
                        tone = AutomationNoteTone.Active
                        baseDetailRes = R.string.automation_continuation_detail_running
                        canCancel = false
                    }
                    contState == "blocked" -> {
                        tone = AutomationNoteTone.Attention
                        baseDetailRes = R.string.automation_continuation_detail_blocked_unavailable
                        canCancel = true
                    }
                    contState == "queued" -> {
                        tone = AutomationNoteTone.Active
                        baseDetailRes = R.string.automation_continuation_detail_queued
                        canCancel = true
                    }
                    else -> {
                        tone = AutomationNoteTone.Active
                        baseDetailRes = R.string.automation_continuation_detail_delivery_unknown
                        canCancel = false
                    }
                }
            }
            WaitPhase.Expired, WaitPhase.Cancelled -> return null
        }

        val icon = when {
            baseDetailRes == R.string.automation_continuation_detail_delivery_unknown -> AutomationNoteIcon.Clock
            tone == AutomationNoteTone.Attention -> AutomationNoteIcon.Alert
            tone == AutomationNoteTone.Active -> AutomationNoteIcon.Sun
            else -> AutomationNoteIcon.Moon
        }
        val detailRes = if (statusUnavailable) R.string.automation_continuation_status_unavailable else baseDetailRes

        return AutomationWaitSpec(
            tone = tone,
            icon = icon,
            customTitle = wait.reason?.trim()?.takeIf { it.isNotEmpty() },
            detailRes = detailRes,
            nextCheckAtMs = nextCheckAtMs,
            canCancel = canCancel,
            isStoppedNudge = !statusUnavailable && isStoppedBlock,
        )
    }

    fun describeWait(
        context: Context,
        wait: AutomationWait,
        statusUnavailable: Boolean,
    ): AutomationNoteItem? {
        val spec = describeWaitSpec(wait, statusUnavailable) ?: return null
        return AutomationNoteItem(
            id = "wait:${wait.id}",
            kind = AutomationNoteKind.Continuation(wait, statusUnavailable),
            tone = spec.tone,
            icon = spec.icon,
            title = spec.customTitle ?: context.getString(R.string.automation_continuation_fallback_title),
            detail = context.getString(spec.detailRes),
            nextCheckAtMs = spec.nextCheckAtMs,
            canCancel = spec.canCancel,
            isStoppedNudge = spec.isStoppedNudge,
        )
    }

    fun buildNotes(
        context: Context,
        autoDelivery: CatalogAutoDelivery?,
        waits: List<AutomationWait>,
        statusUnavailable: Boolean,
    ): List<AutomationNoteItem> = buildList {
        if (autoDelivery != null) add(autoDeliveryNote(context, autoDelivery))
        for (wait in waits) {
            describeWait(context, wait, statusUnavailable)?.let(::add)
        }
    }

    @StringRes
    fun mergeMethodLabelRes(method: AutoDeliverMergeMethod): Int = when (method) {
        AutoDeliverMergeMethod.Auto -> R.string.automation_auto_delivery_merge_method_auto
        AutoDeliverMergeMethod.Squash -> R.string.automation_auto_delivery_merge_method_squash
        AutoDeliverMergeMethod.Merge -> R.string.automation_auto_delivery_merge_method_merge
        AutoDeliverMergeMethod.Rebase -> R.string.automation_auto_delivery_merge_method_rebase
    }
}

private fun AutomationNoteIcon.vector(): ImageVector = when (this) {
    AutomationNoteIcon.Moon -> LodyIcons.Moon
    AutomationNoteIcon.Sun -> LodyIcons.Sun
    AutomationNoteIcon.Alert -> LodyIcons.Alert
    AutomationNoteIcon.Clock -> LodyIcons.Clock
    AutomationNoteIcon.Send -> LodyIcons.Send
    AutomationNoteIcon.Check -> LodyIcons.Check
}

@Composable
private fun rememberNextCheckText(nextCheckAtMs: Long?, clockMs: StateFlow<Long>?): String? {
    if (nextCheckAtMs == null) return null
    val context = LocalContext.current
    val now = if (clockMs != null) {
        clockMs.collectAsState().value
    } else {
        remember(nextCheckAtMs) { System.currentTimeMillis() }
    }
    return AutomationPresentation.nextCheckText(context, nextCheckAtMs, now)
}

@Composable
internal fun AutomationNoteChip(
    note: AutomationNoteItem,
    onClick: () -> Unit,
    busy: Boolean = false,
    clockMs: StateFlow<Long>? = null,
    onResume: (() -> Unit)? = null,
    onSecondaryAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    if (note.isStoppedNudge) {
        val secondaryLabel = stringResource(
            when (note.kind) {
                is AutomationNoteKind.AutoDelivery -> R.string.automation_auto_delivery_turn_off
                is AutomationNoteKind.Continuation -> R.string.automation_continuation_cancel
            },
        )
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(vertical = LodySpacing.xxs)
                .clip(RoundedCornerShape(LodyRadius.md))
                .background(colors.warningDefault.copy(alpha = 0.11f))
                .border(1.dp, colors.warningDefault.copy(alpha = 0.28f), RoundedCornerShape(LodyRadius.md))
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                Icon(
                    imageVector = LodyIcons.Alert,
                    contentDescription = null,
                    tint = colors.warningDefault,
                    modifier = Modifier.padding(top = 2.dp).size(LodyIconSize.sm),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = note.detail,
                        style = LodyTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = note.title,
                        style = LodyTheme.typography.caption,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (onResume != null || (note.canCancel && onSecondaryAction != null)) {
                Row(
                    modifier = Modifier.padding(start = LodySpacing.xl),
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onResume != null) {
                        Row(
                            modifier = Modifier
                                .heightIn(min = LodySize.controlSm)
                                .clip(RoundedCornerShape(LodyRadius.full))
                                .background(if (busy) colors.accentDefault.copy(alpha = 0.45f) else colors.accentDefault)
                                .clickable(enabled = !busy, role = Role.Button, onClick = onResume)
                                .padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.automation_continuation_resume),
                                style = LodyTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.textOnAccentDefault,
                                maxLines = 1,
                            )
                        }
                    }
                    if (note.canCancel && onSecondaryAction != null) {
                        Row(
                            modifier = Modifier
                                .heightIn(min = LodySize.controlSm)
                                .clip(RoundedCornerShape(LodyRadius.full))
                                .background(colors.bgRaised)
                                .clickable(enabled = !busy, role = Role.Button, onClick = onSecondaryAction)
                                .padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = secondaryLabel,
                                style = LodyTheme.typography.caption.copy(fontWeight = FontWeight.Medium),
                                color = if (busy) colors.textTertiary else colors.textPrimary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
        return
    }

    val timeText = rememberNextCheckText(note.nextCheckAtMs, clockMs)
    val background = when (note.tone) {
        AutomationNoteTone.Attention -> colors.warningDefault.copy(alpha = 0.12f)
        AutomationNoteTone.Active -> colors.accentDefault.copy(alpha = 0.10f)
        AutomationNoteTone.Calm -> colors.bgRaised
    }
    val iconTint = when (note.tone) {
        AutomationNoteTone.Attention -> colors.warningDefault
        AutomationNoteTone.Active -> colors.accentDefault
        AutomationNoteTone.Calm -> colors.iconSecondary
    }
    val spoken = listOfNotNull(note.title, note.detail.takeIf { it.isNotBlank() }, timeText).joinToString(", ")
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = LodySpacing.xxs)
            .clip(RoundedCornerShape(LodyRadius.md))
            .background(background)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = spoken }
            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        Icon(
            imageVector = note.icon.vector(),
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(LodyIconSize.sm),
        )
        val line = buildAnnotatedString {
            withStyle(SpanStyle(color = colors.textPrimary, fontWeight = FontWeight.SemiBold)) {
                append(note.title)
            }
            if (note.detail.isNotBlank()) {
                withStyle(SpanStyle(color = colors.textSecondary)) {
                    append(" · ")
                    append(note.detail)
                }
            }
        }
        Text(
            text = line,
            style = LodyTheme.typography.footnote,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!timeText.isNullOrBlank()) {
            Text(
                text = "· $timeText",
                style = LodyTheme.typography.caption,
                color = colors.textTertiary,
                maxLines = 1,
                softWrap = false,
            )
        }
        Icon(
            imageVector = LodyIcons.Forward,
            contentDescription = null,
            tint = colors.iconTertiary,
            modifier = Modifier.size(12.dp),
        )
    }
}

@Composable
internal fun AutomationDetailSheet(
    note: AutomationNoteItem,
    settings: AutomationSettings?,
    supported: Boolean,
    canMutate: Boolean,
    busy: Boolean,
    clockMs: StateFlow<Long>? = null,
    onDismiss: () -> Unit,
    onOpenPullRequest: ((String) -> Unit)?,
    onUpdateAutoDeliver: (AutomationAutoDeliverOptions?) -> Unit,
    onCancelWait: (String) -> Unit,
    onResume: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)?,
) {
    val colors = LodyTheme.colors
    val nextCheckText = rememberNextCheckText(note.nextCheckAtMs, clockMs)
    val nowMs = if (clockMs != null) clockMs.collectAsState().value else remember(note.id) { System.currentTimeMillis() }

    LodyGlassFormSheet(
        title = note.title,
        closeLabel = stringResource(R.string.message_close),
        onDismiss = onDismiss,
    ) {
        LodyFormSection {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                Icon(
                    imageVector = note.icon.vector(),
                    contentDescription = null,
                    tint = when (note.tone) {
                        AutomationNoteTone.Attention -> colors.warningDefault
                        AutomationNoteTone.Active -> colors.accentDefault
                        AutomationNoteTone.Calm -> colors.iconSecondary
                    },
                    modifier = Modifier.size(LodyIconSize.md),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs)) {
                    Text(note.title, style = LodyTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold), color = colors.textPrimary)
                    Text(note.detail, style = LodyTheme.typography.footnote, color = colors.textSecondary)
                }
            }
        }

        when (val kind = note.kind) {
            is AutomationNoteKind.AutoDelivery -> {
                val status = kind.status
                val prUrl = status.prUrl?.takeIf { it.isNotBlank() }
                val blockReason = if (status.state.isStalled && status.reason == "request_blocked") {
                    status.blockReason?.takeIf { it.isNotBlank() }
                } else null
                val hasMeta = prUrl != null || blockReason != null || status.updatedAt > 0L
                if (hasMeta) {
                    LodyFormSection {
                        var first = true
                        if (prUrl != null) {
                            first = false
                            AutomationMetaRow(
                                label = stringResource(R.string.automation_auto_delivery_current_pr),
                                value = AutomationPresentation.shortPrLabel(prUrl),
                                onClick = if (onOpenPullRequest != null) ({ onDismiss(); onOpenPullRequest(prUrl) }) else null,
                            )
                        }
                        if (blockReason != null) {
                            if (!first) LodyFormDivider()
                            first = false
                            val label = AutomationPresentation.autoDeliveryBlockReasonRes(blockReason)?.let { stringResource(it) } ?: blockReason
                            AutomationMetaRow(
                                label = stringResource(R.string.automation_auto_delivery_block_detail),
                                value = label,
                            )
                        }
                        if (status.updatedAt > 0L) {
                            if (!first) LodyFormDivider()
                            val rel = DateUtils.getRelativeTimeSpanString(
                                status.updatedAt,
                                nowMs,
                                DateUtils.MINUTE_IN_MILLIS,
                                DateUtils.FORMAT_ABBREV_RELATIVE,
                            ).toString()
                            AutomationMetaRow(
                                label = stringResource(R.string.automation_continuation_last_checked),
                                value = rel,
                            )
                        }
                    }
                }

                val opts = settings?.autoDeliver
                if (!status.state.isMerged && supported && canMutate && opts != null) {
                    AutoDeliverOptionsSection(
                        options = opts,
                        enabled = !busy,
                        onChange = onUpdateAutoDeliver,
                    )
                }

                if (supported && canMutate) {
                    if (note.isStoppedNudge && onResume != null) {
                        LodyGlassCapsuleButton(
                            text = stringResource(R.string.automation_continuation_resume),
                            onClick = onResume,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy,
                            loading = busy,
                            role = LodyGlassButtonRole.Primary,
                        )
                    }
                    LodyGlassCapsuleButton(
                        text = stringResource(
                            if (status.state.isMerged) R.string.automation_common_dismiss else R.string.automation_auto_delivery_turn_off,
                        ),
                        onClick = { onUpdateAutoDeliver(null) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                        loading = busy,
                        role = if (!status.state.isMerged) LodyGlassButtonRole.Destructive else LodyGlassButtonRole.Primary,
                    )
                }
            }

            is AutomationNoteKind.Continuation -> {
                val wait = kind.wait
                val lastError = wait.lastError?.takeIf { it.isNotBlank() }
                val hasMeta = lastError != null || !nextCheckText.isNullOrBlank() || (wait.expiresAt ?: 0L) > 0L
                if (hasMeta) {
                    LodyFormSection {
                        var first = true
                        if (lastError != null) {
                            first = false
                            val clipped = if (lastError.length > 160) lastError.take(160) + "…" else lastError
                            AutomationMetaRow(
                                label = stringResource(R.string.automation_continuation_last_error),
                                value = clipped,
                            )
                        }
                        if (!nextCheckText.isNullOrBlank()) {
                            if (!first) LodyFormDivider()
                            first = false
                            AutomationMetaRow(
                                label = stringResource(R.string.automation_continuation_next_check),
                                value = nextCheckText,
                            )
                        }
                        val expiresAt = wait.expiresAt
                        if (expiresAt != null && expiresAt > 0L) {
                            if (!first) LodyFormDivider()
                            AutomationMetaRow(
                                label = stringResource(R.string.automation_continuation_expires),
                                value = AutomationPresentation.formatAbsoluteDate(expiresAt),
                            )
                        }
                    }
                }

                if (supported && canMutate && note.isStoppedNudge && onResume != null) {
                    LodyGlassCapsuleButton(
                        text = stringResource(R.string.automation_continuation_resume),
                        onClick = onResume,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                        loading = busy,
                        role = LodyGlassButtonRole.Primary,
                    )
                }

                if (supported && canMutate && note.canCancel) {
                    LodyGlassCapsuleButton(
                        text = stringResource(R.string.automation_continuation_cancel),
                        onClick = { onCancelWait(wait.id) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                        loading = busy,
                        role = LodyGlassButtonRole.Destructive,
                    )
                }
            }
        }

        if (supported && onOpenSettings != null) {
            LodyFormSection {
                LodyFormActionRow(
                    title = stringResource(R.string.automation_continuation_more_tweaks),
                    onClick = { onDismiss(); onOpenSettings() },
                    enabled = !busy,
                    chevron = true,
                )
            }
        }
        Spacer(Modifier.height(LodySpacing.sm))
    }
}

@Composable
internal fun AutomationSettingsSheet(
    settings: AutomationSettings?,
    unavailable: Boolean,
    canMutate: Boolean,
    busy: Boolean,
    recoverCapacitySupported: Boolean = true,
    onDismiss: () -> Unit,
    onConfigure: (AutomationSettings) -> Unit,
) {
    val enabled = canMutate && !unavailable && settings != null
    val recoverRowSupported = (settings?.recoverCapacity == true) || recoverCapacitySupported
    LodyGlassFormSheet(
        title = stringResource(R.string.automation_tweaks_title),
        closeLabel = stringResource(R.string.message_close),
        onDismiss = onDismiss,
    ) {
        LodyFormSection(
            header = stringResource(R.string.automation_tweaks_scope),
            footer = stringResource(
                if (unavailable || settings == null) R.string.automation_tweaks_unavailable else R.string.automation_tweaks_footer,
            ),
        ) {
            AutomationSwitchRow(
                title = stringResource(R.string.automation_tweaks_recover),
                description = stringResource(
                    if (recoverRowSupported) R.string.automation_tweaks_recover_description
                    else R.string.automation_continuation_quota_unavailable,
                ),
                checked = settings?.recoverCapacity == true,
                enabled = enabled && recoverRowSupported,
                onCheckedChange = { onConfigure(AutomationSettings(recoverCapacity = it)) },
            )
            LodyFormDivider()
            AutomationSwitchRow(
                title = stringResource(R.string.automation_tweaks_archive),
                description = stringResource(R.string.automation_tweaks_archive_description),
                checked = settings?.archiveAfterMerge == true,
                enabled = enabled,
                onCheckedChange = { onConfigure(AutomationSettings(archiveAfterMerge = it)) },
            )
            LodyFormDivider()
            AutomationSwitchRow(
                title = stringResource(R.string.automation_tweaks_compact),
                description = stringResource(R.string.automation_tweaks_compact_description),
                checked = settings?.compactWhenIdleEnabled == true,
                enabled = enabled,
                onCheckedChange = { checked ->
                    onConfigure(
                        if (checked) AutomationSettings(compactWhenIdleEnabled = true, compactWhenIdle = settings?.compactWhenIdle)
                        else AutomationSettings(compactWhenIdleEnabled = false),
                    )
                },
            )
            LodyFormDivider()
            AutomationSwitchRow(
                title = stringResource(R.string.automation_tweaks_auto_deliver),
                description = stringResource(R.string.automation_tweaks_auto_deliver_description),
                checked = settings?.autoDeliverEnabled == true,
                enabled = enabled,
                onCheckedChange = { checked ->
                    onConfigure(
                        if (checked) AutomationSettings(autoDeliverEnabled = true, autoDeliver = settings?.autoDeliver ?: AutomationPresentation.defaultAutoDeliverOptions)
                        else AutomationSettings(autoDeliverEnabled = false),
                    )
                },
            )
        }

        val autoDeliverOpts = settings?.autoDeliver
        if (settings?.autoDeliverEnabled == true && autoDeliverOpts != null) {
            AutoDeliverOptionsSection(
                options = autoDeliverOpts,
                enabled = enabled,
                onChange = { next ->
                    onConfigure(
                        if (next != null) AutomationSettings(autoDeliverEnabled = true, autoDeliver = next)
                        else AutomationSettings(autoDeliverEnabled = false),
                    )
                },
            )
        }
        Spacer(Modifier.height(LodySpacing.sm))
    }
}

@Composable
internal fun AutoDeliveryStartSheet(
    openPullRequests: List<AutoDeliveryPullRequestOption>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onStart: (AutomationAutoDeliverOptions) -> Unit,
) {
    val colors = LodyTheme.colors
    var options by remember { mutableStateOf(AutomationPresentation.defaultAutoDeliverOptions) }
    var selectedUrls by remember(openPullRequests) {
        mutableStateOf(openPullRequests.map { it.url }.toSet())
    }
    val multiPr = openPullRequests.size > 1
    val canStart = !busy && (!multiPr || selectedUrls.isNotEmpty())

    LodyGlassFormSheet(
        title = stringResource(R.string.automation_auto_delivery_title),
        closeLabel = stringResource(R.string.message_close),
        onDismiss = onDismiss,
    ) {
        Text(
            text = stringResource(R.string.automation_auto_delivery_description),
            style = LodyTheme.typography.footnote,
            color = colors.textSecondary,
            modifier = Modifier.fillMaxWidth().padding(horizontal = LodySpacing.xs),
        )

        AutoDeliverOptionsSection(
            options = options,
            enabled = !busy,
            onChange = { next -> if (next != null) options = next },
        )

        if (multiPr) {
            LodyFormSection(header = stringResource(R.string.automation_auto_delivery_target_prs)) {
                openPullRequests.forEachIndexed { index, pr ->
                    if (index > 0) LodyFormDivider()
                    val selected = pr.url in selectedUrls
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = LodySize.controlLg)
                            .toggleable(value = selected, enabled = !busy, role = Role.Checkbox) { checked ->
                                selectedUrls = if (checked) selectedUrls + pr.url else selectedUrls - pr.url
                            }
                            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                    ) {
                        Icon(
                            imageVector = LodyIcons.PullRequest,
                            contentDescription = null,
                            tint = if (selected) colors.accentDefault else colors.iconSecondary,
                            modifier = Modifier.size(LodyIconSize.sm),
                        )
                        Text(
                            text = pr.label,
                            style = LodyTheme.typography.subhead,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (selected) {
                            Icon(
                                imageVector = LodyIcons.Check,
                                contentDescription = null,
                                tint = colors.accentDefault,
                                modifier = Modifier.size(LodyIconSize.sm),
                            )
                        }
                    }
                }
            }
        }

        LodyGlassCapsuleButton(
            text = stringResource(R.string.automation_auto_delivery_start),
            onClick = {
                val payload = if (multiPr) {
                    val ordered = openPullRequests.map { it.url }.filter { it in selectedUrls }
                    if (ordered.size < openPullRequests.size) options.copy(prUrls = ordered) else options.copy(prUrls = null)
                } else {
                    options.copy(prUrls = null)
                }
                onStart(payload)
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = canStart,
            loading = busy,
            role = LodyGlassButtonRole.Primary,
        )
        Spacer(Modifier.height(LodySpacing.sm))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AutoDeliverOptionsSection(
    options: AutomationAutoDeliverOptions,
    enabled: Boolean,
    onChange: (AutomationAutoDeliverOptions?) -> Unit,
) {
    val colors = LodyTheme.colors
    LodyFormSection(header = stringResource(R.string.automation_auto_delivery_title)) {
        AutomationSwitchRow(
            title = stringResource(R.string.automation_auto_delivery_option_fix_ci),
            description = null,
            checked = options.fixCi,
            enabled = enabled,
            onCheckedChange = { onChange(options.copy(fixCi = it)) },
        )
        LodyFormDivider()
        AutomationSwitchRow(
            title = stringResource(R.string.automation_auto_delivery_option_resolve_conflicts),
            description = null,
            checked = options.resolveConflicts,
            enabled = enabled,
            onCheckedChange = { onChange(options.copy(resolveConflicts = it)) },
        )
        LodyFormDivider()
        AutomationSwitchRow(
            title = stringResource(R.string.automation_auto_delivery_option_merge),
            description = null,
            checked = options.merge,
            enabled = enabled,
            onCheckedChange = { onChange(options.copy(merge = it)) },
        )
        if (options.merge) {
            LodyFormDivider()
            Column(
                Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
            ) {
                Text(
                    text = stringResource(R.string.automation_auto_delivery_merge_method_label),
                    style = LodyTheme.typography.footnote,
                    color = colors.textSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    AutoDeliverMergeMethod.entries.forEach { method ->
                        FilterChip(
                            selected = options.mergeMethod == method,
                            onClick = { if (enabled) onChange(options.copy(mergeMethod = method)) },
                            enabled = enabled,
                            label = { Text(stringResource(AutomationPresentation.mergeMethodLabelRes(method))) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AutomationSwitchRow(
    title: String,
    description: String?,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = LodyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlLg)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = LodyTheme.typography.subhead, color = colors.textPrimary)
            if (!description.isNullOrBlank()) {
                Text(description, style = LodyTheme.typography.footnote, color = colors.textSecondary)
            }
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun AutomationMetaRow(label: String, value: String, onClick: (() -> Unit)? = null) {
    val colors = LodyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlLg)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Text(label, style = LodyTheme.typography.footnote, color = colors.textSecondary)
        Spacer(Modifier.weight(1f))
        Text(value, style = LodyTheme.typography.footnote, color = if (onClick != null) colors.accentDefault else colors.textPrimary)
        if (onClick != null) {
            Icon(
                imageVector = LodyIcons.Forward,
                contentDescription = null,
                tint = colors.iconTertiary,
                modifier = Modifier.size(LodyIconSize.sm),
            )
        }
    }
}
