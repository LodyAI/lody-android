package app.lody.android.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackMotionTest {
    private val shift = 56f
    private val width = 1080f

    @Test fun systemShiftWaitsForTheThresholdThenDeceleratesToTheCap() {
        assertEquals(0f, BackMotion.systemShift(0f, shift), 0f)
        assertEquals(0f, BackMotion.systemShift(0.015f, shift), 0f)
        // Telegram's curve: about 49.6 dp at half progress, the full 56 dp at the end.
        assertEquals(49.6f, BackMotion.systemShift(0.5f, shift), 0.3f)
        assertEquals(shift, BackMotion.systemShift(1f, shift), 0.01f)
        assertEquals(shift, BackMotion.systemShift(2f, shift), 0.01f)
    }

    @Test fun theCardShrinksToNinetyPercentWithoutMovingUntilReleased() {
        assertEquals(1f, BackMotion.scale(0f, shift), 0f)
        assertEquals(0.95f, BackMotion.scale(28f, shift), 1e-4f)
        assertEquals(0.9f, BackMotion.scale(shift, shift), 1e-4f)
        assertEquals(0.9f, BackMotion.scale(width, shift), 1e-4f)
        // During the gesture T == inner, so the card stays in place.
        assertEquals(0f, BackMotion.systemTranslation(40f, 40f, shift), 0f)
        // Leaving: T ends at width + shift and inner at width, so the page ends exactly off screen.
        assertEquals(width, BackMotion.systemTranslation(width + shift, width, shift), 0f)
    }

    @Test fun theDimFadesWithInnerAndStaysUntilInnerReachesTheWidth() {
        assertEquals(120f / 255f * 0.8f, BackMotion.dim(0f, width), 1e-5f)
        assertEquals(120f / 255f * 0.5f, BackMotion.dim(width / 2, width), 1e-5f)
        assertTrue(BackMotion.dim(width - 1f, width) > 0f)
        assertEquals(0f, BackMotion.dim(width, width), 0f)
    }

    @Test fun releaseDurationsFollowTelegramsFloors() {
        // System gesture: the distance never exceeds 56 dp, so the floors always win.
        assertEquals(380, BackMotion.releaseMillis(back = true, from = shift, width = width, predictive = true))
        assertEquals(320, BackMotion.releaseMillis(back = false, from = shift, width = width, predictive = true))
        // Page swipe: proportional to the distance left, with 50 ms / 120 ms floors.
        assertEquals(100, BackMotion.releaseMillis(back = true, from = width / 2, width = width, predictive = false))
        assertEquals(50, BackMotion.releaseMillis(back = true, from = width - 10f, width = width, predictive = false))
        assertEquals(160, BackMotion.releaseMillis(back = false, from = width / 2, width = width, predictive = false))
        assertEquals(120, BackMotion.releaseMillis(back = false, from = 10f, width = width, predictive = false))
    }

    @Test fun aSwipeGoesBackWhenFarOrFastEnough() {
        assertTrue(BackMotion.swipeGoesBack(width / 3, width, 0f, 0f))
        assertFalse(BackMotion.swipeGoesBack(width / 3 - 1f, width, 3499f, 0f))
        assertTrue(BackMotion.swipeGoesBack(10f, width, 3500f, 3500f))
        assertFalse(BackMotion.swipeGoesBack(10f, width, 3500f, 3600f))
        // Past a third, even a fling back toward the start still goes back, as in Telegram.
        assertTrue(BackMotion.swipeGoesBack(width / 2, width, -5000f, 0f))
    }

    @Test fun aSwipeStartsOnlyWhenMostlySideways() {
        val slop = 25f
        assertFalse(BackMotion.swipeStarts(24f, 0f, slop))
        assertTrue(BackMotion.swipeStarts(30f, 9f, slop))
        assertFalse(BackMotion.swipeStarts(30f, 10f, slop))
        assertFalse(BackMotion.swipeStarts(-30f, 0f, slop))
        assertTrue(BackMotion.flingStarts(3500f, 3499f))
        assertFalse(BackMotion.flingStarts(3500f, 3500f))
        assertFalse(BackMotion.flingStarts(3499f, 0f))
    }

    @Test fun handoffClaimsOnlyWhenEligibleAndMovingInBackDirection() {
        val slop = BackMotion.handoffSlopPx(backSlop = 32f, touchSlop = 24f)
        assertEquals(24f, slop, 0f)

        // Not eligible (e.g., Page > 0 or dragged from Page 1 over Page 0 boundary): always yields.
        assertEquals(
            BackMotion.BackHandoffDecision.Yield,
            BackMotion.evaluateBackHandoff(eligible = false, dx = 40f, dy = 0f, handoffSlop = slop, isRtl = false),
        )
        // Below slop stays pending.
        assertEquals(
            BackMotion.BackHandoffDecision.Pending,
            BackMotion.evaluateBackHandoff(eligible = true, dx = 16f, dy = 0f, handoffSlop = slop, isRtl = false),
        )
        // LTR back direction claims once past slop and mostly horizontal.
        assertEquals(
            BackMotion.BackHandoffDecision.Claim,
            BackMotion.evaluateBackHandoff(eligible = true, dx = 24f, dy = 5f, handoffSlop = slop, isRtl = false),
        )
        // LTR forward direction (toward next page) yields immediately.
        assertEquals(
            BackMotion.BackHandoffDecision.Yield,
            BackMotion.evaluateBackHandoff(eligible = true, dx = -24f, dy = 0f, handoffSlop = slop, isRtl = false),
        )
        // Vertical scroll yields immediately.
        assertEquals(
            BackMotion.BackHandoffDecision.Yield,
            BackMotion.evaluateBackHandoff(eligible = true, dx = 5f, dy = 24f, handoffSlop = slop, isRtl = false),
        )
        // RTL: swipeBack only supports LTR right-swipes, so handoff yields in RTL to avoid swallowing pager drags.
        assertEquals(
            BackMotion.BackHandoffDecision.Yield,
            BackMotion.evaluateBackHandoff(eligible = true, dx = -24f, dy = 4f, handoffSlop = slop, isRtl = true),
        )
        assertEquals(
            BackMotion.BackHandoffDecision.Yield,
            BackMotion.evaluateBackHandoff(eligible = true, dx = 24f, dy = 0f, handoffSlop = slop, isRtl = true),
        )
    }
}
