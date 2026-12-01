package app.lody.android.chat

import android.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerAttachmentsTest {
    @Test fun sampleSizeReducesLargeImagesWithoutUndersamplingTarget() {
        assertEquals(1, LocalAttachmentImages.computeInSampleSize(300, 200, 384))
        assertEquals(1, LocalAttachmentImages.computeInSampleSize(384, 256, 384))
        assertEquals(2, LocalAttachmentImages.computeInSampleSize(1200, 900, 384))
        assertEquals(8, LocalAttachmentImages.computeInSampleSize(4000, 3000, 384))
        assertEquals(1, LocalAttachmentImages.computeInSampleSize(0, 100, 384))
    }

    @Test fun scaledDimensionsPreserveAspectRatioWithoutUpscaling() {
        assertEquals(300 to 200, LocalAttachmentImages.scaledDimensions(300, 200, 384))
        assertEquals(384 to 288, LocalAttachmentImages.scaledDimensions(4000, 3000, 384))
        assertEquals(288 to 384, LocalAttachmentImages.scaledDimensions(1500, 2000, 384))
        assertEquals(384 to 1, LocalAttachmentImages.scaledDimensions(10000, 1, 384))
        assertEquals(0 to 0, LocalAttachmentImages.scaledDimensions(0, 100, 384))
    }

    @Test fun exifTransformCoversAllEightOrientations() {
        assertEquals(0f, LocalAttachmentImages.exifRotationDegrees(ExifInterface.ORIENTATION_NORMAL), 0f)
        assertFalse(LocalAttachmentImages.exifFlipHorizontal(ExifInterface.ORIENTATION_NORMAL))

        assertEquals(0f, LocalAttachmentImages.exifRotationDegrees(ExifInterface.ORIENTATION_FLIP_HORIZONTAL), 0f)
        assertTrue(LocalAttachmentImages.exifFlipHorizontal(ExifInterface.ORIENTATION_FLIP_HORIZONTAL))

        assertEquals(180f, LocalAttachmentImages.exifRotationDegrees(ExifInterface.ORIENTATION_ROTATE_180), 0f)
        assertFalse(LocalAttachmentImages.exifFlipHorizontal(ExifInterface.ORIENTATION_ROTATE_180))

        assertEquals(180f, LocalAttachmentImages.exifRotationDegrees(ExifInterface.ORIENTATION_FLIP_VERTICAL), 0f)
        assertTrue(LocalAttachmentImages.exifFlipHorizontal(ExifInterface.ORIENTATION_FLIP_VERTICAL))

        assertEquals(90f, LocalAttachmentImages.exifRotationDegrees(ExifInterface.ORIENTATION_TRANSPOSE), 0f)
        assertTrue(LocalAttachmentImages.exifFlipHorizontal(ExifInterface.ORIENTATION_TRANSPOSE))

        assertEquals(90f, LocalAttachmentImages.exifRotationDegrees(ExifInterface.ORIENTATION_ROTATE_90), 0f)
        assertFalse(LocalAttachmentImages.exifFlipHorizontal(ExifInterface.ORIENTATION_ROTATE_90))

        assertEquals(270f, LocalAttachmentImages.exifRotationDegrees(ExifInterface.ORIENTATION_TRANSVERSE), 0f)
        assertTrue(LocalAttachmentImages.exifFlipHorizontal(ExifInterface.ORIENTATION_TRANSVERSE))

        assertEquals(270f, LocalAttachmentImages.exifRotationDegrees(ExifInterface.ORIENTATION_ROTATE_270), 0f)
        assertFalse(LocalAttachmentImages.exifFlipHorizontal(ExifInterface.ORIENTATION_ROTATE_270))
    }

    @Test fun previewSelectionFiltersImagesAndResolvesTappedIndex() {
        data class Item(val id: String, val image: Boolean)

        val mixed = listOf(
            Item("file-1", image = false),
            Item("img-1", image = true),
            Item("file-2", image = false),
            Item("img-2", image = true),
            Item("img-3", image = true),
        )

        val selected = imagePreviewSelection(mixed, "img-2", { it.id }, { it.image })
        assertEquals(listOf(Item("img-1", true), Item("img-2", true), Item("img-3", true)) to 1, selected)

        assertNull(imagePreviewSelection(mixed, "file-1", { it.id }, { it.image }))
        assertNull(imagePreviewSelection(mixed, "missing", { it.id }, { it.image }))
    }

    @Test fun bitmapCacheGuardProtectsAgainstOversizedEntries() {
        val fullCap = 32 * 1024 * 1024
        assertEquals(384 * 288 * 4, LocalAttachmentImages.bitmapByteSize(384, 288))
        assertTrue(LocalAttachmentImages.shouldCacheBitmap(384, 288, 12 * 1024 * 1024))
        assertTrue(LocalAttachmentImages.shouldCacheBitmap(3000, 2000, fullCap))
        assertFalse(LocalAttachmentImages.shouldCacheBitmap(4096, 3072, fullCap))
        assertFalse(LocalAttachmentImages.shouldCacheBitmap(0, 100, fullCap))
    }

    @Test fun imageExtensionMapsAllSupportedMimes() {
        assertEquals("jpg", imageExtensionForMime("image/jpeg"))
        assertEquals("webp", imageExtensionForMime("image/webp"))
        assertEquals("gif", imageExtensionForMime("image/gif"))
        assertEquals("heic", imageExtensionForMime("image/heic"))
        assertEquals("heif", imageExtensionForMime("image/heif"))
        assertEquals("avif", imageExtensionForMime("image/avif"))
        assertEquals("bmp", imageExtensionForMime("image/bmp"))
        assertEquals("bmp", imageExtensionForMime("image/x-ms-bmp"))
        assertEquals("png", imageExtensionForMime("image/png"))
        assertEquals("png", imageExtensionForMime("application/octet-stream"))
    }
}
