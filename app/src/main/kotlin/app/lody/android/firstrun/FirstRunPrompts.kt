package app.lody.android.firstrun

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import app.lody.android.R
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTheme

/**
 * Things to send as the first task; a tap only fills the composer. A computer that was just set up
 * has no project, so prompts about code wait until one is chosen.
 */
@Composable
internal fun FirstRunPrompts(hasProject: Boolean, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = LodyTheme.colors
    val haptics = LocalHapticFeedback.current
    val prompts = if (hasProject) {
        listOf(R.string.first_run_prompt_organize, R.string.first_run_prompt_tests, R.string.first_run_prompt_entry)
    } else {
        listOf(R.string.first_run_prompt_tools, R.string.first_run_prompt_page)
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
        for (prompt in prompts) {
            val text = stringResource(prompt)
            val shape = RoundedCornerShape(LodySize.touchTarget / 2)
            Box(
                Modifier.heightIn(min = LodySize.touchTarget).clip(shape).border(LodyStroke.default, colors.borderDefault, shape)
                    .clickable(role = Role.Button) {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        onPick(text)
                    }
                    .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
                contentAlignment = Alignment.CenterStart,
            ) { Text(text, style = LodyTheme.typography.bodySmall, color = colors.textPrimary) }
        }
    }
}
