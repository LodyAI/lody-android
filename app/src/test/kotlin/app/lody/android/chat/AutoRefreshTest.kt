package app.lody.android.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * State-machine coverage for [rememberAutoRefresh]'s `refreshWhileReady` stale-while-revalidate
 * behavior, plus the default path the other callers rely on.
 */
class AutoRefreshTest {
    private fun controller() = AutoRefreshController<String, Int>(initial = "cached")

    private fun AutoRefreshController<String, Int>.readyValue(): String =
        (state as AutoRefreshState.Ready).value

    @Test
    fun readyValueStaysVisibleWhileRefreshWhileReadyReads() {
        val controller = controller()
        controller.beginRead(wasReady = true, refreshWhileReady = true)
        assertEquals("cached", controller.readyValue())
    }

    @Test
    fun defaultReadStillShowsLoadingSoOtherCallersAreUnchanged() {
        val controller = controller()
        controller.beginRead(wasReady = true, refreshWhileReady = false)
        assertTrue(controller.state is AutoRefreshState.Loading)
    }

    @Test
    fun defaultReadReplacesAReadyValueWithARetryableFailure() {
        val controller = controller()
        controller.applyOutcome(
            AutoRefreshOutcome.Failed(7, retryable = true),
            wasReady = true,
            refreshWhileReady = false,
        )
        assertTrue(controller.state is AutoRefreshState.Failed)
        assertFalse(controller.staleRetryableFailure)
    }

    @Test
    fun retryableFailureKeepsTheStaleValueAndRecordsItForForegroundRetry() {
        val controller = controller()
        controller.applyOutcome(
            AutoRefreshOutcome.Failed(7, retryable = true),
            wasReady = true,
            refreshWhileReady = true,
        )
        assertEquals("cached", controller.readyValue())
        assertTrue(controller.staleRetryableFailure)
    }

    @Test
    fun permanentFailureReplacesTheStaleValue() {
        val controller = controller()
        controller.applyOutcome(
            AutoRefreshOutcome.Failed(7, retryable = false),
            wasReady = true,
            refreshWhileReady = true,
        )
        assertTrue(controller.state is AutoRefreshState.Failed)
        assertFalse(controller.staleRetryableFailure)
    }

    @Test
    fun aSuccessfulReadClearsTheRecordedStaleFailure() {
        val controller = controller()
        controller.applyOutcome(
            AutoRefreshOutcome.Failed(7, retryable = true),
            wasReady = true,
            refreshWhileReady = true,
        )
        controller.applyOutcome(
            AutoRefreshOutcome.Ready("fresh"),
            wasReady = true,
            refreshWhileReady = true,
        )
        assertEquals("fresh", controller.readyValue())
        assertFalse(controller.staleRetryableFailure)
    }

    @Test
    fun foregroundReturnRetriesAfterAStaleRetryableFailure() {
        val controller = controller()
        controller.applyOutcome(
            AutoRefreshOutcome.Failed(7, retryable = true),
            wasReady = true,
            refreshWhileReady = true,
        )
        val before = controller.foregroundGeneration
        controller.onForegroundReturn()
        assertEquals(before + 1, controller.foregroundGeneration)
    }

    @Test
    fun foregroundReturnRetriesAFailedRetryableValue() {
        val controller = controller()
        controller.applyOutcome(
            AutoRefreshOutcome.Failed(7, retryable = true),
            wasReady = false,
            refreshWhileReady = true,
        )
        val before = controller.foregroundGeneration
        controller.onForegroundReturn()
        assertEquals(before + 1, controller.foregroundGeneration)
    }

    @Test
    fun foregroundReturnLeavesAHealthyReadyValueAlone() {
        val controller = controller()
        val before = controller.foregroundGeneration
        controller.onForegroundReturn()
        assertEquals(before, controller.foregroundGeneration)
    }
}
