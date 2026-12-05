package app.lody.android.designsystem

import androidx.compose.runtime.MonotonicFrameClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkingGridClockTest {
    @Test fun sharesOneTickerAndHandsOffWhenFirstHostDisposes() = runTest {
        var nowNanos = 0L
        val clock = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
                nowNanos += 50_000_000L
                return onFrame(nowNanos)
            }
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = CoroutineScope(SupervisorJob() + dispatcher + clock)
        val second = CoroutineScope(SupervisorJob() + dispatcher + clock)
        val channel = WorkingGridClock.Channel()

        WorkingGridClock.acquire(channel, first)
        val initialJob = channel.job
        WorkingGridClock.acquire(channel, second)
        assertSame("Second subscriber reuses the running ticker job", initialJob, channel.job)

        testScheduler.advanceTimeBy(120)
        testScheduler.runCurrent()
        val beforeHandoff = channel.phase.floatValue
        assertTrue("Ticker advances phase before handoff ($beforeHandoff)", beforeHandoff > 0f)

        // Simulate the first row scrolling off-screen: its scope cancels and releases.
        first.cancel()
        WorkingGridClock.release(channel, first)
        assertSame("Surviving scope owns the handed-off ticker", second, channel.ownerScope)
        assertTrue("Handed-off ticker stays active", channel.job?.isActive == true)

        testScheduler.advanceTimeBy(150)
        testScheduler.runCurrent()
        assertNotEquals("Phase keeps advancing after first host disposes", beforeHandoff, channel.phase.floatValue)

        // Last subscriber unmounts: ticker stops cleanly.
        WorkingGridClock.release(channel, second)
        assertNull("Ticker job clears once all subscribers release", channel.job)
        assertNull("Owner clears once all subscribers release", channel.ownerScope)
        assertEquals(0, channel.scopes.size)
        second.cancel()
    }
}
