package app.lody.android.chat

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import app.lody.android.auth.AuthFailure
import app.lody.android.designsystem.LodyDarkColors
import app.lody.android.designsystem.LodyElevations
import app.lody.android.designsystem.LodyLightColors
import app.lody.android.designsystem.composeRadius
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.TurnImage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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

    private fun fakeBitmap(w: Int = 10, h: Int = 10): ImageBitmap = object : ImageBitmap {
        override val width: Int = w
        override val height: Int = h
        override val config: ImageBitmapConfig = ImageBitmapConfig.Argb8888
        override val colorSpace: ColorSpace = ColorSpaces.Srgb
        override val hasAlpha: Boolean = true
        override fun readPixels(buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int) {}
        override fun prepareToDraw() {}
    }

    @Test
    fun thumbnail502FallsBackToOriginalImmediatelyWithoutBackoff() = runTest {
        val scope = RuntimeScope("acct-img-502", "ws-img-502")
        val image = TurnImage("img-502", "shot.png", null, 600, 400)
        val widths = mutableListOf<Int?>()
        val delays = mutableListOf<Long>()
        val expected = fakeBitmap()
        val source = SessionImageSource(
            reader = SessionImageReader { _, _, _, width ->
                widths += width
                if (width != null) throw SessionImageFailure.http(502)
                byteArrayOf(1, 2, 3)
            },
            scope = scope,
            sessionId = "s-502",
            sleep = { delays += it },
            decodeImage = { _, _ -> expected },
        )

        assertEquals(expected, source.bitmap(image, full = false))
        assertEquals(listOf(768, null), widths)
        assertTrue("Immediate fallback must not sleep: $delays", delays.isEmpty())
    }

    @Test
    fun transientOutageRetriesOriginalOnlyWithoutTwoXAmplification() = runTest {
        val scope = RuntimeScope("acct-img-retry", "ws-img-retry")
        val image = TurnImage("img-retry", "shot.png", null, 600, 400)
        val widths = mutableListOf<Int?>()
        val delays = mutableListOf<Long>()
        val expected = fakeBitmap()
        var originalCalls = 0
        val source = SessionImageSource(
            reader = SessionImageReader { _, _, _, width ->
                widths += width
                if (width != null) throw SessionImageFailure.http(503)
                originalCalls++
                if (originalCalls < 3) throw SessionImageFailure.network()
                byteArrayOf(4, 5, 6)
            },
            scope = scope,
            sessionId = "s-retry",
            sleep = { delays += it },
            decodeImage = { _, _ -> expected },
        )

        assertEquals(expected, source.bitmap(image, full = false))
        // Attempt 0 tries thumb then original; retries 1 & 2 hit original only (no 2x thumb+original).
        assertEquals(listOf(768, null, null, null), widths)
        assertEquals(listOf(1_000L, 2_000L), delays)
    }

    @Test
    fun permanentImageFailuresStopOnFirstAttemptWithoutSleeping() = runTest {
        val scope = RuntimeScope("acct-img-perm", "ws-img-perm")
        val permanentErrors = listOf(
            "http404" to SessionImageFailure.http(404),
            "http403" to SessionImageFailure.http(403),
            "debug" to SessionImageFailure.debug(),
            "tooLarge" to SessionImageFailure.tooLarge(),
            "authExpired" to AuthFailure("auth_expired"),
        )
        for ((tag, failure) in permanentErrors) {
            val widths = mutableListOf<Int?>()
            val delays = mutableListOf<Long>()
            val source = SessionImageSource(
                reader = SessionImageReader { _, _, _, width ->
                    widths += width
                    throw failure
                },
                scope = scope,
                sessionId = "s-$tag",
                sleep = { delays += it },
                decodeImage = { _, _ -> fakeBitmap() },
            )
            val thrown = runCatching { source.bitmap(TurnImage("img-$tag", "a.png", null, 10, 10), full = false) }.exceptionOrNull()
            assertEquals("tag=$tag", failure, thrown)
            assertEquals("tag=$tag must make only 1 request", listOf(768), widths)
            assertTrue("tag=$tag must not sleep: $delays", delays.isEmpty())
        }

        // Corrupt image bytes fail decode once without retrying.
        val decodeWidths = mutableListOf<Int?>()
        val decodeDelays = mutableListOf<Long>()
        val corruptSource = SessionImageSource(
            reader = SessionImageReader { _, _, _, width ->
                decodeWidths += width
                byteArrayOf(0, 1)
            },
            scope = scope,
            sessionId = "s-decode",
            sleep = { decodeDelays += it },
            decodeImage = { _, _ -> null },
        )
        val decodeError = runCatching {
            corruptSource.bitmap(TurnImage("img-decode", "bad.png", null, 10, 10), full = false)
        }.exceptionOrNull() as? SessionImageFailure
        assertEquals("decode", decodeError?.code)
        assertFalse(decodeError!!.readRetryable)
        assertEquals(listOf(768), decodeWidths)
        assertTrue(decodeDelays.isEmpty())
    }
}
