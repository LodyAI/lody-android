package app.lody.android.chat

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTabsMenuLayoutTest {
    @Test
    fun `chatTabsPanelWidth prevents back-button overlap across phone widths`() {
        val backCircleRight = 12.dp + 40.dp // 8.dp row padding + 4.dp visual inset + 40.dp circle
        for (screenWidth in listOf(320.dp, 360.dp, 375.dp, 390.dp, 412.dp, 600.dp, 840.dp)) {
            val panelWidth = chatTabsPanelWidth(
                availableWidth = screenWidth,
                leadingReserve = ChatTabsControlLeadingReserve,
                trailingInset = ChatTabsDefaultTrailingInset,
            )
            val panelLeft = screenWidth - ChatTabsDefaultTrailingInset - panelWidth
            assertTrue(
                "Panel left ($panelLeft) overlaps back circle ($backCircleRight) on $screenWidth screen",
                panelLeft >= backCircleRight,
            )
            assertTrue("Panel width ($panelWidth) exceeds max width", panelWidth <= 320.dp)
        }
        assertEquals(248.dp, chatTabsPanelWidth(320.dp, ChatTabsControlLeadingReserve, ChatTabsDefaultTrailingInset))
        assertEquals(288.dp, chatTabsPanelWidth(360.dp, ChatTabsControlLeadingReserve, ChatTabsDefaultTrailingInset))
        assertEquals(303.dp, chatTabsPanelWidth(375.dp, ChatTabsControlLeadingReserve, ChatTabsDefaultTrailingInset))
        assertEquals(318.dp, chatTabsPanelWidth(390.dp, ChatTabsControlLeadingReserve, ChatTabsDefaultTrailingInset))
        assertEquals(320.dp, chatTabsPanelWidth(412.dp, ChatTabsControlLeadingReserve, ChatTabsDefaultTrailingInset))
    }

    @Test
    fun `chatTabsPanelWidth shrinks safely on split-screen panes below min width`() {
        assertEquals(168.dp, chatTabsPanelWidth(240.dp, ChatTabsControlLeadingReserve, ChatTabsDefaultTrailingInset))
        assertEquals(0.dp, chatTabsPanelWidth(60.dp, ChatTabsControlLeadingReserve, ChatTabsDefaultTrailingInset))
    }

    @Test
    fun `chatTabsPanelWidth honors default insets without leading control`() {
        assertEquals(248.dp, chatTabsPanelWidth(280.dp))
        assertEquals(288.dp, chatTabsPanelWidth(320.dp))
        assertEquals(320.dp, chatTabsPanelWidth(412.dp))
    }

    @Test
    fun `swipeClosePillWidthPx sizes single-line capsule and clamps to bounds`() {
        // Short localized text clamps to min pill width
        assertEquals(
            136,
            swipeClosePillWidthPx(
                labelWidthPx = 40,
                horizontalPaddingPx = 24,
                iconWidthPx = 32,
                iconGapPx = 8,
                minPillPx = 136,
                maxPillPx = 248,
                rowWidthPx = 640,
                marginEndPx = 16,
                minContentPx = 240,
            ),
        )
        // Medium text expands pill without wrapping
        assertEquals(
            158,
            swipeClosePillWidthPx(
                labelWidthPx = 70,
                horizontalPaddingPx = 24,
                iconWidthPx = 32,
                iconGapPx = 8,
                minPillPx = 136,
                maxPillPx = 248,
                rowWidthPx = 640,
                marginEndPx = 16,
                minContentPx = 240,
            ),
        )
        // Very long text caps at max pill width
        assertEquals(
            248,
            swipeClosePillWidthPx(
                labelWidthPx = 300,
                horizontalPaddingPx = 24,
                iconWidthPx = 32,
                iconGapPx = 8,
                minPillPx = 136,
                maxPillPx = 248,
                rowWidthPx = 640,
                marginEndPx = 16,
                minContentPx = 240,
            ),
        )
        // Narrow row caps availableMax below maxPillPx while preserving row content room
        assertEquals(
            188,
            swipeClosePillWidthPx(
                labelWidthPx = 200,
                horizontalPaddingPx = 24,
                iconWidthPx = 32,
                iconGapPx = 8,
                minPillPx = 136,
                maxPillPx = 248,
                rowWidthPx = 460,
                marginEndPx = 16,
                minContentPx = 240,
            ),
        )
    }

    @Test
    fun `swipeRevealWidthPx and isSwipeActionVisible handle rounded pixel offsets`() {
        assertEquals(0, swipeRevealWidthPx(0))
        assertFalse(isSwipeActionVisible(0))

        assertEquals(0, swipeRevealWidthPx(12))
        assertFalse(isSwipeActionVisible(12))

        assertEquals(1, swipeRevealWidthPx(-1))
        assertFalse(isSwipeActionVisible(-1))

        assertEquals(2, swipeRevealWidthPx(-2))
        assertTrue(isSwipeActionVisible(-2))

        assertEquals(160, swipeRevealWidthPx(-160))
        assertTrue(isSwipeActionVisible(-160))
    }
}
