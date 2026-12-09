package app.lody.android.chat

import app.lody.android.designsystem.LodyIcons
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.file.Files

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

    @Test fun sessionFilesPreviewKindAndIconRespectPrecedenceSdkGatesAndSafeNames() {
        fun ref(name: String, mime: String? = null) = SessionFileRef("f1", name, transport = "r2", mimeType = mime)

        // Extension/MIME precedence and extensionless text files.
        assertEquals(SessionFilePreviewKind.Markdown, SessionFiles.previewKind(ref("doc.bin", "text/markdown; charset=utf-8"), sdkInt = 34))
        assertEquals(SessionFilePreviewKind.Html, SessionFiles.previewKind(ref("report.html", "application/octet-stream"), sdkInt = 34))
        assertEquals(SessionFilePreviewKind.Html, SessionFiles.previewKind(ref("page", "text/html; charset=utf-8"), sdkInt = 34))
        assertEquals(SessionFilePreviewKind.Pdf, SessionFiles.previewKind(ref("spec.pdf"), sdkInt = 34))
        assertEquals(SessionFilePreviewKind.Text, SessionFiles.previewKind(ref("Makefile"), sdkInt = 34))
        assertEquals(SessionFilePreviewKind.Text, SessionFiles.previewKind(ref("data", "application/json; charset=utf-8"), sdkInt = 34))

        // API-gated raster formats vs SVG (SVG previews as text/code, never raster image).
        assertEquals(SessionFilePreviewKind.Image, SessionFiles.previewKind(ref("photo.heic"), sdkInt = 28))
        assertEquals(null, SessionFiles.previewKind(ref("photo.heic"), sdkInt = 27))
        assertEquals(SessionFilePreviewKind.Image, SessionFiles.previewKind(ref("photo.avif"), sdkInt = 31))
        assertEquals(null, SessionFiles.previewKind(ref("photo.avif"), sdkInt = 30))
        val svg = ref("diagram.svg", "image/svg+xml")
        assertEquals(SessionFilePreviewKind.Text, SessionFiles.previewKind(svg, sdkInt = 34))
        assertEquals(LodyIcons.FileCode, SessionFiles.icon(svg, sdkInt = 34))
        assertEquals(LodyIcons.Image, SessionFiles.icon(ref("shot.png"), sdkInt = 34))
        assertEquals(LodyIcons.Play, SessionFiles.icon(ref("demo.mp4", "video/mp4"), sdkInt = 34))

        // Videos, archives, and unknown binaries stay on the external ACTION_VIEW path.
        assertEquals(null, SessionFiles.previewKind(ref("demo.mp4", "video/mp4"), sdkInt = 34))
        assertEquals(null, SessionFiles.previewKind(ref("archive.zip", "application/zip"), sdkInt = 34))
        assertEquals(null, SessionFiles.previewKind(ref("blob.bin", "application/octet-stream"), sdkInt = 34))

        // Safe cache file names strip directories and reject empty/dot traversals.
        assertEquals("report.html", SessionFiles.safeName("dir\\sub/report.html"))
        assertEquals("file", SessionFiles.safeName(""))
        assertEquals("file", SessionFiles.safeName("."))
        assertEquals("file", SessionFiles.safeName(".."))
    }

    @Test fun decodeAttachmentPreviewEnforcesUtf8SizeCapAndHtmlIsolation() = runTest {
        val dir = Files.createTempDirectory("attachment-preview-decode").toFile()
        try {
            val htmlFile = dir.resolve("page.html").apply { writeText("<h1>Hello</h1>") }
            val htmlResult = decodeAttachmentPreview(htmlFile, "page.html", SessionFilePreviewKind.Html)
            val htmlBody = (htmlResult as AttachmentPreviewResult.Ready).body as FilePreviewBody.Html
            assertEquals(HtmlResourceLoader.Isolated, htmlBody.resources)
            assertEquals("<h1>Hello</h1>", htmlBody.text)

            val invalidUtf8 = dir.resolve("bad.txt").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x80.toByte())) }
            assertEquals(
                AttachmentPreviewResult.Unavailable(SessionFileError.NotText),
                decodeAttachmentPreview(invalidUtf8, "bad.txt", SessionFilePreviewKind.Text),
            )

            val oversized = dir.resolve("huge.log")
            java.io.RandomAccessFile(oversized, "rw").use { it.setLength(SessionFiles.MAX_TEXT_PREVIEW_BYTES + 1) }
            assertEquals(
                AttachmentPreviewResult.Unavailable(SessionFileError.PreviewTooLarge),
                decodeAttachmentPreview(oversized, "huge.log", SessionFilePreviewKind.Text),
            )
        } finally {
            dir.deleteRecursively()
        }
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

    @Test fun sessionFileHttpClassifiesPermanentAndTransientDownloadFailures() = runTest {
        fun fakeHttp(respond: (Request) -> Result<Response>): SessionFileHttp = SessionFileHttp(
            callFactory = Call.Factory { request ->
                object : Call {
                    override fun request(): Request = request
                    override fun execute(): Response = respond(request).getOrThrow()
                    override fun enqueue(responseCallback: Callback) {
                        respond(request).fold(
                            onSuccess = { responseCallback.onResponse(this, it) },
                            onFailure = { responseCallback.onFailure(this, it as? IOException ?: IOException(it)) },
                        )
                    }
                    override fun cancel() {}
                    override fun isExecuted(): Boolean = false
                    override fun isCanceled(): Boolean = false
                    override fun timeout(): Timeout = Timeout.NONE
                    override fun clone(): Call = this
                }
            },
        )
        fun response(request: Request, code: Int): Response = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("status-$code")
            .body("".toResponseBody("text/plain".toMediaType()))
            .build()

        val dir = Files.createTempDirectory("session-file-http").toFile()
        try {
            val file = SessionFileRef("f1", "notes.md", transport = "r2")

            // 401/403 -> Permission (permanent, non-retryable).
            for (status in listOf(401, 403)) {
                val err = runCatching {
                    fakeHttp { Result.success(response(it, status)) }.download("tok", "ws", "s", file, dir)
                }.exceptionOrNull() as SessionFileFailure
                assertEquals(SessionFileError.Permission, err.error)
                assertFalse("status=$status must not retry", err.readRetryable)
            }

            // 404/410 -> Unavailable (permanent, non-retryable).
            for (status in listOf(404, 410)) {
                val err = runCatching {
                    fakeHttp { Result.success(response(it, status)) }.download("tok", "ws", "s", file, dir)
                }.exceptionOrNull() as SessionFileFailure
                assertEquals(SessionFileError.Unavailable, err.error)
                assertFalse("status=$status must not retry", err.readRetryable)
            }

            // Non-uploaded file -> Pending (permanent, non-retryable).
            val pendingErr = runCatching {
                fakeHttp { error("must not call HTTP") }.download("tok", "ws", "s", file.copy(transport = "local"), dir)
            }.exceptionOrNull() as SessionFileFailure
            assertEquals(SessionFileError.Pending, pendingErr.error)
            assertFalse(pendingErr.readRetryable)

            // 503 and IOException -> Download (transient, retryable).
            val err503 = runCatching {
                fakeHttp { Result.success(response(it, 503)) }.download("tok", "ws", "s", file, dir)
            }.exceptionOrNull() as SessionFileFailure
            assertEquals(SessionFileError.Download, err503.error)
            assertTrue(err503.readRetryable)

            val errIo = runCatching {
                fakeHttp { Result.failure(IOException("reset")) }.download("tok", "ws", "s", file, dir)
            }.exceptionOrNull() as SessionFileFailure
            assertEquals(SessionFileError.Download, errIo.error)
            assertTrue(errIo.readRetryable)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun sessionFileHttpRequestsRawBytesAndEnforcesExactSize() = runTest {
        var captured: Request? = null
        fun fakeHttp(respond: (Request) -> Response): SessionFileHttp = SessionFileHttp(
            callFactory = Call.Factory { request ->
                captured = request
                object : Call {
                    override fun request(): Request = request
                    override fun execute(): Response = respond(request)
                    override fun enqueue(responseCallback: Callback) = responseCallback.onResponse(this, respond(request))
                    override fun cancel() {}
                    override fun isExecuted(): Boolean = false
                    override fun isCanceled(): Boolean = false
                    override fun timeout(): Timeout = Timeout.NONE
                    override fun clone(): Call = this
                }
            },
        )

        val dir = Files.createTempDirectory("session-file-http-raw").toFile()
        try {
            val html = "<!doctype html><html><body>clock</body></html>"
            val htmlBytes = html.toByteArray(Charsets.UTF_8)
            val ref = SessionFileRef("f1", "clock.html", transport = "r2", sizeBytes = htmlBytes.size.toLong(), mimeType = "text/html")

            // Exact-size HTML download succeeds and requests raw untransformed bytes so edge proxies
            // do not inject HTML analytics scripts.
            val downloaded = fakeHttp { request ->
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_2)
                    .code(200)
                    .message("OK")
                    .body(htmlBytes.toResponseBody("text/html".toMediaType()))
                    .build()
            }.download("tok-123", "ws-1", "s-1", ref, dir)

            assertEquals("Bearer tok-123", captured?.header("Authorization"))
            assertEquals("application/octet-stream", captured?.header("Accept"))
            assertEquals("no-transform", captured?.header("Cache-Control"))
            assertEquals(html, downloaded.readText(Charsets.UTF_8))

            // A proxy-inflated body mismatches sizeBytes, deletes the cache file, and fails retryably.
            val mismatchDir = dir.resolve("mismatch")
            val err = runCatching {
                fakeHttp { request ->
                    val inflated = (html + "<script src=\"beacon.js\"></script>").toByteArray(Charsets.UTF_8)
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_2)
                        .code(200)
                        .message("OK")
                        .body(inflated.toResponseBody("text/html".toMediaType()))
                        .build()
                }.download("tok-123", "ws-1", "s-1", ref, mismatchDir)
            }.exceptionOrNull() as SessionFileFailure
            assertEquals(SessionFileError.Download, err.error)
            assertTrue(err.readRetryable)
            assertFalse("mismatched file must be deleted", mismatchDir.resolve("clock.html").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
