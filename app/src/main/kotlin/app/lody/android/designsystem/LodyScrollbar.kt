package app.lody.android.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Pure scrollbar thumb geometry for deterministic unit tests and draw-phase rendering. */
internal object LodyScrollbarGeometry {
    data class Thumb(val offsetPx: Float, val lengthPx: Float)

    fun forScrollState(
        valuePx: Int,
        maxValuePx: Int,
        viewportPx: Float,
        trackStartPx: Float,
        trackEndPx: Float,
        minThumbPx: Float,
    ): Thumb? {
        val trackLength = trackEndPx - trackStartPx
        if (maxValuePx <= 0 || viewportPx <= 0f || trackLength <= 0f) return null
        val totalContent = viewportPx + maxValuePx.toFloat()
        val fraction = (viewportPx / totalContent).coerceIn(0f, 1f)
        val thumbLength = (trackLength * fraction).coerceIn(minThumbPx.coerceAtMost(trackLength), trackLength)
        val progress = (valuePx.toFloat() / maxValuePx.toFloat()).coerceIn(0f, 1f)
        val offset = trackStartPx + progress * (trackLength - thumbLength)
        return Thumb(offset, thumbLength)
    }

    fun forLazyList(
        firstIndex: Int,
        firstOffsetPx: Int,
        visibleItemsCount: Int,
        totalItemsCount: Int,
        averageVisibleItemSizePx: Float,
        viewportPx: Float,
        trackStartPx: Float,
        trackEndPx: Float,
        minThumbPx: Float,
        canScrollBackward: Boolean,
        canScrollForward: Boolean,
        reverseLayout: Boolean = false,
    ): Thumb? {
        val trackLength = trackEndPx - trackStartPx
        if ((!canScrollBackward && !canScrollForward) ||
            totalItemsCount <= 0 ||
            visibleItemsCount <= 0 ||
            averageVisibleItemSizePx <= 0f ||
            viewportPx <= 0f ||
            trackLength <= 0f
        ) {
            return null
        }
        val visibleSpan = (viewportPx / averageVisibleItemSizePx).coerceIn(0.5f, totalItemsCount.toFloat())
        val fraction = (visibleSpan / totalItemsCount.toFloat()).coerceIn(0f, 1f)
        val thumbLength = (trackLength * fraction).coerceIn(minThumbPx.coerceAtMost(trackLength), trackLength)
        val rawProgress = when {
            !canScrollBackward -> 0f
            !canScrollForward -> 1f
            else -> {
                val maxScrollItems = (totalItemsCount.toFloat() - visibleSpan).coerceAtLeast(1f)
                val scrollItems = firstIndex.toFloat() + (firstOffsetPx.toFloat() / averageVisibleItemSizePx)
                (scrollItems / maxScrollItems).coerceIn(0f, 1f)
            }
        }
        val progress = if (reverseLayout) 1f - rawProgress else rawProgress
        val offset = trackStartPx + progress * (trackLength - thumbLength)
        return Thumb(offset, thumbLength)
    }
}

private val ScrollbarThickness = 3.dp
private val ScrollbarEdgeInset = 2.dp
private val ScrollbarMinThumb = 28.dp
private const val ScrollbarMaxAlpha = 0.45f
private const val ScrollbarFadeInMs = 120
private const val ScrollbarHoldMs = 750L
private const val ScrollbarFadeOutMs = 300

/**
 * Transient overlay vertical scrollbar for [LazyListState], drawn purely in the draw phase so fast
 * flings and streaming updates trigger zero extra recompositions.
 */
fun Modifier.lodyVerticalScrollbar(
    state: LazyListState,
    topPadding: Dp = 0.dp,
    bottomPadding: Dp = 0.dp,
    enabled: Boolean = true,
): Modifier = if (!enabled) this else composed {
    val thumbColor = LodyTheme.colors.textTertiary
    val alpha = remember(state) { Animatable(0f) }
    LaunchedEffect(state) {
        var fadeJob: kotlinx.coroutines.Job? = null
        snapshotFlow { state.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                fadeJob?.cancel()
                if (scrolling) {
                    fadeJob = launch { alpha.animateTo(1f, tween(ScrollbarFadeInMs)) }
                } else if (alpha.value > 0f) {
                    fadeJob = launch {
                        delay(ScrollbarHoldMs)
                        alpha.animateTo(0f, tween(ScrollbarFadeOutMs))
                    }
                }
            }
    }
    drawWithContent {
        drawContent()
        val currentAlpha = alpha.value
        if (currentAlpha <= 0.005f) return@drawWithContent
        val layout = state.layoutInfo
        val visible = layout.visibleItemsInfo
        if (visible.isEmpty()) return@drawWithContent
        val averageItemSize = visible.sumOf { it.size }.toFloat() / visible.size.toFloat()
        val topPx = topPadding.toPx()
        val bottomPx = bottomPadding.toPx()
        val trackStart = topPx + ScrollbarEdgeInset.toPx()
        val trackEnd = (size.height - bottomPx - ScrollbarEdgeInset.toPx()).coerceAtLeast(trackStart)
        val viewportPx = (layout.viewportEndOffset - layout.viewportStartOffset - layout.beforeContentPadding - layout.afterContentPadding)
            .toFloat()
            .coerceAtLeast(1f)
        val thumb = LodyScrollbarGeometry.forLazyList(
            firstIndex = state.firstVisibleItemIndex,
            firstOffsetPx = state.firstVisibleItemScrollOffset,
            visibleItemsCount = visible.size,
            totalItemsCount = layout.totalItemsCount,
            averageVisibleItemSizePx = averageItemSize,
            viewportPx = viewportPx,
            trackStartPx = trackStart,
            trackEndPx = trackEnd,
            minThumbPx = ScrollbarMinThumb.toPx(),
            canScrollBackward = state.canScrollBackward,
            canScrollForward = state.canScrollForward,
            reverseLayout = layout.reverseLayout,
        ) ?: return@drawWithContent
        val thicknessPx = ScrollbarThickness.toPx()
        val insetPx = ScrollbarEdgeInset.toPx()
        val x = if (layoutDirection == LayoutDirection.Rtl) insetPx else size.width - thicknessPx - insetPx
        val radius = CornerRadius(thicknessPx / 2f, thicknessPx / 2f)
        drawRoundRect(
            color = thumbColor.copy(alpha = ScrollbarMaxAlpha * currentAlpha),
            topLeft = Offset(x, thumb.offsetPx),
            size = Size(thicknessPx, thumb.lengthPx),
            cornerRadius = radius,
        )
    }
}

