package app.lody.android.chat

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import app.lody.android.runtime.MessageAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A picked attachment waiting in the composer; [image] ones go through the image endpoint. */
data class PendingAttachment(val id: String, val uri: Uri, val name: String, val mime: String, val size: Long, val image: Boolean)

/** The waiting bubble's attachment: a picked picture keeps its local bytes (iOS `localURI`). */
fun PendingAttachment.preview(): MessageAttachment =
    MessageAttachment(name, image, localUri = if (image) uri.toString() else null)

/** A transcript picture still held locally, as the viewer's item; [index] keeps repeated URIs distinct. */
fun MessageAttachment.localPicture(index: Int): PendingAttachment? {
    val uri = localUri ?: return null
    val mime = android.webkit.MimeTypeMap.getSingleton()
        .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()).orEmpty()
    return PendingAttachment("$uri#$index", Uri.parse(uri), name, mime, 0, image = true)
}

/** An attachment that could not be prepared or uploaded; [code] maps to copy (`limit`, `too_large`, …). */
class AttachmentFailure(val code: String) : Exception(code)

/** Uploads a turn's attachments with the account's verified credential; null where uploads are unavailable. */
fun interface AttachmentUploader {
    suspend fun upload(scope: app.lody.android.runtime.RuntimeScope, sessionId: String, items: List<PendingAttachment>): List<JSONObject>
}

/**
 * iOS `SessionAttachments.upload`, natively: bytes go straight to the fixed official API with the
 * account bearer; only the server's attachment blocks (`imageId` / `fileId` references) reach the
 * runtime and Streams. Images over 5 MiB or in other formats are re-encoded as JPEG (longest side
 * 2048); files up to 100 MiB upload whole, or in 16 MiB parts above that (aborted on failure).
 * Nothing is retried: a failed upload fails the send before any turn is written.
 */
