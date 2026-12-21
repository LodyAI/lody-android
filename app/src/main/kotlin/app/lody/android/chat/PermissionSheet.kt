package app.lody.android.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import app.lody.android.R
import app.lody.android.designsystem.LodyFormDivider
import app.lody.android.designsystem.LodyFormNotice
import app.lody.android.designsystem.LodyFormSection
import app.lody.android.designsystem.LodyGlassButtonRole
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodyGlassFormSheet
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodyNoticeTone
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.PermissionOption
import app.lody.android.runtime.QuestionMeta
import app.lody.android.runtime.RuntimeException
import app.lody.android.runtime.SessionMessage
import app.lody.android.runtime.StepBlock
import app.lody.android.runtime.StepDetail
import app.lody.android.runtime.ToolPermission
import app.lody.android.runtime.TurnItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The first pending permission or `ask_user_question` extracted from raw (unfiltered)
 * [SessionMessage] entries, matching iOS `SessionPermission.first(in:)`.
 */
internal data class PendingPermissionTarget(
    val entryId: String,
    val itemId: String,
    val requestId: String,
    val kind: String,
    val title: String,
    val path: String?,
    val hasDetail: Boolean,
    val permission: ToolPermission,
    /** True for `switch_mode` when the turn already displays its plan (carried or `proposed_plan`). */
    val showsPlan: Boolean,
)

internal object PendingPermissionExtractor {
    fun isInlinePlanApproval(tool: TurnItem.Tool, hasSeparatePlan: Boolean): Boolean =
        tool.kind == "switch_mode" &&
            tool.permission?.pending == true &&
            (!tool.plan.isNullOrBlank() || hasSeparatePlan)

    fun hasInlinePlanApproval(entries: List<ChatEntry>): Boolean =
        entries.asSequence()
            .filterIsInstance<ChatEntry.Assistant>()
            .any { entry ->
                entry.layout.blocks.any { block ->
                    block is TurnLayout.Content &&
                        block.item is TurnItem.Tool &&
                        isInlinePlanApproval(block.item, entry.layout.separatePlan)
                }
            }

    fun first(messages: List<SessionMessage>): PendingPermissionTarget? {
        for (message in messages) {
            val hasSeparatePlan = message.items.any { it is TurnItem.ProposedPlan && it.markdown.isNotBlank() }
            for (item in message.items) {
                if (item !is TurnItem.Tool) continue
                val permission = item.permission ?: continue
                if (!permission.pending) continue
                val showsPlan = isInlinePlanApproval(item, hasSeparatePlan)
                return PendingPermissionTarget(
                    entryId = message.id,
                    itemId = item.id,
                    requestId = permission.requestId,
                    kind = if (permission.question) "ask_user_question" else item.kind,
                    title = item.title,
                    path = item.path,
                    hasDetail = item.hasDetail,
                    permission = permission,
                    showsPlan = showsPlan,
                )
            }
        }
        return null
    }
}

/**
 * Gating state for the automatic permission / ask-user-question modal sheet, aligned with iOS
 * `SessionPermissionGate` and extended per `requestId` so a manual dismissal suppresses only that
 * request while allowing new `requestId`s to prompt.
 */
internal data class SessionPermissionGate(
    val open: Boolean = false,
    val openedAutomatically: Boolean = false,
    val answeredRequestIds: Set<String> = emptySet(),
    val dismissedRequestIds: Set<String> = emptySet(),
    val dismissedBeforeReady: Boolean = false,
    val presentedBeforeReady: Boolean = false,
    val scopeKey: Any? = null,
) {
    fun shouldAutoOpen(requestId: String?): Boolean {
        if (open) return false
        return if (requestId != null) {
            requestId !in answeredRequestIds && requestId !in dismissedRequestIds
        } else {
            !dismissedBeforeReady && !presentedBeforeReady
        }
    }

    fun opened(automatically: Boolean, requestId: String?, scope: Any?): SessionPermissionGate = copy(
        open = true,
        openedAutomatically = automatically,
        presentedBeforeReady = presentedBeforeReady || requestId == null,
        scopeKey = scope,
    )

    fun closed(
        answeredRequestId: String? = null,
        cancelled: Boolean = false,
        currentRequestId: String? = null,
    ): SessionPermissionGate = copy(
        open = false,
        openedAutomatically = false,
        answeredRequestIds = if (answeredRequestId != null) answeredRequestIds + answeredRequestId else answeredRequestIds,
        dismissedRequestIds = if (cancelled && currentRequestId != null) dismissedRequestIds + currentRequestId else dismissedRequestIds,
        dismissedBeforeReady = dismissedBeforeReady || (cancelled && currentRequestId == null),
    )

    fun markAnswered(requestId: String): SessionPermissionGate = copy(
        answeredRequestIds = answeredRequestIds + requestId,
    )
}

