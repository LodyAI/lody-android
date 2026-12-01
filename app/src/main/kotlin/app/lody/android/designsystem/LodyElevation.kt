// Imported from Lody Mobile; maintained as platform-owned appearance code.

package app.lody.android.designsystem

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shadow for custom floating surfaces. Apply with
 * `Modifier.dropShadow(shape, LodyElevations.md.shadow())`.
 * [blur] is in Figma / CSS terms (twice the rendered Compose radius); [color] resolves against the
 * active [LodyColors]. Mirror an iOS `CALayer.shadowRadius` with `blur = radius * 2`, since
 * the rendered Compose radius uses the same scale as the iOS shadow radius.
 */
@Immutable
class LodyElevation(val blur: Dp, val y: Dp, val color: (LodyColors) -> Color)

/** Compose `Shadow.radius` for this elevation: half the Figma / CSS [LodyElevation.blur]. */
val LodyElevation.composeRadius: Dp get() = blur / 2

object LodyElevations {
    /** Floating chips, the composer when content scrolls under it. */
    val sm = LodyElevation(blur = 3.dp, y = 1.dp) { it.shadowSm }
    /**
     * Stacked cards (e.g. fanned conversation image stack). Renders at Compose radius 6 / y 2,
     * the same scale as iOS `ChatImageStackCell` (`CALayer.shadowRadius = 6`, offset y 2).
     */
    val card = LodyElevation(blur = 12.dp, y = 2.dp) { it.shadowSm }
    /** Menus, popovers, toasts. */
    val md = LodyElevation(blur = 16.dp, y = 4.dp) { it.shadowMd }
    /** Custom sheets and dialogs. */
    val lg = LodyElevation(blur = 32.dp, y = 12.dp) { it.shadowLg }
}
