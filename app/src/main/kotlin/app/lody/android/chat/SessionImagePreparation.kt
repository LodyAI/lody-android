package app.lody.android.chat

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream

/**
 * Conservative client-side image preparation shared by plaintext and encrypted
 * Android attachment uploads:
 * - PNG, WebP, transparent images, long screenshots (`>= 3:1`), and animated
 *   images (GIF, animated WebP, APNG) are NEVER downscaled and NEVER lossy-encoded.
 *   On Android 11+ (API 30+), static sRGB PNGs may use true bit-exact
 *   `WEBP_LOSSLESS` at identical original pixel dimensions when it saves >= 15%
 *   (or fits an oversized PNG under 5 MiB losslessly).
 * - Oversized (> 5 MiB) screenshots, transparent images, or animations return
 *   [Outcome.FallbackToFile] so the uploader preserves exact original bytes via
 *   `session-files` instead of silently dropping frames, alpha, or resolution.
 * - Ordinary opaque non-long photos (`jpeg`, `heic`, `heif`, `avif`, `bmp`,
 *   `tiff`) are moderately compressed (`<= 2048px`, `q=82` WEBP_LOSSY on API 30+
 *   or JPEG on API < 30), keeping valid originals when savings are < 15%.
 */
internal object SessionImagePreparation {
    const val MAX_IMAGE_BYTES = SessionAttachmentUploads.IMAGE_LIMIT
    const val SKIP_COMPRESS_BYTES = 256L * 1024L
    const val MAX_INPUT_BYTES = 50L * 1024L * 1024L
    private const val PHOTO_MAX_SIDE = 2048
    private const val LONG_ASPECT_RATIO = 3.0
    private const val MIN_SAVING = 0.15
    private const val PHOTO_QUALITY = 82
    private val RESCUE_QUALITIES = intArrayOf(72, 62)

    private val ALLOWED_IMAGE_MIMES = setOf("image/png", "image/jpeg", "image/webp", "image/gif")
    private val PHOTO_CANDIDATE_MIMES = setOf(
        "image/jpeg",
        "image/heic",
        "image/heif",
        "image/avif",
        "image/bmp",
        "image/tiff",
    )

    enum class FallbackReason {
        ANIMATED_TOO_LARGE,
        UNREADABLE_INPUT,
        SCREENSHOT_TOO_LARGE,
        UNSUPPORTED_TYPE,
        PHOTO_EXCEEDS_LIMIT,
        ORIGINAL_EXCEEDS_LIMIT,
    }

    sealed interface Plan {
        data object Keep : Plan
        /** Dimensions are strictly preserved; downscaling is unrepresentable on this plan. */
        data class LosslessOnly(val originalValid: Boolean) : Plan
        data class CompressPhoto(
            val targetWidth: Int,
            val targetHeight: Int,
            val originalValid: Boolean,
        ) : Plan
        data class FallbackToFile(val reason: FallbackReason) : Plan
    }

    class PreparedImage(
        val bytes: ByteArray,
        val fileName: String,
        val mimeType: String,
        val width: Int?,
        val height: Int?,
        val converted: Boolean,
    ) {
        init {
            require(bytes.isNotEmpty()) { "Prepared image bytes must not be empty" }
            require(bytes.size <= MAX_IMAGE_BYTES) { "Prepared image exceeds MAX_IMAGE_BYTES" }
        }
    }

    sealed interface Outcome {
        data class Image(val prepared: PreparedImage) : Outcome
        data class FallbackToFile(val reason: FallbackReason) : Outcome
    }

