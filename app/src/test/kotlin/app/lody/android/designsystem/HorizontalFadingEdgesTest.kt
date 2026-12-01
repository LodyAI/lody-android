package app.lody.android.designsystem

import org.junit.Assert.assertEquals
import org.junit.Test

class HorizontalFadingEdgesTest {
    @Test
    fun noFadeWhenTextFitsOrLayoutPendingOrInvalidBounds() {
        assertEquals(HorizontalFadingEdges(0f, 0f), horizontalFadingEdges(0, 0, 300f, 72f))
        assertEquals(HorizontalFadingEdges(0f, 0f), horizontalFadingEdges(0, Int.MAX_VALUE, 300f, 72f))
        assertEquals(HorizontalFadingEdges(0f, 0f), horizontalFadingEdges(0, 200, 0f, 72f))
        assertEquals(HorizontalFadingEdges(0f, 0f), horizontalFadingEdges(0, 200, 300f, 0f))
    }

    @Test
    fun ltrEdgesRampSmoothlyAcrossScrollRange() {
        assertEquals(HorizontalFadingEdges(0f, 72f), horizontalFadingEdges(0, 200, 300f, 72f))
        assertEquals(HorizontalFadingEdges(20f, 72f), horizontalFadingEdges(20, 200, 300f, 72f))
        assertEquals(HorizontalFadingEdges(72f, 72f), horizontalFadingEdges(100, 200, 300f, 72f))
        assertEquals(HorizontalFadingEdges(72f, 15f), horizontalFadingEdges(185, 200, 300f, 72f))
        assertEquals(HorizontalFadingEdges(72f, 0f), horizontalFadingEdges(200, 200, 300f, 72f))
    }

    @Test
    fun capsFadeToHalfViewportAndClampsScrollOffset() {
        assertEquals(HorizontalFadingEdges(0f, 30f), horizontalFadingEdges(0, 200, 60f, 72f))
        assertEquals(HorizontalFadingEdges(10f, 30f), horizontalFadingEdges(10, 200, 60f, 72f))
        assertEquals(HorizontalFadingEdges(30f, 30f), horizontalFadingEdges(100, 200, 60f, 72f))
        assertEquals(HorizontalFadingEdges(30f, 0f), horizontalFadingEdges(200, 200, 60f, 72f))
        assertEquals(HorizontalFadingEdges(0f, 72f), horizontalFadingEdges(-10, 200, 300f, 72f))
        assertEquals(HorizontalFadingEdges(72f, 0f), horizontalFadingEdges(250, 200, 300f, 72f))
    }

    @Test
    fun rtlMirrorsStartAndEndEdgesToPhysicalSides() {
        assertEquals(HorizontalFadingEdges(72f, 0f), horizontalFadingEdges(0, 200, 300f, 72f, isRtl = true))
        assertEquals(HorizontalFadingEdges(72f, 20f), horizontalFadingEdges(20, 200, 300f, 72f, isRtl = true))
        assertEquals(HorizontalFadingEdges(72f, 72f), horizontalFadingEdges(100, 200, 300f, 72f, isRtl = true))
        assertEquals(HorizontalFadingEdges(15f, 72f), horizontalFadingEdges(185, 200, 300f, 72f, isRtl = true))
        assertEquals(HorizontalFadingEdges(0f, 72f), horizontalFadingEdges(200, 200, 300f, 72f, isRtl = true))
        assertEquals(HorizontalFadingEdges(30f, 0f), horizontalFadingEdges(0, 200, 60f, 72f, isRtl = true))
        assertEquals(HorizontalFadingEdges(30f, 10f), horizontalFadingEdges(10, 200, 60f, 72f, isRtl = true))
        assertEquals(HorizontalFadingEdges(30f, 30f), horizontalFadingEdges(100, 200, 60f, 72f, isRtl = true))
        assertEquals(HorizontalFadingEdges(0f, 30f), horizontalFadingEdges(200, 200, 60f, 72f, isRtl = true))
    }

    @Test
    fun supportsFractionalViewportAndFadeWidths() {
        val edges = horizontalFadingEdges(100, 200, 55.5f, 36.25f)
        assertEquals(27.75f, edges.leftPx, 1e-4f)
        assertEquals(27.75f, edges.rightPx, 1e-4f)
    }
}
