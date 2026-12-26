package app.lody.android.e2ee.join

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.LodyFormDivider
import app.lody.android.designsystem.LodyFormNotice
import app.lody.android.designsystem.LodyFormSection
import app.lody.android.designsystem.LodyGlassButtonRole
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodyGlassPageHeader
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodyNoticeTone
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.e2ee.E2eeCommandFailure
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.E2eeWorkspaceStateKind
import app.lody.android.e2ee.gate.E2eeRedaction
import app.lody.android.runtime.rust.RecoveryBackupSupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface E2eeCheckpointReplaceStep {
    data object Confirm : E2eeCheckpointReplaceStep
    data object Replacing : E2eeCheckpointReplaceStep
    data object Replaced : E2eeCheckpointReplaceStep
    data class Failed(val code: String) : E2eeCheckpointReplaceStep {
        override fun toString(): String = "Failed(code=$code)"
    }
}

/**
 * Controller for safely replacing a revoked local device checkpoint (`REVOKED` -> fresh `LOCKED`
 * identity ready for device pairing or recovery), while preserving E2EE mode pins.
 */
internal class E2eeCheckpointReplaceController(
    private val store: E2eeSessionStore,
    private val workspaceId: String,
) {
    private val mutableStep = MutableStateFlow<E2eeCheckpointReplaceStep>(E2eeCheckpointReplaceStep.Confirm)
    val step: StateFlow<E2eeCheckpointReplaceStep> = mutableStep.asStateFlow()

    suspend fun replaceCheckpoint() {
        if (mutableStep.value is E2eeCheckpointReplaceStep.Replacing) return
        mutableStep.value = E2eeCheckpointReplaceStep.Replacing
        try {
            val previous = store.state(workspaceId)
            if (previous?.kind != E2eeWorkspaceStateKind.REVOKED || previous.pendingWipe) {
                throw E2eeCommandFailure("reset_requires_completed_wipe")
            }
            val gateway = store.commandGateway ?: throw E2eeCommandFailure("e2ee_runtime_unavailable")
            val state = gateway.resetRevokedIdentity(workspaceId)
            if (gateway !== store.commandGateway || state.workspaceId != workspaceId ||
                state.kind != E2eeWorkspaceStateKind.LOCKED || state.pendingWipe ||
                state.deviceId != null || state.genesisHash.isNullOrBlank() ||
                (previous.genesisHash != null && previous.genesisHash != state.genesisHash)
            ) throw E2eeCommandFailure("invalid_reply")
            store.applyState(state)
            mutableStep.value = E2eeCheckpointReplaceStep.Replaced
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            val code = if (error is E2eeCommandFailure) error.code else "checkpoint_replace_failed"
            mutableStep.value = E2eeCheckpointReplaceStep.Failed(code)
        }
    }

    fun resetToConfirm() {
        mutableStep.value = E2eeCheckpointReplaceStep.Confirm
    }
}

private val ReplaceHeroBadgeSize = 64.dp

/**
 * Full-screen Checkpoint Replacement flow shown when an E2EE workspace enters `REVOKED`.
 * Guides the user through safely clearing the revoked device identity and immediately pairing or recovering.
 */
