@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.lody.android.designsystem

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min

/** Whether system animator duration scale is enabled (respects Remove Animations accessibility setting). */
internal fun lodyAnimationsEnabled(): Boolean = runCatching { ValueAnimator.areAnimatorsEnabled() }.getOrDefault(true)

/**
 * Tactile spring press scale matching `afk-surf/comma`'s `tactile()` / `ButtonScale`:
 * shrinks subtly on press with `LodySpring.scale()` and springs back on release, without
 * recomposing while animating.
 */
@Composable
fun Modifier.lodyTactilePress(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.96f,
    enabled: Boolean = true,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale = remember { Animatable(1f) }
    LaunchedEffect(pressed, pressedScale, enabled) {
        val target = if (pressed && enabled && lodyAnimationsEnabled()) pressedScale else 1f
        if (!lodyAnimationsEnabled()) {
            scale.snapTo(target)
        } else {
            scale.animateTo(target, LodySpring.scale())
        }
    }
    return graphicsLayer {
        val s = scale.value
        scaleX = s
        scaleY = s
    }
}

/**
 * Target scale for an interactive glass control under full press, synced from `afk-surf/comma`'s
 * `glassPressScale`: circular buttons swell most, wide capsules far less so they stay balanced.
 */
internal fun lodyGlassPressScale(width: Float, height: Float, growth: Float = LodyGlassPressGrowth): Float {
    if (width <= 0f || height <= 0f) return 1f
    return 1f + growth * min(1f, min(width, height) / max(width, height))
}

internal const val LodyGlassPressGrowth = 0.22f

@Stable
class LodyGlassPressState internal constructor(private val amount: Animatable<Float, *>) {
    /** Raw spring progress (may rebound slightly below 0 on release). */
    val raw: Float get() = amount.value
    /** Clamped 0..1 glass whitening amount for [lodyFloatingSurface] / [lodyFloatingCapsule]. */
    val press: Float get() = amount.value.coerceIn(0f, 1f)
}

/**
 * Drives interactive Liquid Glass press physics synced from `afk-surf/comma`'s `GlassPress`:
 * rises on `LodySpring.glassPressRise()` and rebounds with `LodySpring.glassPressRebound()`.
 */
@Composable
fun rememberLodyGlassPress(
    interactionSource: InteractionSource,
    enabled: Boolean = true,
): LodyGlassPressState {
    val pressed by interactionSource.collectIsPressedAsState()
    val amount = remember { Animatable(0f) }
    LaunchedEffect(pressed, enabled) {
        if (!lodyAnimationsEnabled()) {
            amount.snapTo(0f)
            return@LaunchedEffect
        }
        if (pressed && enabled) {
            amount.animateTo(1f, LodySpring.glassPressRise())
        } else if (amount.value != 0f || amount.targetValue != 0f) {
            amount.animateTo(0f, LodySpring.glassPressRebound())
        }
    }
    return remember(amount) { LodyGlassPressState(amount) }
}

/** Applies the glass swell & jelly rebound from [state] in the graphics layer (zero recompositions). */
fun Modifier.lodyGlassPress(state: LodyGlassPressState, growth: Float = LodyGlassPressGrowth): Modifier =
    graphicsLayer {
        val a = state.raw
        if (a != 0f) {
            val s = 1f + (lodyGlassPressScale(size.width, size.height, growth) - 1f) * a
            scaleX = s
            scaleY = s
        }
    }

/** Expressive controls with the existing Lody geometry and comma-aligned spring press physics. */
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
) {
    val resolvedInteraction = interactionSource ?: remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        modifier = modifier.lodyTactilePress(resolvedInteraction, pressedScale = 0.96f, enabled = enabled),
        enabled = enabled,
        shapes = ButtonDefaults.shapes(shape = shape),
        colors = colors,
        elevation = elevation,
        border = border,
        contentPadding = contentPadding,
        interactionSource = resolvedInteraction,
        content = content,
    )
}

@Composable
fun LodyTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.textButtonColors(),
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val resolvedInteraction = interactionSource ?: remember { MutableInteractionSource() }
    val shape = ButtonDefaults.textShape
    TextButton(
        onClick = onClick,
        modifier = modifier
            .lodyTactilePress(resolvedInteraction, pressedScale = 0.96f, enabled = enabled)
            .clip(shape)
            .indication(resolvedInteraction, LocalIndication.current),
        enabled = enabled,
        shapes = ButtonDefaults.shapes(shape = shape),
        colors = colors,
        contentPadding = contentPadding,
        interactionSource = resolvedInteraction,
        content = content,
    )
}

@Composable
fun LodyIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.iconButtonColors(),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable () -> Unit,
) {
    val resolvedInteraction = interactionSource ?: remember { MutableInteractionSource() }
    IconButton(
        onClick = onClick,
        modifier = modifier
            .size(LodySize.controlLg)
            .lodyTactilePress(resolvedInteraction, pressedScale = 0.90f, enabled = enabled)
            .clip(CircleShape)
            .indication(resolvedInteraction, LocalIndication.current),
        enabled = enabled,
        shapes = IconButtonDefaults.shapes(),
        colors = colors,
        interactionSource = resolvedInteraction,
        content = content,
    )
}

/** Icon button sized to a 44 dp floating bar capsule so its press highlight stays inside the capsule. */
@Composable
fun LodyBarIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.iconButtonColors(),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable () -> Unit,
) {
    val resolvedInteraction = interactionSource ?: remember { MutableInteractionSource() }
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        IconButton(
            onClick = onClick,
            modifier = modifier
                .size(LodySize.touchTarget)
                .lodyTactilePress(resolvedInteraction, pressedScale = 0.90f, enabled = enabled)
                .clip(CircleShape)
                .indication(resolvedInteraction, LocalIndication.current),
            enabled = enabled,
            shapes = IconButtonDefaults.shapes(),
            colors = colors,
            interactionSource = resolvedInteraction,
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
    interactionSource: MutableInteractionSource? = null,
    content: @Composable () -> Unit,
) {
    val resolvedInteraction = interactionSource ?: remember { MutableInteractionSource() }
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        FilledIconButton(
            onClick = onClick,
            modifier = modifier.lodyTactilePress(resolvedInteraction, pressedScale = 0.94f, enabled = enabled),
            enabled = enabled,
            shapes = IconButtonDefaults.shapes(),
            colors = colors,
            interactionSource = resolvedInteraction,
            content = content,
        )
    }
}

/**
 * Circular floating glass button with a full touch target on the outer box (keeping TalkBack
 * semantics and pointer hit area unified) and tactile glass press swell on the inner circle.
 */
@Composable
fun LodyRoundGlassButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    touchSize: Dp = LodySize.controlLg,
    visualSize: Dp = LodySize.controlMd,
    iconSize: Dp = LodyIconSize.md,
    iconTint: Color = LodyTheme.colors.iconPrimary,
    elevation: LodyElevation = LodyElevations.sm,
    outline: Boolean = true,
    surfaceAlpha: Float = 1f,
    fillAlpha: Float = 0f,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val glassPress = rememberLodyGlassPress(interaction, enabled)
    Box(
        modifier = modifier
            .size(touchSize)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(visualSize)
                .lodyGlassPress(glassPress)
                .lodyFloatingCapsule(
                    elevation = elevation,
                    outline = outline,
                    surfaceAlpha = surfaceAlpha,
                    fillAlpha = fillAlpha,
                    pressAmount = { glassPress.press },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) iconTint else LodyTheme.colors.iconDisabled,
                modifier = Modifier.size(iconSize),
            )
        }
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
