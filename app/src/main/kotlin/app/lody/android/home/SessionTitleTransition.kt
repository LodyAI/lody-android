package app.lody.android.home

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import app.lody.android.designsystem.LodyMotion

internal data class SessionTitleTransitionScope(
    val shared: SharedTransitionScope,
    val visibility: AnimatedVisibilityScope,
)

internal val LocalSessionTitleTransition = compositionLocalOf<SessionTitleTransitionScope?> { null }

internal fun sessionTitleTransitionKey(sessionId: String): String = "session-title:$sessionId"

/**
 * Shared-element bounds modifier that flies a conversation title between its `ChatRow` position
 * and `ChatHeader` across `HomeActivity`'s route transition. Outside a `SharedTransitionLayout`
 * (previews, isolated probes, or tests) it is a no-op.
 */
@Composable
internal fun Modifier.sessionTitleSharedBounds(sessionId: String): Modifier {
    val scope = LocalSessionTitleTransition.current ?: return this
    if (sessionId.isBlank()) return this
    return with(scope.shared) {
        this@sessionTitleSharedBounds.sharedBounds(
            sharedContentState = rememberSharedContentState(sessionTitleTransitionKey(sessionId)),
            animatedVisibilityScope = scope.visibility,
            enter = fadeIn(tween(LodyMotion.baseMillis)),
            exit = fadeOut(tween(LodyMotion.baseMillis)),
            boundsTransform = { _, _ -> tween(LodyMotion.slowMillis) },
            resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
            zIndexInOverlay = 1f,
        )
    }
}
