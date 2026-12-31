package app.lody.android.firstrun

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import app.lody.android.designsystem.LodyButton
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTheme

/** The one filled action of a first-run page. */
@Composable
internal fun FirstRunPrimaryButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, loading: Boolean = false,
    trailing: ImageVector? = null,
) {
    val colors = LodyTheme.colors
    val haptics = LocalHapticFeedback.current
    LodyButton(
        onClick = { haptics.performHapticFeedback(HapticFeedbackType.ContextClick); onClick() },
        modifier = modifier.fillMaxWidth().heightIn(min = LodySize.controlLg),
        enabled = enabled && !loading,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.bgInverse, contentColor = colors.textInverse,
            disabledContainerColor = colors.fillDisabled, disabledContentColor = colors.textTertiary,
        ),
        elevation = null,
    ) {
        if (loading) CircularProgressIndicator(
            Modifier.padding(end = LodySpacing.sm).size(LodyIconSize.sm), color = colors.textTertiary, strokeWidth = LodyStroke.focus,
        )
        Text(text, style = LodyTheme.typography.bodyEmphasis)
        if (trailing != null && !loading) Icon(trailing, null, Modifier.padding(start = LodySpacing.sm).size(LodyIconSize.sm))
    }
}
