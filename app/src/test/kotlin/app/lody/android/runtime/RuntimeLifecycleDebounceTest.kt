package app.lody.android.runtime

import android.content.ComponentCallbacks2
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RuntimeLifecycleDebounceTest {
    private val host = object : LifecycleOwner {
        override val lifecycle: Lifecycle get() = error("unused")
    }

    private class FakeSuspendableRuntime(
        override val scope: RuntimeScope,
        private val suspendGate: CompletableDeferred<Unit>? = null,
    ) : CloudRuntime, SuspendableCloudRuntime {
        override val state: StateFlow<RuntimeStatus> = MutableStateFlow(RuntimeStatus(phase = RuntimePhase.READY, generation = 1))
        override val events: Flow<RuntimeEmission> = MutableSharedFlow()
        val suspendCalls = mutableListOf<Long>()
        var resumeCalls = 0
        var isSuspendedState = false
        val trimCalls = mutableListOf<Pair<Long, Int>>()
        var lockCalls = 0

        override suspend fun start() = Unit
        override suspend fun setActive(active: Boolean) = Unit
        override suspend fun execute(command: RuntimeCommand) = RuntimeResult.Pong(true)
        override suspend fun stop() = Unit
        override suspend fun suspendRuntime(drainTimeoutMs: Long) {
            isSuspendedState = true
            suspendCalls.add(drainTimeoutMs)
            suspendGate?.await()
        }
        override suspend fun resumeRuntime() {
            isSuspendedState = false
            resumeCalls++
        }
        override suspend fun trimMemory(maxBytes: Long, maxRooms: Int) { trimCalls.add(maxBytes to maxRooms) }
        override suspend fun lockE2ee(workspaceId: String?, reason: String) { lockCalls++ }
    }

    @Test
    fun onStopDebounces2500MsBeforeSuspendingAndTransientReturnCancelsDebounce() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runtime = FakeSuspendableRuntime(RuntimeScope("u1", "ws1"))
        val owner = RuntimeOwner({ runtime }, dispatcher)
        owner.activate(runtime.scope)
        runCurrent()

        val network = MutableSharedFlow<Boolean>()
        val lifecycle = RuntimeLifecycle(
            owner = owner,
            tasks = backgroundScope,
            networks = network,
            suspendDebounceMs = 2_500L,
            ioDispatcher = dispatcher,
            recovered = {},
        )
        runCurrent()
        lifecycle.onStart(host)
        runCurrent()

        // Short foreground excursion (e.g. biometric/CredentialManager/photo picker < 2.5s) cancels suspend.
        lifecycle.onStop(host)
        advanceTimeBy(2_499L)
        runCurrent()
        assertEquals(emptyList<Long>(), runtime.suspendCalls)

        lifecycle.onStart(host)
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(emptyList<Long>(), runtime.suspendCalls)
        assertEquals(0, runtime.resumeCalls)

        // Real backgrounding >= 2.5s calls suspend(4_000) and NEVER calls lock().
        lifecycle.onStop(host)
        advanceTimeBy(2_499L)
        runCurrent()
        assertEquals(emptyList<Long>(), runtime.suspendCalls)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf(4_000L), runtime.suspendCalls)
        assertEquals(0, runtime.lockCalls)

        // Returning to foreground calls resume().
        lifecycle.onStart(host)
        runCurrent()
        assertEquals(1, runtime.resumeCalls)
        owner.clear()
    }

    @Suppress("DEPRECATION")
    @Test
    fun onTrimMemoryRoutesRunningAndBackgroundTrimLevels() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runtime = FakeSuspendableRuntime(RuntimeScope("u1", "ws1"))
        val owner = RuntimeOwner({ runtime }, dispatcher)
        owner.activate(runtime.scope)
        runCurrent()

        val lifecycle = RuntimeLifecycle(
            owner = owner,
            tasks = backgroundScope,
            networks = MutableSharedFlow(),
            suspendDebounceMs = 2_500L,
            ioDispatcher = dispatcher,
            recovered = {},
        )
        runCurrent()

        // Foreground running low / critical -> 8 MiB / 4 rooms
        lifecycle.onStart(host)
        runCurrent()
        lifecycle.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        lifecycle.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        runCurrent()
        assertEquals(
            listOf((8L * 1024 * 1024) to 4, (8L * 1024 * 1024) to 4),
            runtime.trimCalls,
        )

        // Foreground UI_HIDDEN -> 2 MiB / 1 room
        lifecycle.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        runCurrent()
        assertEquals((2L * 1024 * 1024) to 1, runtime.trimCalls.last())

        // Already backgrounded -> UI_HIDDEN / BACKGROUND / COMPLETE ensures suspend() immediately.
        lifecycle.onStop(host)
        runCurrent()
        assertEquals(emptyList<Long>(), runtime.suspendCalls)
        lifecycle.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        runCurrent()
        assertEquals(listOf(4_000L), runtime.suspendCalls)
        assertEquals(0, runtime.lockCalls)
        owner.clear()
    }

    @Suppress("DEPRECATION")
    @Test
    fun onTrimMemoryQueuedSuspendIsCancelledAndInvalidatedWhenOnStartReturnsImmediately() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val runtime = FakeSuspendableRuntime(RuntimeScope("u1", "ws1"))
        val owner = RuntimeOwner({ runtime }, mainDispatcher)
        owner.activate(runtime.scope)
        runCurrent()

        val lifecycle = RuntimeLifecycle(
            owner = owner,
            tasks = backgroundScope,
            networks = MutableSharedFlow(),
            suspendDebounceMs = 2_500L,
            ioDispatcher = ioDispatcher,
            recovered = {},
        )
        runCurrent()
        lifecycle.onStart(host)
        runCurrent()

        // Background + onTrimMemory schedules suspend on ioDispatcher, then user immediately returns to foreground.
        lifecycle.onStop(host)
        lifecycle.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        lifecycle.onStart(host)
        advanceUntilIdle()

        assertEquals(emptyList<Long>(), runtime.suspendCalls)
        assertEquals(0, runtime.resumeCalls)
        assertFalse(runtime.isSuspendedState)
        assertTrue(owner.state.value.active)
        owner.clear()
    }

    @Suppress("DEPRECATION")
    @Test
    fun inFlightOnTrimMemorySuspendResumesCleanlyWhenOnStartArrivesMidFlight() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val suspendGate = CompletableDeferred<Unit>()
        val runtime = FakeSuspendableRuntime(RuntimeScope("u1", "ws1"), suspendGate = suspendGate)
        val owner = RuntimeOwner({ runtime }, mainDispatcher)
        owner.activate(runtime.scope)
        runCurrent()

        val lifecycle = RuntimeLifecycle(
            owner = owner,
            tasks = backgroundScope,
            networks = MutableSharedFlow(),
            suspendDebounceMs = 2_500L,
            ioDispatcher = ioDispatcher,
            recovered = {},
        )
        runCurrent()
        lifecycle.onStart(host)
        runCurrent()

        // Start onTrimMemory suspend and pause mid-flight inside suspendRuntime.
        lifecycle.onStop(host)
        lifecycle.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        runCurrent()
        assertEquals(listOf(4_000L), runtime.suspendCalls)
        assertTrue(runtime.isSuspendedState)

        // Foreground returns while suspendRuntime is still in-flight.
        lifecycle.onStart(host)
        runCurrent()
        suspendGate.complete(Unit)
        advanceUntilIdle()

        // Serial coordinator ensures resumeRuntime runs after the in-flight suspend, leaving foreground usable.
        assertEquals(1, runtime.resumeCalls)
        assertFalse(runtime.isSuspendedState)
        assertTrue(owner.state.value.active)
        owner.clear()
    }
}
