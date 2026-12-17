package app.lody.android.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.min

private val DefaultLinearProgressWidth = 240.dp

/**
 * Coerces a raw progress value to `[0f, 1f]`, treating `NaN`, `-Infinity`, and negative zero as `0f`,
 * and `+Infinity` as `1f`.
 */
internal fun coerceProgressFraction(raw: Float): Float {
    if (raw.isNaN()) return 0f
    val clamped = raw.coerceIn(0f, 1f)
    return if (clamped <= 0f) 0f else clamped
}

internal data class ProgressBarGeometry(
    val startX: Float,
    val fillWidth: Float,
    val cornerRadius: Float,
)

/**
 * Computes the foreground fill geometry inside a pill-shaped track of `(width, height)`.
 * Returns `null` when the canvas has non-positive bounds.
 */
internal fun computeProgressBarGeometry(
    width: Float,
    height: Float,
    fraction: Float,
    isRtl: Boolean,
): ProgressBarGeometry? {
    if (width <= 0f || height <= 0f) return null
    val radius = min(width, height) / 2f
    if (fraction <= 0f) return ProgressBarGeometry(startX = 0f, fillWidth = 0f, cornerRadius = radius)
    val fillWidth = (width * fraction).coerceIn(0f, width)
    val startX = if (isRtl) width - fillWidth else 0f
    return ProgressBarGeometry(startX = startX, fillWidth = fillWidth, cornerRadius = radius)
}

/**
 * Shared determinate linear progress indicator: a continuous pill track with an overlaid rounded
 * foreground fill, without Material 3's trailing stop-indicator dot or track-to-fill gap.
 */
@Composable
fun LodyLinearProgressIndicator(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = LodyTheme.colors.accentFg,
    trackColor: Color = LodyTheme.colors.fillSecondary,
) {
    val fraction = coerceProgressFraction(progress())
    Canvas(
        modifier = modifier
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
            }
            .size(width = DefaultLinearProgressWidth, height = LodySize.progress),
    ) {
        val geometry = computeProgressBarGeometry(
            width = size.width,
            height = size.height,
            fraction = fraction,
            isRtl = layoutDirection == LayoutDirection.Rtl,
        ) ?: return@Canvas

        val cornerRadius = CornerRadius(geometry.cornerRadius, geometry.cornerRadius)
        val trackPath = Path().apply {
            addRoundRect(
                RoundRect(
                    left = 0f,
                    top = 0f,
                    right = size.width,
                    bottom = size.height,
                    cornerRadius = cornerRadius,
                ),
            )
        }
        drawRoundRect(
            color = trackColor,
            topLeft = Offset.Zero,
            size = size,
            cornerRadius = cornerRadius,
        )
        if (geometry.fillWidth > 0f) {
            clipPath(trackPath) {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(geometry.startX, 0f),
                    size = Size(geometry.fillWidth, size.height),
                    cornerRadius = cornerRadius,
                )
            }
        }
    }
}

/**
 * Convenience overload of [LodyLinearProgressIndicator] accepting a static [Float] progress value.
 */
@Composable
fun LodyLinearProgressIndicator(
    progress: Float,
    modifier: Modifier = Modifier,
    color: Color = LodyTheme.colors.accentFg,
    trackColor: Color = LodyTheme.colors.fillSecondary,
) {
    LodyLinearProgressIndicator(
        progress = { progress },
        modifier = modifier,
        color = color,
        trackColor = trackColor,
    )
}