@Composable
internal fun E2eeCheckpointReplaceScreen(
    store: E2eeSessionStore,
    workspaceId: String,
    workspaceName: String?,
    onBusyChange: (Boolean) -> Unit = {},
    onBack: () -> Unit,
    onStartPairing: () -> Unit,
    onOpenRecovery: () -> Unit,
) {
    val colors = LodyTheme.colors
    val tasks = rememberCoroutineScope()
    val workspaceStates by store.states.collectAsState()
    val currentState = workspaceStates[workspaceId]
    val controller = remember(store, workspaceId) {
        E2eeCheckpointReplaceController(store, workspaceId)
    }
    val step by controller.step.collectAsState()
    val replacing = step is E2eeCheckpointReplaceStep.Replacing

    LaunchedEffect(replacing) {
        onBusyChange(replacing)
    }
    DisposableEffect(Unit) {
        onDispose { onBusyChange(false) }
    }

    BackHandler(enabled = replacing) { /* Wait for checkpoint replacement to complete. */ }

    val pageColor = colors.bgGrouped
    Scaffold(
        containerColor = pageColor,
        topBar = {
            LodyGlassPageHeader(
                title = stringResource(R.string.e2ee_checkpoint_title),
                backLabel = stringResource(R.string.settings_agent_back),
                onBack = { if (!replacing) onBack() },
                backEnabled = !replacing,
            )
        },
    ) { padding ->
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides pageColor) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = padding.calculateTopPadding())
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = LodyLayout.screenPaddingX,
                        end = LodyLayout.screenPaddingX,
                        top = LodySpacing.xl,
                        bottom = padding.calculateBottomPadding() + LodySpacing.xxl,
                    )
                    .navigationBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(LodyLayout.sectionGap),
            ) {
                when (val current = step) {
                    E2eeCheckpointReplaceStep.Confirm -> {
                        Box(
                            modifier = Modifier
                                .size(ReplaceHeroBadgeSize)
                                .clip(CircleShape)
                                .background(colors.dangerSubtle),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = LodyIcons.PermissionWarning,
                                contentDescription = null,
                                tint = colors.dangerOnSubtle,
                                modifier = Modifier.size(LodyIconSize.xl),
                            )
                        }

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                        ) {
                            Text(
                                text = stringResource(R.string.e2ee_checkpoint_heading),
                                style = LodyTheme.typography.title,
                                color = colors.textPrimary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.semantics { heading() },
                            )
                            Text(
                                text = stringResource(R.string.e2ee_checkpoint_subtitle),
                                style = LodyTheme.typography.bodySmall,
                                color = colors.textSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }

                        LodyFormSection(
                            header = stringResource(R.string.e2ee_checkpoint_details_header),
                        ) {
                            CheckpointDetailRow(
                                label = stringResource(R.string.e2ee_invite_workspace_label),
                                value = workspaceName ?: workspaceId,
                            )
                            currentState?.deviceId?.takeIf { it.isNotBlank() }?.let { devId ->
                                LodyFormDivider()
                                CheckpointDetailRow(
                                    label = stringResource(R.string.e2ee_checkpoint_revoked_device_label),
                                    value = devId,
                                )
                            }
                            E2eeRedaction.sanitize(currentState?.reason)?.let { reason ->
                                LodyFormDivider()
                                CheckpointDetailRow(
                                    label = stringResource(R.string.e2ee_checkpoint_reason_label),
                                    value = reason,
                                )
                            }
                        }

                        LodyFormNotice(
                            lines = listOf(stringResource(R.string.e2ee_checkpoint_warning_notice)),
                            tone = LodyNoticeTone.Warning,
                        )

                        LodyGlassCapsuleButton(
                            text = stringResource(R.string.e2ee_checkpoint_replace_button),
                            onClick = { tasks.launch { controller.replaceCheckpoint() } },
                            role = LodyGlassButtonRole.Destructive,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("e2ee-checkpoint-replace-button"),
                        )
                    }

                    E2eeCheckpointReplaceStep.Replacing -> {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = LodySpacing.xxl),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
                        ) {
                            LodyLoadingIndicator(Modifier.size(LodySize.controlMd), color = colors.accentDefault)
                            Text(
                                text = stringResource(R.string.e2ee_checkpoint_replacing),
                                style = LodyTheme.typography.bodySmall,
                                color = colors.textSecondary,
                            )
                        }
                    }

                    E2eeCheckpointReplaceStep.Replaced -> {
                        Box(
                            modifier = Modifier
                                .size(ReplaceHeroBadgeSize)
                                .clip(CircleShape)
                                .background(colors.successSubtle),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = LodyIcons.StateDone,
                                contentDescription = null,
                                tint = colors.successOnSubtle,
                                modifier = Modifier.size(LodyIconSize.xl),
                            )
                        }

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                        ) {
                            Text(
                                text = stringResource(R.string.e2ee_checkpoint_replaced_title),
                                style = LodyTheme.typography.title,
                                color = colors.textPrimary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .semantics { heading() }
                                    .testTag("e2ee-checkpoint-replaced-title"),
                            )
                            Text(
                                text = stringResource(R.string.e2ee_checkpoint_replaced_message),
                                style = LodyTheme.typography.bodySmall,
                                color = colors.textSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                        ) {
                            LodyGlassCapsuleButton(
                                text = stringResource(R.string.e2ee_gate_action_pair_device),
                                onClick = onStartPairing,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("e2ee-checkpoint-pair-action"),
                            )
                            if (RecoveryBackupSupport.isAvailable) {
                                LodyGlassCapsuleButton(
                                    text = stringResource(R.string.e2ee_gate_action_unlock_recovery),
                                    onClick = onOpenRecovery,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("e2ee-checkpoint-recovery-action"),
                                )
                            }
                        }
                    }

                    is E2eeCheckpointReplaceStep.Failed -> {
                        LodyFormNotice(
                            lines = listOf(
                                stringResource(
                                    if (current.code == "revoked_reset_unsupported") R.string.e2ee_gate_upgrade_title
                                    else R.string.e2ee_checkpoint_failed_message,
                                ),
                            ),
                            tone = LodyNoticeTone.Danger,
                        )
                        if (current.code != "revoked_reset_unsupported") {
                            LodyGlassCapsuleButton(
                                text = stringResource(R.string.e2ee_gate_action_retry),
                                onClick = { controller.resetToConfirm() },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CheckpointDetailRow(label: String, value: String) {
    val colors = LodyTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = LodyTheme.typography.bodySmall,
            color = colors.textSecondary,
        )
        Text(
            text = value,
            style = LodyTheme.typography.body,
            color = colors.textPrimary,
        )
    }
}
