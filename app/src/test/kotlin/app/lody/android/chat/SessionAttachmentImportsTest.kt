package app.lody.android.chat

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.lody.android.auth.Workspace
import app.lody.android.catalog.CatalogState
import app.lody.android.catalog.ConnectionPhase
import app.lody.android.runtime.MessageAttachment
import app.lody.android.runtime.RoleSend
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.SendTextRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The picked-picture copy that lets a waiting turn draw its local bytes: the copy itself, the
 * composer's discard, the cache's logout clear and startup prune, and the outbox restore that
 * keeps files for Retry.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SessionAttachmentImportsTest {
    @get:Rule val temporary = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var imports: File
    private val resolver get() = context.contentResolver

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        SessionAttachmentUploads.clearImports(context)
        imports = temporary.newFolder("imports")
    }

    @After fun tearDown() {
        SessionAttachmentUploads.clearImports(context)
    }

    private fun source(name: String, bytes: ByteArray): File =
        temporary.newFile(name).apply { writeBytes(bytes) }

    @Test fun copiesPickedBytesUnderASanitizedUniqueName() = runTest {
        val bytes = "png-bytes".toByteArray()
        val copied = SessionAttachmentUploads.import(resolver, Uri.fromFile(source("photo.png", bytes)), "../photo.png", imports)
        assertNotNull(copied)
        assertEquals(imports.canonicalFile, copied!!.canonicalFile.parentFile)
        assertArrayEquals(bytes, copied.readBytes())
        assertTrue(copied.name.endsWith(".png"))
        assertFalse(copied.name.contains("/"))
    }

    @Test fun emptyStreamsLeaveNothingBehind() = runTest {
        val empty = source("empty.png", ByteArray(0))
        assertNull(SessionAttachmentUploads.import(resolver, Uri.fromFile(empty), "empty.png", imports))
        assertTrue(imports.listFiles().isNullOrEmpty())
    }

    @Test fun copiesOverTheLimitAreDroppedWhole() = runTest {
        val big = source("big.png", ByteArray(64) { 1 })
        assertNull(SessionAttachmentUploads.import(resolver, Uri.fromFile(big), "big.png", imports, limit = 32))
        assertTrue(imports.listFiles().isNullOrEmpty())
    }

    @Test fun discardRemovesOnlyFilesUnderTheImportsDirectory() = runTest {
        val inside = SessionAttachmentUploads.import(resolver, Uri.fromFile(source("a.png", byteArrayOf(1))), "a.png", imports)!!
        val outside = source("b.png", byteArrayOf(2))
        SessionAttachmentUploads.discard(
            listOf(
                PendingAttachment("a", Uri.fromFile(inside), "a.png", "image/png", 1, image = true),
                PendingAttachment("b", Uri.fromFile(outside), "b.png", "image/png", 1, image = true),
                PendingAttachment("c", Uri.parse("content://media/picker/1"), "c.jpg", "image/jpeg", 1, image = true),
            ),
            imports,
        )
        assertFalse(inside.exists())
        assertTrue(outside.exists())
    }

    @Test fun describeCopiesEveryPickIntoTheImportsDirectory() = runTest {
        val image = source("photo.png", ByteArray(12) { 3 })
        val picture = SessionAttachmentUploads.describe(resolver, Uri.fromFile(image), image = true, imports = imports)!!
        assertTrue(picture.image)
        assertEquals("file", picture.uri.scheme)
        val pictureCopy = File(picture.uri.path!!)
        assertEquals(imports.canonicalFile, pictureCopy.canonicalFile.parentFile)
        assertArrayEquals(image.readBytes(), pictureCopy.readBytes())
        // A file:// pick reports no SIZE; the copy's length fills it so upload keeps PNG/JPEG direct.
        assertEquals(12L, picture.size)

        // Documents and videos are copied too: the picker's content grant dies with the process,
        // so a restored turn can only retry from the copy (iOS ChatAttachment.store).
        val notes = source("notes.txt", "hi".toByteArray())
        val document = SessionAttachmentUploads.describe(resolver, Uri.fromFile(notes), image = false, imports = imports)!!
        assertFalse(document.image)
        assertEquals("file", document.uri.scheme)
        val documentCopy = File(document.uri.path!!)
        assertEquals(imports.canonicalFile, documentCopy.canonicalFile.parentFile)
        assertArrayEquals(notes.readBytes(), documentCopy.readBytes())
        assertEquals(2L, document.size)
        assertEquals(2, imports.listFiles()?.size)
    }

    @Test fun describeUsesFallbackMimeAndRejectsEmptyStreamsWhenImporting() = runTest {
        val rawImage = source("blob", ByteArray(10) { 7 })
        val described = SessionAttachmentUploads.describe(
            resolver,
            Uri.fromFile(rawImage),
            image = true,
            imports = imports,
            fallbackMime = "image/png",
        )!!
        assertTrue(described.image)
        assertEquals("image/png", described.mime)
        assertEquals(10L, described.size)

        val empty = source("empty.bin", ByteArray(0))
        assertNull(
            SessionAttachmentUploads.describe(
                resolver,
                Uri.fromFile(empty),
                image = false,
                imports = imports,
                fallbackMime = "application/pdf",
            ),
        )
    }

    @Test fun restoredDocumentKeepsItsBytesAfterThePickerGrantIsGone() = runTest {
        val original = source("contract.txt", "signed".toByteArray())
        val document = SessionAttachmentUploads.describe(resolver, Uri.fromFile(original), image = false, imports = imports)!!
        // The picker's grant is gone after process death; only the cache copy is still addressable.
        original.delete()
        assertArrayEquals("signed".toByteArray(), File(document.uri.path!!).readBytes())
    }

    @Test fun readableRequiresBytesNotJustAnOpenStream() {
        assertTrue(SessionAttachmentUploads.readable(resolver, Uri.fromFile(source("a.bin", byteArrayOf(1)))))
        assertFalse(SessionAttachmentUploads.readable(resolver, Uri.fromFile(source("empty.bin", ByteArray(0)))))
    }

    @Test fun pruneDropsOldCopiesUnlessAPendingRecordStillNeedsThem() {
        val directory = SessionAttachmentUploads.importsDir(context).apply { mkdirs() }
        val old = File(directory, "old.png").apply { writeBytes(byteArrayOf(1)); setLastModified(1_000L) }
        val referenced = File(directory, "pending.png").apply { writeBytes(byteArrayOf(3)); setLastModified(1_000L) }
        val fresh = File(directory, "fresh.png").apply { writeBytes(byteArrayOf(2)); setLastModified(10_000L) }
        SessionAttachmentUploads.pruneStaleImports(
            context,
            keep = setOf(referenced.absolutePath),
            nowMs = 10_000L + SessionAttachmentUploads.IMPORT_MAX_AGE_MS,
        )
        assertFalse(old.exists())
        assertTrue(referenced.exists())
        assertTrue(fresh.exists())
    }

    @Test fun referencedImportsFollowThePersistedPendingRecords() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storage = MemoryStorage()
        val scope = RuntimeScope("account", "workspace")
        val copy = File(imports, "pending.png").apply { writeBytes(byteArrayOf(1)) }
        val files = listOf(PendingAttachment("f1", Uri.fromFile(copy), "pending.png", "image/png", 1, image = true))
        fun outbox() = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = MutableStateFlow(CatalogState()),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("not_sent", null) },
        )
        outbox().submit(record(scope).copy(files = files, previews = files.map { it.preview() }))
        // A cold start prunes with this set, so the copy a pending turn still needs survives.
        assertEquals(setOf(copy.absolutePath), outbox().referencedImports())
    }

    @Test fun previewsKeepLocalBytesForPicturesOnly() {
        val picture = PendingAttachment("1", Uri.parse("file:///tmp/a.jpg"), "a.jpg", "image/jpeg", 3, image = true)
        assertEquals("file:///tmp/a.jpg", picture.preview().localUri)
        val document = PendingAttachment("2", Uri.parse("content://docs/2"), "b.pdf", "application/pdf", 3, image = false)
        assertNull(document.preview().localUri)
    }

    @Test fun localPicturesBecomeViewerItemsWithIndexedIds() {
        val item = MessageAttachment("shot.png", image = true, localUri = "file:///tmp/shot.png").localPicture(2)!!
        assertEquals("file:///tmp/shot.png#2", item.id)
        assertEquals(Uri.parse("file:///tmp/shot.png"), item.uri)
        assertEquals("image/png", item.mime)
        assertNull(MessageAttachment("x.png", image = true).localPicture(0))
    }

    @Test fun restoredTurnsKeepTheirFilesForRetry() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storage = MemoryStorage()
        val scope = RuntimeScope("account", "workspace")
        val files = listOf(
            PendingAttachment("f1", Uri.parse("file:///tmp/shot.jpg"), "shot.jpg", "image/jpeg", 42, image = true),
            PendingAttachment("f2", Uri.parse("content://docs/2"), "notes.pdf", "application/pdf", 7, image = false),
        )
        val previews = listOf(
            MessageAttachment("shot.jpg", image = true, localUri = "file:///tmp/shot.jpg"),
            MessageAttachment("notes.pdf", image = false),
        )
        fun outbox() = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE)),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> emptyList() },
            send = { _, _ -> RuntimeResult.Sent("not_sent", null) },
        )
        outbox().submit(record(scope).copy(files = files, previews = previews))

        // A process restart restores the waiting turn with both its local pictures and the files Retry re-uploads.
        val restored = outbox().record(scope, "s1")!!
        assertEquals(files, restored.files)
        assertEquals(previews, restored.previews)
        assertEquals("failed", restored.phase)
    }

    @Test fun retryUploadsTheRestoredFiles() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storage = MemoryStorage()
        val scope = RuntimeScope("account", "workspace")
        val files = listOf(
            PendingAttachment("f1", Uri.parse("file:///tmp/shot.jpg"), "shot.jpg", "image/jpeg", 42, image = true),
            PendingAttachment("f2", Uri.parse("content://docs/2"), "notes.pdf", "application/pdf", 7, image = false),
        )
        val previews = files.map { it.preview() }
        fun outbox(
            upload: suspend (RuntimeScope, String, List<PendingAttachment>) -> List<org.json.JSONObject>,
            send: suspend (RuntimeScope, SendTextRequest) -> RuntimeResult.Sent,
        ) = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE)),
            turnQuota = { _, _ -> null },
            upload = upload,
            send = send,
        )
        val blocks = listOf(
            org.json.JSONObject("""{"type":"image","imageId":"photo","mimeType":"image/jpeg","sizeBytes":42}"""),
            org.json.JSONObject("""{"type":"file","fileId":"notes","fileName":"notes.pdf","mimeType":"application/pdf","sizeBytes":7}"""),
        )
        val sent = mutableListOf<SendTextRequest>()
        val first = outbox(
            upload = { _, _, _ -> blocks.take(1) },
            send = { _, request -> sent += request; RuntimeResult.Sent("accepted") },
        )
        first.submit(record(scope).copy(files = files, previews = previews))
        assertTrue(sent.isEmpty())
        assertEquals("upload_failed", first.record(scope, "s1")?.reason)

        val uploaded = mutableListOf<List<PendingAttachment>>()
        val restored = outbox(
            upload = { _, _, items -> uploaded += items; blocks },
            send = { _, request -> sent += request; RuntimeResult.Sent("accepted", null) },
        )
        restored.retry(scope, "s1", "turn-1")

        // Retry re-uploads the restored pictures and files instead of sending the text alone.
        assertEquals(listOf(files), uploaded)
        val request = sent.single()
        assertEquals("turn-1", request.turnId)
        assertEquals(listOf("image", "file"), request.attachments.map { it.getString("type") })
        assertEquals("photo", request.attachments[0].getString("imageId"))
        assertEquals("notes", request.attachments[1].getString("fileId"))
        assertEquals("sent", restored.record(scope, "s1")?.phase)
    }

    @Test fun retryFailsInsteadOfSendingWhenNoAttachmentsCanBeRestored() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storage = MemoryStorage()
        val scope = RuntimeScope("account", "workspace")
        val previews = listOf(MessageAttachment("shot.jpg", image = true, localUri = "file:///tmp/gone.jpg"))
        val sent = mutableListOf<SendTextRequest>()
        fun outbox() = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE)),
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> error("an attachment turn must not upload nothing") },
            send = { _, request -> sent += request; RuntimeResult.Sent("accepted", null) },
        )
        // A record persisted before files were stored: its bubble shows the picture, but there is
        // nothing left to upload, so Retry must fail it rather than send a text-only turn.
        outbox().submit(record(scope).copy(files = emptyList(), previews = previews))
        outbox().retry(scope, "s1", "turn-1")

        assertTrue(sent.isEmpty())
        assertEquals("failed", outbox().record(scope, "s1")?.phase)
        assertEquals("upload_failed", outbox().record(scope, "s1")?.reason)
    }

    @Test fun restoredFilesWithAnIllegalSchemeAreDroppedAndBlockRetry() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val storage = MemoryStorage()
        val scope = RuntimeScope("account", "workspace")
        val file = PendingAttachment("f1", Uri.parse("http://example.com/shot.jpg"), "shot.jpg", "image/jpeg", 42, image = true)
        val previews = listOf(MessageAttachment("shot.jpg", image = true, localUri = "http://example.com/shot.jpg"))
        fun outbox(
            upload: suspend (RuntimeScope, String, List<PendingAttachment>) -> List<org.json.JSONObject>,
            send: suspend (RuntimeScope, SendTextRequest) -> RuntimeResult.Sent,
        ) = SessionOutbox(
            storage = storage,
            tasks = CoroutineScope(dispatcher),
            catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE)),
            turnQuota = { _, _ -> null },
            upload = upload,
            send = send,
        )
        outbox(upload = { _, _, _ -> emptyList() }, send = { _, _ -> RuntimeResult.Sent("not_sent", null) })
            .submit(record(scope).copy(files = listOf(file), previews = previews))

        val sent = mutableListOf<SendTextRequest>()
        val restored = outbox(
            upload = { _, _, _ -> error("a filtered http file must not upload") },
            send = { _, request -> sent += request; RuntimeResult.Sent("accepted", null) },
        )
        assertTrue(restored.record(scope, "s1")!!.files.isEmpty())
        restored.retry(scope, "s1", "turn-1")

        assertTrue(sent.isEmpty())
        assertEquals("upload_failed", restored.record(scope, "s1")?.reason)
    }

    @Test fun logoutClearsThePickedPictureCopies() {
        val directory = SessionAttachmentUploads.importsDir(context).apply { mkdirs() }
        File(directory, "copy.png").writeBytes(byteArrayOf(1))
        SessionAttachmentUploads.clearImports(context)
        assertFalse(directory.exists())
    }

    private fun record(scope: RuntimeScope) = SessionOutbox.Record(
        scope = scope,
        sessionId = "s1",
        turnId = "turn-1",
        text = "hello",
        shownText = "hello",
        shownReferences = emptyList(),
        quotes = emptyList(),
        files = emptyList(),
        previews = emptyList(),
        at = "2026-01-01T00:00:00Z",
        machineId = "m1",
        cliType = "builtin",
        agentType = "claude",
        resume = null,
        role = RoleSend.Inherit,
        agentConfigId = null,
        persist = true,
        phase = "waiting",
    )

    private class MemoryStorage(initial: Map<String, String> = emptyMap()) : OutboxStorage {
        val entries = initial.toMutableMap()
        override fun readAll(): Map<String, String> = entries.toMap()
        override fun write(key: String, value: String) { entries[key] = value }
        override fun remove(key: String) { entries.remove(key) }
        override fun clear() { entries.clear() }
    }
}
