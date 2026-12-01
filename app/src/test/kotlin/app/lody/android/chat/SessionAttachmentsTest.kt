package app.lody.android.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionAttachmentsTest {
    @Test fun textPreviewAcceptsUtf8EvenWhenTheProbeCutsACharacter() {
        val text = "日志 log ✓".toByteArray()
        assertTrue(SessionAttachmentUploads.textPreview(text))
        assertTrue("a cut multi-byte tail still counts", SessionAttachmentUploads.textPreview(text.copyOf(text.size - 1)))
    }

    @Test fun binaryPrefixesAreNotPreviewable() {
        assertFalse(SessionAttachmentUploads.textPreview(byteArrayOf(0x50, 0x4b, 0x03, 0x04, 0x00)))
        assertFalse(SessionAttachmentUploads.textPreview(byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0xc3.toByte(), 0x28)))
    }

    @Test fun headerSegmentsArePercentEncoded() {
        assertEquals("my%20notes%E6%97%A5.md", SessionAttachmentUploads.segment("my notes日.md"))
    }

    @Test fun videoAttachmentsResolveVideoMimeTypesEvenWhenDeclaredGeneric() {
        val mp4 = SessionFileRef("f1", "demo.mp4", mimeType = "application/octet-stream")
        val mov = SessionFileRef("f2", "capture.MOV", mimeType = null)
        val typed = SessionFileRef("f3", "clip.bin", mimeType = "video/webm; codecs=vp9")
        val doc = SessionFileRef("f4", "notes.pdf", mimeType = "application/pdf")

        assertTrue(mp4.video)
        assertTrue(mov.video)
        assertTrue(typed.video)
        assertFalse(doc.video)

        assertEquals("video/mp4", SessionFiles.mimeType(mp4))
        assertEquals("video/quicktime", SessionFiles.mimeType(mov))
        assertEquals("video/webm", SessionFiles.mimeType(typed))
        assertEquals("application/pdf", SessionFiles.mimeType(doc))
    }

    @Test fun imageDetectionRecognizesImagesAcrossMimeAndExtension() {
        assertTrue(SessionAttachmentUploads.isImage("image/jpeg", "7338.jpg", sdkInt = 28))
        assertTrue(SessionAttachmentUploads.isImage("IMAGE/PNG; charset=utf-8", "photo.bin", sdkInt = 28))
        assertTrue(SessionAttachmentUploads.isImage("", "7338.jpg", sdkInt = 28))
        assertTrue(SessionAttachmentUploads.isImage("application/octet-stream", "photo.HEIC", sdkInt = 28))

        // API 26-27 cannot decode HEIC/HEIF via BitmapFactory, so fall back to ordinary file upload.
        assertFalse(SessionAttachmentUploads.isImage("image/heic", "photo.heic", sdkInt = 26))
        assertFalse(SessionAttachmentUploads.isImage("application/octet-stream", "photo.HEIC", sdkInt = 27))
        assertTrue(SessionAttachmentUploads.isImage("image/jpeg", "7338.jpg", sdkInt = 26))
        assertTrue(SessionAttachmentUploads.isImage("", "diagram.bmp", sdkInt = 26))

        assertFalse(SessionAttachmentUploads.isImage("video/mp4", "clip.jpg", sdkInt = 28))
        assertFalse(SessionAttachmentUploads.isImage("image/svg+xml", "icon.svg", sdkInt = 28))
        assertFalse(SessionAttachmentUploads.isImage("application/pdf", "photo.jpg", sdkInt = 28))
        assertFalse(SessionAttachmentUploads.isImage("text/plain", "notes.txt", sdkInt = 28))
        assertFalse(SessionAttachmentUploads.isImage("", "archive.zip", sdkInt = 28))
    }

    @Test fun avifIsAnImageOnlyWhereThePlatformCanDecodeIt() {
        // ImageDecoder gains AVIF on Android 12 (API 31) and BitmapFactory never decodes it, so on
        // API 28-30 a picked .avif must upload as a file instead of failing the whole send at decode.
        assertFalse(SessionAttachmentUploads.isImage("image/avif", "shot.avif", sdkInt = 26))
        assertFalse(SessionAttachmentUploads.isImage("image/avif", "shot.avif", sdkInt = 28))
        assertFalse(SessionAttachmentUploads.isImage("image/avif", "shot.avif", sdkInt = 30))
        assertFalse(SessionAttachmentUploads.isImage("application/octet-stream", "shot.avif", sdkInt = 30))
        assertTrue(SessionAttachmentUploads.isImage("image/avif", "shot.avif", sdkInt = 31))
        assertTrue(SessionAttachmentUploads.isImage("application/octet-stream", "shot.avif", sdkInt = 31))
    }

    @Test fun directImageMimeNormalizesAndInfersDirectUploadTypes() {
        assertEquals("image/png", SessionAttachmentUploads.directImageMime("IMAGE/PNG; charset=utf-8", "x.bin"))
        assertEquals("image/jpeg", SessionAttachmentUploads.directImageMime("image/jpg", "x.bin"))
        assertEquals("image/jpeg", SessionAttachmentUploads.directImageMime("", "7338.JPG"))
        assertEquals("image/png", SessionAttachmentUploads.directImageMime("application/octet-stream", "shot.png"))
        assertEquals("image/webp", SessionAttachmentUploads.directImageMime("", "shot.webp"))
        assertEquals("image/gif", SessionAttachmentUploads.directImageMime("", "anim.gif"))

        assertEquals(null, SessionAttachmentUploads.directImageMime("image/heic", "photo.heic"))
        assertEquals(null, SessionAttachmentUploads.directImageMime("image/bmp", "photo.bmp"))
        assertEquals(null, SessionAttachmentUploads.directImageMime("", "photo.heic"))
    }
}
