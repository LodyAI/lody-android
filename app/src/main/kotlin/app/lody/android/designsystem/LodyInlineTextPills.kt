package app.lody.android.designsystem

import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp

internal const val LODY_INLINE_PILL_ANNOTATION_TAG = "lody_inline_pill"

@Immutable
internal data class LodyInlinePillStyle(
    val fill: Color,
    val horizontalPad: Dp,
    val maxCornerRadius: Dp,
    val verticalPad: Dp = Dp.Unspecified,
    val strokeColor: Color = Color.Unspecified,
    val strokeWidth: Dp = 0.dp,
)

internal object LodyInlinePillStyles {
    fun reference(fill: Color) = LodyInlinePillStyle(
        fill = fill,
        horizontalPad = 3.dp,
        maxCornerRadius = 6.dp,
    )

    fun inlineCode(fill: Color) = LodyInlinePillStyle(
        fill = fill,
        horizontalPad = 2.dp,
        maxCornerRadius = 4.dp,
    )

    fun inlineBadge(fill: Color) = LodyInlinePillStyle(
        fill = fill,
        horizontalPad = 2.dp,
        maxCornerRadius = 5.dp,
    )

    fun searchHighlight(
        fill: Color,
        strokeColor: Color = Color.Unspecified,
        strokeWidth: Dp = 0.dp,
    ) = LodyInlinePillStyle(
        fill = fill,
        horizontalPad = 0.dp,
        maxCornerRadius = 2.dp,
        verticalPad = 1.dp,
        strokeColor = strokeColor,
        strokeWidth = strokeWidth,
    )
}

@Immutable
internal data class LodyInlinePillRange(
    val start: Int,
    val end: Int,
    val style: LodyInlinePillStyle,
)

@Immutable
internal data class LodyInlinePillRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val cornerRadius: Float,
)

private fun encodePillStyle(style: LodyInlinePillStyle): String {
    val prefix = when (style.maxCornerRadius) {
        6.dp -> 'R'
        4.dp -> 'C'
        else -> 'B'
    }
    return "$prefix:${style.fill.value}"
}

private fun decodePillStyle(raw: String): LodyInlinePillStyle? {
    if (raw.length < 3 || raw[1] != ':') return null
    val fill = raw.substring(2).toULongOrNull()?.let(::Color) ?: return null
    return when (raw[0]) {
        'R' -> LodyInlinePillStyles.reference(fill)
        'C' -> LodyInlinePillStyles.inlineCode(fill)
        'B' -> LodyInlinePillStyles.inlineBadge(fill)
        else -> null
    }
}

internal fun AnnotatedString.Builder.addInlinePill(
    start: Int,
    end: Int,
    style: LodyInlinePillStyle,
) {
    if (end <= start) return
    addStringAnnotation(
        tag = LODY_INLINE_PILL_ANNOTATION_TAG,
        annotation = encodePillStyle(style),
        start = start,
        end = end,
    )
}

internal inline fun AnnotatedString.Builder.withInlinePill(
    spanStyle: SpanStyle,
    pillStyle: LodyInlinePillStyle,
    block: AnnotatedString.Builder.() -> Unit,
) {
    val start = length
    val cleanSpan = if (spanStyle.background.isSpecified) spanStyle.copy(background = Color.Unspecified) else spanStyle
    pushStyle(cleanSpan)
    try {
        block()
    } finally {
        pop()
    }
    addInlinePill(start, length, pillStyle)
}

internal fun extractInlinePillRanges(text: AnnotatedString): List<LodyInlinePillRange> {
    val annotations = text.getStringAnnotations(LODY_INLINE_PILL_ANNOTATION_TAG, 0, text.length)
    if (annotations.isEmpty()) return emptyList()
    return annotations.mapNotNull { annotation ->
        val style = decodePillStyle(annotation.item) ?: return@mapNotNull null
        LodyInlinePillRange(annotation.start, annotation.end, style)
    }
}

internal fun hasInlinePillAnnotations(text: AnnotatedString): Boolean =
    text.getStringAnnotations(LODY_INLINE_PILL_ANNOTATION_TAG, 0, text.length).isNotEmpty()

/**
 * Computes baseline-centered vertical pill bounds `[top, bottom]` for a single line.
 *
 * `lody_inter_medium.ttf` has asymmetric metrics (`ascent = +1984`, `descent = -494` on UPM 2048),
 * so `lineTop..lineBottom` has excess space above cap-height and tight space below descenders.
 * Anchoring around `baseline` with visual ascent (`0.80 * fontSize`) and descent (`0.22 * fontSize`)
 * keeps pills optically centered (~20.2 dp in `body` 16sp/22sp) while clamping to `[lineTop, lineBottom]`
 * prevents adjacent lines from overlapping.
 */
