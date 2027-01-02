package app.lody.android.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val DOWN = 1
private const val UP = -1

private fun HomeBarScrollState.move(
    index: Int,
    offset: Int,
    direction: Int,
    scrolling: Boolean = true,
    size: Int = 100,
) = update(index, offset, scrolling, direction, size, threshold = 24f)

class HomeBarScrollStateTest {
    @Test fun collapsesOnlyAfterScrollingDown() {
        val state = HomeBarScrollState()
        state.move(0, 0, direction = 0)
        assertFalse(state.collapsed)
        state.move(0, 12, direction = DOWN)
        assertFalse(state.collapsed)
        state.move(0, 100, direction = DOWN, scrolling = false)
        assertFalse(state.collapsed)
        state.move(0, 100, direction = DOWN)
        assertFalse(state.collapsed)
        state.move(0, 140, direction = DOWN)
        assertTrue(state.collapsed)
    }

    @Test fun expandsOnScrollingBackUpAwayFromTheTop() {
        val state = HomeBarScrollState()
        state.move(0, 0, direction = 0)
        state.move(0, 100, direction = DOWN)
        assertTrue(state.collapsed)
        state.move(0, 60, direction = UP)
        assertFalse(state.collapsed)
    }

    @Test fun anUpwardScrollBelowTheThresholdKeepsTheBarCompact() {
        val state = HomeBarScrollState()
        state.move(0, 0, direction = 0)
        state.move(0, 100, direction = DOWN)
        state.move(0, 80, direction = UP)
        assertTrue(state.collapsed)
        state.move(0, 70, direction = UP)
        assertFalse(state.collapsed)
    }

    @Test fun expandsAtTheTopEvenWhenNotScrolling() {
        val state = HomeBarScrollState()
        state.move(0, 0, direction = 0)
        state.move(0, 100, direction = DOWN)
        assertTrue(state.collapsed)
        state.move(0, 0, direction = 0, scrolling = false)
        assertFalse(state.collapsed)
    }

    @Test fun crossingAnItemBoundaryUpExpandsTheBar() {
        val state = HomeBarScrollState()
        state.move(0, 0, direction = 0)
        state.move(1, 40, direction = DOWN)
        assertTrue(state.collapsed)
        // Back up: item 0 is first again, scrolled 50 px into the viewport.
        state.move(0, 50, direction = UP)
        assertFalse(state.collapsed)
    }

    @Test fun aBoundaryCrossingCountsTheRealDistance() {
        val state = HomeBarScrollState()
        state.move(0, 0, direction = 0)
        // Rest with the first row 5 px from sliding off, then restore the bar by tapping it.
        state.move(0, 95, direction = DOWN)
        assertTrue(state.collapsed)
        state.expand()
        // Crossing into the next row moves only 10 px, below the 24 dp threshold.
        state.move(1, 5, direction = DOWN)
        assertFalse(state.collapsed)
    }

    @Test fun anIdleIndexIncreaseIsNotReplayedOnTheNextDrag() {
        val state = HomeBarScrollState()
        state.move(0, 0, direction = 0)
        // A catalog refresh inserts chats above the viewport while idle.
        state.move(5, 0, direction = 0, scrolling = false)
        assertFalse(state.collapsed)
        // A 10 dp downward drag with no boundary crossing stays below the threshold.
        state.move(5, 10, direction = DOWN)
        assertFalse(state.collapsed)
    }

    @Test fun aReorderAgainstTheScrollDoesNotStopTheRestore() {
        val state = HomeBarScrollState()
        state.move(0, 0, direction = 0)
        state.move(0, 100, direction = DOWN)
        assertTrue(state.collapsed)
        state.move(0, 80, direction = UP)
        assertTrue(state.collapsed)
        // A chat jumps above the viewport, so the index rises against the drag.
        state.move(1, 70, direction = UP)
        state.move(1, 50, direction = UP)
        assertFalse(state.collapsed)
    }

    @Test fun aProgrammaticJumpDoesNotFlipTheBar() {
        val state = HomeBarScrollState()
        state.move(0, 0, direction = 0)
        state.move(0, 20, direction = DOWN)
        assertFalse(state.collapsed)
        state.ignoreJump()
        // The project index snaps far down the list; the stale gesture direction is irrelevant.
        state.move(20, 0, direction = DOWN)
        state.move(20, 0, direction = DOWN, scrolling = false)
        assertFalse(state.collapsed)
        // The next real drag still collapses the bar.
        state.move(20, 40, direction = DOWN)
        assertTrue(state.collapsed)
    }

    @Test fun tapExpandsTheCompactBarUntilTheNextScroll() {
        val state = HomeBarScrollState()
        state.move(0, 0, direction = 0)
        state.move(0, 100, direction = DOWN)
        assertTrue(state.collapsed)
        state.expand()
        assertFalse(state.collapsed)
        state.move(0, 100, direction = DOWN, scrolling = false)
        assertFalse(state.collapsed)
        state.move(0, 140, direction = DOWN)
        assertTrue(state.collapsed)
    }

    @Test fun resetClearsBaselineAcrossTabSwitchesSoBotsTabCollapsesCleanly() {
        val state = HomeBarScrollState()
        // Chats tab scrolled far down and collapsed the bar.
        state.move(0, 0, direction = 0)
        state.move(10, 80, direction = DOWN)
        assertTrue(state.collapsed)

        // Switching to Bots tab resets both collapsed state and the previous tab's index baseline.
        state.reset()
        assertFalse(state.collapsed)

        // Bots tab was previously resting at index 2, offset 10; first sample sets the new baseline.
        state.move(2, 10, direction = 0, scrolling = false)
        assertFalse(state.collapsed)
        // Small downward nudge stays expanded; crossing threshold collapses the bar on Bots too.
        state.move(2, 20, direction = DOWN)
        assertFalse(state.collapsed)
        state.move(2, 40, direction = DOWN)
        assertTrue(state.collapsed)
    }
}
