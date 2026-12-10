package app.lody.android.home

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FoldableLayoutTest {

    @Test
    fun foldableAndTabletPosturesResolveCompactWideAndBookModes() {
        assertEquals(LodyHomeLayout.Compact, LodyHomeLayout.resolve(411f, 891f, hinge = null))
        assertEquals(LodyHomeLayout.Compact, LodyHomeLayout.resolve(599f, 840f, hinge = null))

        // Portrait tablets and flat portrait foldables resolve to Compact so they keep the
        // full-width mobile conversation list, bottom bar, and swipe-right back navigation.
        assertEquals(LodyHomeLayout.Compact, LodyHomeLayout.resolve(673f, 841f, hinge = null))
        assertEquals(LodyHomeLayout.Compact, LodyHomeLayout.resolve(768f, 1024f, hinge = null))
        val portraitTablet = LodyHomeLayout.resolve(800f, 1280f, hinge = null)
        assertEquals(LodyHomeLayout.Compact, portraitTablet)
        assertFalse(portraitTablet.isRegular)
        assertFalse(portraitTablet.showsInspectorColumn)

        // Wide landscape unfolded foldable / tablet (841 dp: 320 dp sidebar, 45% = 378 dp inspector).
        val wide = LodyHomeLayout.resolve(841f, 701f, hinge = null)
        assertTrue(wide is LodyHomeLayout.Regular.Wide)
        wide as LodyHomeLayout.Regular.Wide
        assertEquals(LodyHomeLayout.PREFERRED_SIDEBAR_DP, wide.sidebarWidthDp, 0.01f)
        assertEquals(378f, wide.inspectorWidthDp, 0.01f)

        // Landscape tablet and square unfolded foldable also resolve to Regular.Wide.
        assertTrue(LodyHomeLayout.resolve(1280f, 800f, hinge = null) is LodyHomeLayout.Regular.Wide)
        assertTrue(LodyHomeLayout.resolve(720f, 720f, hinge = null) is LodyHomeLayout.Regular.Wide)

        // Vertical half-open hinge takes precedence even on a portrait aspect ratio (673x841).
        val verticalBookHinge = HingeGeometry(
            orientation = HingeOrientation.Vertical,
            halfOpened = true,
            isSeparating = true,
            boundsLeftDp = 330f,
            boundsTopDp = 0f,
            boundsRightDp = 343f,
            boundsBottomDp = 841f,
        )
        val book = LodyHomeLayout.resolve(673f, 841f, verticalBookHinge)
        assertTrue(book is LodyHomeLayout.Regular.Book)
        book as LodyHomeLayout.Regular.Book
        assertEquals(330f, book.leadingWidthDp, 0.01f)
        assertEquals(13f, book.hingeGapDp, 0.01f)
        assertEquals(330f, book.trailingWidthDp, 0.01f)

        // Asymmetric hinge leaving either pane below MIN_BOOK_PANE_WIDTH_DP (280 dp) falls back to Compact on portrait.
        val crampedHinge = verticalBookHinge.copy(boundsLeftDp = 240f, boundsRightDp = 250f)
        assertEquals(LodyHomeLayout.Compact, LodyHomeLayout.resolve(673f, 841f, crampedHinge))

        // Horizontal half-open hinge on a portrait window resolves to Compact while TabletopDivision still applies.
        val horizontalHinge = HingeGeometry(
            orientation = HingeOrientation.Horizontal,
            halfOpened = true,
            isSeparating = true,
            boundsLeftDp = 0f,
            boundsTopDp = 415f,
            boundsRightDp = 673f,
            boundsBottomDp = 426f,
        )
        val portraitTabletop = LodyWindowMetrics(widthDp = 673f, heightDp = 841f, hinge = horizontalHinge)
        assertEquals(LodyHomeLayout.Compact, portraitTabletop.layout)
        assertNotNull(portraitTabletop.tabletop)
    }

    @Test
    fun tabletopDivisionRequiresSeparatingHorizontalFoldWithUsableHalves() {
        val valid = HingeGeometry(
            orientation = HingeOrientation.Horizontal,
            halfOpened = true,
            isSeparating = true,
            boundsLeftDp = 0f,
            boundsTopDp = 380f,
            boundsRightDp = 700f,
            boundsBottomDp = 392f,
        )
        val division = TabletopDivision.resolve(760f, valid)
        assertNotNull(division)
        assertEquals(380f, division!!.topHeightDp, 0.01f)
        assertEquals(12f, division.hingeHeightDp, 0.01f)
        assertEquals(368f, division.bottomHeightDp, 0.01f)

        // Flat non-separating fold or vertical Book hinge must not trigger tabletop division;
        // a flat physical separating hinge (e.g. dual-screen device) still divides around the seam.
        assertNull(TabletopDivision.resolve(760f, valid.copy(halfOpened = false, isSeparating = false)))
        assertNotNull(TabletopDivision.resolve(760f, valid.copy(halfOpened = false, isSeparating = true)))
        assertNull(TabletopDivision.resolve(760f, valid.copy(orientation = HingeOrientation.Vertical)))

        // Crushed top (< 180 dp) or bottom (< 140 dp) halves are rejected.
        assertNull(TabletopDivision.resolve(760f, valid.copy(boundsTopDp = 150f, boundsBottomDp = 160f)))
        assertNull(TabletopDivision.resolve(500f, valid.copy(boundsTopDp = 360f, boundsBottomDp = 370f)))
    }

    @Test
    fun pinnedTodayLayoutEnforcesBookInspectorWidthAndMainFloor() {
        val wide = LodyHomeLayout.resolve(1100f, 800f, hinge = null)
        val book = LodyHomeLayout.resolve(
            841f,
            701f,
            HingeGeometry(
                orientation = HingeOrientation.Vertical,
                halfOpened = true,
                isSeparating = true,
                boundsLeftDp = 415f,
                boundsTopDp = 0f,
                boundsRightDp = 426f,
                boundsBottomDp = 701f,
            ),
        )

        // Hidden on Compact, Book, open Inspector, or detail containers narrower than 620 dp (e.g. Pixel Fold 521 dp).
        assertEquals(PinnedTodayState.Unavailable, PinnedTodayLayout.resolve(LodyHomeLayout.Compact, 700f, false, true, 360f))
        assertEquals(PinnedTodayState.Unavailable, PinnedTodayLayout.resolve(book, 700f, false, true, 360f))
        assertEquals(PinnedTodayState.Unavailable, PinnedTodayLayout.resolve(wide, 780f, panelOpen = true, pinned = true, 360f))
        assertEquals(PinnedTodayState.Unavailable, PinnedTodayLayout.resolve(wide, 521f, panelOpen = false, pinned = true, 360f))

        // Unpinned while fitting offers the pin action without mounting the column.
        assertEquals(PinnedTodayState.AvailableUnpinned, PinnedTodayLayout.resolve(wide, 780f, false, pinned = false, 360f))

        // Preferred width clamps so the main detail column preserves its 340 dp minimum floor.
        val shown = PinnedTodayLayout.resolve(wide, 650f, false, pinned = true, preferredWidthDp = 500f)
        assertTrue(shown is PinnedTodayState.Shown)
        shown as PinnedTodayState.Shown
        assertEquals(310f, shown.todayWidthDp, 0.01f)
        assertEquals(340f, shown.mainWidthDp, 0.01f)
        assertEquals(PinnedTodayLayout.MIN_TODAY_WIDTH_DP, shown.minWidthDp, 0.01f)
        assertEquals(310f, shown.maxWidthDp, 0.01f)
    }

    @Test
    fun regularColumnPlanEnforcesMutualExclusionAcrossAllModes() {
        val wide = LodyHomeLayout.resolve(841f, 701f, hinge = null) as LodyHomeLayout.Regular.Wide
        val book = LodyHomeLayout.resolve(
            841f,
            701f,
            HingeGeometry(
                orientation = HingeOrientation.Vertical,
                halfOpened = true,
                isSeparating = true,
                boundsLeftDp = 415f,
                boundsTopDp = 0f,
                boundsRightDp = 426f,
                boundsBottomDp = 701f,
            ),
        ) as LodyHomeLayout.Regular.Book

        // Spot-check mode-specific column assignments.
        val wideInline = RegularColumnPlan.resolve(wide, 841f, panelOpen = false, wideSidebarShown = true, overlaySidebarOpen = false)
        assertTrue(wideInline is RegularColumnPlan.SidebarAndDetail)
        assertEquals(SidebarToggleMode.Inline, wideInline.toggleMode)
        assertEquals(841f - LodyHomeLayout.PREFERRED_SIDEBAR_DP - 1f, wideInline.detailWidthDp, 0.01f)

        val wideHiddenSidebar = RegularColumnPlan.resolve(wide, 841f, panelOpen = false, wideSidebarShown = false, overlaySidebarOpen = false)
        assertTrue(wideHiddenSidebar is RegularColumnPlan.SingleDetail)
        assertEquals(SidebarToggleMode.Inline, wideHiddenSidebar.toggleMode)
        assertEquals(841f, wideHiddenSidebar.detailWidthDp, 0.01f)

        val wideInspector = RegularColumnPlan.resolve(wide, 841f, panelOpen = true, wideSidebarShown = true, overlaySidebarOpen = false)
        assertTrue(wideInspector is RegularColumnPlan.DetailAndInspector)
        assertTrue(wideInspector.overlaySidebar is OverlaySidebar.Drawer)
        assertEquals(SidebarToggleMode.Overlay, wideInspector.toggleMode)

        val bookNormal = RegularColumnPlan.resolve(book, 841f, panelOpen = false, wideSidebarShown = true, overlaySidebarOpen = false)
        assertTrue(bookNormal is RegularColumnPlan.SidebarAndDetail)
        assertNull(bookNormal.toggleMode)
        assertEquals(11f, (bookNormal as RegularColumnPlan.SidebarAndDetail).dividerGapDp, 0.01f)

        val bookInspector = RegularColumnPlan.resolve(book, 841f, panelOpen = true, wideSidebarShown = true, overlaySidebarOpen = true)
        assertTrue(bookInspector is RegularColumnPlan.DetailAndInspector)
        assertTrue(bookInspector.overlaySidebar is OverlaySidebar.BookPopover)
        assertTrue(bookInspector.sidebarCurrentlyShown)

        // Exhaustive invariant: inline sidebar is strictly exclusive with both overlay sidebar and inline inspector.
        for (layout in listOf<LodyHomeLayout.Regular>(wide, book)) {
            for (panelOpen in listOf(false, true)) {
                for (wideShown in listOf(false, true)) {
                    for (overlayOpen in listOf(false, true)) {
                        val plan = RegularColumnPlan.resolve(layout, 841f, panelOpen, wideShown, overlayOpen)
                        assertFalse(
                            "Inline and overlay sidebar must never coexist: $plan",
                            plan.inlineSidebar && plan.overlaySidebar != null,
                        )
                        assertFalse(
                            "Inline sidebar and inline inspector must never coexist: $plan",
                            plan.inlineSidebar && plan.inlineInspector,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun homeSyncPillCentersOnWideBarAndClearsControlsInNarrowSidebar() {
        // Wide phone bar (411 dp) has room to center cleanly ((411 - 120) / 2 = 145).
        assertEquals(145, homeSyncPillHorizontalPlacement(411, pillWidthPx = 120, startClearancePx = 68, endClearancePx = 128))

        // 320 dp regular-width sidebar shifts the pill clear of the trailing Filter/Search capsule (LTR & RTL).
        val ltrX = homeSyncPillHorizontalPlacement(320, pillWidthPx = 110, startClearancePx = 68, endClearancePx = 128, isRtl = false)
        assertTrue("LTR pill must clear start avatar", ltrX >= 68)
        assertTrue("LTR pill must clear trailing capsule", ltrX + 110 <= 320 - 128)

        val rtlX = homeSyncPillHorizontalPlacement(320, pillWidthPx = 110, startClearancePx = 68, endClearancePx = 128, isRtl = true)
        assertTrue("RTL pill must clear trailing capsule on left", rtlX >= 128)
        assertTrue("RTL pill must clear start avatar on right", rtlX + 110 <= 320 - 68)

        // Ultra-narrow overflow where start + end + pill > total clamps to leftBound without throwing.
        assertEquals(68, homeSyncPillHorizontalPlacement(200, pillWidthPx = 120, startClearancePx = 68, endClearancePx = 128))
    }

    @Test
    fun regularModalMaxHeightUsesFullSafeViewportWhileKeyboardIsOpen() {
        // Closed keyboard: applies the 88% fraction capped at 860 dp.
        assertEquals(572.dp, resolveRegularModalMaxHeight(650.dp, 0.88f, imeVisible = false))
        assertEquals(860.dp, resolveRegularModalMaxHeight(1100.dp, 0.88f, imeVisible = false))

        // Open keyboard on an unfolded foldable (~340 dp clear above IME): uses full safe height
        // instead of shrinking further by 12%, while still respecting the 860 dp cap.
        assertEquals(340.dp, resolveRegularModalMaxHeight(340.dp, 0.88f, imeVisible = true))
        assertEquals(860.dp, resolveRegularModalMaxHeight(920.dp, 0.88f, imeVisible = true))
    }
}
