package app.lody.android.cloud

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import app.lody.android.R
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyFloatingCapsule

/**
 * Calm `LodyGlass` strip rendered above composers when a selected or active Cloud Machine is
 * sleeping, waking, updating its compute spec, provisioning, or in error.
 */
@Composable
internal fun CloudMachineComposerStrip(
    info: CloudMachineDisplayInfo,
    wakeBusy: Boolean,
    onWake: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (info.displayState == CloudMachineDisplayState.AWAKE) return
    val colors = LodyTheme.colors
    val text = when (info.displayState) {
        CloudMachineDisplayState.ASLEEP, CloudMachineDisplayState.STOPPING ->
            stringResource(R.string.cloud_machines_sleeping_hint)
        CloudMachineDisplayState.WAKING ->
            stringResource(R.string.cloud_machines_waking_indicator)
        CloudMachineDisplayState.UPDATING_SPEC ->
            stringResource(R.string.cloud_machines_updating_spec_indicator)
        CloudMachineDisplayState.PROVISIONING ->
            stringResource(CloudMachineFormatting.provisionStageLabelRes(info.provisionStage))
        CloudMachineDisplayState.ERROR ->
            info.sanitizedLastError(stringResource(R.string.cloud_machines_compute_error_fallback))
                ?: stringResource(R.string.cloud_machines_compute_error_fallback)
        CloudMachineDisplayState.AWAKE -> ""
    }
    val tint = when (info.displayState) {
        CloudMachineDisplayState.ERROR -> colors.warningDefault
        else -> colors.iconSecondary
    }
    val textColor = when (info.displayState) {
        CloudMachineDisplayState.ERROR -> colors.warningDefault
        else -> colors.textSecondary
    }
    Box(
        modifier
            .fillMaxWidth()
            .testTag("cloud-machine-strip")
            .lodyFloatingCapsule(fillAlpha = LodyOpacity.glassControlFill)
            .padding(
                start = LodySpacing.md,
                end = if (info.isWakeable) LodySpacing.xs else LodySpacing.md,
                top = LodySpacing.xs,
                bottom = LodySpacing.xs,
            ),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            when (info.displayState) {
                CloudMachineDisplayState.WAKING,
                CloudMachineDisplayState.UPDATING_SPEC,
                CloudMachineDisplayState.PROVISIONING -> LodyLoadingIndicator(
                    Modifier.size(LodyIconSize.sm),
                    color = tint,
                )
                CloudMachineDisplayState.ERROR -> Icon(
                    LodyIcons.Alert,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(LodyIconSize.sm),
                )
                CloudMachineDisplayState.ASLEEP,
                CloudMachineDisplayState.STOPPING -> Icon(
                    LodyIcons.Moon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(LodyIconSize.sm),
                )
                CloudMachineDisplayState.AWAKE -> Unit
            }
            Text(
                text = text,
                style = LodyTheme.typography.footnote,
                color = textColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (info.isWakeable) {
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.cloud_machines_compute_wake_action),
                    onClick = onWake,
                    loading = wakeBusy,
                    enabled = !wakeBusy,
                    modifier = Modifier.testTag("cloud-machine-strip-wake"),
                )
            }
        }
    }
}
