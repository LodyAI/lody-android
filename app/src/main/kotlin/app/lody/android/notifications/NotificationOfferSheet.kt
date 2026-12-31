package app.lody.android.notifications

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTextButton
import app.lody.android.designsystem.LodyTheme
import app.lody.android.firstrun.FirstRunPrimaryButton

private val BadgeSize = 52.dp
private val BodyWidth = 310.dp

/** Explains session alerts before Android asks, once, after the first message is on its way. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NotificationOfferSheet(onTurnOn: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = LodyTheme.colors.bgGrouped,
    ) { NotificationOffer(onTurnOn, onDismiss) }
}

@Composable
internal fun NotificationOffer(onTurnOn: () -> Unit, onDismiss: () -> Unit) {
    val colors = LodyTheme.colors
    val haptics = LocalHapticFeedback.current
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = LodySpacing.xxl).padding(bottom = LodySpacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(BadgeSize).background(colors.fillTertiary, CircleShape), contentAlignment = Alignment.Center) {
            Icon(LodyIcons.Bell, null, Modifier.size(LodyIconSize.lg), tint = colors.iconPrimary)
        }
        Spacer(Modifier.height(LodySpacing.lg))
        Text(
            stringResource(R.string.first_run_notifications_title), Modifier.semantics { heading() },
            style = LodyTheme.typography.title, color = colors.textPrimary, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(LodySpacing.sm))
        Text(
            stringResource(R.string.first_run_notifications_body), Modifier.widthIn(max = BodyWidth),
            style = LodyTheme.typography.body, color = colors.textSecondary, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(LodySpacing.xxl))
        FirstRunPrimaryButton(stringResource(R.string.first_run_notifications_turn_on), onTurnOn)
        Spacer(Modifier.height(LodySpacing.xs))
        LodyTextButton(onClick = { haptics.performHapticFeedback(HapticFeedbackType.ContextClick); onDismiss() }) {
            Text(stringResource(R.string.first_run_notifications_not_now), style = LodyTheme.typography.body, color = colors.textPrimary)
        }
    }
}