/**
 * Hosts the automatic permission / ask-user-question [PermissionSheet] lifecycle and gating for
 * `ChatScreen`, extracted to keep `ChatScreen` bytecode size bounded.
 */
@Composable
internal fun PermissionSheetHost(
    scope: Any,
    sessionId: String,
    tabClosed: Boolean,
    selectingForShare: Boolean,
    controlReady: Boolean,
    holders: ChatDecisionHolders,
    awaitingUserSince: Long?,
    loadDetail: suspend (entryId: String, itemId: String) -> StepDetail,
    respond: PermissionResponder?,
) {
    val gate = holders.permissionGate
    val pendingTarget = holders.pendingPermissionTarget
    var pageStarted by remember(scope, sessionId) { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleStartEffect(scope, sessionId) {
        pageStarted = true
        onStopOrDispose { pageStarted = false }
    }
    val visible = pageStarted && !tabClosed && !selectingForShare
    LaunchedEffect(
        scope,
        sessionId,
        visible,
        controlReady,
        pendingTarget,
        awaitingUserSince,
        gate,
    ) {
        if (!visible) {
            if (gate.open) holders.permissionGate = gate.closed(cancelled = false)
            return@LaunchedEffect
        }
        val target = if (controlReady) pendingTarget else null
        val planReview = target?.showsPlan == true
        if (gate.open) {
            if ((planReview && gate.openedAutomatically) || (controlReady && target == null)) {
                holders.permissionGate = gate.closed(cancelled = false)
            }
        } else if (
            gate.shouldAutoOpen(target?.requestId) &&
            !planReview &&
            (target != null || (!controlReady && awaitingUserSince != null))
        ) {
            holders.permissionGate = gate.opened(automatically = true, requestId = target?.requestId, scope = scope)
        }
    }
    if (gate.open) {
        PermissionSheet(
            target = if (controlReady) pendingTarget else null,
            controlReady = controlReady,
            loadDetail = loadDetail,
            respond = if (controlReady && !tabClosed && !selectingForShare) respond else null,
            onAnswered = { reqId -> holders.permissionGate = gate.closed(answeredRequestId = reqId) },
            onDismiss = { reqId -> holders.permissionGate = gate.closed(cancelled = true, currentRequestId = reqId) },
        )
    }
}

/**
 * Native Glass UI sheet for answering pending permissions and `ask_user_question` requests,
 * aligned with iOS `PermissionController` + `PermissionQuestionView`.
 */
@Composable
internal fun PermissionSheet(
    target: PendingPermissionTarget?,
    controlReady: Boolean,
    loadDetail: (suspend (entryId: String, itemId: String) -> StepDetail)?,
    respond: PermissionResponder?,
    onAnswered: (String) -> Unit,
    onDismiss: (currentRequestId: String?) -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val requestId = target?.requestId
    var busy by remember(requestId) { mutableStateOf<String?>(null) }
    var failure by remember(requestId) { mutableStateOf<String?>(null) }
    var detail by remember(requestId) { mutableStateOf<StepDetail?>(null) }

    if (target != null && !target.permission.question && target.hasDetail && controlReady && loadDetail != null) {
        LaunchedEffect(requestId, controlReady) {
            if (detail != null) return@LaunchedEffect
            try {
                detail = loadDetail(target.entryId, target.itemId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
        }
    }

    val isQuestion = target?.permission?.question == true
    val title = stringResource(if (isQuestion) R.string.chat_question_title else R.string.chat_permission_title)

    LodyGlassFormSheet(
        title = title,
        closeLabel = stringResource(R.string.message_close),
        onDismiss = { onDismiss(requestId) },
        dismissEnabled = busy == null,
        closeAtEnd = true,
    ) {
        if (!controlReady || target == null) {
            LodyFormSection {
                Row(
                    Modifier.fillMaxWidth().padding(LodySpacing.lg),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                ) {
                    LodyLoadingIndicator(Modifier.size(LodyIconSize.md), color = colors.textSecondary)
                    Text(stringResource(R.string.chat_permission_waiting), style = type.body, color = colors.textSecondary)
                }
            }
            return@LodyGlassFormSheet
        }

        val submit: (PermissionOption, Map<String, Any>?) -> Unit = { option, answers ->
            if (busy == null && respond != null) {
                busy = option.optionId
                failure = null
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                scope.launch {
                    try {
                        when (respond(target.entryId, target.itemId, target.requestId, option.optionId, answers)) {
                            "accepted" -> onAnswered(target.requestId)
                            "conflict" -> failure = "conflict"
                            else -> failure = "stale"
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: RuntimeException) {
                        failure = error.fault.code
                    } catch (_: Exception) {
                        failure = "failed"
                    } finally {
                        busy = null
                    }
                }
            }
        }

        if (isQuestion) {
            val permission = target.permission
            val meta = permission.questions
            val allow = permission.options.firstOrNull { it.allows }
            val decline = permission.options.firstOrNull { it.tone == "reject" }
                ?: permission.options.firstOrNull { it.tone == "rejectAlways" }

            if (meta == null || allow == null) {
                LodyFormNotice(listOf(stringResource(R.string.chat_permission_error_options)), LodyNoticeTone.Danger)
            } else {
                SheetQuestionForm(
                    requestId = target.requestId,
                    meta = meta,
                    busy = busy,
                    submitting = busy == allow.optionId,
                    enabled = respond != null && busy == null,
                    failure = failure?.let { permissionFailure(it) },
                    onSubmit = { answers -> submit(allow, answers) },
                )
            }
            decline?.let { option ->
                LodyGlassCapsuleButton(
                    text = option.name,
                    onClick = { submit(option, null) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = respond != null && busy == null,
                    loading = busy == option.optionId,
                    role = LodyGlassButtonRole.Destructive,
                )
            }
        } else {
            val command = detail?.blocks?.firstNotNullOfOrNull { it as? StepBlock.Command }
            val subjectLines = when {
                command != null -> listOfNotNull("$ ${command.command}", command.cwd)
                target.path != null -> listOf(target.path)
                else -> emptyList()
            }
            LodyFormSection(header = target.title.takeIf { it.isNotBlank() }) {
                if (subjectLines.isNotEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                        verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
                    ) {
                        subjectLines.forEachIndexed { index, line ->
                            Text(
                                line,
                                style = type.code,
                                color = if (index == 0) colors.textPrimary else colors.textSecondary,
                            )
                        }
                    }
                } else {
                    Text(
                        stringResource(R.string.chat_permission_waiting),
                        style = type.footnote,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                    )
                }
            }

            failure?.let { code ->
                LodyFormNotice(listOf(permissionFailure(code)), LodyNoticeTone.Danger)
            }

            val options = target.permission.options
            if (options.isEmpty() || respond == null) {
                LodyFormNotice(listOf(stringResource(R.string.chat_permission_waiting)), LodyNoticeTone.Warning)
            } else {
                val suggested = target.permission.suggested
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                    for (option in options) {
                        val isReject = option.tone.startsWith("reject")
                        LodyGlassCapsuleButton(
                            text = option.name,
                            onClick = { submit(option, null) },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = busy == null,
                            loading = busy == option.optionId,
                            role = if (isReject) LodyGlassButtonRole.Destructive else LodyGlassButtonRole.Primary,
                            // Match the inline filled suggestion: the modal's suggested option is the
                            // emphasized accent capsule; refusal options keep their destructive ink.
                            emphasized = !isReject && option == suggested,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetQuestionForm(
    requestId: String,
    meta: QuestionMeta,
    busy: String?,
    submitting: Boolean,
    enabled: Boolean,
    failure: String?,
    onSubmit: (Map<String, Any>) -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val drafts = remember(requestId) {
        mutableStateListOf<QuestionDraft>().apply { repeat(meta.questions.size) { add(QuestionDraft()) } }
    }
    var page by remember(requestId) { mutableIntStateOf(0) }
    var editing by remember(requestId) { mutableStateOf<Int?>(null) }
    val safePage = page.coerceIn(0, (meta.questions.size - 1).coerceAtLeast(0))
    val question = meta.questions[safePage]
    val draft = drafts[safePage]

    if (meta.questions.size > 1) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            meta.questions.forEachIndexed { index, item ->
                val isCurrent = index == safePage
                val isDone = drafts[index].answered
                val pillColor = if (isCurrent) colors.accentDefault else colors.bgRaised
                val inkColor = if (isCurrent) colors.textInverse else colors.textPrimary
                Row(
                    Modifier
                        .heightIn(min = LodySize.controlSm)
                        .clip(CircleShape)
                        .background(pillColor)
                        .selectable(selected = isCurrent, enabled = busy == null, role = Role.Tab) { page = index }
                        .padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    if (isDone) {
                        Icon(LodyIcons.Check, contentDescription = null, tint = inkColor, modifier = Modifier.size(LodyIconSize.xs))
                    }
                    Text(
                        item.header.ifBlank { "${index + 1}" },
                        style = type.footnote,
                        color = inkColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    LodyFormSection(header = question.question, footer = questionHelperText(question)) {
        question.options.forEachIndexed { optIndex, option ->
            if (optIndex > 0) LodyFormDivider()
            val selectedOption = option.label in draft.labels
            val choose = {
                drafts[safePage] = QuestionDraft(
                    labels = if (!question.multiSelect) listOf(option.label)
                    else if (selectedOption) draft.labels - option.label else draft.labels + option.label,
                )
            }
            QuestionOptionRow(
                option = option,
                selected = selectedOption,
                enabled = enabled && busy == null,
                onClick = choose,
            )
        }
        if (meta.allowsText(safePage)) {
            if (question.options.isNotEmpty()) LodyFormDivider()
            QuestionCustomRow(
                title = questionCustomRowTitle(question, draft.text),
                selected = draft.text.isNotEmpty(),
                enabled = enabled && busy == null,
                onClick = { editing = safePage },
            )
        }
    }

    editing?.let { index ->
        val editingQuestion = meta.questions.getOrNull(index) ?: return@let
        QuestionCustomAnswerDialog(
            question = editingQuestion,
            initialText = drafts[index].text,
            enabled = enabled && busy == null,
            onDismiss = { editing = null },
            onConfirm = { answer ->
                drafts[index] = QuestionDraft(text = answer)
                editing = null
            },
        )
    }

    failure?.let { LodyFormNotice(listOf(it), LodyNoticeTone.Danger) }

    val isLast = safePage == drafts.lastIndex
    val canAdvance = if (isLast) drafts.all { it.answered } else draft.answered
    LodyGlassCapsuleButton(
        text = stringResource(if (isLast) R.string.chat_question_submit else R.string.chat_question_next),
        onClick = {
            if (!isLast) {
                page = safePage + 1
            } else {
                onSubmit(
                    drafts.mapIndexed { index, item ->
                        val value: Any = when {
                            item.text.isNotBlank() -> item.text.trim()
                            meta.questions[index].multiSelect -> item.labels
                            else -> item.labels.first()
                        }
                        meta.key(index) to value
                    }.toMap(),
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled && canAdvance,
        loading = submitting,
        role = LodyGlassButtonRole.Primary,
    )
}
