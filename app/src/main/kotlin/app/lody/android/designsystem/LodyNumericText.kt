package app.lody.android.designsystem

import android.graphics.Bitmap
import android.icu.text.BreakIterator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.roundToInt

private val SPRING_CD_NORM = 1.0 - 7.2 * exp(-6.2)
internal val LodyNumericWaveOffset = 7.dp
internal val LodyNumericMaxBlur = 2.8.dp

internal data class TextWaveSlice(
    val left: Float,
    val right: Float,
    val token: String = "",
)

internal data class WaveSliceDiff(
    val matched: List<Pair<TextWaveSlice, TextWaveSlice>>,
    val removed: List<TextWaveSlice>,
    val inserted: List<TextWaveSlice>,
)

internal data class WaveTiming(
    val durationMillis: Int,
    val waveSpan: Float,
)

internal data class WaveGlyphTransform(
    val alpha: Float,
    val offsetYFactor: Float,
    val scale: Float,
    val blurFraction: Float,
)

internal class CachedBlurredText(
    val padPx: Int,
    val midBlur: ImageBitmap,
    val maxBlur: ImageBitmap,
)

internal fun graphemeTokens(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val iterator = BreakIterator.getCharacterInstance()
    iterator.setText(text)
    val tokens = mutableListOf<String>()
    var start = iterator.first()
    var end = iterator.next()
    while (end != BreakIterator.DONE) {
        tokens += text.substring(start, end)
        start = end
        end = iterator.next()
    }
    return tokens
}

internal fun countGraphemes(text: String): Int = graphemeTokens(text).size

internal fun countChangedGraphemes(from: String, to: String): Int {
    val a = graphemeTokens(from)
    val b = graphemeTokens(to)
    val minLen = minOf(a.size, b.size)
    var prefixLen = 0
    while (prefixLen < minLen && a[prefixLen] == b[prefixLen]) {
        prefixLen++
    }
    var suffixLen = 0
    while (prefixLen + suffixLen < minLen && a[a.lastIndex - suffixLen] == b[b.lastIndex - suffixLen]) {
        suffixLen++
    }
    if (prefixLen == 0 && suffixLen == 1 && a.size >= 4 && b.size >= 4) {
        suffixLen = 0
    }
    return maxOf(a.size - prefixLen - suffixLen, b.size - prefixLen - suffixLen)
}

internal fun computeWaveTiming(changedSlots: Int): WaveTiming {
    val glyphMillis = 320
    val staggerMillis = ((changedSlots - 1).coerceAtLeast(0) * 14).coerceAtMost(200)
    val totalMillis = glyphMillis + staggerMillis
    val waveSpan = if (staggerMillis == 0) 0f else staggerMillis.toFloat() / totalMillis.toFloat()
    return WaveTiming(totalMillis, waveSpan)
}

/**
 * Slices [text] along grapheme-cluster boundaries into non-overlapping horizontal clips within
 * `[lineLeft, lineRight]`, preserving each real grapheme's [TextWaveSlice.token] while keeping
 * `token = ""` on synthesized gap/ellipsis slices.
 */
