package app.lody.android.e2ee

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.chat.AttachmentFailure
import app.lody.android.chat.ModeAwareSessionFileReader
import app.lody.android.chat.PendingAttachment
import app.lody.android.chat.SessionAttachmentUploads
import app.lody.android.chat.SessionFileError
import app.lody.android.chat.SessionFileFailure
import app.lody.android.chat.SessionFileHttp
import app.lody.android.chat.SessionFileRef
import app.lody.android.images.EncryptedSessionImageFetcher
import app.lody.android.images.EncryptedSessionImageRequest
import app.lody.android.images.PermanentImageFetchException
import app.lody.android.runtime.RuntimeCommand
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.SendTextRequest
import app.lody.android.runtime.TurnImage
import app.lody.android.runtime.rust.sessionCall
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.disk.DiskCache
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.serviceLoaderEnabled
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.spec.SecretKeySpec

@OptIn(ExperimentalCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class E2eeMediaIsolationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    // Valid 1x1 PNG bytes
    private val samplePngBytes = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2Z0AAAAASUVORK5CYII=",
    )

    @Test
    fun aadSerializesWithoutEscapingSlashesAndChunksRoundTrip() {
        val aad = E2eeAttachmentCrypto.buildAad(
            workspaceId = "ws-1",
            sessionId = "s-1",
            resourceId = "00112233445566778899aabbccddeeff",
            kind = "image",
            sizeBytes = 128L,
            fileName = "dir/photo.png",
            mimeType = "image/png",
            chunkBytes = 64,
            index = 0,
        ).toString(Charsets.UTF_8)
        assertTrue(aad.contains(""""image/png""""))
        assertFalse(aad.contains("""image\/png"""))

        val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        val nonce = E2eeAttachmentCrypto.nonceForChunk(0)
        val plain = "encrypted-attachment-body".toByteArray()
        val sealed = E2eeAttachmentCrypto.encryptChunk(key, nonce, aad.toByteArray(), plain)
        assertArrayEquals(plain, E2eeAttachmentCrypto.decryptChunk(key, nonce, aad.toByteArray(), sealed))
    }

    @Test
    fun uploadForWorkspaceIsolatesPlaintextEncryptedAndUnknownModes() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val server = MockWebServer()
        server.start()
        try {
            val pins = WorkspaceModePins(File(tempFolder.root, "pins-upload.json"))
            pins.observe("ws-e2ee", WorkspaceContentMode.E2EE, "g1")
            val encryptedHttp = EncryptedAttachmentHttp(
                callFactory = OkHttpClient(),
                workerBase = server.url("/").toString(),
            )
            val uploads = SessionAttachmentUploads(context.contentResolver, encryptedHttp)
            val localFile = tempFolder.newFile("secret.txt").apply { writeText("top-secret-file".padEnd(64, '.')) }
            val item = PendingAttachment(
                id = "att-1",
                uri = Uri.fromFile(localFile),
                name = "secret.txt",
                mime = "text/plain",
                size = localFile.length(),
                image = false,
            )

            // Unknown mode fails closed.
            try {
                uploads.uploadForWorkspace(
                    mode = WorkspaceContentMode.UNKNOWN,
                    workspace = "ws-unknown",
                    session = "s-1",
                    items = listOf(item),
                    plaintextTokenProvider = { error("must not fetch plaintext bearer") },
                    e2eeReady = { false },
                    pins = pins,
                    attachmentTokenProvider = { null },
                )
                fail("Expected workspace_mode_unconfirmed")
            } catch (ex: AttachmentFailure) {
                assertEquals("workspace_mode_unconfirmed", ex.code)
            }

            // E2EE locked fails closed.
            try {
                uploads.uploadForWorkspace(
                    mode = WorkspaceContentMode.E2EE,
                    workspace = "ws-e2ee",
                    session = "s-1",
                    items = listOf(item),
                    plaintextTokenProvider = { error("must not fetch plaintext bearer") },
                    e2eeReady = { false },
                    pins = pins,
                    attachmentTokenProvider = { "scoped-att-tok" },
                )
                fail("Expected e2ee_locked")
            } catch (ex: AttachmentFailure) {
                assertEquals("e2ee_locked", ex.code)
            }

            // E2EE ready encrypts and uploads to session-encrypted-files using scoped attachment token.
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"fileId":"part-enc-1"}"""))
            val startedAt = System.currentTimeMillis()
            val blocks = uploads.uploadForWorkspace(
                mode = WorkspaceContentMode.E2EE,
                workspace = "ws-e2ee",
                session = "s-1",
                items = listOf(item),
                plaintextTokenProvider = { error("E2EE must never use account bearer") },
                e2eeReady = { true },
                pins = pins,
                attachmentTokenProvider = { "scoped-att-tok" },
            )
            val finishedAt = System.currentTimeMillis()
            assertEquals(1, blocks.size)
            val req = server.takeRequest()
            assertEquals("/api/workspaces/ws-e2ee/session-encrypted-files/upload", req.path)
            assertEquals("Bearer scoped-att-tok", req.getHeader("Authorization"))
            assertEquals("s-1", req.getHeader("x-session-id"))
            assertEquals("false", req.getHeader("x-file-text-preview"))
            val bodyBytes = req.body.readByteArray()
            assertFalse(bodyBytes.decodeToString().contains("top-secret-file"))

            // Rust validates the file block before sending anything to Streams.
            val send = SendTextRequest("s-1", "turn", "hello", "machine", "cli", "agent", attachments = blocks)
            val (_, payload) = requireNotNull(
                sessionCall(RuntimeScope("u1", "ws-e2ee"), RuntimeCommand.SendText(send), preferRoost = true),
            )
            val file = payload.getJSONArray("attachmentBlocks").getJSONObject(0)
            val uploadedAt = file.opt("uploadedAt")
            assertTrue("uploadedAt must be epoch milliseconds", uploadedAt is Long && uploadedAt in startedAt..finishedAt)
            assertEquals("file", file.get("type"))
            assertEquals("r2", file.get("transport"))
            assertEquals("part-enc-1", file.get("fileId"))
            assertEquals(item.name, file.get("fileName"))
            assertEquals(item.mime, file.get("mimeType"))
            assertEquals(item.size, file.getLong("sizeBytes"))
            assertEquals(true, file.get("textPreview"))
            val hash = MessageDigest.getInstance("SHA-256").digest(localFile.readBytes())
            assertEquals(E2eeAttachmentCrypto.hexEncode(hash), file.get("sha256"))
            val manifest = requireNotNull(E2eeAttachmentManifest.fromJson(file.getJSONObject("encryption")))
            E2eeAttachmentCrypto.validateManifest(manifest)
            assertEquals(E2eeAttachmentManifest.Kind.FILE, manifest.kind)
            assertEquals(file.get("fileId"), manifest.parts.first())
            assertEquals(item.name, manifest.fileName)
            assertEquals(item.mime, manifest.mimeType)
            assertEquals(item.size, manifest.sizeBytes)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun encryptedImageFetcherDecryptsStrictlyInRamWithZeroDiskCacheWrites() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val server = MockWebServer()
        server.start()
        val diskCacheDir = tempFolder.newFolder("coil-disk-cache")
        try {
            val pins = WorkspaceModePins(File(tempFolder.root, "pins-img.json"))
            pins.observe("ws-e2ee", WorkspaceContentMode.E2EE, "g1")
            pins.observe("ws-plain", WorkspaceContentMode.PLAINTEXT)
            val store = E2eeSessionStore(pins)
            val encryptedHttp = EncryptedAttachmentHttp(
                callFactory = OkHttpClient(),
                workerBase = server.url("/").toString(),
            )

            // Upload an encrypted PNG into MockWebServer so we get a real manifest + sealed part.
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"imageId":"part-img-1"}"""))
            val uploaded = encryptedHttp.uploadEncryptedStream(
                workspaceId = "ws-e2ee",
                sessionId = "s-1",
                kind = E2eeAttachmentManifest.Kind.IMAGE,
                fileName = "photo.png",
                mimeType = "image/png",
                sizeBytes = samplePngBytes.size.toLong(),
                inputProvider = { samplePngBytes.inputStream() },
                pins = pins,
                tokenProvider = { "att-tok" },
            )
            val sealedPartBytes = server.takeRequest().body.readByteArray()

            val diskCache = DiskCache.Builder().directory(diskCacheDir.toOkioPath()).build()
            val loader = ImageLoader.Builder(context)
                .serviceLoaderEnabled(false)
                .diskCache(diskCache)
                .components {
                    add(
                        EncryptedSessionImageFetcher.Factory(
                            workspaceMode = pins::mode,
                            pins = pins,
                            e2eeReady = store::isReady,
                            attachmentTokenProvider = { ws, force -> store.resolveAttachmentToken(ws, force) },
                            encryptedHttp = encryptedHttp,
                        ),
                    )
                }
                .build()

            val turnImage = TurnImage(
                id = "part-img-1",
                fileName = "photo.png",
                storageSessionId = "s-1",
                width = 1,
                height = 1,
                encryption = uploaded.manifest,
            )

            // 1. Locked E2EE workspace fails closed.
            store.applyState(E2eeWorkspaceState("ws-e2ee", E2eeWorkspaceStateKind.LOCKED, genesisHash = "g1"))
            val lockedResult = loader.execute(
                ImageRequest.Builder(context)
                    .data(EncryptedSessionImageRequest("ws-e2ee", "s-1", turnImage))
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .build(),
            ) as ErrorResult
            assertTrue(lockedResult.throwable is PermanentImageFetchException)
            assertEquals("e2ee_locked", (lockedResult.throwable as PermanentImageFetchException).code)

            // 2. Writing to disk cache is explicitly forbidden for encrypted images.
            store.applyState(E2eeWorkspaceState("ws-e2ee", E2eeWorkspaceStateKind.READY, genesisHash = "g1"))
            store.commandGateway = E2eeSessionStoreTest.FakeGateway().apply { attachmentGrant = { "att-tok" } }
            val diskForbiddenResult = loader.execute(
                ImageRequest.Builder(context)
                    .data(EncryptedSessionImageRequest("ws-e2ee", "s-1", turnImage))
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .build(),
            ) as ErrorResult
            assertEquals("e2ee_disk_cache_forbidden", (diskForbiddenResult.throwable as PermanentImageFetchException).code)

            // 3. Ready E2EE workspace + disabled disk cache succeeds and writes ZERO files to diskCacheDir.
            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(sealedPartBytes)))
            val success = loader.execute(
                ImageRequest.Builder(context)
                    .data(EncryptedSessionImageRequest("ws-e2ee", "s-1", turnImage))
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .build(),
            )
            assertTrue("Expected SuccessResult, got $success", success is SuccessResult)
            val req = server.takeRequest()
            assertEquals("/api/workspaces/ws-e2ee/session-encrypted-images/s-1/part-img-1", req.path)
            assertEquals("Bearer att-tok", req.getHeader("Authorization"))
            assertNull(diskCache.openSnapshot("ws-e2ee:part-img-1"))
            val cacheFiles = diskCacheDir.listFiles()?.filter { it.name != "journal" && !it.name.endsWith(".tmp") }.orEmpty()
            assertTrue("Expected zero cached image files on disk, found $cacheFiles", cacheFiles.isEmpty())

            // 4. Plaintext workspace rejects encrypted fetcher.
            val wrongMode = loader.execute(
                ImageRequest.Builder(context)
                    .data(EncryptedSessionImageRequest("ws-plain", "s-1", turnImage))
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .build(),
            ) as ErrorResult
            assertEquals("workspace_not_e2ee", (wrongMode.throwable as PermanentImageFetchException).code)

            // 5. ModeAwareSessionFileReader isolates plaintext vs E2EE file downloads.
            val fileReader = ModeAwareSessionFileReader(
                workspaceMode = pins::mode,
                pins = pins,
                e2eeReady = store::isReady,
                attachmentTokenProvider = { ws, force -> store.resolveAttachmentToken(ws, force) },
                plaintextTokenProvider = { "plain-tok" },
                plaintextHttp = SessionFileHttp(),
                encryptedHttp = encryptedHttp,
            )
            try {
                fileReader.download(
                    RuntimeScope("u1", "ws-plain"),
                    "s-1",
                    SessionFileRef("f1", "a.txt", encryption = uploaded.manifest),
                    tempFolder.newFolder("dl-plain"),
                )
                fail("Expected plaintext workspace to reject encrypted file manifest")
            } catch (ex: SessionFileFailure) {
                assertEquals(SessionFileError.Invalid, ex.error)
            }

            // Encrypted file download works when E2EE ready.
            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(sealedPartBytes)))
            val downloaded = fileReader.download(
                RuntimeScope("u1", "ws-e2ee"),
                "s-1",
                SessionFileRef("part-img-1", "photo.png", encryption = uploaded.manifest),
                tempFolder.newFolder("dl-e2ee"),
            )
            assertArrayEquals(samplePngBytes, downloaded.readBytes())
        } finally {
            server.shutdown()
        }
    }
}
