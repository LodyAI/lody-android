package app.lody.android.home

import android.graphics.Rect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HingeFeatureConversionTest {

    private class FakeFold(
        override val bounds: Rect,
        override val orientation: FoldingFeature.Orientation,
        override val state: FoldingFeature.State,
        override val isSeparating: Boolean,
        override val occlusionType: FoldingFeature.OcclusionType,
    ) : FoldingFeature

    @Test
    fun halfOpenedVerticalFoldConvertsPixelBoundsToDp() {
        val fold = FakeFold(
            bounds = Rect(1000, 0, 1000, 2000),
            orientation = FoldingFeature.Orientation.VERTICAL,
            state = FoldingFeature.State.HALF_OPENED,
            isSeparating = true,
            occlusionType = FoldingFeature.OcclusionType.NONE,
        )
        val hinge = fold.toHingeFeature(Density(2.5f))
        assertEquals(HingeOrientation.Vertical, hinge.orientation)
        assertTrue(hinge.isSeparating)
        assertTrue(hinge.isHalfOpened)
        assertFalse(hinge.occludesContent)
        assertEquals(400.dp, hinge.leftDp)
        assertEquals(400.dp, hinge.rightDp)
        assertEquals(800.dp, hinge.bottomDp)
        assertEquals(0.dp, hinge.widthDp)

        val layout = resolveAdaptiveHomeLayout(800.dp, 800.dp, hinge)
        assertEquals(HomeLayoutMode.Book, layout.mode)
        assertEquals(400.dp, layout.hingeLeadingDp)
    }

    @Test
    fun flatHorizontalOccludingFoldMapsOcclusionAndOrientation() {
        val fold = FakeFold(
            bounds = Rect(0, 900, 1200, 960),
            orientation = FoldingFeature.Orientation.HORIZONTAL,
            state = FoldingFeature.State.FLAT,
            isSeparating = true,
            occlusionType = FoldingFeature.OcclusionType.FULL,
        )
        val hinge = fold.toHingeFeature(Density(3f))
        assertEquals(HingeOrientation.Horizontal, hinge.orientation)
        assertFalse(hinge.isHalfOpened)
        assertTrue(hinge.occludesContent)
        assertEquals(300.dp, hinge.topDp)
        assertEquals(20.dp, hinge.heightDp)
    }
}