internal fun sliceGraphemeBounds(
    text: String,
    lineLeft: Float,
    lineRight: Float,
    charBox: (Int) -> Pair<Float, Float>,
): List<TextWaveSlice> {
    if (text.isEmpty() || lineRight <= lineLeft) return emptyList()

    val iterator = BreakIterator.getCharacterInstance()
    iterator.setText(text)
    val rawBoxes = mutableListOf<Triple<Float, Float, String>>()
    var start = iterator.first()
    var end = iterator.next()
    while (end != BreakIterator.DONE) {
        var gLeft = Float.POSITIVE_INFINITY
        var gRight = Float.NEGATIVE_INFINITY
        for (i in start until end) {
            val (l, r) = charBox(i)
            if (r > l) {
                if (l < gLeft) gLeft = l
                if (r > gRight) gRight = r
            }
        }
        if (gLeft.isFinite() && gRight.isFinite()) {
            val clampedL = gLeft.coerceIn(lineLeft, lineRight)
            val clampedR = gRight.coerceIn(lineLeft, lineRight)
            if (clampedR - clampedL > 0.5f) {
                rawBoxes += Triple(clampedL, clampedR, text.substring(start, end))
            }
        }
        start = end
        end = iterator.next()
    }

    rawBoxes.sortBy { it.first }
    val slices = mutableListOf<TextWaveSlice>()
    var prevRight = lineLeft
    for ((rawL, rawR, token) in rawBoxes) {
        if (rawL - prevRight > 0.5f) {
            slices += TextWaveSlice(prevRight, rawL)
        }
        val l = maxOf(rawL, prevRight)
        if (rawR - l > 0.5f) {
            slices += TextWaveSlice(l, rawR, token)
            prevRight = rawR
        }
    }
    if (lineRight - prevRight > 0.5f) {
        slices += TextWaveSlice(prevRight, lineRight)
    }
    if (slices.isEmpty() && lineRight > lineLeft) {
        slices += TextWaveSlice(lineLeft, lineRight)
    }
    return slices
}

internal fun buildWaveSlices(
    layout: TextLayoutResult,
    text: String,
): List<TextWaveSlice> {
    if (layout.lineCount == 0 || text.isEmpty()) return emptyList()
    val lineLeft = layout.getLineLeft(0)
    val lineRight = layout.getLineRight(0)
    val count = layout.layoutInput.text.length
    return sliceGraphemeBounds(text, lineLeft, lineRight) { idx ->
        if (idx in 0 until count) {
            val box = layout.getBoundingBox(idx)
            box.left to box.right
        } else {
            0f to 0f
        }
    }
}

internal fun diffWaveSlices(
    oldSlices: List<TextWaveSlice>,
    newSlices: List<TextWaveSlice>,
    rtl: Boolean,
): WaveSliceDiff {
    val oldOrdered = if (rtl) oldSlices.sortedByDescending { it.left } else oldSlices.sortedBy { it.left }
    val newOrdered = if (rtl) newSlices.sortedByDescending { it.left } else newSlices.sortedBy { it.left }
    val minLen = minOf(oldOrdered.size, newOrdered.size)

    var prefixLen = 0
    while (prefixLen < minLen) {
        val o = oldOrdered[prefixLen]
        val n = newOrdered[prefixLen]
        if (o.token.isNotEmpty() && o.token == n.token) prefixLen++ else break
    }

    var suffixLen = 0
    while (prefixLen + suffixLen < minLen) {
        val o = oldOrdered[oldOrdered.lastIndex - suffixLen]
        val n = newOrdered[newOrdered.lastIndex - suffixLen]
        if (o.token.isNotEmpty() && o.token == n.token) suffixLen++ else break
    }
    if (prefixLen == 0 && suffixLen == 1 && oldOrdered.size >= 4 && newOrdered.size >= 4) {
        suffixLen = 0
    }

    val matched = ArrayList<Pair<TextWaveSlice, TextWaveSlice>>(prefixLen + suffixLen)
    for (i in 0 until prefixLen) {
        matched += oldOrdered[i] to newOrdered[i]
    }
    for (j in 0 until suffixLen) {
        matched += oldOrdered[oldOrdered.size - suffixLen + j] to newOrdered[newOrdered.size - suffixLen + j]
    }
    val removed = oldOrdered.subList(prefixLen, oldOrdered.size - suffixLen)
    val inserted = newOrdered.subList(prefixLen, newOrdered.size - suffixLen)
    return WaveSliceDiff(matched, removed, inserted)
}

internal fun waveSpringProgress(t: Float): Float {
    val clamped = t.coerceIn(0f, 1f)
    return if (clamped >= 1f) 1f else ((1.0 - (1.0 + 6.2 * clamped) * exp(-6.2 * clamped)) / SPRING_CD_NORM).toFloat()
}

