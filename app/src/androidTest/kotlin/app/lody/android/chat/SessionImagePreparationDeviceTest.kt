package app.lody.android.chat

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lody.android.chat.SessionImagePreparation.FallbackReason
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class SessionImagePreparationDeviceTest {
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        tempDir = File(context.cacheDir, "img-prep-verify-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun decodeUnpremultiplied(bytes: ByteArray): Bitmap {
        assumeTrue("Requires API 30+ for ImageDecoder lossless verification", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        return ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isUnpremultipliedRequired = true
        }
    }

    private fun maxRgbaDiff(expected: Bitmap, actual: Bitmap): Int {
        assertEquals("Width mismatch", expected.width, actual.width)
        assertEquals("Height mismatch", expected.height, actual.height)
        val count = expected.width * expected.height
        val a = IntArray(count)
        val b = IntArray(count)
        expected.getPixels(a, 0, expected.width, 0, 0, expected.width, expected.height)
        actual.getPixels(b, 0, actual.width, 0, 0, actual.width, actual.height)
        var maxDiff = 0
        for (i in 0 until count) {
            val pa = a[i]
            val pb = b[i]
            val aa = (pa ushr 24) and 0xFF
            val ab = (pb ushr 24) and 0xFF
            maxDiff = maxOf(maxDiff, abs(aa - ab))
            if (aa > 0 || ab > 0) {
                val dr = abs(((pa ushr 16) and 0xFF) - ((pb ushr 16) and 0xFF))
                val dg = abs(((pa ushr 8) and 0xFF) - ((pb ushr 8) and 0xFF))
                val db = abs((pa and 0xFF) - (pb and 0xFF))
                maxDiff = maxOf(maxDiff, dr, dg, db)
            }
        }
        return maxDiff
    }

    private fun writePng(name: String, bitmap: Bitmap): Pair<File, ByteArray> {
        val file = File(tempDir, name)
        file.outputStream().use { out ->
            assertTrue("PNG compress failed", bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        }
        return file to file.readBytes()
    }

    private fun pendingFor(file: File, mime: String): PendingAttachment =
        PendingAttachment(
            id = "att-${file.name}",
            uri = Uri.fromFile(file),
            name = file.name,
            mime = mime,
            size = file.length(),
            image = true,
        )

    @Test
    fun pngLosslessWebpPreservesExactPixelsAlphaAndLongDimensions() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver

        // 1. Opaque Retina UI screenshot PNG (> 256 KiB): bit-exact WEBP_LOSSLESS
        val scrBmp = Bitmap.createBitmap(1800, 1200, Bitmap.Config.ARGB_8888)
        val scrCanvas = Canvas(scrBmp)
        scrCanvas.drawColor(Color.rgb(24, 26, 31))
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f }
        for (y in 24 until 1180 step 22) {
            textPaint.color = Color.rgb(34 + (y % 20), 38 + (y % 18), 46 + (y % 20))
            scrCanvas.drawRect(24f, y.toFloat(), 1776f, (y + 16).toFloat(), textPaint)
            textPaint.color = Color.rgb(180 + (y % 60), 210, 240)
            scrCanvas.drawText("const line_$y = SessionImagePreparation.prepare(resolver, item); // 0x${y.toString(16)}", 36f, (y + 14).toFloat(), textPaint)
            scrCanvas.drawText("verify_lossless_pixel_exact($y, ${y * 7})", 960f, (y + 14).toFloat(), textPaint)
        }
        val (scrFile, scrRaw) = writePng("retina_screenshot.png", scrBmp)
        scrBmp.recycle()
        assertTrue(scrRaw.size > SessionImagePreparation.SKIP_COMPRESS_BYTES)

        val scrPrepared = (SessionImagePreparation.prepare(resolver, pendingFor(scrFile, "image/png")) as SessionImagePreparation.Outcome.Image).prepared
        assertTrue(scrPrepared.converted)
        assertEquals("image/webp", scrPrepared.mimeType)
        assertEquals(1800, scrPrepared.width)
        assertEquals(1200, scrPrepared.height)
        assertTrue(scrPrepared.bytes.size <= scrRaw.size * 0.85)
        val scrOrigDec = decodeUnpremultiplied(scrRaw)
        val scrOutDec = decodeUnpremultiplied(scrPrepared.bytes)
        try {
            assertEquals(0, maxRgbaDiff(scrOrigDec, scrOutDec))
        } finally {
            scrOrigDec.recycle()
            scrOutDec.recycle()
        }

        // 2. Transparent RGBA PNG (> 256 KiB): exact pixels + alpha (0, 180, 230)
        val alphaBmp = Bitmap.createBitmap(1400, 1000, Bitmap.Config.ARGB_8888)
        alphaBmp.eraseColor(Color.TRANSPARENT)
        val alphaCanvas = Canvas(alphaBmp)
        alphaCanvas.drawRoundRect(80f, 80f, 1320f, 920f, 40f, 40f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(180, 45, 136, 255) })
        val alphaText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 22f; color = Color.argb(230, 255, 255, 255) }
        for (y in 120 until 900 step 22) {
            alphaCanvas.drawText("alpha_row_$y translucent_badge_check_${y * 13}", 110f, y.toFloat(), alphaText)
            alphaCanvas.drawText("RGBA(45,136,255,180) crisp_edge_$y", 720f, y.toFloat(), alphaText)
        }
        val (alphaFile, alphaRaw) = writePng("transparent_ui.png", alphaBmp)
        alphaBmp.recycle()
        assertTrue(alphaRaw.size > SessionImagePreparation.SKIP_COMPRESS_BYTES)

        val alphaPrepared = (SessionImagePreparation.prepare(resolver, pendingFor(alphaFile, "image/png")) as SessionImagePreparation.Outcome.Image).prepared
        assertEquals(1400, alphaPrepared.width)
        assertEquals(1000, alphaPrepared.height)
        val alphaOrigDec = decodeUnpremultiplied(alphaRaw)
        val alphaOutDec = decodeUnpremultiplied(alphaPrepared.bytes)
        try {
            assertTrue(alphaOutDec.hasAlpha())
            assertEquals(0, (alphaOutDec.getPixel(4, 4) ushr 24) and 0xFF)
            assertEquals(180, (alphaOutDec.getPixel(100, 100) ushr 24) and 0xFF)
            assertEquals(0, maxRgbaDiff(alphaOrigDec, alphaOutDec))
        } finally {
            alphaOrigDec.recycle()
            alphaOutDec.recycle()
        }

        // 3. Long scrolling screenshot PNG (900x3200, ratio 3.55 >= 3.0): never downscaled, bit-exact
        val longBmp = Bitmap.createBitmap(900, 3200, Bitmap.Config.ARGB_8888)
        val longCanvas = Canvas(longBmp)
        longCanvas.drawColor(Color.WHITE)
        val longPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f; color = Color.rgb(20, 24, 30) }
        for (y in 32 until 3180 step 26) {
            longCanvas.drawText("Long screenshot line $y: crisp text must never be downscaled.", 24f, y.toFloat(), longPaint)
        }
        val (longFile, longRaw) = writePng("long_screenshot.png", longBmp)
        longBmp.recycle()
        assertTrue(longRaw.size > SessionImagePreparation.SKIP_COMPRESS_BYTES)

        val longPrepared = (SessionImagePreparation.prepare(resolver, pendingFor(longFile, "image/png")) as SessionImagePreparation.Outcome.Image).prepared
        assertEquals(900, longPrepared.width)
        assertEquals(3200, longPrepared.height)
        val longOrigDec = decodeUnpremultiplied(longRaw)
        val longOutDec = decodeUnpremultiplied(longPrepared.bytes)
        try {
            assertEquals(0, maxRgbaDiff(longOrigDec, longOutDec))
        } finally {
            longOrigDec.recycle()
            longOutDec.recycle()
        }
    }

    @Test
    fun lowSavingAndOversizedIncompressiblePngsPreserveOriginalOrFallBackToFile() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver

        var state = 0x9E3779B97F4A7C15UL
        fun noisePng(name: String, side: Int): Pair<File, ByteArray> {
            val pixels = IntArray(side * side)
            for (i in pixels.indices) {
                state = state * 2862933555777941757UL + 3037000493UL
                pixels[i] = Color.rgb(
                    ((state shr 48) and 0xFFUL).toInt(),
                    ((state shr 32) and 0xFFUL).toInt(),
                    ((state shr 16) and 0xFFUL).toInt(),
                )
            }
            val bmp = Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
            return try {
                writePng(name, bmp)
            } finally {
                bmp.recycle()
            }
        }

        // Low-saving (< 15%) valid PNG keeps exact original PNG bytes.
        val (noiseFile, noiseRaw) = noisePng("incompressible_noise.png", 480)
        assertTrue(noiseRaw.size > SessionImagePreparation.SKIP_COMPRESS_BYTES)
        val noisePrepared = (SessionImagePreparation.prepare(resolver, pendingFor(noiseFile, "image/png")) as SessionImagePreparation.Outcome.Image).prepared
        assertFalse(noisePrepared.converted)
        assertEquals("image/png", noisePrepared.mimeType)
        assertArrayEquals(noiseRaw, noisePrepared.bytes)

        // Truly incompressible > 5 MiB PNG falls back to file instead of downscaling.
        val (hugeFile, hugeRaw) = noisePng("huge_noise.png", 1400)
        assertTrue(hugeRaw.size > SessionImagePreparation.MAX_IMAGE_BYTES)
        assertEquals(
            SessionImagePreparation.Outcome.FallbackToFile(FallbackReason.SCREENSHOT_TOO_LARGE),
            SessionImagePreparation.prepare(resolver, pendingFor(hugeFile, "image/png")),
        )
    }

    @SuppressLint("ExifInterface")
    @Test
    fun highResPhotoRespectsExifRotationAndCompressesToWebpLossy() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver

        val photoW = 3200
        val photoH = 2400
        val pixels = IntArray(photoW * photoH)
        var state = 0x123456789ABCDEF0UL
        for (y in 0 until photoH) {
            val rBase = 40 + (180 * y) / photoH
            val row = y * photoW
            for (x in 0 until photoW) {
                state = state * 2862933555777941757UL + 3037000493UL
                val n = (((state shr 56) and 0x1FUL).toInt()) - 16
                val gBase = 50 + (170 * x) / photoW
                val bBase = 90 + ((x + y) and 0x7F)
                pixels[row + x] = Color.rgb(
                    (rBase + n).coerceIn(0, 255),
                    (gBase + n).coerceIn(0, 255),
                    (bBase + n).coerceIn(0, 255),
                )
            }
        }
        val bmp = Bitmap.createBitmap(pixels, photoW, photoH, Bitmap.Config.ARGB_8888)
        val photoFile = File(tempDir, "portrait_rotated.jpg")
        try {
            photoFile.outputStream().use { out ->
                assertTrue(bmp.compress(Bitmap.CompressFormat.JPEG, 92, out))
            }
        } finally {
            bmp.recycle()
        }
        ExifInterface(photoFile.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        val rawSize = photoFile.length()
        assertTrue(rawSize > SessionImagePreparation.SKIP_COMPRESS_BYTES && rawSize <= SessionImagePreparation.MAX_IMAGE_BYTES)

        val prepared = (SessionImagePreparation.prepare(resolver, pendingFor(photoFile, "image/jpeg")) as SessionImagePreparation.Outcome.Image).prepared
        assertTrue(prepared.converted)
        assertEquals("image/webp", prepared.mimeType)
        assertEquals(1536, prepared.width)
        assertEquals(2048, prepared.height)
        assertTrue(prepared.bytes.size <= rawSize * 0.85)
    }
}
