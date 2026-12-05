package app.lody.android.designsystem

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LodyMenusTest {
    private data class SettledMenu(
        val windowOffset: IntOffset,
        val popupSize: IntSize,
        val room: MenuRoomPx,
        val panelBounds: IntRect,
        val origin: TransformOrigin,
        val roomUpdates: Int,
    )

    /**
     * Simulates the `LodyDropdownMenu` layout + `PopupLayout` positioning loop, plus Android's
     * `WindowManager` clamping of non-`NO_LIMITS` popup windows into [visibleBounds].
     */
    private fun settle(
        anchor: IntRect,
        panelSize: IntSize,
        visibleBounds: IntRect,
        density: Density = Density(1f),
        offset: DpOffset = DpOffset.Zero,
        topAligned: Boolean = false,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ): SettledMenu {
        val windowSize = IntSize(visibleBounds.width, visibleBounds.height)
        var targetRoom = MenuRoomPx.Zero
        var roomUpdates = 0
        var origin = TransformOrigin.Center
        val position = GlassMenuPosition(
            offset = offset,
            maxRoom = MenuRoom,
            density = density,
            topAligned = topAligned,
            visibleBounds = { visibleBounds },
            onOrigin = { origin = it },
            onRoom = {
                targetRoom = it
                roomUpdates++
            },
        )
        var windowOffset = IntOffset.Zero
        var popupSize = IntSize.Zero
        repeat(4) {
            val applied = targetRoom
            position.appliedRoom = applied
            val measuredPanel = IntSize(
                width = panelSize.width.coerceAtMost((windowSize.width - applied.horizontal).coerceAtLeast(0)),
                height = panelSize.height.coerceAtMost((windowSize.height - applied.vertical).coerceAtLeast(0)),
            )
            popupSize = IntSize(measuredPanel.width + applied.horizontal, measuredPanel.height + applied.vertical)
            windowOffset = position.calculatePosition(anchor, windowSize, layoutDirection, popupSize)
            if (targetRoom == applied) {
                val clampedX = windowOffset.x.coerceIn(
                    visibleBounds.left,
                    (visibleBounds.right - popupSize.width).coerceAtLeast(visibleBounds.left),
                )
                val clampedY = windowOffset.y.coerceIn(
                    visibleBounds.top,
                    (visibleBounds.bottom - popupSize.height).coerceAtLeast(visibleBounds.top),
                )
                assertEquals("Popup window X must not be clamped by WindowManager", windowOffset.x, clampedX)
                assertEquals("Popup window Y must not be clamped by WindowManager", windowOffset.y, clampedY)
                val panelLeft = clampedX + applied.left
                val panelTop = clampedY + applied.top
                return SettledMenu(
                    windowOffset = windowOffset,
                    popupSize = popupSize,
                    room = applied,
                    panelBounds = IntRect(panelLeft, panelTop, panelLeft + measuredPanel.width, panelTop + measuredPanel.height),
                    origin = origin,
                    roomUpdates = roomUpdates,
                )
            }
        }
        error("GlassMenuPosition did not converge (targetRoom=$targetRoom, applied=${position.appliedRoom})")
    }

    @Test
    fun leftEdgeAnchorAlignsFlushWithoutWindowManagerClamp() {
        // Matches a 1080x2400 screen at 2.8125x (384 dp wide) with a 16 dp left margin and 320 dp menu.
        val density = Density(2.8125f)
        val anchor = with(density) { IntRect(16.dp.roundToPx(), 740.dp.roundToPx(), 200.dp.roundToPx(), 776.dp.roundToPx()) }
        val panel = with(density) { IntSize(320.dp.roundToPx(), 180.dp.roundToPx()) }
        val visible = IntRect(0, 112, 1080, 2332)

        val result = settle(anchor, panel, visible, density)

        assertEquals(anchor.left, result.panelBounds.left)
        assertEquals(panel.width, result.panelBounds.width)
        assertEquals(0, result.windowOffset.x)
        assertEquals(anchor.left, result.room.left)
        assertEquals(with(density) { MenuRoom.roundToPx() }, result.room.right)
        assertEquals(anchor.top - with(density) { MenuGap.roundToPx() }, result.panelBounds.bottom)
        assertEquals(1, result.roomUpdates)
    }

    @Test
    fun rightEdgeAnchorAlignsTrailingEdgeWithoutWindowManagerClamp() {
        val visible = IntRect(0, 44, 384, 820)
        val anchor = IntRect(320, 740, 368, 776) // 16 dp from right edge
        val panel = IntSize(200, 160)

        val result = settle(anchor, panel, visible)

        assertEquals(anchor.right, result.panelBounds.right)
        assertEquals(16, result.room.right)
        assertEquals(28, result.room.left)
        assertEquals(visible.right, result.windowOffset.x + result.popupSize.width)
        assertEquals(1, result.roomUpdates)
    }

    @Test
    fun narrowScreenKeepsFullPanelWidthByTrimmingBothSides() {
        val visible = IntRect(0, 0, 360, 760)
        val anchor = IntRect(16, 680, 180, 716)
        val panel = IntSize(320, 180)

        val result = settle(anchor, panel, visible)

        assertEquals(16, result.panelBounds.left)
        assertEquals(320, result.panelBounds.width)
        assertEquals(16, result.room.left)
        assertEquals(24, result.room.right)
        assertEquals(360, result.popupSize.width)
    }

    @Test
    fun respectsStatusBarAndImeVisibleFrameBounds() {
        // Status bar at top (44), keyboard open at bottom (visible bottom = 460).
        val visible = IntRect(0, 44, 390, 460)
        // Anchor sits near the keyboard top, with room above but tight against the status bar.
        val anchor = IntRect(16, 400, 64, 436)
        val panel = IntSize(236, 330)

        val result = settle(anchor, panel, visible)

        // Opens above anchor: 400 - 8 - 330 = 62, leaving 18 px (< 28 px) below the status bar.
        assertEquals(62, result.panelBounds.top)
        assertEquals(18, result.room.top)
        assertEquals(visible.top, result.windowOffset.y)
        assertTrue(result.panelBounds.bottom <= anchor.top - 8)
    }

    @Test
    fun centeredAnchorKeepsFullShadowRoomOnAllFourSides() {
        val visible = IntRect(0, 0, 400, 800)
        val anchor = IntRect(100, 200, 180, 240)
        val panel = IntSize(160, 120)

        val result = settle(anchor, panel, visible)

        assertEquals(anchor.left, result.panelBounds.left)
        assertEquals(anchor.bottom + 8, result.panelBounds.top)
        assertEquals(MenuRoomPx(28, 28, 28, 28), result.room)
        assertEquals(0f, result.origin.pivotFractionY)
    }

    @Test
    fun rtlStartEdgeAlignsRightEdgeAndTrimsRightShadowRoom() {
        val visible = IntRect(0, 0, 384, 800)
        val anchor = IntRect(320, 100, 368, 136) // 16 px from right (start in RTL)
        val panel = IntSize(200, 120)

        val result = settle(anchor, panel, visible, layoutDirection = LayoutDirection.Rtl)

        assertEquals(anchor.right, result.panelBounds.right)
        assertEquals(16, result.room.right)
        assertEquals(28, result.room.left)
        assertEquals(visible.right, result.windowOffset.x + result.popupSize.width)
    }

    @Test
    fun topAlignedPanelStartsAtTheAnchorTopAndTrimsTheShadowRoom() {
        // A top-right More button 12 px below the status bar, as the conversation header sits.
        val visible = IntRect(0, 44, 384, 820)
        val anchor = IntRect(320, 56, 368, 104)
        val panel = IntSize(248, 160)

        val result = settle(anchor, panel, visible, topAligned = true)

        assertEquals(anchor.top, result.panelBounds.top)
        assertEquals(anchor.right, result.panelBounds.right)
        assertEquals(12, result.room.top)
        assertEquals(visible.top, result.windowOffset.y)
        assertEquals(0f, result.origin.pivotFractionY)
        assertEquals(1, result.roomUpdates)
    }

    @Test
    fun topAlignedPanelTallerThanTheFrameMovesUpToTheFrameBottom() {
        val visible = IntRect(0, 0, 400, 500)
        val anchor = IntRect(100, 352, 148, 400)
        val panel = IntSize(296, 392)

        val result = settle(anchor, panel, visible, topAligned = true)

        // The panel only fits with its top at 100, which is above the anchor's 400 bottom.
        assertEquals(100, result.panelBounds.top)
        assertEquals(visible.bottom - 8, result.panelBounds.bottom)
        assertEquals(0f, result.origin.pivotFractionY)
    }

    @Test
    fun topAlignedPanelIgnoresTheVerticalOffset() {
        val visible = IntRect(0, 0, 400, 800)
        val anchor = IntRect(100, 200, 148, 248)
        val panel = IntSize(296, 160)

        val result = settle(anchor, panel, visible, offset = DpOffset(0.dp, 40.dp), topAligned = true)

        assertEquals(anchor.top, result.panelBounds.top)
    }

    @Test
    fun menuItemColorsUsePrimaryInkForLeadingAndTrailingIcons() {
        for (palette in listOf(LodyLightColors, LodyDarkColors)) {
            val item = lodyMenuItemColors(palette)
            assertEquals(palette.textPrimary, item.textColor)
            assertEquals(palette.textPrimary, item.leadingIconColor)
            assertEquals(palette.textPrimary, item.trailingIconColor)
            assertEquals(palette.textDisabled, item.disabledTextColor)
            assertEquals(palette.iconDisabled, item.disabledLeadingIconColor)
            assertEquals(palette.iconDisabled, item.disabledTrailingIconColor)
        }
    }

    @Test
    fun pressInkUsesSixPercentOfPrimaryTextInLightAndDarkThemes() {
        val light = lodyPressInk(LodyLightColors)
        assertEquals(LodyLightColors.textPrimary.copy(alpha = LodyPressInkAlpha), light)
        assertEquals(LodyPressInkAlpha, light.alpha, 0.004f)

        val dark = lodyPressInk(LodyDarkColors)
        assertEquals(LodyDarkColors.textPrimary.copy(alpha = LodyPressInkAlpha), dark)
        assertEquals(LodyPressInkAlpha, dark.alpha, 0.004f)
    }

    @Test
    fun menuMorphAnchorStartClampsCompactAnchorsAndSkipsLargeAnchors() {
        // Top-aligned More button (44x44) at top-right of a 240x320 panel.
        val topRight = glassMenuMorphAnchorStart(
            anchorBounds = IntRect(300, 48, 344, 92),
            panelLeft = 104,
            panelTop = 48,
            panelWidth = 240,
            panelHeight = 320,
            maxAnchorPx = 64,
        )
        assertEquals(Rect(196f, 0f, 240f, 44f), topRight)

        // Anchor above a panel clamps flush to the panel's top edge.
        val belowButton = glassMenuMorphAnchorStart(
            anchorBounds = IntRect(16, 40, 60, 84),
            panelLeft = 16,
            panelTop = 92,
            panelWidth = 200,
            panelHeight = 160,
            maxAnchorPx = 64,
        )
        assertEquals(Rect(0f, 0f, 44f, 44f), belowButton)

        // Large anchor (e.g. a message bubble or full-width row) uses the plain spring popup instead.
        val large = glassMenuMorphAnchorStart(
            anchorBounds = IntRect(16, 200, 260, 260),
            panelLeft = 16,
            panelTop = 268,
            panelWidth = 240,
            panelHeight = 160,
            maxAnchorPx = 64,
        )
        assertNull(large)
    }

    @Test
    fun menuMorphRectAndCornerFollowCommaCubicProgression() {
        val start = Rect(196f, 0f, 240f, 44f)
        val end = Rect(0f, 0f, 240f, 320f)
        assertEquals(start, glassMenuMorphRect(start, end, wide = 0f, tall = 0f))
        assertEquals(end, glassMenuMorphRect(start, end, wide = 1f, tall = 1f))
        // Tall leads wide while opening: droplet stretches vertically while staying narrow.
        val droplet = glassMenuMorphRect(start, end, wide = 0f, tall = 1f)
        assertEquals(Rect(196f, 0f, 240f, 320f), droplet)
        // Corner stays capsule-round early and tightens to target at wide = 1.
        assertEquals(22f, glassMenuMorphCorner(droplet, targetRadiusPx = 16f, wide = 0f), 1e-3f)
        assertEquals(16f, glassMenuMorphCorner(end, targetRadiusPx = 16f, wide = 1f), 1e-3f)
        // Closing narrow (-0.12) stays clamped inside the panel bounds.
        val narrowed = glassMenuMorphRect(start, end, wide = -0.12f, tall = 0.5f)
        assertTrue(narrowed.left >= start.left && narrowed.right <= end.right)
        assertNotNull(narrowed)
    }

    @Test
    fun glassPressScaleShrinksGrowthForWideCapsules() {
        val circle = lodyGlassPressScale(44f, 44f)
        val capsule = lodyGlassPressScale(176f, 44f)
        assertEquals(1f + LodyGlassPressGrowth, circle, 1e-4f)
        assertEquals(1f + LodyGlassPressGrowth * 0.25f, capsule, 1e-4f)
        assertTrue(circle > capsule)
        assertEquals(1f, lodyGlassPressScale(0f, 44f), 1e-4f)
    }
}