internal fun computeInlinePillVerticalBounds(
    lineTop: Float,
    lineBottom: Float,
    baseline: Float,
    fontSizePx: Float,
    verticalPadPx: Float,
): Pair<Float, Float> {
    if (lineBottom <= lineTop) return lineTop to lineTop
    val safeFontSize = if (fontSizePx > 0f) fontSizePx else ((lineBottom - lineTop) * 0.72f).coerceAtLeast(1f)
    val safePad = verticalPadPx.coerceAtLeast(0f)
    val idealTop = baseline - safeFontSize * 0.80f - safePad
    val idealBottom = baseline + safeFontSize * 0.22f + safePad
    val top = idealTop.coerceIn(lineTop, lineBottom)
    val bottom = idealBottom.coerceIn(top, lineBottom)
    return top to bottom
}

internal fun computeInlinePillRectForLine(
    lineLeft: Float,
    lineRight: Float,
    lineTop: Float,
    lineBottom: Float,
    baseline: Float,
    fontSizePx: Float,
    horizontalPadPx: Float,
    verticalPadPx: Float,
    maxCornerRadiusPx: Float,
): LodyInlinePillRect? {
    val rawLeft = minOf(lineLeft, lineRight)
    val rawRight = maxOf(lineLeft, lineRight)
    if (rawRight <= rawLeft) return null
    val (top, bottom) = computeInlinePillVerticalBounds(
        lineTop = lineTop,
        lineBottom = lineBottom,
        baseline = baseline,
        fontSizePx = fontSizePx,
        verticalPadPx = verticalPadPx,
    )
    val height = bottom - top
    if (height < 1f) return null
    val left = rawLeft - horizontalPadPx.coerceAtLeast(0f)
    val right = rawRight + horizontalPadPx.coerceAtLeast(0f)
    if (right <= left) return null
    val cornerRadius = minOf(maxCornerRadiusPx.coerceAtLeast(0f), height / 2f)
    return LodyInlinePillRect(left, top, right, bottom, cornerRadius)
}

internal fun resolveEffectiveFontSizePx(
    layout: TextLayoutResult,
    start: Int,
    end: Int,
    density: Density,
): Float {
    val baseStyleSize = layout.layoutInput.style.fontSize
    var currentPx = with(density) {
        if (baseStyleSize.isSpecified && baseStyleSize.isSp) baseStyleSize.toPx() else 16.sp.toPx()
    }
    val spans = layout.layoutInput.text.spanStyles
    for (i in spans.indices) {
        val span = spans[i]
        if (span.start < end && span.end > start) {
            val unit = span.item.fontSize
            if (unit.isSpecified) {
                when {
                    unit.isSp -> currentPx = with(density) { unit.toPx() }
                    unit.isEm -> currentPx *= unit.value
                }
            }
        }
    }
    return currentPx
}

private data class LinePillEntry(
    val line: Int,
    val rawLeft: Float,
    val rawRight: Float,
    val style: LodyInlinePillStyle,
    var rect: LodyInlinePillRect,
)

