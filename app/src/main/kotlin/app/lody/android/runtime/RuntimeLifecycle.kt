package app.lody.android.runtime

import android.content.ComponentCallbacks2
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.lody.android.diagnostics.Diagnostics
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Process lifecycle & OS memory-trim coordinator, independently of any Activity or destination.
 *
 * Uses a single serial [coordinatorMutex] and monotonic [generation] lease counter so a late
 * background `onTrimMemory` or `onStop` suspend task can never overwrite or suspend a runtime
 * after `onStart` returns the app to the foreground.
 *
 * - `onStop`: debounces for [suspendDebounceMs] (2.5 s by default) to avoid suspending across
 *   transient system sheets (permissions, biometrics, CredentialManager, photo picker), then
 *   calls `suspendRuntime(4_000)` on [ioDispatcher] if still in background at the same generation.
 * - `onStart`: advances [generation], cancels/invalidates any in-flight background suspend or trim
 *   tasks, sets active, and calls `resumeRuntime()` if suspended.
 * - `onTrimMemory`: forwards running/hidden memory pressure trims and ensures backgrounded
 *   runtimes are suspended (`D3 = 3A`: never calls `lock()` on background/screen lock).
 */
internal class RuntimeLifecycle(
    private val owner: RuntimeOwner,
    private val tasks: CoroutineScope,
    private val networks: Flow<Boolean>,
    private val suspendDebounceMs: Long = SUSPEND_DEBOUNCE_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val recovered: () -> Unit,
) : DefaultLifecycleObserver {
    private val stateLock = Any()
    private val coordinatorMutex = Mutex()
    private var foreground = false
    private var networkAvailable = false
    private var suspended = false
    private var generation = 0L
    private var debounceJob: Job? = null
    private var pendingSuspendJob: Job? = null
    private val trimJobs = mutableSetOf<Job>()

    init {
        tasks.launch {
            coordinatorMutex.withLock {
                if (synchronized(stateLock) { !foreground && generation == 0L }) {
                    owner.setActive(false)
                }
            }
        }
        observe()
    }

    private fun observe() {
        tasks.launch {
            var lastAvailable: Boolean? = null
            networks.collect { available ->
                val (shouldRecover, isForeground) = synchronized(stateLock) {
                    networkAvailable = available
                    (available && foreground) to foreground
                }
                if (lastAvailable != available) {
                    lastAvailable = available
                    Diagnostics.record(
                        category = "network",
                        event = "availability_changed",
                        fields = mapOf(
                            "networkAvailable" to available.toString(),
                            "foreground" to isForeground.toString(),
                        ),
                    )
                }
                if (shouldRecover) recovered()
            }
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        Diagnostics.record("app", "foreground")
        val targetGen = synchronized(stateLock) {
            foreground = true
            val next = ++generation
            debounceJob?.cancel()
            debounceJob = null
            pendingSuspendJob?.cancel()
            pendingSuspendJob = null
            trimJobs.forEach { it.cancel() }
            trimJobs.clear()
            next
        }
        tasks.launch {
            coordinatorMutex.withLock {
                if (!isForegroundForGeneration(targetGen)) return@withLock
                this@RuntimeLifecycle.owner.setActive(true)
                if (suspended) {
                    suspended = false
                    Diagnostics.record("runtime", "runtime_resumed")
                    withContext(ioDispatcher) {
                        this@RuntimeLifecycle.owner.resumeRuntime()
                    }
                }
                val shouldRecover = synchronized(stateLock) {
                    networkAvailable && foreground && generation == targetGen
                }
                if (shouldRecover) recovered()
            }
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        Diagnostics.record("app", "background")
        Diagnostics.flush()
        val targetGen = synchronized(stateLock) {
            foreground = false
            val next = ++generation
            debounceJob?.cancel()
            debounceJob = null
            pendingSuspendJob?.cancel()
            pendingSuspendJob = null
            next
        }
        tasks.launch {
            coordinatorMutex.withLock {
                if (!isBackgroundForGeneration(targetGen)) return@withLock
                this@RuntimeLifecycle.owner.setActive(false)
            }
        }
        val job = tasks.launch(start = CoroutineStart.LAZY) {
            delay(suspendDebounceMs)
            if (!isBackgroundForGeneration(targetGen)) return@launch
            coordinatorMutex.withLock {
                suspendIfBackgroundAndMatching(targetGen)
            }
        }
        val shouldStart = synchronized(stateLock) {
            if (!foreground && generation == targetGen) {
                debounceJob = job
                true
            } else {
                false
            }
        }
        if (shouldStart) job.start() else job.cancel()
    }

    @Suppress("DEPRECATION")
    fun onTrimMemory(level: Int) {
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                val targetGen = synchronized(stateLock) { generation }
                launchTrackedTrim(
                    targetGen = targetGen,
                    maxBytes = TRIM_RUNNING_MAX_BYTES,
                    maxRooms = TRIM_RUNNING_MAX_ROOMS,
                    requireForeground = false,
                )
            }
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> {
                val (isForeground, targetGen) = synchronized(stateLock) { foreground to generation }
                if (!isForeground) {
                    val job = tasks.launch(start = CoroutineStart.LAZY) {
                        coordinatorMutex.withLock {
                            suspendIfBackgroundAndMatching(targetGen)
                        }
                    }
                    val shouldStart = synchronized(stateLock) {
                        if (!foreground && generation == targetGen) {
                            debounceJob?.cancel()
                            debounceJob = null
                            pendingSuspendJob?.cancel()
                            pendingSuspendJob = job
                            true
                        } else {
                            false
                        }
                    }
                    if (shouldStart) job.start() else job.cancel()
                } else {
                    launchTrackedTrim(
                        targetGen = targetGen,
                        maxBytes = TRIM_BACKGROUND_MAX_BYTES,
                        maxRooms = TRIM_BACKGROUND_MAX_ROOMS,
                        requireForeground = true,
                    )
                }
            }
        }
    }

    private fun launchTrackedTrim(
        targetGen: Long,
        maxBytes: Long,
        maxRooms: Int,
        requireForeground: Boolean,
    ) {
        val job = tasks.launch(start = CoroutineStart.LAZY) {
            try {
                coordinatorMutex.withLock {
                    val valid = synchronized(stateLock) {
                        generation == targetGen && (!requireForeground || foreground)
                    }
                    if (!valid) return@withLock
                    withContext(ioDispatcher) {
                        val stillValid = synchronized(stateLock) {
                            generation == targetGen && (!requireForeground || foreground)
                        }
                        if (!stillValid) return@withContext
                        owner.trimMemory(maxBytes, maxRooms)
                    }
                }
            } finally {
                val self = coroutineContext[Job]
                if (self != null) {
                    synchronized(stateLock) { trimJobs.remove(self) }
                }
            }
        }
        val shouldStart = synchronized(stateLock) {
            if (generation == targetGen && (!requireForeground || foreground)) {
                trimJobs.add(job)
                true
            } else {
                false
            }
        }
        if (shouldStart) job.start() else job.cancel()
    }

    private suspend fun suspendIfBackgroundAndMatching(targetGen: Long) {
        if (!isBackgroundForGeneration(targetGen) || suspended) return
        withContext(ioDispatcher) {
            if (!isBackgroundForGeneration(targetGen)) return@withContext
            suspended = true
            Diagnostics.record("runtime", "runtime_suspended")
            owner.suspendRuntime(SUSPEND_DRAIN_TIMEOUT_MS)
        }
    }

    private fun isForegroundForGeneration(targetGen: Long): Boolean =
        synchronized(stateLock) { foreground && generation == targetGen }

    private fun isBackgroundForGeneration(targetGen: Long): Boolean =
        synchronized(stateLock) { !foreground && generation == targetGen }

    companion object {
        const val SUSPEND_DEBOUNCE_MS = 2_500L
        const val SUSPEND_DRAIN_TIMEOUT_MS = 4_000L
        const val TRIM_RUNNING_MAX_BYTES = 8L * 1024L * 1024L
        const val TRIM_RUNNING_MAX_ROOMS = 4
        const val TRIM_BACKGROUND_MAX_BYTES = 2L * 1024L * 1024L
        const val TRIM_BACKGROUND_MAX_ROOMS = 1
    }
}
