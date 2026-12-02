@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.lody.android.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** Expressive controls with the existing Lody geometry. No page-level spacing belongs here. */
@Composable
fun LodyButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.shape,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    elevation: ButtonElevation? = ButtonDefaults.buttonElevation(),
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) = Button(
    onClick = onClick, modifier = modifier, enabled = enabled,
    shapes = ButtonDefaults.shapes(shape = shape), colors = colors,
    elevation = elevation, border = border, contentPadding = contentPadding,
    interactionSource = interactionSource, content = content,
)

@Composable
fun LodyTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.textButtonColors(),
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    content: @Composable RowScope.() -> Unit,
) = TextButton(
    onClick = onClick, modifier = modifier, enabled = enabled,
    shapes = ButtonDefaults.shapes(shape = ButtonDefaults.textShape),
    colors = colors, contentPadding = contentPadding, content = content,
)

@Composable
fun LodyIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.iconButtonColors(),
    content: @Composable () -> Unit,
) = IconButton(
    onClick = onClick, modifier = modifier.size(LodySize.controlLg), enabled = enabled,
    shapes = IconButtonDefaults.shapes(), colors = colors, content = content,
)

/** Icon button sized to a 44 dp floating bar capsule so its ripple stays unclipped. */
@Composable
fun LodyBarIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.iconButtonColors(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        IconButton(
            onClick = onClick,
            modifier = modifier.size(LodySize.touchTarget),
            enabled = enabled,
            shapes = IconButtonDefaults.shapes(),
            colors = colors,
            content = content,
        )
    }
}

/** For existing fixed-size controls (send, new chat). The caller owns their occupied bounds. */
@Composable
fun LodyFilledIconButton(
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.filledIconButtonColors(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        FilledIconButton(
            onClick = onClick, modifier = modifier, enabled = enabled,
            shapes = IconButtonDefaults.shapes(), colors = colors, content = content,
        )
    }
}

/** Size-adaptive jellyfish indeterminate loading, constrained by each existing inline indicator's bounds. */
@Composable
fun LodyLoadingIndicator(
    modifier: Modifier = Modifier,
    color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary,
) = LodyJellyfishLoading(modifier = modifier, color = color)

/**
 * One line of text that fades out at its trailing edge instead of an ellipsis when it overflows
 * (RTL-aware; iOS `LodyFadingLabel`). The full text stays in accessibility semantics.
 */
@Composable
fun LodyFadingText(
    text: String,
    style: androidx.compose.ui.text.TextStyle,
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    var overflowing by androidx.compose.runtime.remember(text, rtl) { androidx.compose.runtime.mutableStateOf(false) }
    Text(
        text,
        style = style,
        color = color,
        maxLines = 1,
        softWrap = false,
        overflow = androidx.compose.ui.text.style.TextOverflow.Clip,
        onTextLayout = { overflowing = it.didOverflowWidth },
        modifier = modifier
            .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                if (overflowing && size.width > 0f) {
                    val fade = LodySpacing.xl.toPx().coerceAtMost(size.width)
                    val clear = androidx.compose.ui.graphics.Color.Transparent
                    val solid = androidx.compose.ui.graphics.Color.Black
                    drawRect(
                        brush = androidx.compose.ui.graphics.Brush.horizontalGradient(
                            colors = if (rtl) listOf(clear, solid) else listOf(solid, clear),
                            startX = if (rtl) 0f else size.width - fade,
                            endX = if (rtl) fade else size.width,
                        ),
                        blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
                    )
                }
            },
    )
}

internal data class HorizontalFadingEdges(val leftPx: Float, val rightPx: Float)

/** Computes the physical left/right fade widths in pixels from horizontal scroll overflow. */
internal fun horizontalFadingEdges(
    scrollValue: Int,
    maxValue: Int,
    viewportWidth: Float,
    maxFadePx: Float,
    isRtl: Boolean = false,
): HorizontalFadingEdges {
    if (viewportWidth <= 0f || maxFadePx <= 0f || maxValue <= 0 || maxValue == Int.MAX_VALUE) {
        return HorizontalFadingEdges(0f, 0f)
    }
    val cap = maxFadePx.coerceAtMost(viewportWidth / 2f)
    val clamped = scrollValue.coerceIn(0, maxValue)
    val startOverflow = clamped.toFloat()
    val endOverflow = (maxValue - clamped).toFloat()
    val leftOverflow = if (isRtl) endOverflow else startOverflow
    val rightOverflow = if (isRtl) startOverflow else endOverflow
    return HorizontalFadingEdges(
        leftPx = leftOverflow.coerceAtMost(cap),
        rightPx = rightOverflow.coerceAtMost(cap),
    )
}

/**
 * Alpha-masks whichever horizontal edge of a scrolling viewport has hidden content, using
 * [BlendMode.DstIn] on an offscreen layer so it composites cleanly over translucent backdrops.
 */
fun Modifier.horizontalFadingEdges(
    scrollState: ScrollState,
    fadeWidth: Dp = LodySpacing.xxl,
): Modifier = this
    .clipToBounds()
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val edges = horizontalFadingEdges(
            scrollValue = scrollState.value,
            maxValue = scrollState.maxValue,
            viewportWidth = size.width,
            maxFadePx = fadeWidth.toPx(),
            isRtl = layoutDirection == LayoutDirection.Rtl,
        )
        if (edges.leftPx > 0f) {
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(Color.Transparent, Color.Black),
                    startX = 0f,
                    endX = edges.leftPx,
                ),
                topLeft = Offset.Zero,
                size = Size(edges.leftPx, size.height),
                blendMode = BlendMode.DstIn,
            )
        }
        if (edges.rightPx > 0f) {
            val rightStart = size.width - edges.rightPx
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(Color.Black, Color.Transparent),
                    startX = rightStart,
                    endX = size.width,
                ),
                topLeft = Offset(rightStart, 0f),
                size = Size(edges.rightPx, size.height),
                blendMode = BlendMode.DstIn,
            )
        }
    }

/**
 * One line of text that scrolls horizontally when it overflows and fades whichever edge has
 * hidden content (RTL-aware, alpha-masked so it composites over translucent backdrops).
 * Non-overflowing text renders directly without a scroll container so TalkBack does not announce
 * a `HorizontalScrollView`. The full text stays in accessibility semantics.
 */
@Composable
fun LodyScrollingFadingText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    fadeWidth: Dp = LodySpacing.xxl,
) {
    val textMeasurer = rememberTextMeasurer()
    val mergedStyle = LocalTextStyle.current.merge(style)
    BoxWithConstraints(modifier, contentAlignment = Alignment.CenterStart) {
        val maxWidthPx = constraints.maxWidth
        val overflows = if (constraints.hasBoundedWidth) {
            remember(text, mergedStyle, maxWidthPx, textMeasurer) {
                textMeasurer.measure(
                    text = text,
                    style = mergedStyle,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                    constraints = Constraints(),
                ).size.width > maxWidthPx
            }
        } else {
            false
        }
        if (!overflows) {
            Text(
                text = text,
                style = mergedStyle,
                color = color,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
            )
        } else {
            val scrollState = remember(text) { ScrollState(0) }
            Box(Modifier.horizontalFadingEdges(scrollState, fadeWidth)) {
                Box(Modifier.horizontalScroll(scrollState)) {
                    Text(
                        text = text,
                        style = mergedStyle,
                        color = color,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip,
                    )
                }
            }
        }
    }
}
