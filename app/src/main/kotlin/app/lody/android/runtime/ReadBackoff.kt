package app.lody.android.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Marks a domain failure that declares whether a read-only operation is safe and worthwhile to
 * auto-retry. Strictly for reads: writes and mutations must never be auto-retried.
 */
interface RetryableReadFailure {
    val readRetryable: Boolean
}

/**
 * Exponential-backoff schedules for read-only operations and live-connection recovery.
 * Never apply any policy here to writes or mutations.
 */
enum class ReadBackoffPolicy(
    val delaysMs: LongArray,
    val repeatsLastDelay: Boolean,
) {
    /** Ongoing live conversation reconnection while foreground-visible: 1s → 2s → 4s → 8s → 16s → 30s (capped). */
    Connection(longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L), repeatsLastDelay = true),

    /** Bounded retries for transient RPC/data reads in conversation sheets, mentions & options: 1s → 2s → 4s → 8s. */
    TransientRead(longArrayOf(1_000L, 2_000L, 4_000L, 8_000L), repeatsLastDelay = false),

    /** Bounded retries for transient conversation image/media fetches: 1s → 2s → 4s → 8s → 16s. */
    Media(longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L), repeatsLastDelay = false),

    /** Single attempt without backoff (e.g. composables whose loader owns backoff internally). */
    None(longArrayOf(), repeatsLastDelay = false),
    ;

    /** Delay in ms before retry [attempt] (0-based), or null when bounded retries are exhausted. */
    fun delayMs(attempt: Int): Long? {
        if (attempt < 0 || delaysMs.isEmpty()) return null
        if (attempt < delaysMs.size) return delaysMs[attempt]
        return if (repeatsLastDelay) delaysMs.last() else null
    }
}

/**
 * Classifies whether a thrown read failure should be retried. Domain exceptions implement
 * [RetryableReadFailure]; unknown transport/IO exceptions default to retryable.
 */
internal fun Throwable.isRetryableRead(): Boolean = when (this) {
    is CancellationException -> false
    is RetryableReadFailure -> readRetryable
    else -> true
}

/**
 * Runs a read-only suspending [block] with exponential backoff on retryable errors or retryable results.
 * [onIntermediateResult] lets callers surface partial results while retries continue.
 */
internal suspend fun <T> retryRead(
    policy: ReadBackoffPolicy = ReadBackoffPolicy.TransientRead,
    shouldRetryResult: (T) -> Boolean = { false },
    shouldRetryError: (Throwable) -> Boolean = Throwable::isRetryableRead,
    onIntermediateResult: ((T) -> Unit)? = null,
    sleep: suspend (Long) -> Unit = { delay(it) },
    block: suspend () -> T,
): T {
    var attempt = 0
    while (true) {
        try {
            val value = block()
            if (shouldRetryResult(value)) {
                onIntermediateResult?.invoke(value)
                val wait = policy.delayMs(attempt)
                if (wait != null) {
                    attempt++
                    sleep(wait)
                    continue
                }
            }
            return value
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val wait = if (shouldRetryError(error)) policy.delayMs(attempt) else null
            if (wait == null) throw error
            attempt++
            sleep(wait)
        }
    }
}