internal class SessionAttachmentUploads(
    private val resolver: ContentResolver,
    private val encryptedHttp: app.lody.android.e2ee.EncryptedAttachmentHttp = app.lody.android.e2ee.EncryptedAttachmentHttp(),
) {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).writeTimeout(120, TimeUnit.SECONDS).build()

    /**
     * Mode-isolated attachment upload:
     * - `PLAINTEXT`: uploads unencrypted bytes with the verified account bearer.
     * - `E2EE`: requires verified readiness and scoped attachment token, encrypts 4 MiB AES-256-GCM
     *   chunks client-side (`lody-encrypted-attachment-v1`), and never sends plaintext bytes.
     * - `UNKNOWN`: fails closed.
     */
    suspend fun uploadForWorkspace(
        mode: app.lody.android.auth.WorkspaceContentMode,
        workspace: String,
        session: String,
        items: List<PendingAttachment>,
        plaintextTokenProvider: suspend () -> String,
        e2eeReady: () -> Boolean,
        pins: app.lody.android.auth.WorkspaceModePins?,
        attachmentTokenProvider: suspend (forceRefresh: Boolean) -> String?,
    ): List<JSONObject> = when (mode) {
        app.lody.android.auth.WorkspaceContentMode.PLAINTEXT ->
            upload(plaintextTokenProvider(), workspace, session, items)
        app.lody.android.auth.WorkspaceContentMode.E2EE -> {
            if (!e2eeReady()) throw AttachmentFailure("e2ee_locked")
            uploadEncrypted(workspace, session, items, pins, attachmentTokenProvider)
        }
        app.lody.android.auth.WorkspaceContentMode.UNKNOWN ->
            throw AttachmentFailure("workspace_mode_unconfirmed")
    }

    private suspend fun uploadEncrypted(
        workspace: String,
        session: String,
        items: List<PendingAttachment>,
        pins: app.lody.android.auth.WorkspaceModePins?,
        attachmentTokenProvider: suspend (forceRefresh: Boolean) -> String?,
    ): List<JSONObject> = withContext(Dispatchers.IO) {
        if (items.size > 16 || items.count { it.image } > 8 || items.count { !it.image } > 8) {
            throw AttachmentFailure("limit")
        }
        items.map { item ->
            coroutineContext.ensureActive()
            if (item.image) uploadEncryptedImage(workspace, session, item, pins, attachmentTokenProvider)
            else uploadEncryptedFile(workspace, session, item, pins, attachmentTokenProvider)
        }
    }

    private suspend fun uploadEncryptedImage(
        workspace: String,
        session: String,
        item: PendingAttachment,
        pins: app.lody.android.auth.WorkspaceModePins?,
        attachmentTokenProvider: suspend (forceRefresh: Boolean) -> String?,
    ): JSONObject {
        var name = item.name
        val type: String
        var width: Int? = null
        var height: Int? = null
        val bytes: ByteArray
        val directMime = directImageMime(item.mime, item.name)
        if (directMime != null && item.size in 1..IMAGE_LIMIT) {
            bytes = read(item.uri, IMAGE_LIMIT)
            type = directMime
        } else {
            val bitmap = LocalAttachmentImages.decodeBitmap(resolver, item.uri, 2048)
                ?: throw AttachmentFailure("image_read")
            width = bitmap.width
            height = bitmap.height
            bytes = try {
                ByteArrayOutputStream().use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                    out.toByteArray()
                }
            } finally {
                bitmap.recycle()
            }
            type = "image/jpeg"
            name = name.substringBeforeLast('.', name) + ".jpg"
        }
        if (bytes.isEmpty()) throw AttachmentFailure("empty")
        if (bytes.size > IMAGE_LIMIT) throw AttachmentFailure("image_too_large")
        val outcome = try {
            encryptedHttp.uploadEncryptedStream(
                workspaceId = workspace,
                sessionId = session,
                kind = app.lody.android.e2ee.E2eeAttachmentManifest.Kind.IMAGE,
                fileName = name,
                mimeType = type,
                sizeBytes = bytes.size.toLong(),
                inputProvider = { bytes.inputStream() },
                pins = pins,
                tokenProvider = attachmentTokenProvider,
            )
        } finally {
            bytes.fill(0)
        }
        val firstPartId = outcome.manifest.parts.firstOrNull() ?: throw AttachmentFailure("invalid_response")
        return JSONObject()
            .put("type", "image")
            .put("imageId", firstPartId)
            .put("mimeType", type)
            .put("fileName", name)
            .put("sizeBytes", outcome.manifest.sizeBytes)
            .put("transport", "r2")
            .put("encryption", outcome.manifest.toJson())
            .apply {
                width?.let { put("width", it) }
                height?.let { put("height", it) }
            }
    }

    private suspend fun uploadEncryptedFile(
        workspace: String,
        session: String,
        item: PendingAttachment,
        pins: app.lody.android.auth.WorkspaceModePins?,
        attachmentTokenProvider: suspend (forceRefresh: Boolean) -> String?,
    ): JSONObject {
        if (item.size <= 0) throw AttachmentFailure("empty")
        if (item.size > FILE_LIMIT) throw AttachmentFailure("too_large")
        val prefix = open(item.uri).use { readUpTo(it, 8192) }
        val mime = item.mime.ifBlank { "application/octet-stream" }
        val outcome = encryptedHttp.uploadEncryptedStream(
            workspaceId = workspace,
            sessionId = session,
            kind = app.lody.android.e2ee.E2eeAttachmentManifest.Kind.FILE,
            fileName = item.name,
            mimeType = mime,
            sizeBytes = item.size,
            inputProvider = { open(item.uri) },
            pins = pins,
            tokenProvider = attachmentTokenProvider,
        )
        val firstPartId = outcome.manifest.parts.firstOrNull() ?: throw AttachmentFailure("invalid_response")
        return JSONObject()
            .put("type", "file")
            .put("fileId", firstPartId)
            .put("fileName", item.name)
            .put("mimeType", mime)
            .put("sizeBytes", outcome.manifest.sizeBytes)
            .put("sha256", outcome.sha256Hex)
            .put("textPreview", textPreview(prefix))
            .put("transport", "r2")
            .put("encryption", outcome.manifest.toJson())
    }

    suspend fun upload(token: String, workspace: String, session: String, items: List<PendingAttachment>): List<JSONObject> = withContext(Dispatchers.IO) {
        if (items.size > 16 || items.count { it.image } > 8 || items.count { !it.image } > 8) throw AttachmentFailure("limit")
        items.map { item ->
            coroutineContext.ensureActive()
            val kind = if (item.image) "image" else "file"
            val base = "${app.lody.android.BackendEnvironment.worker}/api/workspaces/${segment(workspace)}/session-${if (item.image) "images" else "files"}"
            val result = if (item.image) uploadImage(token, base, session, item) else uploadFile(token, base, session, item)
            val block = result.optJSONObject(kind)
            val id = block?.optString(if (item.image) "imageId" else "fileId").orEmpty()
            if (block == null || block.optString("type") != kind || id.isEmpty() || block.opt("mimeType") !is String || block.optLong("sizeBytes") <= 0) {
                throw AttachmentFailure("invalid_response")
            }
            block
        }
    }

    private suspend fun uploadImage(token: String, base: String, session: String, item: PendingAttachment): JSONObject {
        var bytes: ByteArray
        var name = item.name
        var type: String
        val directMime = directImageMime(item.mime, item.name)
        if (directMime != null && item.size in 1..IMAGE_LIMIT) {
            bytes = read(item.uri, IMAGE_LIMIT)
            type = directMime
        } else {
            // Decode upright at most ~2048 px on the longest side, then JPEG 85 (iOS thumbnail path).
            val bitmap = LocalAttachmentImages.decodeBitmap(resolver, item.uri, 2048) ?: throw AttachmentFailure("image_read")
            bytes = try {
                ByteArrayOutputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out); out.toByteArray() }
            } finally {
                bitmap.recycle()
            }
            type = "image/jpeg"
            name = name.substringBeforeLast('.', name) + ".jpg"
        }
        if (bytes.isEmpty()) throw AttachmentFailure("empty")
        if (bytes.size > IMAGE_LIMIT) throw AttachmentFailure("image_too_large")
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("sessionId", session)
            .addFormDataPart("file", name.replace(Regex("[\"\r\n]"), "_"), bytes.toRequestBody(type.toMediaType()))
            .build()
        return request(token, "POST", "$base/upload", body)
    }

    private suspend fun uploadFile(token: String, base: String, session: String, item: PendingAttachment): JSONObject {
        if (item.size <= 0) throw AttachmentFailure("empty")
        if (item.size > FILE_LIMIT) throw AttachmentFailure("too_large")
        // One pass for the hash and the text-preview probe (the first 8 KiB decode as UTF-8, no NUL).
        val digest = MessageDigest.getInstance("SHA-256")
        var prefix = ByteArray(0)
        var total = 0L
        open(item.uri).use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                coroutineContext.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (prefix.size < 8192) prefix += buffer.copyOf(minOf(count, 8192 - prefix.size))
                digest.update(buffer, 0, count)
                total += count
                if (total > FILE_LIMIT) throw AttachmentFailure("too_large")
            }
        }
        if (total <= 0) throw AttachmentFailure("empty")
        val headers = Headers.Builder()
            .add("x-session-id", session)
            .add("x-file-name", segment(item.name))
            .add("x-file-mime-type", item.mime.ifBlank { "application/octet-stream" })
            .add("x-file-sha256", digest.digest().joinToString("") { "%02x".format(it) })
            .add("x-file-size-bytes", total.toString())
            .add("x-file-text-preview", textPreview(prefix).toString())
            .build()
        if (total <= PART_SIZE) {
            return request(token, "POST", "$base/upload", read(item.uri, PART_SIZE.toLong()).toRequestBody(), headers)
        }
        val created = request(token, "POST", "$base/multipart/create", ByteArray(0).toRequestBody(), headers)
        val uploadId = created.optString("uploadId")
        val fileId = created.optString("fileId")
        if (uploadId.isEmpty() || fileId.isEmpty()) throw AttachmentFailure("invalid_response")
        val path = "$base/multipart/${segment(uploadId)}"
        val identity = Headers.Builder().add("x-session-id", session).add("x-file-id", fileId).build()
        try {
            val parts = JSONArray()
            open(item.uri).use { input ->
                while (true) {
                    coroutineContext.ensureActive()
                    val data = readUpTo(input, PART_SIZE)
                    if (data.isEmpty()) break
                    val number = parts.length() + 1
                    val part = request(token, "PUT", "$path/part/$number", data.toRequestBody(),
                        identity.newBuilder().add("x-file-part-size-bytes", data.size.toString()).build())
                    val etag = part.optString("etag").ifEmpty { throw AttachmentFailure("invalid_response") }
                    parts.put(JSONObject().put("partNumber", number).put("etag", etag))
                }
            }
            return request(token, "POST", "$path/complete",
                JSONObject().put("parts", parts).toString().toRequestBody("application/json".toMediaType()), identity)
        } catch (error: Throwable) {
            // Cleanup also runs after cancellation; the send itself is never retried.
            withContext(kotlinx.coroutines.NonCancellable) {
                try { request(token, "DELETE", "$path/abort", null, identity) } catch (_: Exception) { }
            }
            throw error
        }
    }

    private suspend fun request(token: String, verb: String, url: String, body: RequestBody?, headers: Headers? = null): JSONObject = suspendCancellableCoroutine { continuation ->
        val builder = Request.Builder().url(url)
        if (headers != null) builder.headers(headers)
        val request = builder.header("Authorization", "Bearer $token").method(verb, body).build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { continuation.resumeWithException(AttachmentFailure("network")) }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    try {
                        // Never surface response text: only the status decides the copy.
                        if (it.code !in 200..299) throw AttachmentFailure(if (it.code == 401 || it.code == 403) "sign_in" else "upload")
                        val source = it.body.source()
                        source.request(256 * 1024 + 1L)
                        if (source.buffer.size > 256 * 1024) throw AttachmentFailure("invalid_response")
                        val text = source.buffer.readUtf8()
                        continuation.resume(if (text.isBlank()) JSONObject() else JSONObject(text))
                    } catch (failure: AttachmentFailure) { continuation.resumeWithException(failure) }
                    catch (_: Exception) { continuation.resumeWithException(AttachmentFailure("invalid_response")) }
                }
            }
        })
    }

    private fun open(uri: Uri): InputStream = resolver.openInputStream(uri) ?: throw AttachmentFailure("invalid")

    private fun read(uri: Uri, limit: Long): ByteArray = open(uri).use { input ->
        val bytes = readUpTo(input, (limit + 1).toInt())
        if (bytes.size > limit) throw AttachmentFailure("too_large")
        bytes
    }

    /** Up to [limit] bytes (fewer only at the end of the stream); `readNBytes` needs API 33. */
    private fun readUpTo(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(1 shl 16)
        while (out.size() < limit) {
            val count = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (count < 0) break
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    companion object {
        const val IMAGE_LIMIT = 5L * 1024 * 1024
        const val FILE_LIMIT = 100L * 1024 * 1024
        const val PART_SIZE = 16 * 1024 * 1024
        /** How long a picked picture's cache copy may wait for a send before startup pruning drops it. */
        const val IMPORT_MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L

        /** Web's composer limit: a file (or a video, which uploads as one) over 100 MB is refused when picked. */
        fun oversized(item: PendingAttachment): Boolean = !item.image && item.size > FILE_LIMIT
        const val FILE_LIMIT_MB = (FILE_LIMIT / (1024 * 1024)).toInt()

        fun segment(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        /** iOS: the prefix has no NUL and decodes as UTF-8 (a cut multi-byte tail still counts). */
        fun textPreview(prefix: ByteArray): Boolean {
            if (prefix.any { it == 0.toByte() }) return false
            val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            for (trim in 0..3) {
                if (trim > prefix.size) break
                try { decoder.reset().decode(ByteBuffer.wrap(prefix, 0, prefix.size - trim)); return true } catch (_: Exception) { }
            }
            return false
        }

        private val LEGACY_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
        private val API_28_IMAGE_EXTENSIONS = setOf("heic", "heif")
        private val API_28_IMAGE_MIMES = setOf("image/heic", "image/heif")
        // AVIF arrived with ImageDecoder on Android 12 (API 31); BitmapFactory never decodes it.
        private val API_31_IMAGE_EXTENSIONS = setOf("avif")
        private val API_31_IMAGE_MIMES = setOf("image/avif")

        /** Matches iOS `ChatAttachment.isImage`: detects images by MIME or extension while excluding videos, SVGs, and API-unsupported formats. */
        internal fun isImage(mime: String, name: String, sdkInt: Int = Build.VERSION.SDK_INT): Boolean {
            val normalized = mime.substringBefore(';').trim().lowercase()
            if (normalized.startsWith("video/") || normalized == "image/svg+xml") return false
            if (sdkInt < Build.VERSION_CODES.S && normalized in API_31_IMAGE_MIMES) return false
            if (sdkInt < Build.VERSION_CODES.P && normalized in API_28_IMAGE_MIMES) return false
            if (normalized.startsWith("image/")) return true
            if (normalized.isNotEmpty() && normalized != "application/octet-stream") return false
            val ext = name.substringAfterLast('.', "").lowercase()
            return ext in LEGACY_IMAGE_EXTENSIONS ||
                (sdkInt >= Build.VERSION_CODES.S && ext in API_31_IMAGE_EXTENSIONS) ||
                (sdkInt >= Build.VERSION_CODES.P && ext in API_28_IMAGE_EXTENSIONS)
        }

        /** Normalized direct-upload MIME (`png`/`jpeg`/`webp`/`gif`) when no re-encode is needed, else null. */
        internal fun directImageMime(mime: String, name: String): String? {
            val normalized = mime.substringBefore(';').trim().lowercase()
            when (normalized) {
                "image/jpeg", "image/jpg" -> return "image/jpeg"
                "image/png", "image/webp", "image/gif" -> return normalized
            }
            if (normalized.isNotEmpty() && normalized != "application/octet-stream") return null
            return when (name.substringAfterLast('.', "").lowercase()) {
                "png" -> "image/png"
                "jpg", "jpeg" -> "image/jpeg"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                else -> null
            }
        }

        /** Where a plaintext composer keeps copied picks for its waiting turn, under the app cache. */
        fun importsDir(context: Context): File = File(context.cacheDir, "chat-attachments")

        /** Drops every copied pick, as logout clears the rest of the account's local data. */
        fun clearImports(context: Context) {
            runCatching { importsDir(context).deleteRecursively() }
        }

        /**
         * Removes copies no send picked up for longer than [IMPORT_MAX_AGE_MS], keeping [keep]
         * (absolute paths a persisted pending record still references) alive for Retry.
         */
        fun pruneStaleImports(context: Context, keep: Set<String> = emptySet(), nowMs: Long = System.currentTimeMillis()) {
            runCatching {
                importsDir(context).listFiles()?.forEach { file ->
                    if (file.absolutePath !in keep && nowMs - file.lastModified() > IMPORT_MAX_AGE_MS) file.delete()
                }
            }
        }

        /** Whether [uri] still yields bytes; a restored pick outlives the picker's temporary grant. */
        fun readable(resolver: ContentResolver, uri: Uri): Boolean =
            runCatching { resolver.openInputStream(uri)?.use { it.read() >= 0 } == true }.getOrDefault(false)

        private sealed interface ImportOutcome {
            data class Copied(val file: File) : ImportOutcome
            data object TooLarge : ImportOutcome
            data object Unreadable : ImportOutcome
        }

        /**
         * A picked document's display name, size and type, or null when it cannot be read. With
         * [imports], every pick is copied there first and the copy is kept, so a sent turn still
         * has its bytes if the process dies and the picker's grant goes with it (iOS
         * `ChatAttachment.store` writes every pick into the temporary directory). Images use the
         * copy for their waiting thumbnail; documents and videos use it to retry the upload.
         */
        suspend fun describe(
            resolver: ContentResolver,
            uri: Uri,
            image: Boolean,
            imports: File? = null,
            fallbackMime: String = "",
        ): PendingAttachment? {
            var name = ""
            var size = -1L
            try {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        name = cursor.getString(0).orEmpty()
                        if (!cursor.isNull(1)) size = cursor.getLong(1)
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Some share providers deny query() while still supporting openInputStream().
            }
            val normalizedFallback = fallbackMime.substringBefore(';').trim().takeUnless { it.isEmpty() || it.contains('*') }.orEmpty()
            val mime = resolver.getType(uri).orEmpty().ifBlank { normalizedFallback }
            if (name.isBlank()) {
                val segment = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
                name = if (segment.isNotBlank()) {
                    segment
                } else {
                    val base = if (image || mime.startsWith("image/", ignoreCase = true)) "image" else "file"
                    val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime.lowercase())
                    if (!ext.isNullOrBlank()) "$base.$ext" else base
                }
            }
            // Images picked from Photos or Files upload as images; videos upload as files (matching iOS).
            val asImage = isImage(mime, name)
            if (size > FILE_LIMIT && !asImage) {
                return PendingAttachment(java.util.UUID.randomUUID().toString(), uri, name, mime, size, image = false)
            }
            if (imports != null) {
                return when (val outcome = importDetailed(resolver, uri, name, imports)) {
                    is ImportOutcome.Copied -> PendingAttachment(
                        java.util.UUID.randomUUID().toString(),
                        Uri.fromFile(outcome.file),
                        name,
                        mime,
                        if (size <= 0) outcome.file.length() else size,
                        asImage,
                    )
                    ImportOutcome.TooLarge -> PendingAttachment(
                        java.util.UUID.randomUUID().toString(),
                        uri,
                        name,
                        mime,
                        FILE_LIMIT + 1,
                        image = false,
                    )
                    ImportOutcome.Unreadable -> null
                }
            }
            return PendingAttachment(
                java.util.UUID.randomUUID().toString(),
                uri,
                name,
                mime,
                size,
                asImage,
            )
        }

        /** Copies a pick into [directory] under a unique name; null when it is unreadable or over [limit]. */
        suspend fun import(resolver: ContentResolver, uri: Uri, name: String, directory: File, limit: Long = FILE_LIMIT): File? =
            (importDetailed(resolver, uri, name, directory, limit) as? ImportOutcome.Copied)?.file

        private suspend fun importDetailed(
            resolver: ContentResolver,
            uri: Uri,
            name: String,
            directory: File,
            limit: Long = FILE_LIMIT,
        ): ImportOutcome {
            if (!directory.isDirectory && !directory.mkdirs()) return ImportOutcome.Unreadable
            val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(120).ifBlank { "attachment" }
            val target = File(directory, java.util.UUID.randomUUID().toString() + "-" + safe)
            return try {
                val input = resolver.openInputStream(uri) ?: return ImportOutcome.Unreadable
                input.use { source ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = source.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > limit) throw AttachmentFailure("too_large")
                            output.write(buffer, 0, read)
                        }
                    }
                }
                if (target.length() > 0) ImportOutcome.Copied(target)
                else {
                    target.delete()
                    ImportOutcome.Unreadable
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                target.delete()
                throw cancelled
            } catch (failure: AttachmentFailure) {
                target.delete()
                if (failure.code == "too_large") ImportOutcome.TooLarge else ImportOutcome.Unreadable
            } catch (_: Exception) {
                target.delete()
                ImportOutcome.Unreadable
            }
        }

        /** Removes the cache copies of pictures the composer dropped (iOS `ChatAttachment.discardImports`). */
        fun discard(items: List<PendingAttachment>, imports: File) {
            val root = runCatching { imports.canonicalFile }.getOrNull() ?: return
            items.forEach { item ->
                if (item.uri.scheme != "file") return@forEach
                val file = item.uri.path?.let(::File) ?: return@forEach
                val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return@forEach
                if (canonical.parentFile == root) canonical.delete()
            }
        }
    }
}
