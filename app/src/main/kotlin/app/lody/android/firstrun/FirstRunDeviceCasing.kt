package app.lody.android.firstrun

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import app.lody.android.designsystem.LodyColors

/** A line-art device: its outline, the rim [depth] behind it, and the edge of its screen. */
internal fun DrawScope.firstRunDeviceCasing(bounds: Rect, radius: Float, depth: Float, colors: LodyColors) {
    val corner = CornerRadius(radius)
    for (offset in if (depth > 0) listOf(depth, 0f) else listOf(0f)) {
        val topLeft = bounds.topLeft - Offset(offset, offset)
        drawRoundRect(colors.bgBase, topLeft, bounds.size, corner)
        drawRoundRect(colors.iconSecondary, topLeft, bounds.size, corner, Stroke(1f))
    }
    val screen = bounds.deflate(5f)
    drawRoundRect(colors.borderDefault, screen.topLeft, screen.size, CornerRadius(radius - 5), Stroke(1f))
}
