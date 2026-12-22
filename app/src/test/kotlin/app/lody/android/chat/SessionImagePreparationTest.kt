package app.lody.android.chat

import app.lody.android.chat.SessionImagePreparation.FallbackReason
import app.lody.android.chat.SessionImagePreparation.Plan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionImagePreparationTest {
    private val mib = 1024L * 1024L
    private val kib = 1024L

    @Test
    fun `screenshots, transparent PNGs, and WebPs never downscale or use lossy encoding`() {
        assertEquals(
            Plan.LosslessOnly(originalValid = true),
            SessionImagePreparation.plan(
                mimeType = "image/png",
                sizeBytes = 2L * mib,
                width = 2880,
                height = 1800,
                hasAlpha = true,
                animated = false,
                supportsTrueLossless = true,
            ),
        )

        assertEquals(
            Plan.Keep,
            SessionImagePreparation.plan(
                mimeType = "image/png",
                sizeBytes = 2L * mib,
                width = 2880,
                height = 1800,
                hasAlpha = true,
                animated = false,
                supportsTrueLossless = false,
            ),
        )

        assertEquals(
            Plan.FallbackToFile(FallbackReason.SCREENSHOT_TOO_LARGE),
            SessionImagePreparation.plan(
                mimeType = "image/png",
                sizeBytes = SessionImagePreparation.MAX_IMAGE_BYTES + 1L,
                width = 3840,
                height = 2160,
                hasAlpha = false,
                animated = false,
                supportsTrueLossless = false,
            ),
        )

        assertEquals(
            Plan.FallbackToFile(FallbackReason.UNSUPPORTED_TYPE),
            SessionImagePreparation.plan(
                mimeType = "image/heic",
                sizeBytes = 2L * mib,
                width = 1600,
                height = 1200,
                hasAlpha = true,
                animated = false,
                supportsTrueLossless = true,
            ),
        )
    }

    @Test
    fun `long screenshots at or above 3 to 1 and animated images never downscale or flatten`() {
        assertEquals(
            Plan.Keep,
            SessionImagePreparation.plan(
                mimeType = "image/jpeg",
                sizeBytes = 3L * mib,
                width = 1000,
                height = 3000,
                hasAlpha = false,
                animated = false,
                supportsTrueLossless = true,
            ),
        )

        assertEquals(
            Plan.CompressPhoto(targetWidth = 683, targetHeight = 2048, originalValid = true),
            SessionImagePreparation.plan(
                mimeType = "image/jpeg",
                sizeBytes = 3L * mib,
                width = 1000,
                height = 2999,
                hasAlpha = false,
                animated = false,
                supportsTrueLossless = true,
            ),
        )

        assertEquals(
            Plan.FallbackToFile(FallbackReason.SCREENSHOT_TOO_LARGE),
            SessionImagePreparation.plan(
                mimeType = "image/jpeg",
                sizeBytes = SessionImagePreparation.MAX_IMAGE_BYTES + 1L,
                width = 1200,
                height = 4000,
                hasAlpha = false,
                animated = false,
                supportsTrueLossless = true,
            ),
        )

        assertEquals(
            Plan.Keep,
            SessionImagePreparation.plan(
                mimeType = "image/gif",
                sizeBytes = 2L * mib,
                width = 480,
                height = 360,
                hasAlpha = false,
                animated = true,
                supportsTrueLossless = true,
            ),
        )

        assertEquals(
            Plan.FallbackToFile(FallbackReason.ANIMATED_TOO_LARGE),
            SessionImagePreparation.plan(
                mimeType = "image/webp",
                sizeBytes = SessionImagePreparation.MAX_IMAGE_BYTES + 1L,
                width = 800,
                height = 600,
                hasAlpha = true,
                animated = true,
                supportsTrueLossless = true,
            ),
        )
    }

    @Test
    fun `ordinary photos compress moderately while small valid photos skip and invalid or over 50MiB inputs fall back`() {
        assertEquals(
            Plan.Keep,
            SessionImagePreparation.plan(
                mimeType = "image/jpeg",
                sizeBytes = 256L * kib,
                width = 1600,
                height = 1200,
                hasAlpha = false,
                animated = false,
                supportsTrueLossless = true,
            ),
        )

        assertEquals(
            Plan.CompressPhoto(targetWidth = 2048, targetHeight = 1536, originalValid = true),
            SessionImagePreparation.plan(
                mimeType = "image/jpeg",
                sizeBytes = 4L * mib,
                width = 4032,
                height = 3024,
                hasAlpha = false,
                animated = false,
                supportsTrueLossless = true,
            ),
        )

        // Small non-allowlisted photo (HEIC/AVIF) must still convert rather than Keep.
        assertEquals(
            Plan.CompressPhoto(targetWidth = 1200, targetHeight = 900, originalValid = false),
            SessionImagePreparation.plan(
                mimeType = "image/avif",
                sizeBytes = 120L * kib,
                width = 1200,
                height = 900,
                hasAlpha = false,
                animated = false,
                supportsTrueLossless = true,
            ),
        )

        assertEquals(
            Plan.FallbackToFile(FallbackReason.ORIGINAL_EXCEEDS_LIMIT),
            SessionImagePreparation.plan(
                mimeType = "image/jpeg",
                sizeBytes = SessionImagePreparation.MAX_INPUT_BYTES + 1L,
                width = 4032,
                height = 3024,
                hasAlpha = false,
                animated = false,
                supportsTrueLossless = true,
            ),
        )

        assertEquals(
            Plan.FallbackToFile(FallbackReason.UNREADABLE_INPUT),
            SessionImagePreparation.plan(
                mimeType = "image/jpeg",
                sizeBytes = 0L,
                width = 100,
                height = 100,
                hasAlpha = false,
                animated = false,
                supportsTrueLossless = true,
            ),
        )
    }

    @Test
    fun `sniffs container magic bytes, animation flags, and normalizes extensions`() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0, 0x49, 0x44, 0x41, 0x54)
        assertEquals("image/png", SessionImagePreparation.sniffMime(png))
        assertFalse(SessionImagePreparation.isAnimatedHeader(png, "image/png"))

        val apng = ByteArray(40)
        png.copyInto(apng, 0, 0, 8)
        "IHDR".toByteArray(Charsets.US_ASCII).copyInto(apng, 12)
        "acTL".toByteArray(Charsets.US_ASCII).copyInto(apng, 24)
        assertTrue(SessionImagePreparation.isAnimatedHeader(apng, "image/png"))

        val animWebp = ByteArray(30)
        "RIFF".toByteArray(Charsets.US_ASCII).copyInto(animWebp, 0)
        "WEBP".toByteArray(Charsets.US_ASCII).copyInto(animWebp, 8)
        "VP8X".toByteArray(Charsets.US_ASCII).copyInto(animWebp, 12)
        animWebp[16] = 10
        animWebp[20] = 0x02
        assertEquals("image/webp", SessionImagePreparation.sniffMime(animWebp))
        assertTrue(SessionImagePreparation.isAnimatedHeader(animWebp, "image/webp"))

        animWebp[20] = 0x00
        assertFalse(SessionImagePreparation.isAnimatedHeader(animWebp, "image/webp"))

        assertEquals("shot.webp", SessionImagePreparation.normalizedFileName("shot.HEIC", "image/webp"))
        assertEquals("IMG_1.JPEG", SessionImagePreparation.normalizedFileName("IMG_1.JPEG", "IMAGE/JPEG"))
        assertEquals("photo.webp", SessionImagePreparation.normalizedFileName("photo", "image/webp"))
        assertEquals("image.webp", SessionImagePreparation.normalizedFileName(".png", "image/webp"))
    }
}