    internal fun plan(
        mimeType: String,
        sizeBytes: Long,
        width: Int,
        height: Int,
        hasAlpha: Boolean,
        animated: Boolean,
        supportsTrueLossless: Boolean,
    ): Plan {
        val mime = mimeType.substringBefore(';').trim().lowercase()
        val isAllowlisted = mime in ALLOWED_IMAGE_MIMES
        if (sizeBytes <= 0L) return Plan.FallbackToFile(FallbackReason.UNREADABLE_INPUT)
        val originalValid = isAllowlisted && sizeBytes <= MAX_IMAGE_BYTES

        if (animated || mime == "image/gif") {
            return if (originalValid) Plan.Keep
            else Plan.FallbackToFile(if (isAllowlisted) FallbackReason.ANIMATED_TOO_LARGE else FallbackReason.UNSUPPORTED_TYPE)
        }
        if (width <= 0 || height <= 0) {
            return if (originalValid) Plan.Keep else Plan.FallbackToFile(FallbackReason.UNREADABLE_INPUT)
        }

        val longSide = maxOf(width, height)
        val shortSide = maxOf(1, minOf(width, height))
        val isLong = longSide.toDouble() / shortSide.toDouble() >= LONG_ASPECT_RATIO
        val isPhotoCandidate = !isLong && !hasAlpha && mime in PHOTO_CANDIDATE_MIMES

        if (!isPhotoCandidate) {
            if (sizeBytes > MAX_INPUT_BYTES) return Plan.FallbackToFile(FallbackReason.SCREENSHOT_TOO_LARGE)
            if (originalValid && sizeBytes <= SKIP_COMPRESS_BYTES) return Plan.Keep
            if (supportsTrueLossless && mime == "image/png") {
                return Plan.LosslessOnly(originalValid = originalValid)
            }
            return if (originalValid) Plan.Keep
            else Plan.FallbackToFile(if (isAllowlisted) FallbackReason.SCREENSHOT_TOO_LARGE else FallbackReason.UNSUPPORTED_TYPE)
        }

        if (sizeBytes > MAX_INPUT_BYTES) return Plan.FallbackToFile(FallbackReason.ORIGINAL_EXCEEDS_LIMIT)
        val (targetWidth, targetHeight) = LocalAttachmentImages.scaledDimensions(width, height, PHOTO_MAX_SIDE)
        if (longSide <= PHOTO_MAX_SIDE && originalValid && sizeBytes <= SKIP_COMPRESS_BYTES) {
            return Plan.Keep
        }
        return Plan.CompressPhoto(
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            originalValid = originalValid,
        )
    }

    internal fun sniffMime(header: ByteArray): String? {
        if (header.size >= 8 &&
            header[0] == 0x89.toByte() && header[1] == 0x50.toByte() &&
            header[2] == 0x4E.toByte() && header[3] == 0x47.toByte() &&
            header[4] == 0x0D.toByte() && header[5] == 0x0A.toByte() &&
            header[6] == 0x1A.toByte() && header[7] == 0x0A.toByte()
        ) return "image/png"
        if (header.size >= 3 &&
            header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte() && header[2] == 0xFF.toByte()
        ) return "image/jpeg"
        if (header.size >= 6 && (matchesAscii(header, 0, "GIF87a") || matchesAscii(header, 0, "GIF89a"))) {
            return "image/gif"
        }
        if (header.size >= 12 && matchesAscii(header, 0, "RIFF") && matchesAscii(header, 8, "WEBP")) {
            return "image/webp"
        }
        if (header.size >= 2 && header[0] == 0x42.toByte() && header[1] == 0x4D.toByte()) {
            return "image/bmp"
        }
        if (header.size >= 12 && matchesAscii(header, 4, "ftyp")) {
            val brand = String(header, 8, 4, Charsets.US_ASCII).lowercase()
            return when (brand) {
                "heic", "heix", "hevc", "hevx", "mif1", "msf1" -> "image/heic"
                "avif", "avis" -> "image/avif"
                else -> null
            }
        }
        return null
    }

    internal fun isAnimatedHeader(header: ByteArray, mime: String): Boolean {
        val normalized = mime.substringBefore(';').trim().lowercase()
        if (normalized == "image/gif") return true
        if (header.size >= 12 && matchesAscii(header, 0, "RIFF") && matchesAscii(header, 8, "WEBP")) {
            var offset = 12
            while (offset + 8 <= header.size) {
                val chunkSize = readUInt32LE(header, offset + 4)
                if (matchesAscii(header, offset, "VP8X") && offset + 9 <= header.size) {
                    if ((header[offset + 8].toInt() and 0x02) != 0) return true
                } else if (matchesAscii(header, offset, "ANIM")) {
                    return true
                }
                val step = 8L + chunkSize + (chunkSize and 1L)
                if (step <= 8L || offset + step > Int.MAX_VALUE) break
                offset += step.toInt()
            }
            return false
        }
        if (header.size >= 8 && sniffMime(header) == "image/png") {
            var offset = 8
            while (offset + 8 <= header.size) {
                val chunkLength = readUInt32BE(header, offset)
                if (matchesAscii(header, offset + 4, "acTL")) return true
                if (matchesAscii(header, offset + 4, "IDAT")) return false
                val step = 12L + chunkLength
                if (step < 12L || offset + step > Int.MAX_VALUE) break
                offset += step.toInt()
            }
        }
        return false
    }

