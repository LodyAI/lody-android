package app.lody.android.chat

import android.graphics.ImageDecoder
import android.os.Build
import androidx.compose.runtime.staticCompositionLocalOf
import app.lody.android.images.SessionImageUrls
import app.lody.android.runtime.ReadBackoffPolicy
import app.lody.android.runtime.RetryableReadFailure
import app.lody.android.runtime.TurnImage
import coil3.network.HttpException
import kotlinx.coroutines.CancellationException
import java.io.IOException

/** An image that could not be read; transient failures auto-retry with bounded Media backoff. */
class SessionImageFailure(
    val code: String,
    override val readRetryable: Boolean = false,
) : Exception(code), RetryableReadFailure {
    companion object {
        fun http(status: Int): SessionImageFailure =
            SessionImageFailure("http_$status", readRetryable = status == 408 || status == 429 || status in 500..599)

        fun network(): SessionImageFailure = SessionImageFailure("network", readRetryable = true)
        fun tooLarge(): SessionImageFailure = SessionImageFailure("too_large", readRetryable = false)
        fun decode(): SessionImageFailure = SessionImageFailure("decode", readRetryable = false)
        fun debug(): SessionImageFailure = SessionImageFailure("debug", readRetryable = false)
        fun unavailable(): SessionImageFailure = SessionImageFailure("unavailable", readRetryable = false)
    }
}

/**
 * Conversation identity supplied to [ImageCard] and [ImageViewer] to construct authenticated
 * Worker URLs and account-scoped Coil cache keys.
 */
internal data class SessionImageContext(
    val accountId: String,
    val workspaceId: String,
    val sessionId: String,
) {
    fun thumbnailUrl(image: TurnImage): String =
        SessionImageUrls.thumbnail(workspaceId, sessionId, image)

    fun originalUrl(image: TurnImage): String =
        SessionImageUrls.original(workspaceId, sessionId, image)

    fun thumbnailMemoryKey(image: TurnImage): String =
        "$accountId:${thumbnailUrl(image)}"

    fun originalMemoryKey(image: TurnImage): String =
        "$accountId:${originalUrl(image)}"

    fun thumbnailDiskKey(image: TurnImage): String =
        "$accountId:${thumbnailUrl(image)}"

    fun originalDiskKey(image: TurnImage): String =
        "$accountId:${originalUrl(image)}"
}

/** The conversation's image context; null outside a conversation (previews, unpinned probes). */
internal val LocalSessionImageContext = staticCompositionLocalOf<SessionImageContext?> { null }

/** Classifies whether a Coil image load failure is transient and safe to auto-retry. */
internal fun isRetryableImageError(throwable: Throwable): Boolean = when (throwable) {
    is CancellationException, is Error -> false
    is RetryableReadFailure -> throwable.readRetryable
    is HttpException -> throwable.response.code !in 400..499 ||
        throwable.response.code == 408 ||
        throwable.response.code == 429
    is IOException -> !(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && throwable is ImageDecoder.DecodeException)
    else -> false
}

/**
 * Matches iOS `ChatImageCell`: fall back immediately from thumbnail to original on HTTP 502 resize
 * failures and transient errors; stop immediately on permanent 401/403/404/410, decode, or guard failures.
 */
internal fun shouldFallbackToOriginal(throwable: Throwable): Boolean = when (throwable) {
    is CancellationException, is Error -> false
    is RetryableReadFailure -> throwable.readRetryable
    is HttpException -> throwable.response.code !in setOf(401, 403, 404, 410)
    else -> isRetryableImageError(throwable)
}

internal sealed interface ImageLoadErrorAction {
    data object FallbackToOriginal : ImageLoadErrorAction
    data class RetryAfter(val delayMs: Long, val nextAttempt: Int) : ImageLoadErrorAction
    data class Fail(val retryable: Boolean) : ImageLoadErrorAction
}

/** Computes the next bounded Media backoff action after an image request error. */
internal fun nextImageErrorAction(
    error: Throwable,
    usingOriginal: Boolean,
    retryAttempt: Int,
    policy: ReadBackoffPolicy = ReadBackoffPolicy.Media,
): ImageLoadErrorAction {
    if (!usingOriginal && shouldFallbackToOriginal(error)) {
        return ImageLoadErrorAction.FallbackToOriginal
    }
    if (!isRetryableImageError(error)) {
        return ImageLoadErrorAction.Fail(retryable = false)
    }
    val wait = policy.delayMs(retryAttempt)
    return if (wait != null) {
        ImageLoadErrorAction.RetryAfter(wait, retryAttempt + 1)
    } else {
        ImageLoadErrorAction.Fail(retryable = true)
    }
}
