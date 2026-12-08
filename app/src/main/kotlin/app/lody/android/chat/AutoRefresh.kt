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

    // Set when stale-while-revalidate kept a shown value after a retryable failure: a foreground
    // return should try the read again instead of waiting for the sheet to be reopened.
    internal var staleRetryableFailure: Boolean = false
        private set

    /** Forces a fresh read regardless of the current state (including `Ready` or permanent `Failed`). */
    fun refresh() {
        manualGeneration += 1
    }

    /** Re-arms only when bounded retries exhausted on a retryable failure, stale value or not. */
    internal fun onForegroundReturn() {
        val current = state
        if ((current is AutoRefreshState.Failed && current.retryable) || staleRetryableFailure) {
            foregroundGeneration += 1
        }
    }

    /**
     * Moves to [AutoRefreshState.Loading] unless [refreshWhileReady] keeps a shown value visible
     * while the read runs.
     */
    internal fun beginRead(wasReady: Boolean, refreshWhileReady: Boolean) {
        if (!refreshWhileReady || !wasReady) state = AutoRefreshState.Loading
    }

    /**
     * Applies one read outcome. With [refreshWhileReady] a retryable failure keeps the shown value
     * and records [staleRetryableFailure]; a permanent failure always replaces it with the error.
     */
    internal fun applyOutcome(
        outcome: AutoRefreshOutcome<T, E>,
        wasReady: Boolean,
        refreshWhileReady: Boolean,
    ) {
        when (outcome) {
            is AutoRefreshOutcome.Ready -> {
                staleRetryableFailure = false
                state = AutoRefreshState.Ready(outcome.value)
            }
            is AutoRefreshOutcome.Failed -> {
                if (!refreshWhileReady || !wasReady || !outcome.retryable) {
                    staleRetryableFailure = false
                    state = AutoRefreshState.Failed(outcome.error, outcome.retryable)
                } else {
                    staleRetryableFailure = true
                }
            }
        }
    }
}

/**
 * Runs a read-only suspending [load] with bounded exponential backoff ([policy]) and automatic
 * foreground re-arm on retryable failures. Never use for writes or mutations.
 *
 * With [refreshWhileReady] a value seeded by [initial] (or a previous read) stays visible while
 * [load] runs again: this is stale-while-revalidate, so a retryable background failure keeps the
 * stale value instead of replacing it with an error, and a foreground return retries it. A
 * permanent failure still shows its error. Leave it off for reads that must show loading.
 */
@Composable
internal fun <T, E> rememberAutoRefresh(
    vararg keys: Any?,
    enabled: Boolean = true,
    initial: T? = null,
    policy: ReadBackoffPolicy = ReadBackoffPolicy.TransientRead,
    refreshWhileReady: Boolean = false,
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
        val wasReady = controller.state is AutoRefreshState.Ready
        if (wasReady && !isManualRefresh && !refreshWhileReady) return@LaunchedEffect
        controller.lastHandledManualGeneration = controller.manualGeneration
        controller.beginRead(wasReady = wasReady, refreshWhileReady = refreshWhileReady)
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
        controller.applyOutcome(outcome, wasReady = wasReady, refreshWhileReady = refreshWhileReady)
    }

    return controller
}