    internal fun normalizedFileName(fileName: String, mime: String): String {
        val normalized = mime.substringBefore(';').trim().lowercase()
        if (normalized !in ALLOWED_IMAGE_MIMES) return fileName
        val ext = imageExtensionForMime(normalized)
        val currentExt = fileName.substringAfterLast('.', "").lowercase()
        if (normalized == "image/jpeg" && (currentExt == "jpg" || currentExt == "jpeg")) return fileName
        if (currentExt == ext) return fileName
        val base = fileName.substringBeforeLast('.', fileName).ifBlank { "image" }
        return "$base.$ext"
    }

    fun prepare(resolver: ContentResolver, item: PendingAttachment): Outcome {
        val header = readHeader(resolver, item.uri, 64 * 1024)
        val mime = sniffMime(header)
            ?: SessionAttachmentUploads.directImageMime(item.mime, item.name)
            ?: item.mime.substringBefore(';').trim().lowercase()
        val animated = isAnimatedHeader(header, mime)
        val bounds = LocalAttachmentImages.measureUprightBounds(resolver, item.uri)
        val hasAlpha = if (!animated && mime in PHOTO_CANDIDATE_MIMES && mime != "image/jpeg") {
            detectAlpha(resolver, item.uri)
        } else {
            mime == "image/png" || mime == "image/webp"
        }
        val supportsTrueLossless = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

        val decision = plan(
            mimeType = mime,
            sizeBytes = item.size,
            width = bounds?.first ?: 0,
            height = bounds?.second ?: 0,
            hasAlpha = hasAlpha,
            animated = animated,
            supportsTrueLossless = supportsTrueLossless,
        )

        fun keepOriginalOutcome(): Outcome {
            val raw = readOriginalBytes(resolver, item.uri)
                ?: return Outcome.FallbackToFile(FallbackReason.ORIGINAL_EXCEEDS_LIMIT)
            return Outcome.Image(
                PreparedImage(
                    bytes = raw,
                    fileName = normalizedFileName(item.name, mime),
                    mimeType = mime,
                    width = bounds?.first,
                    height = bounds?.second,
                    converted = false,
                ),
            )
        }

        return when (decision) {
            Plan.Keep -> keepOriginalOutcome()
            is Plan.FallbackToFile -> Outcome.FallbackToFile(decision.reason)
            is Plan.LosslessOnly -> {
                val expectedW = bounds?.first ?: 0
                val expectedH = bounds?.second ?: 0
                val encoded = encodeLosslessSrgbPngToWebp(resolver, item.uri, expectedW, expectedH)
                if (encoded != null &&
                    encoded.isNotEmpty() &&
                    encoded.size <= MAX_IMAGE_BYTES &&
                    (!decision.originalValid || meetsSavingThreshold(encoded.size, item.size))
                ) {
                    Outcome.Image(
                        PreparedImage(
                            bytes = encoded,
                            fileName = normalizedFileName(item.name, "image/webp"),
                            mimeType = "image/webp",
                            width = expectedW,
                            height = expectedH,
                            converted = true,
                        ),
                    )
                } else if (decision.originalValid) {
                    keepOriginalOutcome()
                } else {
                    Outcome.FallbackToFile(FallbackReason.SCREENSHOT_TOO_LARGE)
                }
            }
            is Plan.CompressPhoto -> {
                val useWebp = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                val format = if (useWebp) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.JPEG
                val targetMime = if (useWebp) "image/webp" else "image/jpeg"
                val compressed = compressPhoto(
                    resolver = resolver,
                    uri = item.uri,
                    initialMaxSide = maxOf(decision.targetWidth, decision.targetHeight),
                    format = format,
                )
                if (compressed == null) {
                    if (decision.originalValid) keepOriginalOutcome()
                    else Outcome.FallbackToFile(FallbackReason.PHOTO_EXCEEDS_LIMIT)
                } else if (decision.originalValid && !meetsSavingThreshold(compressed.first.size, item.size)) {
                    keepOriginalOutcome()
                } else {
                    Outcome.Image(
                        PreparedImage(
                            bytes = compressed.first,
                            fileName = normalizedFileName(item.name, targetMime),
                            mimeType = targetMime,
                            width = compressed.second,
                            height = compressed.third,
                            converted = true,
                        ),
                    )
                }
            }
        }
    }

    private fun meetsSavingThreshold(encodedSize: Int, originalSize: Long): Boolean =
        encodedSize <= originalSize * (1.0 - MIN_SAVING)

