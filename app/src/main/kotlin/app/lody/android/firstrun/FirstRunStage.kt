package app.lody.android.firstrun

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import app.lody.android.designsystem.LodySpacing

internal const val STAGE_WIDTH = 360f
internal const val STAGE_HEIGHT = 350f

/** Room for an illustration, drawn in units of the iOS 360 × 350 stage and only ever scaled down. */
@Composable
internal fun FirstRunStage(modifier: Modifier = Modifier, picture: DrawScope.() -> Unit) {
    Canvas(modifier.fillMaxSize().clearAndSetSemantics {}) {
        val inset = LodySpacing.xxl.toPx()
        val unit = minOf(density, (size.width - inset) / STAGE_WIDTH, (size.height - inset) / STAGE_HEIGHT)
        if (unit <= 0) return@Canvas
        withTransform({
            translate((size.width - STAGE_WIDTH * unit) / 2, (size.height - STAGE_HEIGHT * unit) / 2)
            scale(unit, unit, Offset.Zero)
        }) { picture() }
    }
}

/** A line of stage text, laid out once. Its size ignores the reader's font scale, as artwork does. */
internal class StageText(private val layout: TextLayoutResult, private val density: Float) {
    val width: Float get() = layout.size.width / density
    val height: Float get() = layout.size.height / density

    /** Right edge of the first [count] characters. */
    fun widthOf(count: Int): Float = layout.getHorizontalPosition(count, usePrimaryDirection = true) / density

    fun draw(scope: DrawScope, left: Float, centerY: Float, alpha: Float = 1f, scale: Float = 1f) {
        if (alpha <= 0f) return
        scope.withTransform({
            translate(left, centerY)
            scale(scale / density, scale / density, Offset.Zero)
        }) { drawText(layout, topLeft = Offset(0f, -layout.size.height / 2f), alpha = alpha.coerceAtMost(1f)) }
    }
}

internal class StageTextMeasurer(private val measurer: TextMeasurer, private val density: Float) {
    /** Shrinks to [minScale] before it gives up and ends in an ellipsis. */
    fun measure(
        text: String, style: TextStyle, color: Color,
        maxWidth: Float = Float.MAX_VALUE, minScale: Float = 1f, maxLines: Int = 1,
    ): StageText {
        val room = if (maxWidth == Float.MAX_VALUE) Constraints.Infinity else (maxWidth * density).toInt()
        fun layout(scale: Float) = measurer.measure(
            text, style.copy(color = color, fontSize = style.fontSize * scale), TextOverflow.Ellipsis,
            maxLines = maxLines, constraints = Constraints(maxWidth = room), density = Density(density, 1f),
        )
        var scale = 1f
        var result = layout(scale)
        while (result.hasVisualOverflow && scale > minScale) {
            scale = (scale - 0.05f).coerceAtLeast(minScale)
            result = layout(scale)
        }
        return StageText(result, density)
    }
}

@Composable
internal fun rememberStageTextMeasurer(): StageTextMeasurer {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current.density
    return remember(measurer, density) { StageTextMeasurer(measurer, density) }
}

/** An icon centred on a point. It is rasterized at screen density, then moved with the picture. */
internal fun DrawScope.stageIcon(
    painter: Painter, center: Offset, width: Float, tint: Color,
    height: Float = width, alpha: Float = 1f, rotation: Float = 0f, scale: Float = 1f,
) {
    if (alpha <= 0f) return
    val pixel = 1 / density
    val pixels = Size(width * density, height * density)
    withTransform({
        translate(center.x, center.y)
        rotate(rotation, Offset.Zero)
        scale(scale * pixel, scale * pixel, Offset.Zero)
        translate(-pixels.width / 2, -pixels.height / 2)
    }) { with(painter) { draw(pixels, alpha.coerceAtMost(1f), ColorFilter.tint(tint)) } }
}
