package app.lody.android.chat

import android.content.Context
import android.text.format.DateUtils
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.AutomationAutoDeliverOptions
import app.lody.android.runtime.AutomationSettings
import app.lody.android.runtime.AutomationWait
import app.lody.android.runtime.CatalogAutoDelivery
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
    val timeText: String? = null,
    val canCancel: Boolean = false,
    val isStoppedNudge: Boolean = false,
)

data class AutoDeliveryPullRequestOption(
    val url: String,
    val label: String,
)

object AutomationPresentation {
    private const val NOW_SOON_MS = 5_000L
    private const val MINUTE_MS = 60_000L
    private const val HOUR_MS = 60L * MINUTE_MS
    private const val DAY_MS = 24L * HOUR_MS

    private val GH_PR = Regex("/([^/]+/[^/]+)/pull/(\\d+)", RegexOption.IGNORE_CASE)
    private val GL_MR = Regex("/([^/]+/[^/]+)/-/merge_requests/(\\d+)", RegexOption.IGNORE_CASE)

    val defaultAutoDeliverOptions = AutomationAutoDeliverOptions(
        fixCi = true,
        resolveConflicts = true,
        merge = true,
        mergeMethod = "auto",
    )

    fun shortPrLabel(url: String): String {
        GH_PR.find(url)?.let { return "${it.groupValues[1]}#${it.groupValues[2]}" }
        GL_MR.find(url)?.let { return "${it.groupValues[1]}!${it.groupValues[2]}" }
        return url
    }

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
        "pr" -> context.getString(R.string.automation_auto_delivery_state_pr)
        "ci" -> context.getString(R.string.automation_auto_delivery_state_ci)
        "fix" -> context.getString(R.string.automation_auto_delivery_state_fix, status.attempt ?: 1)
        "conflict" -> context.getString(R.string.automation_auto_delivery_state_conflict, status.attempt ?: 1)
        "merge" -> context.getString(R.string.automation_auto_delivery_state_merge)
        "ready" -> context.getString(R.string.automation_auto_delivery_state_ready)
        "merged" -> context.getString(R.string.automation_auto_delivery_state_merged)
        "stalled" -> context.getString(R.string.automation_auto_delivery_state_stalled, autoDeliveryStallReasonText(context, status))
        else -> status.state
    }

    fun autoDeliveryNote(context: Context, status: CatalogAutoDelivery): AutomationNoteItem {
        val baseTitle = context.getString(R.string.automation_auto_delivery_title)
        val title = if ((status.prTotal ?: 0) > 1) "$baseTitle (${status.prIndex ?: 1}/${status.prTotal})" else baseTitle
        val tone = when (status.state) {
            "stalled" -> AutomationNoteTone.Attention
            "fix", "conflict", "merge" -> AutomationNoteTone.Active
            else -> AutomationNoteTone.Calm
        }
        val icon = when (status.state) {
            "stalled" -> AutomationNoteIcon.Alert
            "merged" -> AutomationNoteIcon.Check
            else -> AutomationNoteIcon.Send
        }
        val isStoppedNudge = status.state == "stalled" && status.reason == "stopped"
        return AutomationNoteItem(
            id = "auto-delivery",
            kind = AutomationNoteKind.AutoDelivery(status),
            tone = tone,
            icon = icon,
            title = title,
            detail = autoDeliveryStatusLabel(context, status),
            canCancel = status.state != "merged",
            isStoppedNudge = isStoppedNudge,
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

    fun describeWait(
        context: Context,
        wait: AutomationWait,
        nowMs: Long,
        statusUnavailable: Boolean,
    ): AutomationNoteItem? {
        val rawPhase = if (wait.state == "checking") "waiting" else wait.state
        val contState = wait.continuation?.state
        val phase = when {
            rawPhase == "matched" && contState == "failed" -> "failed"
            rawPhase == "matched" && (contState == "cancelled" || contState == "superseded") -> "cancelled"
            rawPhase in setOf("waiting", "matched", "failed", "expired", "cancelled") -> rawPhase
            else -> "unknown"
        }
        if (phase == "expired" || phase == "cancelled") return null
        if (phase == "matched" && contState == "settled") return null

        val trimmed = wait.reason?.trim().orEmpty()
        val title = trimmed.ifEmpty { context.getString(R.string.automation_continuation_fallback_title) }
        val isStoppedBlock = contState == "blocked" && wait.continuation.reason == "target_stopped"

        val tone: AutomationNoteTone
        val detailRes: Int
        val timeText: String?
        val canCancel: Boolean
        when (phase) {
            "failed" -> {
                tone = AutomationNoteTone.Attention
                detailRes = R.string.automation_continuation_detail_failed
                timeText = null
                canCancel = true
            }
            "unknown" -> {
                tone = AutomationNoteTone.Calm
                detailRes = R.string.automation_continuation_detail_source_unknown
                timeText = null
                canCancel = true
            }
            "waiting" -> {
                tone = AutomationNoteTone.Calm
                detailRes = if (statusUnavailable) R.string.automation_continuation_detail_source_unknown else R.string.automation_continuation_detail_waiting
                timeText = nextCheckText(context, wait.nextCheckAt, nowMs)
                canCancel = true
            }
            else -> {
                timeText = null
                when {
                    isStoppedBlock -> {
                        tone = AutomationNoteTone.Attention
                        detailRes = R.string.automation_continuation_detail_blocked_stopped
                        canCancel = true
                    }
                    statusUnavailable -> {
                        tone = AutomationNoteTone.Attention
                        detailRes = R.string.automation_continuation_detail_blocked_unavailable
                        canCancel = true
                    }
                    contState == "running" -> {
                        tone = AutomationNoteTone.Active
                        detailRes = R.string.automation_continuation_detail_running
                        canCancel = false
                    }
                    contState == "blocked" -> {
                        tone = AutomationNoteTone.Attention
                        detailRes = R.string.automation_continuation_detail_blocked_unavailable
                        canCancel = true
                    }
                    contState == "queued" -> {
                        tone = AutomationNoteTone.Active
                        detailRes = R.string.automation_continuation_detail_queued
                        canCancel = true
                    }
                    else -> {
                        tone = AutomationNoteTone.Active
                        detailRes = R.string.automation_continuation_detail_delivery_unknown
                        canCancel = false
                    }
                }
            }
        }

        val icon = when {
            detailRes == R.string.automation_continuation_detail_delivery_unknown -> AutomationNoteIcon.Clock
            tone == AutomationNoteTone.Attention -> AutomationNoteIcon.Alert
            tone == AutomationNoteTone.Active -> AutomationNoteIcon.Sun
            else -> AutomationNoteIcon.Moon
        }
        val detail = context.getString(
            if (statusUnavailable) R.string.automation_continuation_status_unavailable else detailRes,
        )
        return AutomationNoteItem(
            id = "wait:${wait.id}",
            kind = AutomationNoteKind.Continuation(wait, statusUnavailable),
            tone = tone,
            icon = icon,
            title = title,
            detail = detail,
            timeText = timeText,
            canCancel = canCancel,
            isStoppedNudge = !statusUnavailable && isStoppedBlock,
        )
    }

    fun buildNotes(
        context: Context,
        autoDelivery: CatalogAutoDelivery?,
        waits: List<AutomationWait>,
        statusUnavailable: Boolean,
        nowMs: Long,
    ): List<AutomationNoteItem> = buildList {
        if (autoDelivery != null) add(autoDeliveryNote(context, autoDelivery))
        for (wait in waits) {
            describeWait(context, wait, nowMs, statusUnavailable)?.let(::add)
        }
    }

    fun mergeMethodLabelRes(method: String): Int = when (method) {
        "squash" -> R.string.automation_auto_delivery_merge_method_squash
        "merge" -> R.string.automation_auto_delivery_merge_method_merge
        "rebase" -> R.string.automation_auto_delivery_merge_method_rebase
        else -> R.string.automation_auto_delivery_merge_method_auto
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
internal fun AutomationNoteChip(
    note: AutomationNoteItem,
    onClick: () -> Unit,
    busy: Boolean = false,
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
                    modifier = Modifier.padding(start = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onResume != null) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (busy) colors.accentDefault.copy(alpha = 0.45f) else colors.accentDefault)
                                .clickable(enabled = !busy, role = Role.Button, onClick = onResume)
                                .padding(horizontal = 14.dp, vertical = 6.dp),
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
                                .clip(RoundedCornerShape(999.dp))
                                .background(colors.bgRaised)
                                .clickable(enabled = !busy, role = Role.Button, onClick = onSecondaryAction)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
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
    val spoken = listOfNotNull(note.title, note.detail.takeIf { it.isNotBlank() }, note.timeText).joinToString(", ")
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
        if (!note.timeText.isNullOrBlank()) {
            Text(
                text = "· ${note.timeText}",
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AutomationDetailSheet(
    note: AutomationNoteItem,
    settings: AutomationSettings?,
    supported: Boolean,
    canMutate: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onOpenPullRequest: ((String) -> Unit)?,
    onUpdateAutoDeliver: (AutomationAutoDeliverOptions?) -> Unit,
    onCancelWait: (String) -> Unit,
    onResume: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)?,
) {
    val context = LocalContext.current
    val colors = LodyTheme.colors
    LodyGlassFormSheet(
        title = note.title,
        closeLabel = stringResource(R.string.message_close),
        onDismiss = onDismiss,
        dismissEnabled = !busy,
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
                val blockReason = if (status.state == "stalled" && status.reason == "request_blocked") status.blockReason?.takeIf { it.isNotBlank() } else null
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
                                System.currentTimeMillis(),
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
                if (status.state != "merged" && supported && canMutate && opts != null) {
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
                            if (status.state == "merged") R.string.automation_common_dismiss else R.string.automation_auto_delivery_turn_off,
                        ),
                        onClick = { onUpdateAutoDeliver(null) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                        loading = busy,
                        role = if (status.state != "merged") LodyGlassButtonRole.Destructive else LodyGlassButtonRole.Primary,
                    )
                }
            }

            is AutomationNoteKind.Continuation -> {
                val wait = kind.wait
                val lastError = wait.lastError?.takeIf { it.isNotBlank() }
                val hasMeta = lastError != null || !note.timeText.isNullOrBlank() || (wait.expiresAt ?: 0L) > 0L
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
                        if (!note.timeText.isNullOrBlank()) {
                            if (!first) LodyFormDivider()
                            first = false
                            AutomationMetaRow(
                                label = stringResource(R.string.automation_continuation_next_check),
                                value = note.timeText,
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
    val enabled = canMutate && !busy && !unavailable && settings != null
    val recoverRowSupported = (settings?.recoverCapacity == true) || recoverCapacitySupported
    LodyGlassFormSheet(
        title = stringResource(R.string.automation_tweaks_title),
        closeLabel = stringResource(R.string.message_close),
        onDismiss = onDismiss,
        dismissEnabled = !busy,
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
        dismissEnabled = !busy,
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
                            .clickable(enabled = !busy, role = Role.Checkbox) {
                                selectedUrls = if (selected) selectedUrls - pr.url else selectedUrls + pr.url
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
                    listOf("auto", "squash", "merge", "rebase").forEach { method ->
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
        Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = LodyTheme.typography.subhead, color = colors.textPrimary)
            if (!description.isNullOrBlank()) {
                Text(description, style = LodyTheme.typography.footnote, color = colors.textSecondary)
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun AutomationMetaRow(label: String, value: String, onClick: (() -> Unit)? = null) {
    val colors = LodyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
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
