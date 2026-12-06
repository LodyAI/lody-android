package app.lody.android.designsystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LodyScrollbarGeometryTest {
    @Test
    fun scrollStateReturnsNullWhenNotScrollable() {
        assertNull(
            LodyScrollbarGeometry.forScrollState(
                valuePx = 0,
                maxValuePx = 0,
                viewportPx = 500f,
                trackStartPx = 0f,
                trackEndPx = 500f,
                minThumbPx = 40f,
            ),
        )
    }

    @Test
    fun scrollStateTracksStartMiddleAndEndWithinTrackBounds() {
        val top = LodyScrollbarGeometry.forScrollState(0, 1000, 500f, 20f, 420f, 40f)
        val mid = LodyScrollbarGeometry.forScrollState(500, 1000, 500f, 20f, 420f, 40f)
        val end = LodyScrollbarGeometry.forScrollState(1000, 1000, 500f, 20f, 420f, 40f)
        assertNotNull(top)
        assertNotNull(mid)
        assertNotNull(end)
        assertEquals(20f, top!!.offsetPx, 0.01f)
        assertEquals(420f, end!!.offsetPx + end.lengthPx, 0.01f)
        assertEquals((top.offsetPx + end.offsetPx) / 2f, mid!!.offsetPx, 0.01f)
    }

    @Test
    fun lazyListReturnsNullWhenContentFitsAndClampsAtEdges() {
        assertNull(
            LodyScrollbarGeometry.forLazyList(
                firstIndex = 0,
                firstOffsetPx = 0,
                visibleItemsCount = 3,
                totalItemsCount = 3,
                averageVisibleItemSizePx = 100f,
                viewportPx = 500f,
                trackStartPx = 10f,
                trackEndPx = 490f,
                minThumbPx = 30f,
                canScrollBackward = false,
                canScrollForward = false,
            ),
        )
        val top = LodyScrollbarGeometry.forLazyList(
            firstIndex = 0,
            firstOffsetPx = 0,
            visibleItemsCount = 5,
            totalItemsCount = 50,
            averageVisibleItemSizePx = 100f,
            viewportPx = 500f,
            trackStartPx = 10f,
            trackEndPx = 490f,
            minThumbPx = 30f,
            canScrollBackward = false,
            canScrollForward = true,
        )!!
        assertEquals(10f, top.offsetPx, 0.01f)
        val bottom = LodyScrollbarGeometry.forLazyList(
            firstIndex = 45,
            firstOffsetPx = 0,
            visibleItemsCount = 5,
            totalItemsCount = 50,
            averageVisibleItemSizePx = 100f,
            viewportPx = 500f,
            trackStartPx = 10f,
            trackEndPx = 490f,
            minThumbPx = 30f,
            canScrollBackward = true,
            canScrollForward = false,
        )!!
        assertEquals(490f, bottom.offsetPx + bottom.lengthPx, 0.01f)
    }

    @Test
    fun lazyListInvertsThumbProgressWhenReverseLayoutIsTrue() {
        val atBottom = LodyScrollbarGeometry.forLazyList(
            firstIndex = 0,
            firstOffsetPx = 0,
            visibleItemsCount = 5,
            totalItemsCount = 50,
            averageVisibleItemSizePx = 100f,
            viewportPx = 500f,
            trackStartPx = 10f,
            trackEndPx = 490f,
            minThumbPx = 30f,
            canScrollBackward = false,
            canScrollForward = true,
            reverseLayout = true,
        )!!
        assertEquals(490f, atBottom.offsetPx + atBottom.lengthPx, 0.01f)
        val atTop = LodyScrollbarGeometry.forLazyList(
            firstIndex = 45,
            firstOffsetPx = 0,
            visibleItemsCount = 5,
            totalItemsCount = 50,
            averageVisibleItemSizePx = 100f,
            viewportPx = 500f,
            trackStartPx = 10f,
            trackEndPx = 490f,
            minThumbPx = 30f,
            canScrollBackward = true,
            canScrollForward = false,
            reverseLayout = true,
        )!!
        assertEquals(10f, atTop.offsetPx, 0.01f)
    }
}
