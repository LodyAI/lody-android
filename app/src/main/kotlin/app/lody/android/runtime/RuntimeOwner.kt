package app.lody.android.runtime

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Account/workspace lease. All mutations run on the injected platform executor. */
class RuntimeOwner(private val factory: (RuntimeScope) -> CloudRuntime, private val dispatcher: CoroutineDispatcher, private val admit: (RuntimeScope) -> Unit = {}) {
    private class Lease(val runtime: CloudRuntime, val job: CompletableJob, val tasks: CoroutineScope)
    private var current: Lease? = null
    @Volatile private var active = true
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(OwnedRuntimeState(active = active))
    val state: StateFlow<OwnedRuntimeState> = mutableState.asStateFlow()
    private val mutablePresence = MutableStateFlow(MachinePresenceInfo())
    val presence: StateFlow<MachinePresenceInfo> = mutablePresence.asStateFlow()
    private val mutableEvents = MutableSharedFlow<ScopedRuntimeEvent>()
    val events: Flow<ScopedRuntimeEvent> = mutableEvents.asSharedFlow()
    suspend fun activate(scope: RuntimeScope) = withContext(dispatcher) {
        mutex.withLock {
            admit(scope)
            if (current?.runtime?.scope == scope) return@withLock
            withContext(NonCancellable) { release() }
            val runtime = factory(scope)
            val job = SupervisorJob()
            val lease = Lease(runtime, job, CoroutineScope(dispatcher + job))
            current = lease
            mutableState.value = OwnedRuntimeState(scope, runtime.state.value, active)
            lease.tasks.launch { runtime.state.collect { if (current === lease) mutableState.value = OwnedRuntimeState(scope, it, active) } }
            lease.tasks.launch {
                runtime.events.collect {
                    if (current === lease && it.generation == runtime.state.value.generation) {
                        val event = it.event
                        if (event is RuntimeEvent.PresenceUpdated) {
                            val previous = mutablePresence.value
                            val next = event.presence
                            mutablePresence.value = next
                            val livenessChanged = previous.live != next.live || previous.onlineMachineIds != next.onlineMachineIds
                            mutableEvents.emit(ScopedRuntimeEvent(scope, event, it.generation))
                            if (livenessChanged) {
                                mutableEvents.emit(ScopedRuntimeEvent(scope, RuntimeEvent.CreationChanged(), it.generation))
                            }
                        } else {
                            mutableEvents.emit(ScopedRuntimeEvent(scope, event, it.generation))
                        }
                    }
                }
            }
            try { runtime.setActive(active); runtime.start() }
            catch (error: Throwable) { withContext(NonCancellable) { release() }; throw error }
        }
    }
    private suspend fun release() {
        val old = current
        current = null
        mutableState.value = OwnedRuntimeState(active = active)
        mutablePresence.value = MachinePresenceInfo()
        old?.job?.cancel()
        old?.runtime?.stop()
    }
    suspend fun clear() = withContext(dispatcher) { mutex.withLock { withContext(NonCancellable) { release() } } }
    suspend fun setActive(active: Boolean) = withContext(dispatcher) {
        mutex.withLock {
            this@RuntimeOwner.active = active
            mutableState.value = mutableState.value.copy(active = active)
            current?.runtime?.setActive(active)
        }
    }
    suspend fun suspendRuntime(drainTimeoutMs: Long = 4_000L) = withContext(dispatcher) {
        mutex.withLock {
            (current?.runtime as? SuspendableCloudRuntime)?.suspendRuntime(drainTimeoutMs)
        }
    }
    suspend fun resumeRuntime() = withContext(dispatcher) {
        mutex.withLock {
            (current?.runtime as? SuspendableCloudRuntime)?.resumeRuntime()
        }
    }
    suspend fun trimMemory(maxBytes: Long, maxRooms: Int) = withContext(dispatcher) {
        val runtime = mutex.withLock { current?.runtime as? SuspendableCloudRuntime }
        runtime?.trimMemory(maxBytes, maxRooms)
    }
    suspend fun lockE2ee(workspaceId: String? = null, reason: String) = withContext(dispatcher) {
        mutex.withLock {
            (current?.runtime as? SuspendableCloudRuntime)?.lockE2ee(workspaceId, reason)
        }
    }
    suspend fun <T> use(scope: RuntimeScope, block: suspend (CloudRuntime) -> T): T = withContext(dispatcher) {
        admit(scope)
        val lease = current?.takeIf { it.runtime.scope == scope } ?: throw scopeChanged()
        val task = lease.tasks.async { block(lease.runtime) }
        try {
            val result = task.await()
            if (current !== lease) throw scopeChanged()
            result
        } finally { task.cancel() }
    }
    private fun scopeChanged() = RuntimeException(RuntimeFault("scope_changed", RuntimeErrorCategory.CANCELLED))
}
