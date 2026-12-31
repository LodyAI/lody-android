package app.lody.android.firstrun

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import app.lody.android.designsystem.LodySpacing

private const val LEAVE_MILLIS = 150

/** One line replaces another: the old one leaves upward before the new one rises into its place. */
@Composable
internal fun firstRunSwap(): ContentTransform {
    val shift = with(LocalDensity.current) { LodySpacing.xs.roundToPx() }
    val enter = fadeIn(tween(LEAVE_MILLIS, LEAVE_MILLIS)) + slideInVertically(tween<IntOffset>(LEAVE_MILLIS, LEAVE_MILLIS)) { shift }
    val exit = fadeOut(tween(LEAVE_MILLIS)) + slideOutVertically(tween<IntOffset>(LEAVE_MILLIS)) { -shift }
    return ContentTransform(enter, exit, sizeTransform = SizeTransform(clip = false))
}