internal fun waveLocalProgress(
    masterProgress: Float,
    normalizedPos: Float,
    waveSpan: Float = 0.38f,
): Float = if (waveSpan <= 0f) {
    masterProgress.coerceIn(0f, 1f)
} else {
    ((masterProgress - normalizedPos * waveSpan) / (1f - waveSpan)).coerceIn(0f, 1f)
}

internal fun waveExitTransform(localT: Float, direction: Int): WaveGlyphTransform {
    val u = (localT / 0.72f).coerceIn(0f, 1f)
    val move = 1f - (1f - u) * (1f - u)
    val alpha = ((1f - u) * (1f - 0.35f * u)).coerceIn(0f, 1f)
    return WaveGlyphTransform(
        alpha = alpha,
        offsetYFactor = direction * move,
        scale = 1f - 0.32f * move,
        blurFraction = (u / 0.65f).coerceIn(0f, 1f),
    )
}

internal fun waveEnterTransform(localT: Float, direction: Int): WaveGlyphTransform {
    val v = ((localT - 0.08f) / 0.92f).coerceIn(0f, 1f)
    if (v <= 0f) return WaveGlyphTransform(0f, -direction.toFloat(), 0.68f, 1f)
    val settle = waveSpringProgress(v)
    val alpha = (v / 0.55f).coerceIn(0f, 1f)
    return WaveGlyphTransform(
        alpha = alpha,
        offsetYFactor = -direction * (1f - settle),
        scale = 0.68f + 0.32f * settle,
        blurFraction = 1f - (v / 0.72f).coerceIn(0f, 1f),
    )
}

internal fun premultiplyArgb(p: Int): Int {
    val a = (p ushr 24) and 0xFF
    if (a == 0) return 0
    if (a == 255) return p
    val r = (((p ushr 16) and 0xFF) * a + 127) / 255
    val g = (((p ushr 8) and 0xFF) * a + 127) / 255
    val b = ((p and 0xFF) * a + 127) / 255
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}