/** Transient overlay vertical scrollbar for [ScrollState] (`verticalScroll`). */
fun Modifier.lodyVerticalScrollbar(
    state: ScrollState,
    topPadding: Dp = 0.dp,
    bottomPadding: Dp = 0.dp,
    enabled: Boolean = true,
): Modifier = if (!enabled) this else composed {
    val thumbColor = LodyTheme.colors.textTertiary
    val alpha = remember(state) { Animatable(0f) }
    LaunchedEffect(state) {
        var fadeJob: kotlinx.coroutines.Job? = null
        snapshotFlow { state.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                fadeJob?.cancel()
                if (scrolling) {
                    fadeJob = launch { alpha.animateTo(1f, tween(ScrollbarFadeInMs)) }
                } else if (alpha.value > 0f) {
                    fadeJob = launch {
                        delay(ScrollbarHoldMs)
                        alpha.animateTo(0f, tween(ScrollbarFadeOutMs))
                    }
                }
            }
    }
    drawWithContent {
        drawContent()
        val currentAlpha = alpha.value
        if (currentAlpha <= 0.005f) return@drawWithContent
        val topPx = topPadding.toPx()
        val bottomPx = bottomPadding.toPx()
        val trackStart = topPx + ScrollbarEdgeInset.toPx()
        val trackEnd = (size.height - bottomPx - ScrollbarEdgeInset.toPx()).coerceAtLeast(trackStart)
        val thumb = LodyScrollbarGeometry.forScrollState(
            valuePx = state.value,
            maxValuePx = state.maxValue,
            viewportPx = size.height,
            trackStartPx = trackStart,
            trackEndPx = trackEnd,
            minThumbPx = ScrollbarMinThumb.toPx(),
        ) ?: return@drawWithContent
        val thicknessPx = ScrollbarThickness.toPx()
        val insetPx = ScrollbarEdgeInset.toPx()
        val x = if (layoutDirection == LayoutDirection.Rtl) insetPx else size.width - thicknessPx - insetPx
        val radius = CornerRadius(thicknessPx / 2f, thicknessPx / 2f)
        drawRoundRect(
            color = thumbColor.copy(alpha = ScrollbarMaxAlpha * currentAlpha),
            topLeft = Offset(x, thumb.offsetPx),
            size = Size(thicknessPx, thumb.lengthPx),
            cornerRadius = radius,
        )
    }
}

/** Transient overlay horizontal scrollbar for [ScrollState] (`horizontalScroll`). */
fun Modifier.lodyHorizontalScrollbar(
    state: ScrollState,
    startPadding: Dp = 0.dp,
    endPadding: Dp = 0.dp,
    enabled: Boolean = true,
): Modifier = if (!enabled) this else composed {
    val thumbColor = LodyTheme.colors.textTertiary
    val alpha = remember(state) { Animatable(0f) }
    LaunchedEffect(state) {
        var fadeJob: kotlinx.coroutines.Job? = null
        snapshotFlow { state.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                fadeJob?.cancel()
                if (scrolling) {
                    fadeJob = launch { alpha.animateTo(1f, tween(ScrollbarFadeInMs)) }
                } else if (alpha.value > 0f) {
                    fadeJob = launch {
                        delay(ScrollbarHoldMs)
                        alpha.animateTo(0f, tween(ScrollbarFadeOutMs))
                    }
                }
            }
    }
    drawWithContent {
        drawContent()
        val currentAlpha = alpha.value
        if (currentAlpha <= 0.005f) return@drawWithContent
        val startPx = startPadding.toPx()
        val endPx = endPadding.toPx()
        val trackStart = startPx + ScrollbarEdgeInset.toPx()
        val trackEnd = (size.width - endPx - ScrollbarEdgeInset.toPx()).coerceAtLeast(trackStart)
        val thumb = LodyScrollbarGeometry.forScrollState(
            valuePx = state.value,
            maxValuePx = state.maxValue,
            viewportPx = size.width,
            trackStartPx = trackStart,
            trackEndPx = trackEnd,
            minThumbPx = ScrollbarMinThumb.toPx(),
        ) ?: return@drawWithContent
        val thicknessPx = ScrollbarThickness.toPx()
        val insetPx = ScrollbarEdgeInset.toPx()
        val y = size.height - thicknessPx - insetPx
        val x = if (layoutDirection == LayoutDirection.Rtl) {
            trackEnd - (thumb.offsetPx - trackStart) - thumb.lengthPx
        } else {
            thumb.offsetPx
        }
        val radius = CornerRadius(thicknessPx / 2f, thicknessPx / 2f)
        drawRoundRect(
            color = thumbColor.copy(alpha = ScrollbarMaxAlpha * currentAlpha),
            topLeft = Offset(x, y),
            size = Size(thumb.lengthPx, thicknessPx),
            cornerRadius = radius,
        )
    }
}
