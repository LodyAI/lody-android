package app.lody.android.chat

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.e2ee.E2eeAttachmentCrypto
import app.lody.android.e2ee.E2eeAttachmentException
import app.lody.android.e2ee.E2eeAttachmentManifest
import app.lody.android.e2ee.EncryptedAttachmentHttp
import app.lody.android.images.CachedVideoCoverRequest
import app.lody.android.images.CachedVideoFrameFetcher
import app.lody.android.images.LocalVideoCoverRequest
import app.lody.android.images.LocalVideoDurationCache
import app.lody.android.images.LocalVideoFrameFetcher
import app.lody.android.runtime.MessageAttachment
import app.lody.android.runtime.RuntimeScope
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.disk.DiskCache
import coil3.request.CachePolicy
import coil3.request.Options
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Path.Companion.toOkioPath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [34])
class SessionVideoPlayerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        LocalVideoDurationCache.clear()
        SessionFiles.clearCache(context)
    }

    @Test
    fun sessionVideoCacheKeysAreUniqueAndInjectionSafe() {
        val k1 = SessionVideoCache.plaintextVideoKey("a1", "w1", "s1", "f1")
        val k2 = SessionVideoCache.plaintextVideoKey("a1|w1", "s1", "", "f1")
        val k3 = SessionVideoCache.plaintextVideoKey("a2", "w1", "s1", "f1")
        assertTrue(k1.startsWith("pv_"))
        assertFalse(k1 == k2)
        assertFalse(k1 == k3)

        val c1 = SessionVideoCache.e2eeChunkKey("w1", "s1", "file", "p1")
        val c2 = SessionVideoCache.e2eeChunkKey("w1", "s1", "image", "p1")
        assertTrue(c1.startsWith("ec_"))
        assertFalse(c1 == c2)

        val m1 = SessionVideoCache.e2eeCoverMemoryKey("a1", "w1", "s1", "f1")
        assertTrue(m1.startsWith("em_"))
        assertFalse(m1 == k1)
    }

    @OptIn(ExperimentalCoilApi::class)
    @Test
    fun plaintextVideoDiskCacheSnapshotClosePreservesFileAndClearRemovesAll() {
        val key = SessionVideoCache.plaintextVideoKey("acc", "ws", "sess", "vid")
        SessionVideoCache.remove(context, key)
        assertNull(SessionVideoCache.openSnapshot(context, key))

        val editor = SessionVideoCache.openEditor(context, key)
        assertNotNull(editor)
        editor!!.data.toFile().writeBytes(byteArrayOf(1, 2, 3, 4))
        val snap = editor.commitAndOpenSnapshot()
        assertNotNull(snap)
        SessionVideoCache.markReady(key)
        assertTrue(key in SessionVideoCache.readyKeys.value)

        val cachedFile = snap!!.data.toFile()
        assertTrue(cachedFile.exists())
        snap.close()
        assertTrue("Closing snapshot must not delete persistent cache entry", cachedFile.exists())

        val hit = SessionVideoCache.openSnapshot(context, key)
        assertNotNull(hit)
        hit!!.close()

        SessionVideoCache.clear(context)
        assertTrue(SessionVideoCache.readyKeys.value.isEmpty())
        assertNull(SessionVideoCache.openSnapshot(context, key))
    }

    @OptIn(ExperimentalCoilApi::class)
    @Test
    fun encryptedAttachmentHttpCachesVerifiedChunksAndRecoversFromTamper() = runTest {
        val tempDir = Files.createTempDirectory("e2ee-chunk-cache-test").toFile()
        val server = MockWebServer()
        server.start()
        try {
            val diskCache = DiskCache.Builder()
                .directory(tempDir.resolve("disk").toOkioPath())
                .maxSizeBytes(10L * 1024 * 1024)
                .build()
            val chunkCache = CoilEncryptedChunkCache(diskCache)
            val pins = WorkspaceModePins(tempDir.resolve("pins.json"))
            pins.observe("ws-e2ee", WorkspaceContentMode.E2EE, "g1")

            val rawKey = ByteArray(32) { (it + 1).toByte() }
            val secretKey = SecretKeySpec(rawKey, "AES")
            val plain = "hello-e2ee-video-chunk-data".toByteArray()
            val resourceId = "00112233445566778899aabbccddeeff"
            val manifest = E2eeAttachmentManifest(
                v = 1,
                resourceId = resourceId,
                kind = E2eeAttachmentManifest.Kind.FILE,
                fileName = "clip.mp4",
                mimeType = "video/mp4",
                sizeBytes = plain.size.toLong(),
                key = E2eeAttachmentCrypto.hexEncode(rawKey),
                parts = listOf("part-0"),
            )
            val aad = E2eeAttachmentCrypto.buildAad(
                workspaceId = "ws-e2ee",
                sessionId = "s-1",
                resourceId = resourceId,
                kind = manifest.kind.wire,
                sizeBytes = manifest.sizeBytes,
                fileName = manifest.fileName,
                mimeType = manifest.mimeType,
                chunkBytes = E2eeAttachmentCrypto.CHUNK_BYTES,
                index = 0,
            )
            val sealed = E2eeAttachmentCrypto.encryptChunk(
                secretKey,
                E2eeAttachmentCrypto.nonceForChunk(0),
                aad,
                plain,
            )

            val http = EncryptedAttachmentHttp(
                callFactory = OkHttpClient(),
                workerBase = server.url("/").toString(),
                chunkCache = chunkCache,
            )

            // 1. Cache miss -> downloads once, decrypts, and caches verified ciphertext.
            server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(sealed)))
            val out1 = ByteArrayOutputStream()
            http.downloadEncryptedToStream("ws-e2ee", "s-1", manifest, out1, pins) { "tok" }
            assertEquals(plain.toList(), out1.toByteArray().toList())
            assertEquals(1, server.requestCount)

            // 2. Cache hit -> 0 network requests.
            val out2 = ByteArrayOutputStream()
            http.downloadEncryptedToStream("ws-e2ee", "s-1", manifest, out2, pins) { "tok" }
            assertEquals(plain.toList(), out2.toByteArray().toList())
            assertEquals(1, server.requestCount)

            // 3. Tampered ciphertext in cache -> GCM auth fails -> remove + re-fetch from network.
            val cacheKey = chunkCache.chunkKey("ws-e2ee", "s-1", manifest.kind.wire, "part-0")
            val tampered = sealed.clone().apply { this[0] = (this[0].toInt() xor 0xFF).toByte() }
            chunkCache.write(cacheKey, tampered)
            server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(sealed)))
            val out3 = ByteArrayOutputStream()
            http.downloadEncryptedToStream("ws-e2ee", "s-1", manifest, out3, pins) { "tok" }
            assertEquals(plain.toList(), out3.toByteArray().toList())
            assertEquals(2, server.requestCount)

            // 4. Wrong length in cache -> ignored -> re-fetch from network.
            chunkCache.write(cacheKey, byteArrayOf(1, 2, 3))
            server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(sealed)))
            val out4 = ByteArrayOutputStream()
            http.downloadEncryptedToStream("ws-e2ee", "s-1", manifest, out4, pins) { "tok" }
            assertEquals(plain.toList(), out4.toByteArray().toList())
            assertEquals(3, server.requestCount)

            // 5. Locked/unknown mode fails closed without hitting cache or network.
            var failedClosed = false
            try {
                http.downloadEncryptedToStream("ws-locked", "s-1", manifest, ByteArrayOutputStream(), pins) { "tok" }
            } catch (_: app.lody.android.auth.AuthFailure) {
                failedClosed = true
            }
            assertTrue(failedClosed)
            assertEquals(3, server.requestCount)
        } finally {
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun cachedVideoFrameFetcherReturnsNullOnMissAndSupportsBackfillState() = runTest {
        val fetcher = CachedVideoFrameFetcher(
            appContext = context,
            data = CachedVideoCoverRequest("pv_missing_key"),
            options = coil3.request.Options(context, diskCachePolicy = coil3.request.CachePolicy.DISABLED),
        )
        assertNull(fetcher.fetch())

        val e2eeKey = SessionVideoCache.e2eeCoverMemoryKey("acc", "ws", "sess", "f1")
        LocalVideoDurationCache.put(e2eeKey, 42_000L)
        SessionVideoCache.markReady(e2eeKey)
        assertTrue(e2eeKey in SessionVideoCache.readyKeys.value)
        assertEquals(42_000L, LocalVideoDurationCache.get(e2eeKey))
    }

    @Test
    fun cachedVideoFrameFetcherRejectsWritableDiskCachePolicy() = runTest {
        val fetcher = CachedVideoFrameFetcher(
            appContext = context,
            data = CachedVideoCoverRequest("pv_any"),
            options = coil3.request.Options(context, diskCachePolicy = coil3.request.CachePolicy.ENABLED),
        )
        var threw = false
        try {
            fetcher.fetch()
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
    }

    @OptIn(ExperimentalCoilApi::class)
    @Test
    fun encryptedAttachmentHttpFailsClosedMidStreamWhenPinsBecomeDisallowed() = runTest {
        val tempDir = Files.createTempDirectory("e2ee-chunk-pins-midstream").toFile()
        val diskCache = DiskCache.Builder()
            .directory(tempDir.resolve("disk").toOkioPath())
            .maxSizeBytes(10L * 1024 * 1024)
            .build()
        try {
            val chunkCache = CoilEncryptedChunkCache(diskCache)
            val pins = WorkspaceModePins(tempDir.resolve("pins.json"))
            pins.observe("ws-e2ee-mid", WorkspaceContentMode.PLAINTEXT, null)

            val rawKey = ByteArray(32) { (it + 7).toByte() }
            val secretKey = SecretKeySpec(rawKey, "AES")
            val chunkBytes = 8
            val part0Plain = ByteArray(chunkBytes) { 0x11 }
            val part1Plain = ByteArray(chunkBytes) { 0x22 }
            val resourceId = "00112233445566778899aabbccddeeff"
            val manifest = E2eeAttachmentManifest(
                v = 1,
                resourceId = resourceId,
                kind = E2eeAttachmentManifest.Kind.FILE,
                fileName = "clip.mp4",
                mimeType = "video/mp4",
                sizeBytes = (part0Plain.size + part1Plain.size).toLong(),
                key = E2eeAttachmentCrypto.hexEncode(rawKey),
                parts = listOf("part-0", "part-1"),
            )
            listOf("part-0" to part0Plain, "part-1" to part1Plain).forEachIndexed { idx, (partId, plain) ->
                val aad = E2eeAttachmentCrypto.buildAad(
                    workspaceId = "ws-e2ee-mid",
                    sessionId = "s-1",
                    resourceId = resourceId,
                    kind = manifest.kind.wire,
                    sizeBytes = manifest.sizeBytes,
                    fileName = manifest.fileName,
                    mimeType = manifest.mimeType,
                    chunkBytes = chunkBytes,
                    index = idx,
                )
                val sealed = E2eeAttachmentCrypto.encryptChunk(
                    secretKey,
                    E2eeAttachmentCrypto.nonceForChunk(idx),
                    aad,
                    plain,
                )
                chunkCache.write(chunkCache.chunkKey("ws-e2ee-mid", "s-1", manifest.kind.wire, partId), sealed)
            }

            val http = EncryptedAttachmentHttp(
                callFactory = OkHttpClient(),
                workerBase = "https://unused.invalid/",
                chunkBytes = chunkBytes,
                chunkCache = chunkCache,
            )
            val collected = ByteArrayOutputStream()
            val lockingStream = object : java.io.OutputStream() {
                override fun write(b: Int) {
                    collected.write(b)
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    collected.write(b, off, len)
                    // Revoke pin right after part-0 is written so part-1 must fail closed before reading chunkCache.
                    pins.rejectPlaintext("ws-e2ee-mid")
                }
            }

            var failedClosed = false
            try {
                http.downloadEncryptedToStream("ws-e2ee-mid", "s-1", manifest, lockingStream, pins) { "tok" }
            } catch (_: app.lody.android.auth.AuthFailure) {
                failedClosed = true
            }
            assertTrue(failedClosed)
            assertEquals(part0Plain.size, collected.size())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @OptIn(ExperimentalCoilApi::class)
    @Test
    fun downloadVideoAbortsEditorAndThrowsPermissionOnModeDowngradeOrEpochChange() = runTest {
        val tempDir = Files.createTempDirectory("video-toctou-test").toFile()
        val server = MockWebServer()
        server.start()
        try {
            val pins = WorkspaceModePins(tempDir.resolve("pins.json"))
            val scope = app.lody.android.runtime.RuntimeScope("acc-toctou", "ws-toctou")
            val ref = SessionFileRef(
                id = "vid-toctou",
                fileName = "clip.mp4",
                mimeType = "video/mp4",
                sizeBytes = 4L,
            )
            val cacheKey = SessionVideoCache.plaintextVideoKey(scope.accountId, scope.workspaceId, "s-1", ref.id)
            SessionVideoCache.remove(context, cacheKey)

            val okClient = OkHttpClient()
            val redirectFactory = okhttp3.Call.Factory { request ->
                okClient.newCall(request.newBuilder().url(server.url(request.url.encodedPath)).build())
            }

            // Case 1: Workspace mode downgrades PLAINTEXT -> E2EE mid-download.
            pins.observe(scope.workspaceId, WorkspaceContentMode.PLAINTEXT, null)
            val snapshot1 = app.lody.android.auth.AuthSnapshot(1L, scope.accountId, "tok-1", setOf(scope.workspaceId))
            val reader1 = ModeAwareSessionFileReader(
                workspaceMode = pins::mode,
                pins = pins,
                e2eeReady = { false },
                attachmentTokenProvider = { _, _ -> null },
                plaintextTokenProvider = { "tok-1" },
                plaintextHttp = SessionFileHttp(redirectFactory),
                context = context,
                authSnapshotProvider = { snapshot1 },
            )
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                    pins.observe(scope.workspaceId, WorkspaceContentMode.E2EE, "g1")
                    return okhttp3.mockwebserver.MockResponse().setResponseCode(200).setBody("1234")
                }
            }
            var error1: SessionFileError? = null
            try {
                reader1.downloadVideo(scope, "s-1", ref, tempDir.resolve("ephemeral-1").apply { mkdirs() })
            } catch (ex: SessionFileFailure) {
                error1 = ex.error
            }
            assertEquals(SessionFileError.Permission, error1)
            assertNull(SessionVideoCache.openSnapshot(context, cacheKey))

            // Case 2: AuthSnapshot epoch changes mid-download.
            pins.observe(scope.workspaceId, WorkspaceContentMode.PLAINTEXT, null)
            var currentSnapshot = app.lody.android.auth.AuthSnapshot(1L, scope.accountId, "tok-1", setOf(scope.workspaceId))
            val reader2 = ModeAwareSessionFileReader(
                workspaceMode = pins::mode,
                pins = pins,
                e2eeReady = { false },
                attachmentTokenProvider = { _, _ -> null },
                plaintextTokenProvider = { "tok-1" },
                plaintextHttp = SessionFileHttp(redirectFactory),
                context = context,
                authSnapshotProvider = { currentSnapshot },
            )
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                    currentSnapshot = app.lody.android.auth.AuthSnapshot(2L, "acc-other", "tok-2", setOf(scope.workspaceId))
                    return okhttp3.mockwebserver.MockResponse().setResponseCode(200).setBody("1234")
                }
            }
            var error2: SessionFileError? = null
            try {
                reader2.downloadVideo(scope, "s-1", ref, tempDir.resolve("ephemeral-2").apply { mkdirs() })
            } catch (ex: SessionFileFailure) {
                error2 = ex.error
            }
            assertEquals(SessionFileError.Permission, error2)
            assertNull(SessionVideoCache.openSnapshot(context, cacheKey))
        } finally {
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun formatVideoDurationHandlesBadgeAndPlayerFormats() {
        assertEquals("0:23", formatVideoDuration(23_000L))
        assertEquals("1:42", formatVideoDuration(102_000L))
        assertEquals("00:12", formatVideoDuration(12_000L, zeroPadMinutes = true))
        assertEquals("01:23", formatVideoDuration(83_000L, zeroPadMinutes = true))
        assertEquals("1:02:03", formatVideoDuration(3_723_000L, zeroPadMinutes = true))
        assertEquals("0:00", formatVideoDuration(-500L))
    }

    @Test
    fun formatPlaybackSpeedAndBadgeExtension() {
        assertEquals("0.5x", formatPlaybackSpeed(0.5f))
        assertEquals("1.0x", formatPlaybackSpeed(1.0f))
        assertEquals("1.25x", formatPlaybackSpeed(1.25f))
        assertEquals("2.0x", formatPlaybackSpeed(2.0f))

        assertEquals("MP4", resolveVideoBadgeExtension("7789.mp4", null))
        assertEquals("MOV", resolveVideoBadgeExtension("clip", "video/quicktime"))
        assertEquals("MKV", resolveVideoBadgeExtension("movie", "video/x-matroska"))
    }

    @Test
    fun playerScreenPhaseAndReplayStateMachine() {
        assertEquals(
            VideoPlayerScreenPhase.Downloading,
            resolveVideoPlayerScreenPhase(isLocal = false, downloadState = AutoRefreshState.Loading, hasPlaybackError = false),
        )
        assertEquals(
            VideoPlayerScreenPhase.PermanentError,
            resolveVideoPlayerScreenPhase(
                isLocal = false,
                downloadState = AutoRefreshState.Failed(SessionFileError.Unavailable, retryable = false),
                hasPlaybackError = false,
            ),
        )
        assertEquals(
            VideoPlayerScreenPhase.RetryableDownloadError,
            resolveVideoPlayerScreenPhase(
                isLocal = false,
                downloadState = AutoRefreshState.Failed(SessionFileError.Download, retryable = true),
                hasPlaybackError = false,
            ),
        )
        assertEquals(
            VideoPlayerScreenPhase.PlaybackFailed,
            resolveVideoPlayerScreenPhase(
                isLocal = false,
                downloadState = AutoRefreshState.Ready(File("demo.mp4")),
                hasPlaybackError = true,
            ),
        )
        assertEquals(
            VideoPlayerScreenPhase.Ready,
            resolveVideoPlayerScreenPhase(
                isLocal = true,
                downloadState = null,
                hasPlaybackError = false,
            ),
        )
        assertEquals(
            VideoPlayerScreenPhase.PlaybackFailed,
            resolveVideoPlayerScreenPhase(
                isLocal = true,
                downloadState = null,
                hasPlaybackError = true,
            ),
        )

        assertEquals(VideoControlAction.Replay, nextReplayOrToggleAction(Player.STATE_ENDED, isPlaying = false))
        assertEquals(VideoControlAction.Replay, nextReplayOrToggleAction(Player.STATE_ENDED, isPlaying = true))
        assertEquals(VideoControlAction.Pause, nextReplayOrToggleAction(Player.STATE_READY, isPlaying = true))
        assertEquals(VideoControlAction.Play, nextReplayOrToggleAction(Player.STATE_READY, isPlaying = false))
    }

    @Test
    fun scrubberMathClampsFractionsAndPositions() {
        assertEquals(0f, computeScrubberFraction(10f, 0f), 0.0001f)
        assertEquals(0f, computeScrubberFraction(-20f, 200f), 0.0001f)
        assertEquals(0.5f, computeScrubberFraction(100f, 200f), 0.0001f)
        assertEquals(1f, computeScrubberFraction(300f, 200f), 0.0001f)

        assertEquals(0L, computeScrubberPositionMs(0.5f, 0L))
        assertEquals(0L, computeScrubberPositionMs(-0.2f, 10_000L))
        assertEquals(5_000L, computeScrubberPositionMs(0.5f, 10_000L))
        assertEquals(10_000L, computeScrubberPositionMs(1.5f, 10_000L))
    }

    @Test
    fun resolveLocalShareRouteDistinguishesFileAndContentUris() {
        assertEquals(LocalShareRoute.CopyToSessionFiles, resolveLocalShareRoute("file"))
        assertEquals(LocalShareRoute.DirectContentUri, resolveLocalShareRoute("content"))
        assertEquals(LocalShareRoute.DirectContentUri, resolveLocalShareRoute(null))
    }

    @Test
    fun sessionFileOpenerRoutesDownloadableVideoAndBlocksPendingVideo() {
        val opener = SessionFileOpener(
            context = context,
            coroutines = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            reader = { _, _, _, dir -> File(dir, "demo.mp4") },
            scope = RuntimeScope("acc", "ws"),
            sessionId = "s1",
        )
        val pending = SessionFileRef("f1", "clip.mp4", transport = "computer", mimeType = "video/mp4")
        opener.open(pending)
        assertNull(opener.videoPreview)

        val ready = SessionFileRef("f2", "clip.mp4", transport = "r2", mimeType = "video/mp4")
        opener.open(ready)
        assertEquals(ready, opener.videoPreview)
        assertNull(opener.preview)
        assertTrue(opener.busy.isEmpty())
    }

    @Test
    fun pendingAttachmentPreviewAndLocalPictureGuard() {
        val videoPick = PendingAttachment(
            id = "v1",
            uri = Uri.parse("file:///cache/chat-attachments/clip.mp4"),
            name = "clip.mp4",
            mime = "video/mp4",
            size = 1024L,
            image = false,
        )
        assertTrue(videoPick.isVideo)
        val videoPreview = videoPick.preview()
        assertEquals("file:///cache/chat-attachments/clip.mp4", videoPreview.localUri)
        assertEquals("video/mp4", videoPreview.mimeType)
        assertFalse(videoPreview.image)
        assertNull(videoPreview.localPicture(0))

        val imagePick = PendingAttachment(
            id = "i1",
            uri = Uri.parse("file:///cache/chat-attachments/pic.png"),
            name = "pic.png",
            mime = "image/png",
            size = 512L,
            image = true,
        )
        val imagePreview = imagePick.preview()
        assertNotNull(imagePreview.localPicture(0))

        val pdfPick = PendingAttachment(
            id = "p1",
            uri = Uri.parse("file:///cache/chat-attachments/doc.pdf"),
            name = "doc.pdf",
            mime = "application/pdf",
            size = 512L,
            image = false,
        )
        assertFalse(pdfPick.isVideo)
        assertNull(pdfPick.preview().localUri)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun messageAttachmentMimeTypeRoundTripsThroughOutboxJson() {
        val scope = RuntimeScope("acc1", "ws1")
        val storage = object : OutboxStorage {
            val entries = mutableMapOf<String, String>()
            override fun readAll(): Map<String, String> = entries.toMap()
            override fun write(key: String, value: String) { entries[key] = value }
            override fun remove(key: String) { entries.remove(key) }
            override fun clear() { entries.clear() }
        }
        val dispatcher = UnconfinedTestDispatcher()
        val outbox = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = kotlinx.coroutines.flow.MutableStateFlow(app.lody.android.catalog.CatalogState()),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> app.lody.android.runtime.RuntimeResult.Sent("unknown", null) },
        )
        val record = SessionOutbox.Record(
            scope = scope,
            sessionId = "s1",
            turnId = "t1",
            text = "",
            shownText = "",
            shownReferences = emptyList(),
            quotes = emptyList(),
            files = emptyList(),
            previews = listOf(
                MessageAttachment(
                    name = "extensionless_clip",
                    image = false,
                    localUri = "content://media/external/video/12",
                    mimeType = "video/mp4",
                ),
            ),
            at = "2026-01-01T00:00:00Z",
            machineId = "m1",
            cliType = "claude",
            agentType = "claude",
            resume = null,
            role = app.lody.android.runtime.RoleSend.Inherit,
            agentConfigId = null,
            persist = true,
            phase = "unknown",
        )
        outbox.submit(record)
        val reloaded = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = kotlinx.coroutines.flow.MutableStateFlow(app.lody.android.catalog.CatalogState()),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> app.lody.android.runtime.RuntimeResult.Sent("unknown", null) },
        )
        val restored = reloaded.record(scope, "s1")
        assertNotNull(restored)
        assertEquals("video/mp4", restored!!.previews.single().mimeType)
        assertEquals("content://media/external/video/12", restored.previews.single().localUri)
        outbox.clear()
    }

    @Test
    fun localVideoDurationCacheEnforcesBoundsAndClears() {
        LocalVideoDurationCache.clear()
        for (i in 1..70) {
            LocalVideoDurationCache.put("content://video/$i", i * 1000L)
        }
        assertEquals(LocalVideoDurationCache.MAX_ENTRIES, LocalVideoDurationCache.size())
        assertNull(LocalVideoDurationCache.get("content://video/1"))
        assertEquals(70_000L, LocalVideoDurationCache.get("content://video/70"))

        LocalVideoDurationCache.clear()
        assertEquals(0, LocalVideoDurationCache.size())
    }

    @Test
    fun localVideoFrameFetcherRejectsDiskCacheWrites() = runTest {
        val loader = ImageLoader.Builder(context).build()
        val request = LocalVideoCoverRequest(Uri.parse("file:///nonexistent.mp4"))
        val factory = LocalVideoFrameFetcher.Factory(context)
        val fetcher = factory.create(
            data = request,
            options = Options(context = context, diskCachePolicy = CachePolicy.ENABLED),
            imageLoader = loader,
        )
        var threw = false
        try {
            fetcher.fetch()
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun sessionFilesClearCacheRemovesSessionFilesDirectory() {
        val dir = SessionFiles.directory(context).apply { mkdirs() }
        val file = File(dir, "secret.mp4").apply { writeText("video-bytes") }
        assertTrue(file.exists())

        SessionFiles.clearCache(context)
        assertFalse(File(context.cacheDir, "session-files").exists())
    }

    @Test
    fun scaleDownVideoBitmapCaps4kAndPreservesSmallBitmaps() {
        val fourK = Bitmap.createBitmap(3840, 2160, Bitmap.Config.ARGB_8888)
        val scaled = scaleDownVideoBitmap(fourK, 384)
        assertNotNull(scaled)
        assertEquals(384, scaled!!.width)
        assertEquals(216, scaled.height)

        val small = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
        val untouched = scaleDownVideoBitmap(small, 384)
        assertTrue(untouched === small)
    }

    @Test
    fun sessionFileErrorReadRetryableMatchesTransientVsPermanent() {
        assertTrue(SessionFileError.Download.readRetryable)
        assertFalse(SessionFileError.Unavailable.readRetryable)
        assertFalse(SessionFileError.Permission.readRetryable)
        assertFalse(SessionFileError.TooLarge.readRetryable)
        assertFalse(SessionFileError.Pending.readRetryable)
        assertFalse(SessionFileError.Invalid.readRetryable)
        assertFalse(SessionFileError.Decode.readRetryable)
    }
}