internal fun unpremultiplyArgbInPlace(pixels: IntArray, count: Int = pixels.size) {
    for (i in 0 until count) {
        val p = pixels[i]
        val a = (p ushr 24) and 0xFF
        if (a == 0) {
            pixels[i] = 0
        } else if (a < 255) {
            val halfA = a ushr 1
            val r = ((((p ushr 16) and 0xFF) * 255 + halfA) / a).coerceIn(0, 255)
            val g = ((((p ushr 8) and 0xFF) * 255 + halfA) / a).coerceIn(0, 255)
            val b = (((p and 0xFF) * 255 + halfA) / a).coerceIn(0, 255)
            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}

/**
 * Separable box blur over premultiplied ARGB_8888 pixels with half-window rounding.
 */
internal fun blurPremultipliedArgb(
    pixels: IntArray,
    width: Int,
    height: Int,
    radius: Int,
    passes: Int = 2,
) {
    if (width <= 0 || height <= 0 || radius <= 0 || passes <= 0 || pixels.size < width * height) return
    val tmp = IntArray(width * height)
    val window = radius * 2 + 1
    val halfW = window ushr 1

    repeat(passes) {
        for (y in 0 until height) {
            val row = y * width
            var sumA = 0
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (k in -radius..radius) {
                val p = pixels[row + k.coerceIn(0, width - 1)]
                sumA += (p ushr 24) and 0xFF
                sumR += (p ushr 16) and 0xFF
                sumG += (p ushr 8) and 0xFF
                sumB += p and 0xFF
            }
            for (x in 0 until width) {
                tmp[row + x] = (((sumA + halfW) / window) shl 24) or
                    (((sumR + halfW) / window) shl 16) or
                    (((sumG + halfW) / window) shl 8) or
                    ((sumB + halfW) / window)
                val outIdx = (x - radius).coerceIn(0, width - 1)
                val inIdx = (x + radius + 1).coerceIn(0, width - 1)
                val pOut = pixels[row + outIdx]
                val pIn = pixels[row + inIdx]
                sumA += ((pIn ushr 24) and 0xFF) - ((pOut ushr 24) and 0xFF)
                sumR += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                sumG += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                sumB += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
        for (x in 0 until width) {
            var sumA = 0
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (k in -radius..radius) {
                val p = tmp[k.coerceIn(0, height - 1) * width + x]
                sumA += (p ushr 24) and 0xFF
                sumR += (p ushr 16) and 0xFF
                sumG += (p ushr 8) and 0xFF
                sumB += p and 0xFF
            }
            for (y in 0 until height) {
                pixels[y * width + x] = (((sumA + halfW) / window) shl 24) or
                    (((sumR + halfW) / window) shl 16) or
                    (((sumG + halfW) / window) shl 8) or
                    ((sumB + halfW) / window)
                val outIdx = (y - radius).coerceIn(0, height - 1)
                val inIdx = (y + radius + 1).coerceIn(0, height - 1)
                val pOut = tmp[outIdx * width + x]
                val pIn = tmp[inIdx * width + x]
                sumA += ((pIn ushr 24) and 0xFF) - ((pOut ushr 24) and 0xFF)
                sumR += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                sumG += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                sumB += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
    }
}

/**
 * Blurs an unpremultiplied ARGB_8888 [pixels] array in-place via premultiplied separable box blur.
 */
internal fun blurUnpremultipliedArgb(
    pixels: IntArray,
    width: Int,
    height: Int,
    radius: Int,
    passes: Int = 2,
) {
    if (width <= 0 || height <= 0 || radius <= 0 || passes <= 0 || pixels.size < width * height) return
    val count = width * height
    for (i in 0 until count) {
        pixels[i] = premultiplyArgb(pixels[i])
    }
    blurPremultipliedArgb(pixels, width, height, radius, passes)
    unpremultiplyArgbInPlace(pixels, count)
}

internal fun bakeBlurredText(
    layout: TextLayoutResult,
    color: Color,
    density: Density,
): CachedBlurredText? {
    val textW = layout.size.width
    val textH = layout.size.height
    if (textW <= 0 || textH <= 0) return null
    val maxBlurPx = with(density) { LodyNumericMaxBlur.toPx() }
    val midBlurPx = maxBlurPx * 0.5f
    val padPx = ceil(maxBlurPx * 2f).toInt().coerceAtLeast(2)
    val bmpW = textW + padPx * 2
    val bmpH = textH + padPx * 2
    if (bmpW !in 1..4096 || bmpH !in 1..512) return null

    val fullBitmap = ImageBitmap(bmpW, bmpH, ImageBitmapConfig.Argb8888)
    val canvas = Canvas(fullBitmap)
    canvas.save()
    canvas.translate(padPx.toFloat(), padPx.toFloat())
    layout.multiParagraph.paint(canvas, color = color)
    canvas.restore()

    val fullPixels = IntArray(bmpW * bmpH)
    fullBitmap.readPixels(fullPixels)
    fullBitmap.asAndroidBitmap().recycle()

    val halfW = (bmpW + 1) / 2
    val halfH = (bmpH + 1) / 2
    if (halfW <= 0 || halfH <= 0) return null

    val downsampled = IntArray(halfW * halfH)
    for (hy in 0 until halfH) {
        val y0 = (hy * 2).coerceAtMost(bmpH - 1)
        val y1 = (hy * 2 + 1).coerceAtMost(bmpH - 1)
        for (hx in 0 until halfW) {
            val x0 = (hx * 2).coerceAtMost(bmpW - 1)
            val x1 = (hx * 2 + 1).coerceAtMost(bmpW - 1)
            val p00 = premultiplyArgb(fullPixels[y0 * bmpW + x0])
            val p01 = premultiplyArgb(fullPixels[y0 * bmpW + x1])
            val p10 = premultiplyArgb(fullPixels[y1 * bmpW + x0])
            val p11 = premultiplyArgb(fullPixels[y1 * bmpW + x1])
            val a = (((p00 ushr 24) and 0xFF) + ((p01 ushr 24) and 0xFF) + ((p10 ushr 24) and 0xFF) + ((p11 ushr 24) and 0xFF) + 2) ushr 2
            val r = (((p00 ushr 16) and 0xFF) + ((p01 ushr 16) and 0xFF) + ((p10 ushr 16) and 0xFF) + ((p11 ushr 16) and 0xFF) + 2) ushr 2
            val g = (((p00 ushr 8) and 0xFF) + ((p01 ushr 8) and 0xFF) + ((p10 ushr 8) and 0xFF) + ((p11 ushr 8) and 0xFF) + 2) ushr 2
            val b = ((p00 and 0xFF) + (p01 and 0xFF) + (p10 and 0xFF) + (p11 and 0xFF) + 2) ushr 2
            downsampled[hy * halfW + hx] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    val midPixels = downsampled.copyOf()
    val maxPixels = downsampled.copyOf()
    val midRadius = (midBlurPx * 0.5f).roundToInt().coerceAtLeast(1)
    val maxRadius = (maxBlurPx * 0.5f).roundToInt().coerceAtLeast(2)
    blurPremultipliedArgb(midPixels, halfW, halfH, midRadius, passes = 2)
    blurPremultipliedArgb(maxPixels, halfW, halfH, maxRadius, passes = 3)
    unpremultiplyArgbInPlace(midPixels)
    unpremultiplyArgbInPlace(maxPixels)

    val midBmp = Bitmap.createBitmap(midPixels, halfW, halfH, Bitmap.Config.ARGB_8888).asImageBitmap()
    val maxBmp = Bitmap.createBitmap(maxPixels, halfW, halfH, Bitmap.Config.ARGB_8888).asImageBitmap()
    return CachedBlurredText(padPx, midBmp, maxBmp)
}

internal fun DrawScope.drawMatchedWaveSlices(
    layout: TextLayoutResult,
    matched: List<Pair<TextWaveSlice, TextWaveSlice>>,
    xOffset: Float,
    yOffset: Float,
    color: Color,
    masterProgress: Float,
) {
    if (matched.isEmpty()) return
    val slide = waveSpringProgress(masterProgress)
    val textH = layout.size.height.toFloat()
    val clipPadY = textH * 0.25f
    for ((oldS, newS) in matched) {
        val curLeft = oldS.left + (newS.left - oldS.left) * slide
        val dx = curLeft - newS.left
        withTransform({
            translate(left = xOffset + dx, top = yOffset)
            clipRect(newS.left, -clipPadY, newS.right, textH + clipPadY)
        }) {
            drawText(layout, color = color)
        }
    }
}

/**
 * Draws a pre-measured [layout] (and optional pre-baked [blurred] levels) slice-by-slice along a
 * symmetric reading-order index wave.
 */
internal fun DrawScope.drawNumericTextWaveLayer(
    layout: TextLayoutResult,
    blurred: CachedBlurredText?,
    slices: List<TextWaveSlice>,
    xOffset: Float,
    yOffset: Float,
    color: Color,
    masterProgress: Float,
    entering: Boolean,
    direction: Int,
    maxOffsetPx: Float,
    waveSpan: Float,
    slotIndexOffset: Int = 0,
    totalSlots: Int = slices.size,
) {
    val textH = layout.size.height.toFloat()
    val lineLeft = if (layout.lineCount > 0) layout.getLineLeft(0) else 0f
    val lineRight = if (layout.lineCount > 0) layout.getLineRight(0) else layout.size.width.toFloat()
    val cy = textH * 0.5f
    val pad = blurred?.padPx?.toFloat() ?: (textH * 0.25f)
    val dstW = if (blurred != null) layout.size.width + blurred.padPx * 2 else 0
    val dstH = if (blurred != null) layout.size.height + blurred.padPx * 2 else 0

    for (i in slices.indices) {
        val s = slices[i]
        val slotIdx = slotIndexOffset + i
        val pos = if (totalSlots <= 1) 0f else slotIdx.toFloat() / (totalSlots - 1).toFloat()
        val localT = waveLocalProgress(masterProgress, pos, waveSpan)
        val tr = if (entering) waveEnterTransform(localT, direction) else waveExitTransform(localT, direction)
        if (tr.alpha <= 0.01f) continue
        val cx = (s.left + s.right) * 0.5f
        val clipLeft = if (s.left <= lineLeft + 0.5f) s.left - pad else s.left
        val clipRight = if (s.right >= lineRight - 0.5f) s.right + pad else s.right
        withTransform({
            translate(left = xOffset, top = yOffset + tr.offsetYFactor * maxOffsetPx)
            scale(tr.scale, tr.scale, pivot = Offset(cx, cy))
            clipRect(clipLeft, -pad, clipRight, textH + pad)
        }) {
            when {
                blurred == null || tr.blurFraction <= 0.02f -> {
                    drawText(layout, color = color.copy(alpha = color.alpha * tr.alpha))
                }
                tr.blurFraction < 0.45f -> {
                    val f = tr.blurFraction / 0.45f
                    drawText(layout, color = color.copy(alpha = color.alpha * tr.alpha * (1f - f)))
                    drawImage(
                        image = blurred.midBlur,
                        dstOffset = IntOffset(-blurred.padPx, -blurred.padPx),
                        dstSize = IntSize(dstW, dstH),
                        alpha = tr.alpha * f,
                    )
                }
                else -> {
                    val f = ((tr.blurFraction - 0.45f) / 0.55f).coerceIn(0f, 1f)
                    drawImage(
                        image = blurred.midBlur,
                        dstOffset = IntOffset(-blurred.padPx, -blurred.padPx),
                        dstSize = IntSize(dstW, dstH),
                        alpha = tr.alpha * (1f - f),
                    )
                    drawImage(
                        image = blurred.maxBlur,
                        dstOffset = IntOffset(-blurred.padPx, -blurred.padPx),
                        dstSize = IntSize(dstW, dstH),
                        alpha = tr.alpha * f,
                    )
                }
            }
        }
    }
}

private class NumericWaveHolder(var text: String)

private class ActiveNumericWave(
    val fromText: String,
    val waveSpan: Float,
)

/**
 * Lightweight numeric/label transition aligned with iOS `.contentTransition(.numericText())`:
 * renders a plain [Text] at rest with zero extra drawing cost, and animates changed grapheme
 * clusters with a staggered blur/scale/slide wave while matched prefix/suffix clusters glide.
 */
@Composable
fun LodyNumericText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    direction: Int = 1,
    animateKey: Any = text,
) {
    val animationsEnabled = lodyAnimationsEnabled()
    val latestText = remember { NumericWaveHolder(text) }
    var settledKey by remember { mutableStateOf(animateKey) }
    var activeWave by remember { mutableStateOf<ActiveNumericWave?>(null) }
    val waveProgress = remember { Animatable(1f) }

    val currentWave = activeWave
    val stateChanged = animateKey != settledKey
    val pending = stateChanged && animationsEnabled
    val isAnimating = animationsEnabled && (pending || currentWave != null)

    SideEffect {
        if (!stateChanged) {
            latestText.text = text
        }
    }

    LaunchedEffect(animateKey, animationsEnabled) {
        if (!animationsEnabled) {
            settledKey = animateKey
            activeWave = null
            waveProgress.snapTo(1f)
            return@LaunchedEffect
        }
        if (animateKey != settledKey) {
            val from = latestText.text
            latestText.text = text
            val timing = computeWaveTiming(countChangedGraphemes(from, text))
            val wave = ActiveNumericWave(from, timing.waveSpan)
            waveProgress.snapTo(0f)
            settledKey = animateKey
            activeWave = wave
            try {
                waveProgress.animateTo(1f, tween(timing.durationMillis, easing = LinearEasing))
            } finally {
                if (activeWave === wave) activeWave = null
            }
        } else if (activeWave != null) {
            waveProgress.snapTo(1f)
            activeWave = null
        }
    }

    if (!isAnimating) {
        Text(
            text = text,
            modifier = modifier,
            style = style,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        return
    }

    val resolvedColor = color.takeOrElse { style.color.takeOrElse { LocalContentColor.current } }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val fromText = if (pending) latestText.text else (currentWave?.fromText ?: latestText.text)
    val currText = text
    val pendingState = rememberUpdatedState(pending)
    val waveSpan = if (pending) {
        computeWaveTiming(countChangedGraphemes(fromText, currText)).waveSpan
    } else {
        currentWave?.waveSpan ?: 0f
    }

    Box(
        modifier = modifier
            .clipToBounds()
            .semantics { this.text = AnnotatedString(currText) },
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = fromText.ifEmpty { " " },
            style = style,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .clearAndSetSemantics {}
                .wrapContentHeight(Alignment.CenterVertically)
                .alpha(0f),
        )
        Text(
            text = currText.ifEmpty { " " },
            style = style,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .clearAndSetSemantics {}
                .wrapContentHeight(Alignment.CenterVertically)
                .alpha(0f),
        )
        Spacer(
            Modifier
                .matchParentSize()
                .drawWithCache {
                    val w = size.width.toInt().coerceAtLeast(1)
                    val constraints = Constraints(minWidth = w, maxWidth = w)
                    val prevLayout = if (fromText.isNotEmpty()) {
                        textMeasurer.measure(AnnotatedString(fromText), style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, constraints = constraints)
                    } else null
                    val currLayout = if (currText.isNotEmpty()) {
                        textMeasurer.measure(AnnotatedString(currText), style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, constraints = constraints)
                    } else null
                    val prevSlices = prevLayout?.let { buildWaveSlices(it, fromText) }.orEmpty()
                    val currSlices = currLayout?.let { buildWaveSlices(it, currText) }.orEmpty()
                    val diff = diffWaveSlices(prevSlices, currSlices, rtl)
                    val prevBlurred = prevLayout?.takeIf { diff.removed.isNotEmpty() }?.let { bakeBlurredText(it, resolvedColor, density) }
                    val currBlurred = currLayout?.takeIf { diff.inserted.isNotEmpty() }?.let { bakeBlurredText(it, resolvedColor, density) }
                    val prevY = if (prevLayout != null) (size.height - prevLayout.size.height) * 0.5f else 0f
                    val currY = if (currLayout != null) (size.height - currLayout.size.height) * 0.5f else 0f
                    onDrawBehind {
                        val master = if (pendingState.value) 0f else waveProgress.value
                        if (currLayout != null && diff.matched.isNotEmpty()) {
                            drawMatchedWaveSlices(
                                layout = currLayout,
                                matched = diff.matched,
                                xOffset = 0f,
                                yOffset = currY,
                                color = resolvedColor,
                                masterProgress = master,
                            )
                        }
                        if (prevLayout != null && diff.removed.isNotEmpty()) {
                            drawNumericTextWaveLayer(
                                layout = prevLayout,
                                blurred = prevBlurred,
                                slices = diff.removed,
                                xOffset = 0f,
                                yOffset = prevY,
                                color = resolvedColor,
                                masterProgress = master,
                                entering = false,
                                direction = direction,
                                maxOffsetPx = prevLayout.size.height * 0.45f,
                                waveSpan = waveSpan,
                            )
                        }
                        if (currLayout != null && diff.inserted.isNotEmpty()) {
                            drawNumericTextWaveLayer(
                                layout = currLayout,
                                blurred = currBlurred,
                                slices = diff.inserted,
                                xOffset = 0f,
                                yOffset = currY,
                                color = resolvedColor,
                                masterProgress = master,
                                entering = true,
                                direction = direction,
                                maxOffsetPx = currLayout.size.height * 0.45f,
                                waveSpan = waveSpan,
                            )
                        }
                    }
                },
        )
    }
}
