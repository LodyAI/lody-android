package app.lody.android.chat

import app.lody.android.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatRepositoryTest {
    private class Fake(override val scope: RuntimeScope) : CloudRuntime {
        val mutable = MutableStateFlow(RuntimeStatus(phase = RuntimePhase.READY, generation = 1))
        override val state = mutable.asStateFlow()
        val emitted = MutableSharedFlow<RuntimeEmission>(extraBufferCapacity = 8)
        override val events = emitted.asSharedFlow()
        val commands = mutableListOf<RuntimeCommand>()
        override suspend fun start() {}
        override suspend fun stop() {}
        override suspend fun setActive(active: Boolean) {}
        override suspend fun execute(command: RuntimeCommand): RuntimeResult {
            commands += command
            return when (command) {
                is RuntimeCommand.WorkspaceChanges -> RuntimeResult.WorkspaceChanges(WorkspaceChanges.Ready(emptyList()))
                is RuntimeCommand.FileDiff -> RuntimeResult.Diff(FileDiff(command.path, "", ""))
                is RuntimeCommand.RetryPendingInput -> RuntimeResult.PendingInputRetried(retryOutcomes.removeFirstOrNull() ?: "pending")
                else -> RuntimeResult.Accepted
            }
        }
        val retryOutcomes = ArrayDeque<String>()
    }

    @Test fun transientNotConnectedRetriesQuicklyWithoutFlashingOffline() = runTest {
        val scope = RuntimeScope("account", "workspace")
        var attempts = 0
        val fake = object : CloudRuntime {
            override val scope = scope
            val mutable = MutableStateFlow(RuntimeStatus(phase = RuntimePhase.READY, generation = 1))
            override val state = mutable.asStateFlow()
            val emitted = MutableSharedFlow<RuntimeEmission>(extraBufferCapacity = 8)
            override val events = emitted.asSharedFlow()
            override suspend fun start() {}
            override suspend fun stop() {}
            override suspend fun setActive(active: Boolean) {}
            override suspend fun execute(command: RuntimeCommand): RuntimeResult {
                if (command is RuntimeCommand.WatchSession && ++attempts <= 2) {
                    throw RuntimeException(RuntimeFault("runtime_command_failed:not_connected", RuntimeErrorCategory.RUNTIME))
                }
                return RuntimeResult.Accepted
            }
        }
        val owner = RuntimeOwner({ fake }, StandardTestDispatcher(testScheduler))
        owner.activate(scope); runCurrent()
        val statuses = mutableListOf<String>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            ChatRepository(owner).observe(scope, "s").collect { statuses += it.status }
        }
        advanceTimeBy(500); runCurrent()
        assertEquals(3, attempts)
        assertFalse("Transient startup race must not flash offline: $statuses", "offline" in statuses)
        job.cancelAndJoin(); owner.clear()
    }

    @Test fun inspectInputReturnsAuthoritativeReconciliationStates() = runTest {
        val scope = RuntimeScope("account", "workspace")
        val fake = Fake(scope)
        val expected = listOf("accepted", "queued", "settled", "not_saved", "terminal", "pending")
        fake.retryOutcomes.addAll(expected)
        val owner = RuntimeOwner({ fake }, StandardTestDispatcher(testScheduler))
        owner.activate(scope); runCurrent()
        val repository = ChatRepository(owner)
        val actual = expected.map { repository.inspectInput(scope, RuntimeCommand.RetryPendingInput("s", "input-1")).state }
        assertEquals(expected, actual)
        owner.clear()
    }

    @Test fun workspaceReadsCarryTheirComparisonScope() = runTest {
        val scope = RuntimeScope("account", "workspace")
        val fake = Fake(scope)
        val owner = RuntimeOwner({ fake }, StandardTestDispatcher(testScheduler))
        owner.activate(scope); runCurrent()
        val repository = ChatRepository(owner)
        repository.workspaceChanges(scope, "s", DiffScope.Uncommitted)
        repository.fileDiff(scope, "s", "a.ts", DiffScope.Uncommitted)
        repository.workspaceChanges(scope, "s", DiffScope.Branch)
        assertEquals(RuntimeCommand.WorkspaceChanges("s", DiffScope.Uncommitted), fake.commands[0])
        assertEquals(RuntimeCommand.FileDiff("s", "a.ts", DiffScope.Uncommitted), fake.commands[1])
        assertEquals(RuntimeCommand.WorkspaceChanges("s", DiffScope.Branch), fake.commands[2])
        owner.clear()
    }
    @Test fun filtersOtherSessionsAndOldGenerationsReopensAfterRecoveryAndClosesOnExit() = runTest {
        val scope = RuntimeScope("account", "workspace")
        val fake = Fake(scope)
        val owner = RuntimeOwner({ fake }, StandardTestDispatcher(testScheduler))
        owner.activate(scope); runCurrent()
        val received = mutableListOf<SessionSnapshot>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { ChatRepository(owner).observe(scope,"s").toList(received) }
        runCurrent()
        assertEquals(listOf(RuntimeCommand.WatchSession("s")), fake.commands)
        val expected = SessionSnapshot("s", "live", listOf(SessionMessage("u","user","hello",false)))
        fake.emitted.emit(RuntimeEmission(1,RuntimeEvent.SessionUpdated(expected)))
        runCurrent(); assertEquals(expected, received.last())
        fake.emitted.emit(RuntimeEmission(0,RuntimeEvent.SessionUpdated(expected.copy(messages=emptyList()))))
        fake.emitted.emit(RuntimeEmission(1,RuntimeEvent.SessionUpdated(expected.copy(id="other"))))
        runCurrent(); assertEquals(expected, received.last())
        fake.mutable.value = fake.mutable.value.copy(generation=2)
        runCurrent(); assertEquals(2, fake.commands.count { it is RuntimeCommand.WatchSession })
        job.cancelAndJoin(); runCurrent()
        assertEquals(RuntimeCommand.CloseSession("s"),fake.commands.last())
        owner.clear()
    }
    @Test fun aShownTranscriptSurvivesForegroundResubscribeUntilReadableAgain() = runTest {
        val scope = RuntimeScope("account", "workspace")
        val fake = Fake(scope)
        val owner = RuntimeOwner({ fake }, StandardTestDispatcher(testScheduler))
        owner.activate(scope); runCurrent()
        var readable: SessionSnapshot? = null
        val shown = mutableListOf<SessionSnapshot>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            ChatRepository(owner).observe(scope, "s", historyStart = { readable?.historyStart }).collect { raw ->
                shown += raw.shown(readable)
                if (raw.readable) readable = raw
            }
        }
        runCurrent()
        assertEquals("A first open without data still shows loading", emptyList<SessionMessage>(), shown.last().messages)
        val hello = SessionMessage("u", "user", "hello", false)
        val loaded = SessionSnapshot("s", "live", listOf(hello), historyHasMore = true, historyStart = 6)
        fake.emitted.emit(RuntimeEmission(1, RuntimeEvent.SessionUpdated(loaded)))
        runCurrent(); assertEquals(loaded, shown.last())
        fake.mutable.value = fake.mutable.value.copy(phase = RuntimePhase.SUSPENDED)
        runCurrent(); assertEquals("offline", shown.last().status); assertEquals(listOf(hello), shown.last().messages)
        // Foreground with a replaced runtime: the reopened replica starts empty and syncing.
        fake.mutable.value = RuntimeStatus(phase = RuntimePhase.READY, generation = 2)
        runCurrent()
        assertEquals(RuntimeCommand.WatchSession("s", historyStart = 6), fake.commands.last())
        fake.emitted.emit(RuntimeEmission(2, RuntimeEvent.SessionUpdated(SessionSnapshot("s", "syncing", emptyList(), liveStatus = LiveSessionStatus("initializing", "resuming")))))
        runCurrent()
        assertEquals("syncing", shown.last().status)
        assertEquals(LiveSessionStatus("initializing", "resuming"), shown.last().liveStatus)
        assertFalse(shown.last().sendReady || shown.last().controlReady)
        assertEquals(listOf(hello), shown.last().messages)
        assertTrue(shown.last().historyHasMore)
        val reply = SessionMessage("a", "assistant", "new", false)
        val caughtUp = SessionSnapshot("s", "live", listOf(hello, reply))
        fake.emitted.emit(RuntimeEmission(2, RuntimeEvent.SessionUpdated(caughtUp)))
        runCurrent(); assertEquals(caughtUp, shown.last())
        val other = SessionSnapshot("t", "syncing", emptyList())
        assertEquals("Another conversation never shows this transcript", other, other.shown(caughtUp))
        job.cancelAndJoin(); owner.clear()
    }
    @Test fun roostHistoryAnchorIdSurvivesReconnectAndResubscribesWithAnchor() = runTest {
        val scope = RuntimeScope("account", "workspace")
        val fake = Fake(scope)
        val owner = RuntimeOwner({ fake }, StandardTestDispatcher(testScheduler))
        owner.activate(scope); runCurrent()
        var readable: SessionSnapshot? = null
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            ChatRepository(owner).observe(
                scope,
                "s",
                historyStart = { readable?.historyStart },
                historyAnchorId = { readable?.historyAnchorId },
            ).collect { raw ->
                if (raw.readable) readable = raw
            }
        }
        runCurrent()
        val hello = SessionMessage("u1", "user", "hello", false)
        val loaded = SessionSnapshot("s", "live", listOf(hello), historyHasMore = true, historyAnchorId = "u1")
        fake.emitted.emit(RuntimeEmission(1, RuntimeEvent.SessionUpdated(loaded)))
        runCurrent()
        fake.mutable.value = RuntimeStatus(phase = RuntimePhase.READY, generation = 2)
        runCurrent()
        assertEquals(RuntimeCommand.WatchSession("s", historyStart = null, historyAnchorId = "u1"), fake.commands.last())
        job.cancelAndJoin(); owner.clear()
    }

    @Test fun leaseLossBackoffEscalatesAcrossFailedStartingFailedPausesInBackgroundAndRecoversImmediatelyOnForeground() = runTest {
        val scope = RuntimeScope("account", "workspace")
        val fake = Fake(scope)
        val owner = RuntimeOwner({ fake }, StandardTestDispatcher(testScheduler))
        owner.activate(scope); runCurrent()
        val recoveryTimes = mutableListOf<Long>()
        val repository = ChatRepository(
            owner,
            recoverConnection = {
                recoveryTimes += testScheduler.currentTime
                // Simulate FAILED -> STARTING -> FAILED on each recovery attempt.
                val nextGen = fake.mutable.value.generation + 1
                fake.mutable.value = RuntimeStatus(phase = RuntimePhase.STARTING, generation = nextGen)
                fake.mutable.value = RuntimeStatus(phase = RuntimePhase.FAILED, generation = nextGen)
            },
        )
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.observe(scope, "s").collect {}
        }
        runCurrent()

        fake.mutable.value = RuntimeStatus(phase = RuntimePhase.FAILED, generation = 1)
        runCurrent()
        assertEquals(emptyList<Long>(), recoveryTimes)

        // Attempt 0: 1s backoff -> FAILED -> STARTING -> FAILED.
        advanceTimeBy(999); runCurrent()
        assertEquals(emptyList<Long>(), recoveryTimes)
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf(1_000L), recoveryTimes)

        // Attempt 1 must escalate to 2s (t = 3_000ms, not reset to 1s across STARTING).
        advanceTimeBy(1_999); runCurrent()
        assertEquals(listOf(1_000L), recoveryTimes)
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf(1_000L, 3_000L), recoveryTimes)

        // Attempt 2 escalates to 4s (t = 7_000ms).
        advanceTimeBy(3_999); runCurrent()
        assertEquals(listOf(1_000L, 3_000L), recoveryTimes)
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf(1_000L, 3_000L, 7_000L), recoveryTimes)

        // Backgrounding pauses all retries completely.
        owner.setActive(false); runCurrent()
        advanceTimeBy(120_000); runCurrent()
        assertEquals(listOf(1_000L, 3_000L, 7_000L), recoveryTimes)

        // Returning to foreground triggers recoverConnection immediately (0 ms delay) and resets backoff.
        owner.setActive(true); runCurrent()
        assertEquals(listOf(1_000L, 3_000L, 7_000L, 127_000L), recoveryTimes)

        // Subsequent failure after foreground recovery restarts backoff at 1s (t = 128_000ms).
        advanceTimeBy(999); runCurrent()
        assertEquals(listOf(1_000L, 3_000L, 7_000L, 127_000L), recoveryTimes)
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf(1_000L, 3_000L, 7_000L, 127_000L, 128_000L), recoveryTimes)

        job.cancelAndJoin(); owner.clear()
    }

    @Test fun disconnectedSessionUpdatedRewatchesInPlaceWithBackoffWithoutClosingSession() = runTest {
        val scope = RuntimeScope("account", "workspace")
        val fake = Fake(scope)
        val owner = RuntimeOwner({ fake }, StandardTestDispatcher(testScheduler))
        owner.activate(scope); runCurrent()
        val delays = mutableListOf<Long>()
        val repository = ChatRepository(owner, sleep = { ms -> delays += ms; delay(ms) })
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.observe(scope, "s").collect {}
        }
        runCurrent()
        assertEquals(1, fake.commands.count { it is RuntimeCommand.WatchSession })
        assertEquals(0, fake.commands.count { it is RuntimeCommand.CloseSession })

        // Establish live session, then drop to offline in JS while WebView stays READY.
        fake.emitted.emit(RuntimeEmission(1, RuntimeEvent.SessionUpdated(SessionSnapshot("s", "live", emptyList()))))
        runCurrent()
        fake.emitted.emit(RuntimeEmission(1, RuntimeEvent.SessionUpdated(SessionSnapshot("s", "offline", emptyList()))))
        runCurrent()

        advanceTimeBy(1_000); runCurrent()
        assertEquals(2, fake.commands.count { it is RuntimeCommand.WatchSession })
        assertEquals(0, fake.commands.count { it is RuntimeCommand.CloseSession })
        assertEquals(listOf(1_000L), delays)

        // Second offline escalates to 2s without closing the session.
        fake.emitted.emit(RuntimeEmission(1, RuntimeEvent.SessionUpdated(SessionSnapshot("s", "offline", emptyList()))))
        runCurrent()
        advanceTimeBy(2_000); runCurrent()
        assertEquals(3, fake.commands.count { it is RuntimeCommand.WatchSession })
        assertEquals(0, fake.commands.count { it is RuntimeCommand.CloseSession })
        assertEquals(listOf(1_000L, 2_000L), delays)

        // Reaching live resets backoff to 1s on the next drop.
        fake.emitted.emit(RuntimeEmission(1, RuntimeEvent.SessionUpdated(SessionSnapshot("s", "live", emptyList()))))
        runCurrent()
        fake.emitted.emit(RuntimeEmission(1, RuntimeEvent.SessionUpdated(SessionSnapshot("s", "failed", emptyList()))))
        runCurrent()
        advanceTimeBy(1_000); runCurrent()
        assertEquals(4, fake.commands.count { it is RuntimeCommand.WatchSession })
        assertEquals(0, fake.commands.count { it is RuntimeCommand.CloseSession })
        assertEquals(listOf(1_000L, 2_000L, 1_000L), delays)

        job.cancelAndJoin(); runCurrent()
        assertEquals(1, fake.commands.count { it is RuntimeCommand.CloseSession })
        owner.clear()
    }

    @Test fun autoReconnectFalseNeverTriggersRecoveryOrRewatch() = runTest {
        val scope = RuntimeScope("account", "workspace")
        val fake = Fake(scope)
        val owner = RuntimeOwner({ fake }, StandardTestDispatcher(testScheduler))
        owner.activate(scope); runCurrent()
        var recoveries = 0
        val repository = ChatRepository(owner, recoverConnection = { recoveries++ })
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.observe(scope, "s", autoReconnect = false).collect {}
        }
        runCurrent()
        assertEquals(1, fake.commands.count { it is RuntimeCommand.WatchSession })

        fake.emitted.emit(RuntimeEmission(1, RuntimeEvent.SessionUpdated(SessionSnapshot("s", "offline", emptyList()))))
        advanceTimeBy(60_000); runCurrent()
        assertEquals(1, fake.commands.count { it is RuntimeCommand.WatchSession })

        fake.mutable.value = RuntimeStatus(phase = RuntimePhase.FAILED, generation = 1)
        advanceTimeBy(60_000); runCurrent()
        assertEquals(0, recoveries)

        job.cancelAndJoin(); owner.clear()
    }

    @Test fun retryReadPropagatesCancellationExhaustsBoundedRetriesAndClassifiesRuntimeFaults() = runTest {
        // Cancellation propagates immediately without sleeping.
        val cancelDelays = mutableListOf<Long>()
        var cancelled = false
        try {
            retryRead(policy = ReadBackoffPolicy.TransientRead, sleep = { cancelDelays += it }) {
                throw CancellationException("caller_cancelled")
            }
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertTrue(cancelDelays.isEmpty())

        // Exhausting bounded retries throws the final transient failure.
        val exhaustDelays = mutableListOf<Long>()
        var attempts = 0
        val finalError = runCatching {
            retryRead(policy = ReadBackoffPolicy.TransientRead, sleep = { exhaustDelays += it }) {
                attempts++
                throw RuntimeException(RuntimeFault("timeout_$attempts", RuntimeErrorCategory.NETWORK))
            }
        }.exceptionOrNull()
        assertEquals("timeout_5", finalError?.message)
        assertEquals(5, attempts)
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L), exhaustDelays)

        // RuntimeErrorCategory + RuntimeFault classification.
        assertFalse(RuntimeException(RuntimeFault("unsupported_command", RuntimeErrorCategory.UNSUPPORTED)).readRetryable)
        assertFalse(RuntimeException(RuntimeFault("auth_expired", RuntimeErrorCategory.AUTH)).readRetryable)
        assertFalse(RuntimeException(RuntimeFault("invalid_reply", RuntimeErrorCategory.PROTOCOL)).readRetryable)
        assertFalse(RuntimeException(RuntimeFault("already_exists", RuntimeErrorCategory.BUSINESS)).readRetryable)
        assertFalse(RuntimeException(RuntimeFault("scope_changed", RuntimeErrorCategory.CANCELLED)).readRetryable)
        assertFalse(RuntimeException(RuntimeFault("runtime_command_failed:permission_denied", RuntimeErrorCategory.RUNTIME)).readRetryable)
        assertFalse(RuntimeException(RuntimeFault("runtime_command_failed:forbidden", RuntimeErrorCategory.RUNTIME)).readRetryable)
        assertFalse(RuntimeException(RuntimeFault("runtime_command_failed:session_archived", RuntimeErrorCategory.RUNTIME)).readRetryable)
        assertFalse(RuntimeException(RuntimeFault("runtime_command_failed:session_not_found", RuntimeErrorCategory.RUNTIME)).readRetryable)
        assertTrue(RuntimeException(RuntimeFault("runtime_suspended", RuntimeErrorCategory.CANCELLED)).readRetryable)
        assertTrue(RuntimeException(RuntimeFault("runtime_replaced", RuntimeErrorCategory.CANCELLED)).readRetryable)
        assertTrue(RuntimeException(RuntimeFault("runtime_stopped", RuntimeErrorCategory.CANCELLED)).readRetryable)
        assertTrue(RuntimeException(RuntimeFault("timeout", RuntimeErrorCategory.NETWORK)).readRetryable)
        assertTrue(RuntimeException(RuntimeFault("runtime_command_failed:transient_io", RuntimeErrorCategory.RUNTIME)).readRetryable)
    }

    @Test fun peekUsesEnsureAndReleaseWithoutDisruptingForegroundWatchAndCachesPerScope() = runTest {
        val scopeA = RuntimeScope("account", "ws-a")
        val scopeB = RuntimeScope("account", "ws-b")
        val fakeA = Fake(scopeA)
        val fakeB = Fake(scopeB)
        val owner = RuntimeOwner({ if (it == scopeA) fakeA else fakeB }, StandardTestDispatcher(testScheduler))
        owner.activate(scopeA); runCurrent()
        val repository = ChatRepository(owner)

        val peeked1 = mutableListOf<SessionSnapshot?>()
        val job1 = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.peek(scopeA, "s1").toList(peeked1)
        }
        runCurrent()
        assertEquals(listOf(RuntimeCommand.EnsureSession("s1")), fakeA.commands)
        assertTrue(fakeA.commands.none { it is RuntimeCommand.WatchSession || it is RuntimeCommand.CloseSession })

        val snap = SessionSnapshot("s1", "live", listOf(SessionMessage("u1", "user", "hello", false)))
        fakeA.emitted.emit(RuntimeEmission(1, RuntimeEvent.SessionCached(snap)))
        runCurrent()
        assertEquals(snap, peeked1.last())

        job1.cancelAndJoin(); runCurrent()
        assertEquals(RuntimeCommand.ReleaseReserve("s1"), fakeA.commands.last())
        assertTrue(fakeA.commands.none { it is RuntimeCommand.CloseSession })

        // Second peek in the same scope replays the cached snapshot immediately before live updates arrive.
        val peeked2 = mutableListOf<SessionSnapshot?>()
        val job2 = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.peek(scopeA, "s1").toList(peeked2)
        }
        runCurrent()
        assertEquals(snap, peeked2.first())
        job2.cancelAndJoin(); runCurrent()

        // Switching scope clears cached snapshots from the previous workspace.
        owner.activate(scopeB); runCurrent()
        val peekedB = mutableListOf<SessionSnapshot?>()
        val jobB = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.peek(scopeB, "s1").toList(peekedB)
        }
        runCurrent()
        assertTrue(peekedB.isEmpty())
        jobB.cancelAndJoin(); owner.clear()
    }

    @Test fun overflowSessionStopsAutoReconnectPreservesShownTranscriptAndNeverCachesPreview() = runTest {
        val scope = RuntimeScope("account", "workspace")
        val fake = Fake(scope)
        val owner = RuntimeOwner({ fake }, StandardTestDispatcher(testScheduler))
        owner.activate(scope); runCurrent()
        val delays = mutableListOf<Long>()
        val repository = ChatRepository(owner, sleep = { ms -> delays += ms; delay(ms) })
        var readable: SessionSnapshot? = null
        val shown = mutableListOf<SessionSnapshot>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.observe(scope, "s-huge").collect { raw ->
                shown += raw.shown(readable)
                if (raw.readable) readable = raw
            }
        }
        runCurrent()
        assertEquals(1, fake.commands.count { it is RuntimeCommand.WatchSession })

        val hello = SessionMessage("u1", "user", "hello", false)
        val loaded = SessionSnapshot("s-huge", "live", listOf(hello))
        fake.emitted.emit(RuntimeEmission(1, RuntimeEvent.SessionUpdated(loaded)))
        runCurrent()
        assertEquals(listOf(hello), shown.last().messages)
        assertFalse(shown.last().overflow)

        // Emit terminal overflow envelope: keeps previously shown transcript readable, marks overflow, and stops rewatching.
        val overflow = SessionSnapshot("s-huge", "offline", emptyList(), sendReady = false, controlReady = false, overflow = true)
        fake.emitted.emit(RuntimeEmission(1, RuntimeEvent.SessionUpdated(overflow)))
        runCurrent()
        assertEquals("offline", shown.last().status)
        assertTrue(shown.last().overflow)
        assertEquals(listOf(hello), shown.last().messages)
        assertFalse(shown.last().sendReady)
        assertFalse(shown.last().controlReady)

        advanceTimeBy(120_000); runCurrent()
        assertEquals("Overflow session must not auto-rewatch", 1, fake.commands.count { it is RuntimeCommand.WatchSession })
        assertTrue(delays.isEmpty())
        job.cancelAndJoin(); owner.clear()
    }

    @Test fun sessionLimitFaultOnWatchOrPeekTerminatesWithOverflowWithoutRetrying() = runTest {
        val scope = RuntimeScope("account", "workspace")
        var watchAttempts = 0
        var ensureAttempts = 0
        val fake = object : CloudRuntime {
            override val scope = scope
            val mutable = MutableStateFlow(RuntimeStatus(phase = RuntimePhase.READY, generation = 1))
            override val state = mutable.asStateFlow()
            val emitted = MutableSharedFlow<RuntimeEmission>(extraBufferCapacity = 8)
            override val events = emitted.asSharedFlow()
            override suspend fun start() {}
            override suspend fun stop() {}
            override suspend fun setActive(active: Boolean) {}
            override suspend fun execute(command: RuntimeCommand): RuntimeResult = when (command) {
                is RuntimeCommand.WatchSession -> {
                    watchAttempts += 1
                    throw RuntimeException(RuntimeFault("session_limit", RuntimeErrorCategory.RUNTIME))
                }
                is RuntimeCommand.EnsureSession -> {
                    ensureAttempts += 1
                    throw RuntimeException(RuntimeFault("session_limit", RuntimeErrorCategory.RUNTIME))
                }
                else -> RuntimeResult.Accepted
            }
        }
        assertFalse(RuntimeException(RuntimeFault("session_limit", RuntimeErrorCategory.RUNTIME)).readRetryable)

        val owner = RuntimeOwner({ fake }, StandardTestDispatcher(testScheduler))
        owner.activate(scope); runCurrent()
        val repository = ChatRepository(owner)

        val observed = mutableListOf<SessionSnapshot>()
        val watchJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.observe(scope, "s-quarantined").toList(observed)
        }
        advanceTimeBy(60_000); runCurrent()
        assertEquals(1, watchAttempts)
        assertTrue(observed.last().overflow)
        assertEquals("offline", observed.last().status)
        watchJob.cancelAndJoin()

        val peeked = mutableListOf<SessionSnapshot?>()
        val peekJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.peek(scope, "s-quarantined").toList(peeked)
        }
        runCurrent()
        assertEquals(1, ensureAttempts)
        assertEquals(true, peeked.last()?.overflow)
        peekJob.cancelAndJoin(); owner.clear()
    }
}
