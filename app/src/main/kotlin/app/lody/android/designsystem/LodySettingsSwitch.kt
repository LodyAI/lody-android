package app.lody.android.designsystem

import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

/**
 * The switch of a Settings row. Material's 52 × 32 dp track outweighs the rows' body and footnote
 * text, so the drawing is scaled to [LodySettingsSwitchScale]; scaling happens at draw time, so
 * the switch keeps its full layout box and the 48 dp minimum touch target.
 */
@Composable
fun LodySettingsSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        modifier = modifier.graphicsLayer {
            scaleX = LodySettingsSwitchScale
            scaleY = LodySettingsSwitchScale
        },
    )
}

const val LodySettingsSwitchScale = 0.8f
