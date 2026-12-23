package app.lody.android.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LodyInlineTextPillsTest {

    @Test
    fun verticalBoundsCenterAroundBaselineForAsymmetricInterMetrics22sp() {
        // Inter 16sp/22sp at 1x density: ascent ~15.5, descent ~3.86, leading 2.64 split 1.32 top/bottom.
        val lineTop = 0f
        val lineBottom = 22f
        val baseline = 16.82f
        val fontSizePx = 16f
        val verticalPadPx = maxOf(2f, fontSizePx * 0.14f) // 2.24f

        val (top, bottom) = computeInlinePillVerticalBounds(
            lineTop = lineTop,
            lineBottom = lineBottom,
            baseline = baseline,
            fontSizePx = fontSizePx,
            verticalPadPx = verticalPadPx,
        )

        val height = bottom - top
        assertTrue("Expected top > 1.5f, was $top", top > 1.5f)
        assertTrue("Expected bottom <= lineBottom, was $bottom", bottom <= lineBottom)
        assertTrue("Expected height in 19.5..20.8dp for 22sp body, was $height", height in 19.5f..20.8f)
    }

    @Test
    fun verticalBoundsLeaveBreathingRoomForReading25spAndInlineCode088Em() {
        // Reading 16sp/25sp: leading 5.64 split 2.82 top/bottom.
        val lineTop = 10f
        val lineBottom = 35f
        val baseline = 28.32f
        val readingFontPx = 16f
        val readingPad = maxOf(2f, readingFontPx * 0.14f)

        val (readTop, readBottom) = computeInlinePillVerticalBounds(
            lineTop = lineTop,
            lineBottom = lineBottom,
            baseline = baseline,
            fontSizePx = readingFontPx,
            verticalPadPx = readingPad,
        )
        assertTrue(readTop > lineTop + 2f)
        assertTrue(readBottom < lineBottom)
        assertTrue(readBottom - baseline > 4.5f)

        // Inline code 0.88.em (14.08sp) on the same 25sp line has a tighter vertical pill.
        val codeFontPx = 16f * 0.88f
        val codePad = maxOf(2f, codeFontPx * 0.14f)
        val (codeTop, codeBottom) = computeInlinePillVerticalBounds(
            lineTop = lineTop,
            lineBottom = lineBottom,
            baseline = baseline,
            fontSizePx = codeFontPx,
            verticalPadPx = codePad,
        )
        assertTrue(codeTop > readTop)
        assertTrue(codeBottom < readBottom)
    }

    @Test
    fun adjacentLinesNeverOverlapVertically() {
        val line0 = computeInlinePillVerticalBounds(
            lineTop = 0f,
            lineBottom = 22f,
            baseline = 16.82f,
            fontSizePx = 16f,
            verticalPadPx = 2.24f,
        )
        val line1 = computeInlinePillVerticalBounds(
            lineTop = 22f,
            lineBottom = 44f,
            baseline = 38.82f,
            fontSizePx = 16f,
            verticalPadPx = 2.24f,
        )
        assertTrue("Line 0 bottom (${line0.second}) must not exceed Line 1 top (${line1.first})", line0.second <= line1.first)
    }

    @Test
    fun computeRectForLineHandlesRtlAndEmptyOrCollapsedBoxes() {
        // RTL: lineLeft > lineRight should still normalize with minOf/maxOf and apply horizontalPad.
        val rtlRect = computeInlinePillRectForLine(
            lineLeft = 120f,
            lineRight = 40f,
            lineTop = 0f,
            lineBottom = 25f,
            baseline = 18.32f,
            fontSizePx = 16f,
            horizontalPadPx = 3f,
            verticalPadPx = 2f,
            maxCornerRadiusPx = 6f,
        )
        assertNotNull(rtlRect)
        assertEquals(37f, rtlRect!!.left, 0.01f)
        assertEquals(123f, rtlRect.right, 0.01f)
        assertEquals(6f, rtlRect.cornerRadius, 0.01f)

        // Empty range (left == right) returns null.
        assertNull(
            computeInlinePillRectForLine(
                lineLeft = 50f,
                lineRight = 50f,
                lineTop = 0f,
                lineBottom = 25f,
                baseline = 18.32f,
                fontSizePx = 16f,
                horizontalPadPx = 3f,
                verticalPadPx = 2f,
                maxCornerRadiusPx = 6f,
            ),
        )

        // Collapsed line height (lineBottom <= lineTop) returns null.
        assertNull(
            computeInlinePillRectForLine(
                lineLeft = 10f,
                lineRight = 50f,
                lineTop = 20f,
                lineBottom = 20f,
                baseline = 20f,
                fontSizePx = 16f,
                horizontalPadPx = 3f,
                verticalPadPx = 2f,
                maxCornerRadiusPx = 6f,
            ),
        )
    }

    @Test
    fun annotatedStringEncodingAndExtractionRoundTripsCompactPresets() {
        val refStyle = LodyInlinePillStyles.reference(fill = Color(0x33007AFF))
        val codeStyle = LodyInlinePillStyles.inlineCode(fill = Color(0x22888888))
        val badgeStyle = LodyInlinePillStyles.inlineBadge(fill = Color(0x4434C759))

        val annotated = buildAnnotatedString {
            append("Hello ")
            withInlinePill(SpanStyle(color = Color.Blue, background = Color.Red), refStyle) {
                append("@alice")
            }
            append(" ")
            withInlinePill(SpanStyle(color = Color.Black), codeStyle) {
                append("foo()")
            }
            append(" ")
            withInlinePill(SpanStyle(color = Color.Green), badgeStyle) {
                append("Live")
            }
        }

        // `withInlinePill` must strip SpanStyle.background so native rectangular BackgroundColorSpan is never used.
        assertTrue(annotated.spanStyles.none { it.item.background != Color.Unspecified })

        val extracted = extractInlinePillRanges(annotated)
        assertEquals(3, extracted.size)

        assertEquals(6, extracted[0].start)
        assertEquals(12, extracted[0].end)
        assertEquals(refStyle, extracted[0].style)

        assertEquals(13, extracted[1].start)
        assertEquals(18, extracted[1].end)
        assertEquals(codeStyle, extracted[1].style)

        assertEquals(19, extracted[2].start)
        assertEquals(23, extracted[2].end)
        assertEquals(badgeStyle, extracted[2].style)
        assertEquals(2.dp, extracted[2].style.horizontalPad)
    }
}
