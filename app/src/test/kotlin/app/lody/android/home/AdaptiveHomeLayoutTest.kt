package app.lody.android.home

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveHomeLayoutTest {

    @Test
    fun compactCoverScreenAndZeroBoundsUseSinglePane() {
        val phone = resolveAdaptiveHomeLayout(widthDp = 412.dp, heightDp = 915.dp)
        assertEquals(HomeLayoutMode.Compact, phone.mode)
        assertFalse(phone.isRegular)
        assertFalse(phone.showsSideBySide)

        val cover = resolveAdaptiveHomeLayout(widthDp = 360.dp, heightDp = 820.dp)
        assertEquals(HomeLayoutMode.Compact, cover.mode)

        val zero = resolveAdaptiveHomeLayout(widthDp = 0.dp, heightDp = 0.dp)
        assertEquals(HomeLayoutMode.Compact, zero.mode)
    }

    @Test
    fun standardLandscapePhoneWithCompactHeightStaysCompact() {
        val landscapePhone = resolveAdaptiveHomeLayout(widthDp = 915.dp, heightDp = 412.dp)
        assertEquals(HomeLayoutMode.Compact, landscapePhone.mode)
        assertFalse(landscapePhone.isRegular)
    }

    @Test
    fun narrowPortraitRegularWindowUsesTallOverlayMode() {
        val splitWindow = resolveAdaptiveHomeLayout(widthDp = 640.dp, heightDp = 960.dp)
        assertEquals(HomeLayoutMode.Tall, splitWindow.mode)
        assertTrue(splitWindow.isRegular)
        assertFalse(splitWindow.showsSideBySide)
        assertEquals(AdaptiveHomeLayout.OverlayDrawerWidth, splitWindow.sidebarWidthDp)
    }

    @Test
    fun unfoldedFoldablePortraitAndLandscapeUseWideSplit() {
        // Galaxy Z Fold / Pixel 9 Pro Fold unfolded portrait
        val zFoldPortrait = resolveAdaptiveHomeLayout(widthDp = 690.dp, heightDp = 800.dp)
        assertEquals(HomeLayoutMode.Wide, zFoldPortrait.mode)
        assertEquals(AdaptiveHomeLayout.FoldableSidebarWidth, zFoldPortrait.sidebarWidthDp)
        assertTrue(zFoldPortrait.showsSideBySide)

        val pixelFoldPortrait = resolveAdaptiveHomeLayout(widthDp = 760.dp, heightDp = 790.dp)
        assertEquals(HomeLayoutMode.Wide, pixelFoldPortrait.mode)
        assertEquals(AdaptiveHomeLayout.FoldableSidebarWidth, pixelFoldPortrait.sidebarWidthDp)

        // Flat non-separating vertical hinge must stay Wide (book alone follows a separating fold).
        val flatHinge = HingeFeature(
            orientation = HingeOrientation.Vertical,
            isSeparating = false,
            isHalfOpened = false,
            occludesContent = false,
            leftDp = 380.dp,
            topDp = 0.dp,
            rightDp = 380.dp,
            bottomDp = 790.dp,
        )
        assertEquals(HomeLayoutMode.Wide, resolveAdaptiveHomeLayout(760.dp, 790.dp, flatHinge).mode)

        // Landscape tablet and extra-large desktop
        val tablet = resolveAdaptiveHomeLayout(widthDp = 1280.dp, heightDp = 800.dp)
        assertEquals(HomeLayoutMode.Wide, tablet.mode)
        assertEquals(AdaptiveHomeLayout.TabletSidebarWidth, tablet.sidebarWidthDp)
    }

    @Test
    fun verticalSeparatingHingeActivatesBookPostureWithHingeGeometry() {
        val hinge = HingeFeature(
            orientation = HingeOrientation.Vertical,
            isSeparating = true,
            isHalfOpened = true,
            occludesContent = false,
            leftDp = 410.dp,
            topDp = 0.dp,
            rightDp = 430.dp,
            bottomDp = 760.dp,
        )
        val layout = resolveAdaptiveHomeLayout(widthDp = 840.dp, heightDp = 760.dp, hinge = hinge)
        assertEquals(HomeLayoutMode.Book, layout.mode)
        assertEquals(410.dp, layout.hingeLeadingDp)
        assertEquals(20.dp, layout.hingeGapDp)
        assertEquals(410.dp, layout.sidebarWidthDp)
        assertTrue(layout.showsSideBySide)
    }

    @Test
    fun narrowVerticalHingeDoesNotForceCrampedBookPanes() {
        val narrowHinge = HingeFeature(
            orientation = HingeOrientation.Vertical,
            isSeparating = true,
            isHalfOpened = true,
            occludesContent = false,
            leftDp = 220.dp,
            topDp = 0.dp,
            rightDp = 240.dp,
            bottomDp = 700.dp,
        )
        val layout = resolveAdaptiveHomeLayout(widthDp = 460.dp, heightDp = 700.dp, hinge = narrowHinge)
        assertEquals(HomeLayoutMode.Compact, layout.mode)
    }

    @Test
    fun horizontalSeparatingHingeActivatesTabletopPosture() {
        val hinge = HingeFeature(
            orientation = HingeOrientation.Horizontal,
            isSeparating = true,
            isHalfOpened = true,
            occludesContent = false,
            leftDp = 0.dp,
            topDp = 340.dp,
            rightDp = 840.dp,
            bottomDp = 356.dp,
        )
        val layout = resolveAdaptiveHomeLayout(widthDp = 840.dp, heightDp = 680.dp, hinge = hinge)
        assertEquals(HomeLayoutMode.Tabletop, layout.mode)
        assertTrue(layout.isTabletop)
        assertFalse(layout.isRegular)
        assertEquals(340.dp, layout.hingeLeadingDp)
        assertEquals(16.dp, layout.hingeGapDp)

        // Clamshell / flip phone in tabletop posture (412x874) also activates Tabletop
        val flipHinge = HingeFeature(
            orientation = HingeOrientation.Horizontal,
            isSeparating = true,
            isHalfOpened = true,
            occludesContent = false,
            leftDp = 0.dp,
            topDp = 430.dp,
            rightDp = 412.dp,
            bottomDp = 444.dp,
        )
        val flipLayout = resolveAdaptiveHomeLayout(widthDp = 412.dp, heightDp = 874.dp, hinge = flipHinge)
        assertEquals(HomeLayoutMode.Tabletop, flipLayout.mode)
    }

    @Test
    fun thresholdBoundariesMatchSpec() {
        assertEquals(HomeLayoutMode.Compact, resolveAdaptiveHomeLayout(599.dp, 800.dp).mode)
        assertEquals(HomeLayoutMode.Compact, resolveAdaptiveHomeLayout(800.dp, 479.dp).mode)
        assertEquals(HomeLayoutMode.Tall, resolveAdaptiveHomeLayout(600.dp, 800.dp).mode)
        assertEquals(HomeLayoutMode.Tall, resolveAdaptiveHomeLayout(679.dp, 800.dp).mode)
        assertEquals(HomeLayoutMode.Wide, resolveAdaptiveHomeLayout(600.dp, 500.dp).mode)

        val foldableEdge = resolveAdaptiveHomeLayout(680.dp, 800.dp)
        assertEquals(HomeLayoutMode.Wide, foldableEdge.mode)
        assertEquals(AdaptiveHomeLayout.FoldableSidebarWidth, foldableEdge.sidebarWidthDp)

        val tabletEdge = resolveAdaptiveHomeLayout(800.dp, 800.dp)
        assertEquals(HomeLayoutMode.Wide, tabletEdge.mode)
        assertEquals(AdaptiveHomeLayout.TabletSidebarWidth, tabletEdge.sidebarWidthDp)


        // Landscape 600..679dp is Wide (sidebar + detail), unlike the Tall portrait band
        val narrowLandscape = resolveAdaptiveHomeLayout(640.dp, 500.dp)
        assertEquals(HomeLayoutMode.Wide, narrowLandscape.mode)
        assertTrue(narrowLandscape.showsSideBySide)
    }

    @Test
    fun hingeEdgeCasesFallBackToSizeClasses() {
        // Non-separating horizontal hinge must not trigger Tabletop
        val flatHorizontal = HingeFeature(
            orientation = HingeOrientation.Horizontal,
            isSeparating = false,
            isHalfOpened = false,
            occludesContent = false,
            leftDp = 0.dp,
            topDp = 380.dp,
            rightDp = 760.dp,
            bottomDp = 380.dp,
        )
        assertEquals(HomeLayoutMode.Wide, resolveAdaptiveHomeLayout(760.dp, 760.dp, flatHorizontal).mode)

        // Horizontal hinge with a pane < 200dp must not trigger cramped Tabletop
        val crampedTabletop = HingeFeature(
            orientation = HingeOrientation.Horizontal,
            isSeparating = true,
            isHalfOpened = true,
            occludesContent = false,
            leftDp = 0.dp,
            topDp = 180.dp,
            rightDp = 840.dp,
            bottomDp = 196.dp,
        )
        assertEquals(HomeLayoutMode.Wide, resolveAdaptiveHomeLayout(840.dp, 680.dp, crampedTabletop).mode)

        // Vertical separating hinge with compact height (< 480dp) stays Compact
        val shortBook = HingeFeature(
            orientation = HingeOrientation.Vertical,
            isSeparating = true,
            isHalfOpened = true,
            occludesContent = false,
            leftDp = 400.dp,
            topDp = 0.dp,
            rightDp = 416.dp,
            bottomDp = 440.dp,
        )
        assertEquals(HomeLayoutMode.Compact, resolveAdaptiveHomeLayout(816.dp, 440.dp, shortBook).mode)

        // Out-of-bounds hinge (negative trailing half) falls back cleanly instead of Book
        val outOfBoundsHinge = HingeFeature(
            orientation = HingeOrientation.Vertical,
            isSeparating = true,
            isHalfOpened = true,
            occludesContent = false,
            leftDp = 700.dp,
            topDp = 0.dp,
            rightDp = 900.dp,
            bottomDp = 760.dp,
        )
        assertEquals(HomeLayoutMode.Wide, resolveAdaptiveHomeLayout(840.dp, 760.dp, outOfBoundsHinge).mode)
    }

    @Test
    fun occludingVerticalHingeKeepsBookGapAsHingeWidth() {
        // Dual-screen devices report a full-occlusion separating hinge even when flat.
        val dualScreen = HingeFeature(
            orientation = HingeOrientation.Vertical,
            isSeparating = true,
            isHalfOpened = false,
            occludesContent = true,
            leftDp = 540.dp,
            topDp = 0.dp,
            rightDp = 566.dp,
            bottomDp = 720.dp,
        )
        val layout = resolveAdaptiveHomeLayout(1106.dp, 720.dp, dualScreen)
        assertEquals(HomeLayoutMode.Book, layout.mode)
        assertEquals(540.dp, layout.hingeLeadingDp)
        assertEquals(26.dp, layout.hingeGapDp)
    }
}
