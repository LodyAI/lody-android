package app.lody.android.chat

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import app.lody.android.auth.AuthFailure
import app.lody.android.designsystem.LodyDarkColors
import app.lody.android.designsystem.LodyElevations
import app.lody.android.designsystem.LodyLightColors
import app.lody.android.designsystem.composeRadius
import app.lody.android.images.PermanentImageFetchException
import app.lody.android.runtime.ReadBackoffPolicy
import coil3.annotation.ExperimentalCoilApi
import coil3.network.HttpException
import coil3.network.NetworkResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoilApi::class)
class ImageStackPresentationTest {
    @Test
    fun stackCardsUseAnOpaqueSurfaceDistinctFromTheCanvas() {
        for (colors in listOf(LodyLightColors, LodyDarkColors)) {
            val surface = imageCardSurfaceColor(colors)
            assertEquals(1f, surface.alpha, 0f)
            assertNotEquals(colors.bgBase, surface)
        }
        assertEquals(0xFFF2F2F2.toInt(), imageCardSurfaceColor(LodyLightColors).toArgb())
        assertEquals(0xFF29292B.toInt(), imageCardSurfaceColor(LodyDarkColors).toArgb())
    }

    @Test
    fun onlyTheTopCardInAStackShowsLoadingOrFailureStatus() {
        assertTrue(imageStackShowsCardStatus(0))
        assertFalse(imageStackShowsCardStatus(1))
        assertFalse(imageStackShowsCardStatus(2))
        assertFalse(imageStackShowsCardStatus(3))
    }

    @Test
    fun cardStackElevationUsesDesignSystemShadowToken() {
        val card = LodyElevations.card
        assertEquals(12.dp, card.blur)
        // iOS `ChatImageStackCell` uses `CALayer.shadowRadius = 6` / y 2; the Figma/CSS blur
        // halves into a 6 dp Compose radius, so the rendered scale matches iOS.
        assertEquals(6.dp, card.composeRadius)
        assertEquals(2.dp, card.y)
        assertEquals(LodyLightColors.shadowSm, card.color(LodyLightColors))
        assertEquals(LodyDarkColors.shadowSm, card.color(LodyDarkColors))
    }

    private sealed interface ProbeOutcome {
        data object Success : ProbeOutcome
        data class Failure(val error: Throwable) : ProbeOutcome
    }

    private fun runPolicySequence(
        policy: ReadBackoffPolicy = ReadBackoffPolicy.Media,
        fetch: (usingOriginal: Boolean) -> ProbeOutcome,
    ): Triple<List<String>, List<Long>, Boolean?> {
        val targets = mutableListOf<String>()
        val delays = mutableListOf<Long>()
        var usingOriginal = false
        var retryAttempt = 0
        while (true) {
            targets += if (usingOriginal) "original" else "thumbnail"
            when (val result = fetch(usingOriginal)) {
                ProbeOutcome.Success -> return Triple(targets, delays, null)
                is ProbeOutcome.Failure -> when (
                    val action = nextImageErrorAction(result.error, usingOriginal, retryAttempt, policy)
                ) {
                    ImageLoadErrorAction.FallbackToOriginal -> {
                        usingOriginal = true
                        retryAttempt = 0
                    }
                    is ImageLoadErrorAction.RetryAfter -> {
                        delays += action.delayMs
                        retryAttempt = action.nextAttempt
                    }
                    is ImageLoadErrorAction.Fail -> return Triple(targets, delays, action.retryable)
                }
            }
        }
    }

    @Test
    fun thumbnail502FallsBackToOriginalImmediatelyWithoutBackoff() {
        val (targets, delays, failedRetryable) = runPolicySequence { usingOriginal ->
            if (!usingOriginal) ProbeOutcome.Failure(HttpException(NetworkResponse(code = 502)))
            else ProbeOutcome.Success
        }

        assertEquals(listOf("thumbnail", "original"), targets)
        assertTrue("Immediate fallback must not sleep: $delays", delays.isEmpty())
        assertEquals(null, failedRetryable)
    }

    @Test
    fun transientOutageRetriesOriginalOnlyWithoutTwoXAmplification() {
        var originalCalls = 0
        val (targets, delays, failedRetryable) = runPolicySequence { usingOriginal ->
            if (!usingOriginal) {
                ProbeOutcome.Failure(HttpException(NetworkResponse(code = 503)))
            } else {
                originalCalls++
                if (originalCalls < 3) ProbeOutcome.Failure(IOException("timeout"))
                else ProbeOutcome.Success
            }
        }

        // Attempt 0 tries thumb then original; retries 1 & 2 hit original only (no 2x thumb+original).
        assertEquals(listOf("thumbnail", "original", "original", "original"), targets)
        assertEquals(listOf(1_000L, 2_000L), delays)
        assertEquals(null, failedRetryable)

        // Exhausting all Media delays ends in a retryable failure ready for foreground re-arm.
        val (exhaustedTargets, exhaustedDelays, retryableAfterExhaustion) = runPolicySequence {
            ProbeOutcome.Failure(IOException("offline"))
        }
        assertEquals("thumbnail", exhaustedTargets.first())
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L), exhaustedDelays)
        assertEquals(true, retryableAfterExhaustion)
    }

    @Test
    fun permanentImageFailuresStopOnFirstAttemptWithoutSleeping() {
        val permanentErrors = listOf(
            "http404" to HttpException(NetworkResponse(code = 404)),
            "http403" to HttpException(NetworkResponse(code = 403)),
            "debug" to PermanentImageFetchException("debug"),
            "tooLarge" to PermanentImageFetchException("image_too_large"),
            "authExpired" to AuthFailure("auth_expired"),
            "decode" to IllegalStateException("corrupt_image"),
        )
        for ((tag, failure) in permanentErrors) {
            val (targets, delays, failedRetryable) = runPolicySequence { ProbeOutcome.Failure(failure) }
            assertEquals("tag=$tag must make only 1 request", listOf("thumbnail"), targets)
            assertTrue("tag=$tag must not sleep: $delays", delays.isEmpty())
            assertEquals("tag=$tag must not be retryable", false, failedRetryable)
            assertFalse("tag=$tag isRetryableImageError", isRetryableImageError(failure))
            assertFalse("tag=$tag shouldFallbackToOriginal", shouldFallbackToOriginal(failure))
        }
    }
}