    private fun compressPhoto(
        resolver: ContentResolver,
        uri: Uri,
        initialMaxSide: Int,
        format: Bitmap.CompressFormat,
    ): Triple<ByteArray, Int, Int>? {
        fun encodeBitmapAt(side: Int, qualities: IntArray): Triple<ByteArray, Int, Int>? {
            val bitmap = try {
                LocalAttachmentImages.decodeBitmap(resolver, uri, side)
            } catch (_: Throwable) {
                null
            } ?: return null
            val w = bitmap.width
            val h = bitmap.height
            try {
                for (q in qualities) {
                    val bytes = ByteArrayOutputStream().use { out ->
                        if (bitmap.compress(format, q, out)) out.toByteArray() else null
                    }
                    if (bytes != null && bytes.isNotEmpty() && bytes.size <= MAX_IMAGE_BYTES) {
                        return Triple(bytes, w, h)
                    }
                }
                return null
            } finally {
                bitmap.recycle()
            }
        }

        // Phase 1: quality ladder at target size (single decode).
        val initialQualities = IntArray(1 + RESCUE_QUALITIES.size) { idx ->
            if (idx == 0) PHOTO_QUALITY else RESCUE_QUALITIES[idx - 1]
        }
        encodeBitmapAt(initialMaxSide, initialQualities)?.let { return it }

        // Confirm the source is decodable before shrinking; if corrupt, stop immediately.
        val probe = try {
            LocalAttachmentImages.decodeBitmap(resolver, uri, initialMaxSide)
        } catch (_: Throwable) {
            null
        } ?: return null
        probe.recycle()

        // Phase 2: monotonic downscale at minimum quality.
        val minQuality = intArrayOf(RESCUE_QUALITIES.last())
        var side = initialMaxSide
        while (side >= 64) {
            val nextSide = (side * 0.85).toInt()
            if (nextSide >= side || nextSide < 64) break
            side = nextSide
            encodeBitmapAt(side, minQuality)?.let { return it }
        }
        return null
    }

    /**
     * Bit-exact lossless WebP encoding for static sRGB PNGs on API 30+.
     * Skips wide-gamut or non-sRGB images so color profiles are never altered.
     */
    private fun encodeLosslessSrgbPngToWebp(
        resolver: ContentResolver,
        uri: Uri,
        expectedWidth: Int,
        expectedHeight: Int,
    ): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return try {
            var isSrgb = false
            val source = ImageDecoder.createSource(resolver, uri)
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isUnpremultipliedRequired = true
                val cs = info.colorSpace
                isSrgb = cs == null || cs == ColorSpace.get(ColorSpace.Named.SRGB)
            }
            try {
                if (!isSrgb || bitmap.width != expectedWidth || bitmap.height != expectedHeight) return null
                ByteArrayOutputStream().use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, out)) null
                    else out.toByteArray()
                }
            } finally {
                bitmap.recycle()
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun readHeader(resolver: ContentResolver, uri: Uri, limit: Int): ByteArray =
        try {
            resolver.openInputStream(uri)?.use { SessionAttachmentUploads.readUpTo(it, limit) }
                ?: ByteArray(0)
        } catch (_: Exception) {
            ByteArray(0)
        }

    /** Returns null if the actual stream exceeds [MAX_IMAGE_BYTES] despite stale metadata. */
    private fun readOriginalBytes(resolver: ContentResolver, uri: Uri): ByteArray? {
        val stream = resolver.openInputStream(uri) ?: throw AttachmentFailure("invalid")
        val bytes = stream.use { SessionAttachmentUploads.readUpTo(it, (MAX_IMAGE_BYTES + 1).toInt()) }
        if (bytes.isEmpty()) throw AttachmentFailure("empty")
        return if (bytes.size > MAX_IMAGE_BYTES) null else bytes
    }

    private fun detectAlpha(resolver: ContentResolver, uri: Uri): Boolean =
        try {
            val sample = LocalAttachmentImages.decodeBitmap(resolver, uri, 256) ?: return true
            try {
                sample.hasAlpha()
            } finally {
                sample.recycle()
            }
        } catch (_: Throwable) {
            true
        }

    private fun matchesAscii(bytes: ByteArray, offset: Int, ascii: String): Boolean {
        if (offset < 0 || offset + ascii.length > bytes.size) return false
        for (i in ascii.indices) {
            if (bytes[offset + i] != ascii[i].code.toByte()) return false
        }
        return true
    }

    private fun readUInt32LE(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

    private fun readUInt32BE(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFFL) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
            (bytes[offset + 3].toLong() and 0xFFL)
}