internal fun computeInlinePillRects(
    layout: TextLayoutResult,
    ranges: List<LodyInlinePillRange>,
    density: Density,
): List<Pair<LodyInlinePillStyle, LodyInlinePillRect>> {
    if (ranges.isEmpty() || layout.lineCount <= 0) return emptyList()
    val text = layout.layoutInput.text.text
    val textLen = text.length
    if (textLen <= 0) return emptyList()

    val entries = ArrayList<LinePillEntry>(ranges.size)
    val minAutoPadPx = with(density) { 2.dp.toPx() }
    val minGapPx = with(density) { 1.5.dp.toPx() }

    for (range in ranges) {
        val segStart = range.start.coerceIn(0, textLen)
        val segEnd = range.end.coerceIn(segStart, textLen)
        if (segEnd <= segStart) continue

        val style = range.style
        val fontSizePx = resolveEffectiveFontSizePx(layout, segStart, segEnd, density)
        val horizontalPadPx = with(density) { style.horizontalPad.toPx() }
        val maxCornerRadiusPx = with(density) { style.maxCornerRadius.toPx() }
        val verticalPadPx = if (style.verticalPad != Dp.Unspecified) {
            with(density) { style.verticalPad.toPx() }
        } else {
            maxOf(minAutoPadPx, fontSizePx * 0.14f)
        }

        val firstLine = layout.getLineForOffset(segStart).coerceIn(0, layout.lineCount - 1)
        val lastLine = layout.getLineForOffset(segEnd - 1).coerceIn(firstLine, layout.lineCount - 1)
        for (line in firstLine..lastLine) {
            val visibleLineEnd = layout.getLineEnd(line, visibleEnd = true)
            val lineStart = maxOf(segStart, layout.getLineStart(line))
            val lineEnd = minOf(segEnd, visibleLineEnd)
            if (lineEnd <= lineStart) continue

            val lastOffset = if (lineEnd - 1 > lineStart && text[lineEnd - 1].isLowSurrogate()) lineEnd - 2 else lineEnd - 1
            val startBox = layout.getBoundingBox(lineStart)
            val endBox = layout.getBoundingBox(lastOffset)
            var rawLeft = minOf(startBox.left, endBox.left)
            var rawRight = maxOf(startBox.right, endBox.right)
            if (layout.isLineEllipsized(line) && segStart < visibleLineEnd && segEnd > visibleLineEnd) {
                if (layout.getParagraphDirection(lineStart) == ResolvedTextDirection.Rtl) {
                    rawLeft = minOf(rawLeft, layout.getLineLeft(line))
                } else {
                    rawRight = maxOf(rawRight, layout.getLineRight(line))
                }
            }
            val rect = computeInlinePillRectForLine(
                lineLeft = rawLeft,
                lineRight = rawRight,
                lineTop = layout.getLineTop(line),
                lineBottom = layout.getLineBottom(line),
                baseline = layout.getLineBaseline(line),
                fontSizePx = fontSizePx,
                horizontalPadPx = horizontalPadPx,
                verticalPadPx = verticalPadPx,
                maxCornerRadiusPx = maxCornerRadiusPx,
            ) ?: continue
            entries.add(LinePillEntry(line, rawLeft, rawRight, style, rect))
        }
    }

    if (entries.size > 1) {
        clampAdjacentSameLinePills(entries, minGapPx)
    }
    return entries.map { it.style to it.rect }
}

private fun clampAdjacentSameLinePills(entries: MutableList<LinePillEntry>, minGapPx: Float) {
    entries.sortWith(compareBy<LinePillEntry> { it.line }.thenBy { it.rawLeft }.thenBy { it.rawRight })
    for (i in 0 until entries.size - 1) {
        val prev = entries[i]
        val next = entries[i + 1]
        if (prev.line != next.line || prev.rawRight > next.rawLeft) continue
        if (next.rect.left - prev.rect.right < minGapPx) {
            val mid = (prev.rawRight + next.rawLeft) * 0.5f
            val clampedPrevRight = minOf(prev.rect.right, maxOf(prev.rawRight, mid - minGapPx * 0.5f))
            val clampedNextLeft = maxOf(next.rect.left, minOf(next.rawLeft, mid + minGapPx * 0.5f))
            if (clampedPrevRight < prev.rect.right) {
                prev.rect = prev.rect.copy(right = clampedPrevRight)
            }
            if (clampedNextLeft > next.rect.left) {
                next.rect = next.rect.copy(left = clampedNextLeft)
            }
        }
    }
}

internal fun DrawScope.drawInlinePillRanges(
    layout: TextLayoutResult,
    ranges: List<LodyInlinePillRange>,
) {
    if (ranges.isEmpty()) return
    val rects = computeInlinePillRects(layout, ranges, this)
    var cachedStrokeWidth = -1f
    var cachedStroke: Stroke? = null
    for ((style, rect) in rects) {
        val topLeft = Offset(rect.left, rect.top)
        val size = Size(rect.right - rect.left, rect.bottom - rect.top)
        val corner = CornerRadius(rect.cornerRadius, rect.cornerRadius)
        if (style.fill.isSpecified) {
            drawRoundRect(color = style.fill, topLeft = topLeft, size = size, cornerRadius = corner)
        }
        if (style.strokeColor.isSpecified && style.strokeWidth > 0.dp) {
            val widthPx = style.strokeWidth.toPx()
            val stroke = if (widthPx == cachedStrokeWidth && cachedStroke != null) {
                cachedStroke
            } else {
                Stroke(width = widthPx).also {
                    cachedStrokeWidth = widthPx
                    cachedStroke = it
                }
            }
            drawRoundRect(color = style.strokeColor, topLeft = topLeft, size = size, cornerRadius = corner, style = stroke)
        }
    }
}

internal fun DrawScope.drawInlineTextPills(layout: TextLayoutResult) {
    val ranges = extractInlinePillRanges(layout.layoutInput.text)
    if (ranges.isNotEmpty()) {
        drawInlinePillRanges(layout, ranges)
    }
}

internal fun Modifier.drawInlineTextPills(
    layoutProvider: () -> TextLayoutResult?,
): Modifier = drawBehind {
    val layout = layoutProvider() ?: return@drawBehind
    drawInlineTextPills(layout)
}
