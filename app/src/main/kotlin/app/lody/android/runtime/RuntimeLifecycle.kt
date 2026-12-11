package app.lody.android.runtime

import android.content.ComponentCallbacks2
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Process lifecycle & OS memory-trim coordinator, independently of any Activity or destination.
 *
 * - `onStop`: debounces for [suspendDebounceMs] (2.5 s by default) to avoid suspending across
 *   transient system sheets (permissions, biometrics, CredentialManager, photo picker), then
 *   calls `suspendRuntime(4_000)` on [ioDispatcher].
 * - `onStart`: cancels any pending suspend debounce and calls `resumeRuntime()` if suspended.
 * - `onTrimMemory`: forwards running/hidden memory pressure trims and ensures backgrounded
 *   runtimes are suspended immediately (`D3 = 3A`: never calls `lock()` on background/screen lock).
 */
internal class RuntimeLifecycle(
    private val owner: RuntimeOwner,
    private val tasks: CoroutineScope,
    private val networks: Flow<Boolean>,
    private val suspendDebounceMs: Long = SUSPEND_DEBOUNCE_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val recovered: () -> Unit,
) : DefaultLifecycleObserver {
    private var foreground = false
    private var networkAvailable = false
    private var suspended = false
    private var suspendJob: Job? = null

    init {
        tasks.launch { owner.setActive(false) }
        observe()
    }

    private fun observe() {
        tasks.launch {
            networks.collect {
                networkAvailable = it
                if (it && foreground) recovered()
            }
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        suspendJob?.cancel()
        suspendJob = null
        foreground = true
        tasks.launch {
            this@RuntimeLifecycle.owner.setActive(true)
            if (suspended) {
                suspended = false
                withContext(ioDispatcher) {
                    this@RuntimeLifecycle.owner.resumeRuntime()
                }
            }
            if (networkAvailable && foreground) recovered()
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        foreground = false
        tasks.launch {
            this@RuntimeLifecycle.owner.setActive(false)
        }
        suspendJob?.cancel()
        suspendJob = tasks.launch {
            delay(suspendDebounceMs)
            if (!foreground) {
                suspended = true
                withContext(ioDispatcher) {
                    this@RuntimeLifecycle.owner.suspendRuntime(SUSPEND_DRAIN_TIMEOUT_MS)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    fun onTrimMemory(level: Int) {
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                tasks.launch(ioDispatcher) {
                    owner.trimMemory(TRIM_RUNNING_MAX_BYTES, TRIM_RUNNING_MAX_ROOMS)
                }
            }
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> {
                if (!foreground) {
                    suspendJob?.cancel()
                    suspendJob = null
                    tasks.launch(ioDispatcher) {
                        suspended = true
                        owner.suspendRuntime(SUSPEND_DRAIN_TIMEOUT_MS)
                    }
                } else {
                    tasks.launch(ioDispatcher) {
                        owner.trimMemory(TRIM_BACKGROUND_MAX_BYTES, TRIM_BACKGROUND_MAX_ROOMS)
                    }
                }
            }
        }
    }

    companion object {
        const val SUSPEND_DEBOUNCE_MS = 2_500L
        const val SUSPEND_DRAIN_TIMEOUT_MS = 4_000L
        const val TRIM_RUNNING_MAX_BYTES = 8L * 1024L * 1024L
        const val TRIM_RUNNING_MAX_ROOMS = 4
        const val TRIM_BACKGROUND_MAX_BYTES = 2L * 1024L * 1024L
        const val TRIM_BACKGROUND_MAX_ROOMS = 1
    }
}
