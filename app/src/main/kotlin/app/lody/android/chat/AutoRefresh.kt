package app.lody.android.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.lody.android.runtime.ReadBackoffPolicy
import app.lody.android.runtime.retryRead
import kotlinx.coroutines.CancellationException

/**
 * Invokes [onReturn] whenever the host lifecycle transitions back to `STARTED` after its initial
 * start, without polluting `LaunchedEffect` keys with an incrementing counter.
 */
@Composable
internal fun OnForegroundReturn(onReturn: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val latest by rememberUpdatedState(onReturn)
    DisposableEffect(owner) {
        var sawStart = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                if (sawStart) latest() else sawStart = true
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}

/** Single-attempt result produced by a read-only [rememberAutoRefresh] loader. */
internal sealed interface AutoRefreshOutcome<out T, out E> {
    data class Ready<T>(val value: T) : AutoRefreshOutcome<T, Nothing>
    data class Failed<E>(val error: E, val retryable: Boolean) : AutoRefreshOutcome<Nothing, E>
}

/** Observable state of a read-only [rememberAutoRefresh] loader. */
internal sealed interface AutoRefreshState<out T, out E> {
    data object Loading : AutoRefreshState<Nothing, Nothing>
    data class Ready<T>(val value: T) : AutoRefreshState<T, Nothing>
    data class Failed<E>(val error: E, val retryable: Boolean) : AutoRefreshState<Nothing, E>
}

/**
 * Owns state, manual refresh generation, and foreground re-arm generation separately so a
 * foreground return never masks a subsequent user-initiated [refresh] call.
 */
@Stable
internal class AutoRefreshController<T, E>(initial: T? = null) {
    var state: AutoRefreshState<T, E> by mutableStateOf(
        if (initial != null) AutoRefreshState.Ready(initial) else AutoRefreshState.Loading,
    )
        internal set

    var manualGeneration: Int by mutableIntStateOf(0)
        private set

    var foregroundGeneration: Int by mutableIntStateOf(0)
        private set

    internal var lastHandledManualGeneration: Int = 0

    /** Forces a fresh read regardless of the current state (including `Ready` or permanent `Failed`). */
    fun refresh() {
        manualGeneration += 1
    }

    /** Re-arms only when bounded retries exhausted on a retryable failure. */
    internal fun onForegroundReturn() {
        val current = state
        if (current is AutoRefreshState.Failed && current.retryable) {
            foregroundGeneration += 1
        }
    }
}

/**
 * Runs a read-only suspending [load] with bounded exponential backoff ([policy]) and automatic
 * foreground re-arm on retryable failures. Never use for writes or mutations.
 */
@Composable
internal fun <T, E> rememberAutoRefresh(
    vararg keys: Any?,
    enabled: Boolean = true,
    initial: T? = null,
    policy: ReadBackoffPolicy = ReadBackoffPolicy.TransientRead,
    onError: (Exception) -> AutoRefreshOutcome.Failed<E>,
    load: suspend () -> AutoRefreshOutcome<T, E>,
): AutoRefreshController<T, E> {
    val controller = remember(*keys) { AutoRefreshController<T, E>(initial) }
    val latestLoad by rememberUpdatedState(load)
    val latestOnError by rememberUpdatedState(onError)

    OnForegroundReturn {
        controller.onForegroundReturn()
    }

    LaunchedEffect(*keys, enabled, controller.manualGeneration, controller.foregroundGeneration) {
        if (!enabled) return@LaunchedEffect
        val isManualRefresh = controller.manualGeneration != controller.lastHandledManualGeneration
        if (controller.state is AutoRefreshState.Ready && !isManualRefresh) return@LaunchedEffect
        controller.lastHandledManualGeneration = controller.manualGeneration
        controller.state = AutoRefreshState.Loading
        val outcome = retryRead(
            policy = policy,
            shouldRetryResult = { it is AutoRefreshOutcome.Failed && it.retryable },
        ) {
            try {
                latestLoad()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                latestOnError(error)
            }
        }
        controller.state = when (outcome) {
            is AutoRefreshOutcome.Ready -> AutoRefreshState.Ready(outcome.value)
            is AutoRefreshOutcome.Failed -> AutoRefreshState.Failed(outcome.error, outcome.retryable)
        }
    }

    return controller
}
