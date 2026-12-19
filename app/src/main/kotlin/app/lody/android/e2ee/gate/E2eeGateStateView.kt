package app.lody.android.e2ee.gate

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.LodyFormNotice
import app.lody.android.designsystem.LodyFormSection
import app.lody.android.designsystem.LodyGlassButtonRole
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyNoticeTone
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.e2ee.E2eeWorkspaceState
import app.lody.android.e2ee.E2eeWorkspaceStateKind

private val GateHeroBadgeSize = 64.dp

/**
 * Canonical 8-state E2EE workspace gate view (`ready` / `locked` / `awaiting_approval` /
 * `awaiting_keys` / `revoked` / `upgrade_required` / `error` / `plaintext`).
 *
 * Uses LodyGlass capsule actions over `bgGrouped` / `bgBase` without bare Material dialogs or buttons.
 */
@Composable
fun E2eeGateStateView(
    state: E2eeWorkspaceState,
    modifier: Modifier = Modifier,
    workspaceName: String? = null,
    todayContext: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    busyAction: E2eeGateAction? = null,
    onUnlockWithRecovery: () -> Unit = {},
    onPairDevice: () -> Unit = {},
    onReplaceCheckpoint: () -> Unit = {},
    onOpenStore: (() -> Unit)? = null,
    onRetry: () -> Unit = {},
) {
    val colors = LodyTheme.colors
    val context = LocalContext.current
    val model = E2eeGateMapper.map(state, todayContext = todayContext)
    val pageColor = LocalLodyGlassPage.current ?: colors.bgBase

    val (iconBg, iconTint) = when (model.tone) {
        E2eeGateTone.Neutral -> colors.fillSecondary to colors.textSecondary
        E2eeGateTone.Accent -> colors.accentSubtle to colors.accentOnSubtle
        E2eeGateTone.Info -> colors.infoSubtle to colors.infoOnSubtle
        E2eeGateTone.Warning -> colors.warningSubtle to colors.warningOnSubtle
        E2eeGateTone.Danger -> colors.dangerSubtle to colors.dangerOnSubtle
        E2eeGateTone.Success -> colors.successSubtle to colors.successOnSubtle
    }

    val icon: ImageVector = when (model.kind) {
        E2eeWorkspaceStateKind.LOCKED -> LodyIcons.Lock
        E2eeWorkspaceStateKind.AWAITING_APPROVAL -> LodyIcons.StateWaiting
        E2eeWorkspaceStateKind.AWAITING_KEYS -> LodyIcons.Key
        E2eeWorkspaceStateKind.REVOKED -> LodyIcons.PermissionWarning
        E2eeWorkspaceStateKind.UPGRADE_REQUIRED -> LodyIcons.Alert
        E2eeWorkspaceStateKind.ERROR -> LodyIcons.Alert
        E2eeWorkspaceStateKind.READY -> if (todayContext) LodyIcons.Lock else LodyIcons.StateDone
        E2eeWorkspaceStateKind.PLAINTEXT -> LodyIcons.Info
    }

    val title: String = when (model.kind) {
        E2eeWorkspaceStateKind.LOCKED -> stringResource(R.string.e2ee_gate_locked_title)
        E2eeWorkspaceStateKind.AWAITING_APPROVAL -> stringResource(R.string.e2ee_gate_awaiting_approval_title)
        E2eeWorkspaceStateKind.AWAITING_KEYS -> stringResource(R.string.e2ee_gate_awaiting_keys_title)
        E2eeWorkspaceStateKind.REVOKED -> stringResource(R.string.e2ee_gate_revoked_title)
        E2eeWorkspaceStateKind.UPGRADE_REQUIRED -> stringResource(R.string.e2ee_gate_upgrade_title)
        E2eeWorkspaceStateKind.ERROR -> stringResource(R.string.e2ee_gate_error_title)
        E2eeWorkspaceStateKind.READY -> stringResource(
            if (todayContext) R.string.today_e2ee_title else R.string.e2ee_gate_ready_title,
        )
        E2eeWorkspaceStateKind.PLAINTEXT -> stringResource(R.string.e2ee_gate_plaintext_title)
    }

    val message: String = when (model.kind) {
        E2eeWorkspaceStateKind.LOCKED -> stringResource(R.string.e2ee_gate_locked_message)
        E2eeWorkspaceStateKind.AWAITING_APPROVAL -> stringResource(R.string.e2ee_gate_awaiting_approval_message)
        E2eeWorkspaceStateKind.AWAITING_KEYS -> stringResource(R.string.e2ee_gate_awaiting_keys_message)
        E2eeWorkspaceStateKind.REVOKED -> stringResource(R.string.e2ee_gate_revoked_message)
        E2eeWorkspaceStateKind.UPGRADE_REQUIRED -> if (model.requiredAtFormatted != null) {
            stringResource(R.string.e2ee_gate_upgrade_message_with_date, model.requiredAtFormatted)
        } else {
            stringResource(R.string.e2ee_gate_upgrade_message)
        }
        E2eeWorkspaceStateKind.ERROR -> stringResource(R.string.e2ee_gate_error_message)
        E2eeWorkspaceStateKind.READY -> stringResource(
            if (todayContext) R.string.today_e2ee_message else R.string.e2ee_gate_ready_message,
        )
        E2eeWorkspaceStateKind.PLAINTEXT -> stringResource(R.string.e2ee_gate_plaintext_message)
    }

    fun dispatch(action: E2eeGateAction) {
        when (action) {
            E2eeGateAction.UnlockWithRecovery -> onUnlockWithRecovery()
            E2eeGateAction.PairDevice -> onPairDevice()
            E2eeGateAction.ReplaceCheckpoint -> onReplaceCheckpoint()
            E2eeGateAction.OpenStore -> {
                if (onOpenStore != null) {
                    onOpenStore()
                } else {
                    openAppStoreListing(context)
                }
            }
            E2eeGateAction.Retry -> onRetry()
        }
    }

    @Composable
    fun actionLabel(action: E2eeGateAction): String = when (action) {
        E2eeGateAction.UnlockWithRecovery -> stringResource(R.string.e2ee_gate_action_unlock_recovery)
        E2eeGateAction.PairDevice -> stringResource(
            if (model.kind == E2eeWorkspaceStateKind.AWAITING_APPROVAL) {
                R.string.e2ee_gate_action_open_pairing
            } else {
                R.string.e2ee_gate_action_pair_device
            },
        )
        E2eeGateAction.ReplaceCheckpoint -> stringResource(R.string.e2ee_gate_action_replace_checkpoint)
        E2eeGateAction.OpenStore -> stringResource(R.string.e2ee_gate_action_open_store)
        E2eeGateAction.Retry -> stringResource(
            if (model.kind == E2eeWorkspaceStateKind.AWAITING_KEYS || model.kind == E2eeWorkspaceStateKind.AWAITING_APPROVAL) {
                R.string.e2ee_gate_action_check_status
            } else {
                R.string.e2ee_gate_action_retry
            },
        )
    }

    CompositionLocalProvider(LocalLodyGlassPage provides pageColor) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(contentPadding)
                .testTag("e2ee-gate-${model.kind.wire}"),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = LodyLayout.readableMaxWidth)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = LodySpacing.xxl, vertical = LodySpacing.xl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
            ) {
                if (!workspaceName.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(LodyRadius.full))
                            .background(colors.fillTertiary)
                            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                        ) {
                            Icon(
                                imageVector = if (model.kind == E2eeWorkspaceStateKind.PLAINTEXT) LodyIcons.ProjectGroup else LodyIcons.Lock,
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(LodyIconSize.xs),
                            )
                            Text(
                                text = workspaceName,
                                style = LodyTheme.typography.caption,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .size(GateHeroBadgeSize)
                        .clip(CircleShape)
                        .background(iconBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(LodyIconSize.xl),
                    )
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Text(
                        text = title,
                        style = LodyTheme.typography.title,
                        color = colors.textPrimary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = message,
                        style = LodyTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center,
                    )
                }

                if (model.showSafetyNumber && model.safetyNumberFormatted != null) {
                    LodyFormSection(
                        header = stringResource(R.string.e2ee_gate_safety_number_label),
                        footer = stringResource(R.string.e2ee_gate_safety_number_hint),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = model.safetyNumberFormatted,
                                style = LodyTheme.typography.code,
                                color = colors.textPrimary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.testTag("e2ee-gate-safety-number"),
                            )
                        }
                    }
                }

                val localizedReason = model.reasonCode?.let { reason ->
                    when (reason) {
                        E2eeGateReason.DEVICE_REVOKED -> stringResource(R.string.e2ee_gate_reason_device_revoked)
                        E2eeGateReason.MEMBER_REMOVED -> stringResource(R.string.e2ee_gate_reason_member_removed)
                        E2eeGateReason.USER_LOCKED -> stringResource(R.string.e2ee_gate_reason_user_locked)
                        E2eeGateReason.ACCOUNT_CHANGED -> stringResource(R.string.e2ee_gate_reason_account_changed)
                        E2eeGateReason.CHECKPOINT_REPLACED -> stringResource(R.string.e2ee_gate_reason_checkpoint_replaced)
                        E2eeGateReason.PENDING_WIPE -> stringResource(R.string.e2ee_gate_reason_pending_wipe)
                        E2eeGateReason.SEALING_HELD -> stringResource(R.string.e2ee_gate_reason_sealing_held)
                        E2eeGateReason.NETWORK_ERROR -> stringResource(R.string.e2ee_gate_reason_network_error)
                        E2eeGateReason.PIN_MISMATCH -> stringResource(R.string.e2ee_gate_reason_pin_mismatch)
                        E2eeGateReason.UPGRADE_REQUIRED -> stringResource(R.string.e2ee_gate_reason_upgrade_required)
                        E2eeGateReason.RUNTIME_UNAVAILABLE -> stringResource(R.string.e2ee_gate_reason_runtime_unavailable)
                        E2eeGateReason.UNKNOWN -> stringResource(R.string.e2ee_gate_reason_unknown)
                    }
                }
                if (localizedReason != null && (model.kind == E2eeWorkspaceStateKind.ERROR || model.kind == E2eeWorkspaceStateKind.REVOKED || model.kind == E2eeWorkspaceStateKind.UPGRADE_REQUIRED)) {
                    LodyFormNotice(
                        lines = listOf(localizedReason),
                        tone = if (model.kind == E2eeWorkspaceStateKind.UPGRADE_REQUIRED) {
                            LodyNoticeTone.Warning
                        } else {
                            LodyNoticeTone.Danger
                        },
                        modifier = Modifier.testTag("e2ee-gate-reason"),
                    )
                }

                val primary = model.primaryAction
                if (primary != null || model.secondaryActions.isNotEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (primary != null) {
                            val role = if (primary == E2eeGateAction.ReplaceCheckpoint) {
                                LodyGlassButtonRole.Destructive
                            } else {
                                LodyGlassButtonRole.Primary
                            }
                            LodyGlassCapsuleButton(
                                text = actionLabel(primary),
                                onClick = { dispatch(primary) },
                                enabled = busyAction == null,
                                loading = busyAction == primary,
                                role = role,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("e2ee-gate-action-${primary.name}"),
                            )
                        }
                        for (secondary in model.secondaryActions) {
                            LodyGlassCapsuleButton(
                                text = actionLabel(secondary),
                                onClick = { dispatch(secondary) },
                                enabled = busyAction == null,
                                loading = busyAction == secondary,
                                role = LodyGlassButtonRole.Primary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("e2ee-gate-action-${secondary.name}"),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(LodySize.chipSm))
            }
        }
    }
}

private fun openAppStoreListing(context: Context) {
    val pkg = context.packageName
    val marketIntent = Intent(Intent.ACTION_VIEW, "market://details?id=$pkg".toUri()).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val opened = runCatching {
        context.startActivity(marketIntent)
        true
    }.getOrDefault(false)
    if (!opened) {
        val webIntent = Intent(Intent.ACTION_VIEW, "https://play.google.com/store/apps/details?id=$pkg".toUri()).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(webIntent) }
    }
}
