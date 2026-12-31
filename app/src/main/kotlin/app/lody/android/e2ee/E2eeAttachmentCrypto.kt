package app.lody.android.e2ee

import app.lody.android.BackendEnvironment
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.chat.SessionAttachmentUploads
import app.lody.android.chat.SessionFileError
import app.lody.android.chat.SessionFileFailure
import app.lody.android.chat.SessionFiles
import app.lody.android.runtime.RetryableReadFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class E2eeAttachmentException(
    val code: String,
    override val readRetryable: Boolean = false,
    cause: Throwable? = null,
) : IOException(code, cause), RetryableReadFailure

/**
 * Encryption manifest embedded in `.e2ee` image/file attachment blocks (`lody-encrypted-attachment-v1`).
 */
data class E2eeAttachmentManifest(
    val v: Int = 1,
    val key: String,
    val resourceId: String,
    val kind: Kind,
    val sizeBytes: Long,
    val fileName: String,
    val mimeType: String,
    val parts: List<String>,
) {
    enum class Kind(val wire: String) {
        IMAGE("image"),
        FILE("file"),
        ;

        companion object {
            fun fromWire(raw: String): Kind? = entries.firstOrNull { it.wire == raw }
        }
    }

    override fun toString(): String =
        "E2eeAttachmentManifest(v=$v, resourceId=$resourceId, kind=${kind.wire}, sizeBytes=$sizeBytes, parts=${parts.size})"

    fun toJson(): JSONObject = JSONObject()
        .put("v", v)
        .put("key", key)
        .put("resourceId", resourceId)
        .put("kind", kind.wire)
        .put("sizeBytes", sizeBytes)
        .put("fileName", fileName)
        .put("mimeType", mimeType)
        .put("parts", JSONArray(parts))

    companion object {
        fun fromJson(json: JSONObject?): E2eeAttachmentManifest? {
            if (json == null) return null
            val v = json.optInt("v", -1)
            val key = json.optString("key")
            val resourceId = json.optString("resourceId")
            val kind = Kind.fromWire(json.optString("kind")) ?: return null
            val sizeBytes = json.optLong("sizeBytes", -1L)
            val fileName = json.optString("fileName")
            val mimeType = json.optString("mimeType")
            val rawParts = json.optJSONArray("parts") ?: return null
            val parts = (0 until rawParts.length()).mapNotNull { i ->
                (rawParts.opt(i) as? String)?.takeIf { it.isNotEmpty() }
            }
            if (parts.size != rawParts.length()) return null
            return E2eeAttachmentManifest(
                v = v,
                key = key,
                resourceId = resourceId,
                kind = kind,
                sizeBytes = sizeBytes,
                fileName = fileName,
                mimeType = mimeType,
                parts = parts,
            )
        }
    }
}

/**
 * Streaming 4 MiB AES-256-GCM chunk codec matching `lody-encrypted-attachment-v1` across
 * desktop, web, and iOS (`SessionAttachments.swift`).
 */
internal object E2eeAttachmentCrypto {
    const val CHUNK_BYTES = 4 * 1024 * 1024
    const val MAX_FILE_BYTES = 100L * 1024 * 1024
    const val MAX_IMAGE_BYTES = 5L * 1024 * 1024
    const val TAG_BYTES = 16
    const val NONCE_BYTES = 12
    const val KEY_BYTES = 32
    val ALLOWED_IMAGE_MIME_TYPES = setOf("image/png", "image/jpeg", "image/webp", "image/gif")

    private val HEX_64 = Regex("[0-9a-f]{64}")
    private val HEX_32 = Regex("[0-9a-f]{32}")
    private val PART_ID = Regex("[A-Za-z0-9_-]{1,128}")

    fun isValidPartId(value: String): Boolean = PART_ID.matches(value)

    fun validateManifest(manifest: E2eeAttachmentManifest, chunkBytes: Int = CHUNK_BYTES) {
        if (chunkBytes <= 0 ||
            manifest.v != 1 ||
            !HEX_64.matches(manifest.key) ||
            !HEX_32.matches(manifest.resourceId) ||
            manifest.sizeBytes <= 0L ||
            manifest.sizeBytes > MAX_FILE_BYTES ||
            manifest.fileName.length > 4096 ||
            manifest.mimeType.length > 256
        ) {
            throw E2eeAttachmentException("e2ee_attachment_invalid_manifest")
        }
        if (manifest.kind == E2eeAttachmentManifest.Kind.IMAGE) {
            if (manifest.sizeBytes > MAX_IMAGE_BYTES || manifest.mimeType !in ALLOWED_IMAGE_MIME_TYPES) {
                throw E2eeAttachmentException("e2ee_attachment_invalid_image_manifest")
            }
        }
        val expectedParts = ((manifest.sizeBytes + chunkBytes - 1L) / chunkBytes).toInt()
        if (manifest.parts.isEmpty() ||
            manifest.parts.size != expectedParts ||
            manifest.parts.toSet().size != manifest.parts.size ||
            !manifest.parts.all(::isValidPartId)
        ) {
            throw E2eeAttachmentException("e2ee_attachment_invalid_manifest")
        }
    }

    /** 12-byte GCM nonce: 8 zero bytes + 4-byte big-endian chunk index. */
    fun nonceForChunk(index: Int): ByteArray {
        if (index < 0) throw E2eeAttachmentException("e2ee_attachment_invalid_chunk")
        val nonce = ByteArray(NONCE_BYTES)
        nonce[8] = ((index ushr 24) and 0xFF).toByte()
        nonce[9] = ((index ushr 16) and 0xFF).toByte()
        nonce[10] = ((index ushr 8) and 0xFF).toByte()
        nonce[11] = (index and 0xFF).toByte()
        return nonce
    }

    /**
     * Canonical UTF-8 JSON array AAD without escaping forward slashes (`/`):
     * `["lody-encrypted-attachment-v1", workspaceId, sessionId, resourceId, kind, sizeBytes, fileName, mimeType, chunkBytes, index]`
     */
    fun buildAad(
        workspaceId: String,
        sessionId: String,
        resourceId: String,
        kind: String,
        sizeBytes: Long,
        fileName: String,
        mimeType: String,
        chunkBytes: Int = CHUNK_BYTES,
        index: Int,
    ): ByteArray {
        val sb = StringBuilder(256)
        sb.append('[')
        appendJsonString(sb, "lody-encrypted-attachment-v1")
        sb.append(',')
        appendJsonString(sb, workspaceId)
        sb.append(',')
        appendJsonString(sb, sessionId)
        sb.append(',')
        appendJsonString(sb, resourceId)
        sb.append(',')
        appendJsonString(sb, kind)
        sb.append(',').append(sizeBytes).append(',')
        appendJsonString(sb, fileName)
        sb.append(',')
        appendJsonString(sb, mimeType)
        sb.append(',').append(chunkBytes).append(',').append(index)
        sb.append(']')
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    fun encryptChunk(
        key: SecretKey,
        nonce: ByteArray,
        aad: ByteArray,
        plaintext: ByteArray,
    ): ByteArray = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * 8, nonce))
        cipher.updateAAD(aad)
        cipher.doFinal(plaintext)
    } catch (error: GeneralSecurityException) {
        throw E2eeAttachmentException("e2ee_attachment_encrypt_failed", cause = error)
    }

    fun decryptChunk(
        key: SecretKey,
        nonce: ByteArray,
        aad: ByteArray,
        sealed: ByteArray,
    ): ByteArray = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * 8, nonce))
        cipher.updateAAD(aad)
        cipher.doFinal(sealed)
    } catch (error: GeneralSecurityException) {
        throw E2eeAttachmentException("e2ee_attachment_decrypt_failed", cause = error)
    }

    fun hexEncode(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    fun hexDecode(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = hex[i * 2].digitToIntOrNull(16) ?: return null
            val lo = hex[i * 2 + 1].digitToIntOrNull(16) ?: return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun appendJsonString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u%04x".format(ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
    }
}

/**
 * Isolated encrypted attachment upload/download transport over Worker
 * `/session-encrypted-images` and `/session-encrypted-files` endpoints.
 *
 * - Never sends or caches plaintext bytes on the server or in Coil's disk cache.
 * - Uses scoped attachment tokens (not the long-lived account bearer).
 * - Disables redirects, cookies, and HTTP caching (`Cache-Control: no-store`).
 */
/** Caches verified raw E2EE ciphertext chunks (never plaintext or manifest keys). */
internal interface EncryptedChunkCache {
    fun chunkKey(workspaceId: String, sessionId: String, kindWire: String, partId: String): String
    suspend fun read(key: String, expectedBytes: Int): ByteArray?
    suspend fun write(key: String, sealed: ByteArray)
    suspend fun remove(key: String)
}

internal class EncryptedAttachmentHttp(
    private val callFactory: Call.Factory = defaultClient(),
    private val random: SecureRandom = SecureRandom(),
    private val workerBase: String = BackendEnvironment.worker,
    private val chunkBytes: Int = E2eeAttachmentCrypto.CHUNK_BYTES,
    private val chunkCache: EncryptedChunkCache? = null,
) {
    data class EncryptedUploadOutcome(
        val manifest: E2eeAttachmentManifest,
        val sha256Hex: String,
    )

    suspend fun uploadEncryptedStream(
        workspaceId: String,
        sessionId: String,
        kind: E2eeAttachmentManifest.Kind,
        fileName: String,
        mimeType: String,
        sizeBytes: Long,
        inputProvider: () -> InputStream,
        pins: WorkspaceModePins?,
        tokenProvider: suspend (forceRefresh: Boolean) -> String?,
    ): EncryptedUploadOutcome = withContext(Dispatchers.IO) {
        pins?.requireRuntimeAllowed(workspaceId)
        if (workspaceId.isBlank() || sessionId.isBlank() || fileName.isBlank() || mimeType.isBlank()) {
            throw E2eeAttachmentException("e2ee_attachment_invalid_params")
        }
        if (sizeBytes <= 0L || sizeBytes > E2eeAttachmentCrypto.MAX_FILE_BYTES) {
            throw E2eeAttachmentException("e2ee_attachment_invalid_size")
        }
        if (kind == E2eeAttachmentManifest.Kind.IMAGE &&
            (sizeBytes > E2eeAttachmentCrypto.MAX_IMAGE_BYTES || mimeType !in E2eeAttachmentCrypto.ALLOWED_IMAGE_MIME_TYPES)
        ) {
            throw E2eeAttachmentException("e2ee_attachment_invalid_image")
        }

        val endpoint = uploadUrl(workspaceId, kind)
        val rawKey = ByteArray(E2eeAttachmentCrypto.KEY_BYTES).also(random::nextBytes)
        val resourceBytes = ByteArray(16).also(random::nextBytes)
        val keyHex = E2eeAttachmentCrypto.hexEncode(rawKey)
        val resourceId = E2eeAttachmentCrypto.hexEncode(resourceBytes)
        val secretKey = SecretKeySpec(rawKey, "AES")

        try {
            val plaintextDigest = MessageDigest.getInstance("SHA-256")
            val parts = mutableListOf<String>()
            var chunkIndex = 0
            var totalRead = 0L

            inputProvider().use { input ->
                val buffer = ByteArray(chunkBytes)
                while (totalRead < sizeBytes) {
                    coroutineContext.ensureActive()
                    val toRead = minOf(chunkBytes.toLong(), sizeBytes - totalRead).toInt()
                    val read = readExact(input, buffer, toRead)
                    if (read != toRead) {
                        throw E2eeAttachmentException("e2ee_attachment_file_changed")
                    }
                    val chunk = if (read == buffer.size) buffer else buffer.copyOf(read)
                    plaintextDigest.update(chunk)
                    val nonce = E2eeAttachmentCrypto.nonceForChunk(chunkIndex)
                    val aad = E2eeAttachmentCrypto.buildAad(
                        workspaceId = workspaceId,
                        sessionId = sessionId,
                        resourceId = resourceId,
                        kind = kind.wire,
                        sizeBytes = sizeBytes,
                        fileName = fileName,
                        mimeType = mimeType,
                        chunkBytes = chunkBytes,
                        index = chunkIndex,
                    )
                    val sealed = E2eeAttachmentCrypto.encryptChunk(secretKey, nonce, aad, chunk)
                    val partId = uploadSealedChunk(
                        endpoint = endpoint,
                        workspaceId = workspaceId,
                        sessionId = sessionId,
                        sealed = sealed,
                        pins = pins,
                        tokenProvider = tokenProvider,
                    )
                    parts.add(partId)
                    totalRead += read
                    chunkIndex++
                }
            }

            val manifest = E2eeAttachmentManifest(
                v = 1,
                key = keyHex,
                resourceId = resourceId,
                kind = kind,
                sizeBytes = sizeBytes,
                fileName = fileName,
                mimeType = mimeType,
                parts = parts,
            )
            E2eeAttachmentCrypto.validateManifest(manifest, chunkBytes)
            EncryptedUploadOutcome(
                manifest = manifest,
                sha256Hex = E2eeAttachmentCrypto.hexEncode(plaintextDigest.digest()),
            )
        } finally {
            rawKey.fill(0)
        }
    }

    suspend fun downloadEncryptedBytes(
        workspaceId: String,
        sessionId: String,
        manifest: E2eeAttachmentManifest,
        pins: WorkspaceModePins?,
        tokenProvider: suspend (forceRefresh: Boolean) -> String?,
    ): ByteArray {
        val out = ByteArrayOutputStream(manifest.sizeBytes.coerceAtMost(E2eeAttachmentCrypto.MAX_IMAGE_BYTES).toInt())
        downloadEncryptedToStream(workspaceId, sessionId, manifest, out, pins, tokenProvider)
        return out.toByteArray()
    }

    suspend fun downloadEncryptedToFile(
        workspaceId: String,
        sessionId: String,
        manifest: E2eeAttachmentManifest,
        directory: File,
        pins: WorkspaceModePins?,
        tokenProvider: suspend (forceRefresh: Boolean) -> String?,
    ): File = withContext(Dispatchers.IO) {
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw SessionFileFailure(SessionFileError.Download)
        }
        val target = File(directory, SessionFiles.safeName(manifest.fileName))
        try {
            target.outputStream().use { output ->
                downloadEncryptedToStream(workspaceId, sessionId, manifest, output, pins, tokenProvider)
            }
            target
        } catch (error: Throwable) {
            target.delete()
            throw error
        }
    }

    suspend fun downloadEncryptedToStream(
        workspaceId: String,
        sessionId: String,
        manifest: E2eeAttachmentManifest,
        output: OutputStream,
        pins: WorkspaceModePins?,
        tokenProvider: suspend (forceRefresh: Boolean) -> String?,
    ) = withContext(Dispatchers.IO) {
        pins?.requireRuntimeAllowed(workspaceId)
        if (workspaceId.isBlank() || sessionId.isBlank()) {
            throw E2eeAttachmentException("e2ee_attachment_invalid_params")
        }
        E2eeAttachmentCrypto.validateManifest(manifest, chunkBytes)
        val rawKey = E2eeAttachmentCrypto.hexDecode(manifest.key)
            ?.takeIf { it.size == E2eeAttachmentCrypto.KEY_BYTES }
            ?: throw E2eeAttachmentException("e2ee_attachment_invalid_manifest")
        val secretKey = SecretKeySpec(rawKey, "AES")

        try {
            var written = 0L
            for ((index, partId) in manifest.parts.withIndex()) {
                coroutineContext.ensureActive()
                val expectedPlaintext = minOf(chunkBytes.toLong(), manifest.sizeBytes - index.toLong() * chunkBytes).toInt()
                val expectedSealed = expectedPlaintext + E2eeAttachmentCrypto.TAG_BYTES
                val url = downloadUrl(workspaceId, sessionId, partId, manifest.kind)
                val nonce = E2eeAttachmentCrypto.nonceForChunk(index)
                val aad = E2eeAttachmentCrypto.buildAad(
                    workspaceId = workspaceId,
                    sessionId = sessionId,
                    resourceId = manifest.resourceId,
                    kind = manifest.kind.wire,
                    sizeBytes = manifest.sizeBytes,
                    fileName = manifest.fileName,
                    mimeType = manifest.mimeType,
                    chunkBytes = chunkBytes,
                    index = index,
                )
                pins?.requireRuntimeAllowed(workspaceId)
                val cacheKey = chunkCache?.chunkKey(workspaceId, sessionId, manifest.kind.wire, partId)
                val cachedSealed = if (cacheKey != null) chunkCache.read(cacheKey, expectedSealed) else null
                val plaintext = if (cachedSealed != null && cacheKey != null) {
                    try {
                        E2eeAttachmentCrypto.decryptChunk(secretKey, nonce, aad, cachedSealed)
                    } catch (error: E2eeAttachmentException) {
                        if (error.cause !is GeneralSecurityException) throw error
                        chunkCache.remove(cacheKey)
                        val fresh = downloadSealedChunk(url, workspaceId, expectedSealed, pins, tokenProvider)
                        if (fresh.size != expectedSealed) {
                            throw E2eeAttachmentException("e2ee_attachment_size_mismatch")
                        }
                        val decrypted = E2eeAttachmentCrypto.decryptChunk(secretKey, nonce, aad, fresh)
                        chunkCache.write(cacheKey, fresh)
                        decrypted
                    }
                } else {
                    val fresh = downloadSealedChunk(url, workspaceId, expectedSealed, pins, tokenProvider)
                    if (fresh.size != expectedSealed) {
                        throw E2eeAttachmentException("e2ee_attachment_size_mismatch")
                    }
                    val decrypted = E2eeAttachmentCrypto.decryptChunk(secretKey, nonce, aad, fresh)
                    if (cacheKey != null) chunkCache.write(cacheKey, fresh)
                    decrypted
                }
                output.write(plaintext)
                written += plaintext.size
                plaintext.fill(0)
            }
            if (written != manifest.sizeBytes) {
                throw E2eeAttachmentException("e2ee_attachment_size_mismatch")
            }
        } finally {
            rawKey.fill(0)
        }
    }

    private suspend fun uploadSealedChunk(
        endpoint: String,
        workspaceId: String,
        sessionId: String,
        sealed: ByteArray,
        pins: WorkspaceModePins?,
        tokenProvider: suspend (forceRefresh: Boolean) -> String?,
    ): String {
        val cipherHash = E2eeAttachmentCrypto.hexEncode(
            MessageDigest.getInstance("SHA-256").digest(sealed),
        )
        var token = tokenProvider(false)?.takeIf { it.isNotBlank() }
            ?: throw E2eeAttachmentException("e2ee_attachment_unavailable")

        for (attempt in 0..1) {
            coroutineContext.ensureActive()
            pins?.requireRuntimeAllowed(workspaceId)
            val request = Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer $token")
                .header("Cache-Control", "no-store")
                .header("x-session-id", sessionId)
                .header("x-file-name", "attachment.bin")
                .header("x-file-mime-type", "application/octet-stream")
                .header("x-file-text-preview", "false")
                .header("x-file-size-bytes", sealed.size.toString())
                .header("x-file-sha256", cipherHash)
                .post(sealed.toRequestBody("application/octet-stream".toMediaType()))
                .build()
            execute(request).use { response ->
                pins?.requireRuntimeAllowed(workspaceId)
                if ((response.code == 401 || response.code == 403) && attempt == 0) {
                    val refreshed = tokenProvider(true)?.takeIf { it.isNotBlank() }
                    if (refreshed != null) {
                        token = refreshed
                        return@use
                    }
                }
                if (response.code !in 200..299) {
                    val retryable = response.code == 408 || response.code == 429 || response.code in 500..599
                    throw E2eeAttachmentException("e2ee_attachment_http_${response.code}", readRetryable = retryable)
                }
                val bodyText = response.body.string()
                return extractUploadedPartId(bodyText)
                    ?: throw E2eeAttachmentException("e2ee_attachment_invalid_response")
            }
        }
        throw E2eeAttachmentException("e2ee_attachment_upload_failed")
    }

    private suspend fun downloadSealedChunk(
        endpoint: String,
        workspaceId: String,
        expectedBytes: Int,
        pins: WorkspaceModePins?,
        tokenProvider: suspend (forceRefresh: Boolean) -> String?,
    ): ByteArray {
        var token = tokenProvider(false)?.takeIf { it.isNotBlank() }
            ?: throw E2eeAttachmentException("e2ee_attachment_unavailable")

        for (attempt in 0..1) {
            coroutineContext.ensureActive()
            pins?.requireRuntimeAllowed(workspaceId)
            val request = Request.Builder()
                .url(endpoint)
                .get()
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/octet-stream")
                .header("Cache-Control", "no-store, no-transform")
                .build()
            execute(request).use { response ->
                pins?.requireRuntimeAllowed(workspaceId)
                if ((response.code == 401 || response.code == 403) && attempt == 0) {
                    val refreshed = tokenProvider(true)?.takeIf { it.isNotBlank() }
                    if (refreshed != null) {
                        token = refreshed
                        return@use
                    }
                }
                if (response.code != 200) {
                    val retryable = response.code == 408 || response.code == 429 || response.code in 500..599
                    throw E2eeAttachmentException("e2ee_attachment_http_${response.code}", readRetryable = retryable)
                }
                val body = response.body
                val contentLength = body.contentLength()
                if (contentLength > 0 && contentLength != expectedBytes.toLong()) {
                    throw E2eeAttachmentException("e2ee_attachment_size_mismatch")
                }
                val bytes = body.bytes()
                if (bytes.size != expectedBytes) {
                    throw E2eeAttachmentException("e2ee_attachment_size_mismatch")
                }
                return bytes
            }
        }
        throw E2eeAttachmentException("e2ee_attachment_download_failed")
    }

    private suspend fun execute(request: Request): Response = suspendCancellableCoroutine { cont ->
        val call = callFactory.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                cont.resumeWithException(E2eeAttachmentException("e2ee_attachment_network", readRetryable = true, cause = e))
            }

            override fun onResponse(call: Call, response: Response) {
                cont.resume(response)
            }
        })
    }

    private fun uploadUrl(workspaceId: String, kind: E2eeAttachmentManifest.Kind): String {
        val seg = SessionAttachmentUploads.segment(workspaceId)
        val route = if (kind == E2eeAttachmentManifest.Kind.IMAGE) "session-encrypted-images" else "session-encrypted-files"
        val url = "${workerBase.trimEnd('/')}/api/workspaces/$seg/$route/upload"
        validateEndpointUrl(url)
        return url
    }

    private fun downloadUrl(
        workspaceId: String,
        sessionId: String,
        partId: String,
        kind: E2eeAttachmentManifest.Kind,
    ): String {
        val seg = SessionAttachmentUploads::segment
        val route = if (kind == E2eeAttachmentManifest.Kind.IMAGE) "session-encrypted-images" else "session-encrypted-files"
        val url = "${workerBase.trimEnd('/')}/api/workspaces/${seg(workspaceId)}/$route/${seg(sessionId)}/${seg(partId)}"
        validateEndpointUrl(url)
        return url
    }

    private fun validateEndpointUrl(raw: String) {
        val parsed = raw.toHttpUrlOrNull() ?: throw E2eeAttachmentException("e2ee_attachment_invalid_url")
        val host = parsed.host.lowercase()
        val allowed = parsed.isHttps || (parsed.scheme == "http" && host in setOf("127.0.0.1", "localhost", "::1"))
        if (!allowed) throw E2eeAttachmentException("e2ee_attachment_invalid_url")
    }

    private fun readExact(input: InputStream, buffer: ByteArray, length: Int): Int {
        var offset = 0
        while (offset < length) {
            val read = input.read(buffer, offset, length - offset)
            if (read < 0) break
            offset += read
        }
        return offset
    }

    private fun extractUploadedPartId(raw: String): String? {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val nested = obj.optJSONObject("file") ?: obj.optJSONObject("image")
        val candidates = listOf(
            obj.opt("fileId"),
            obj.opt("imageId"),
            obj.opt("objectId"),
            obj.opt("partId"),
            obj.opt("id"),
            nested?.opt("fileId"),
            nested?.opt("imageId"),
            nested?.opt("objectId"),
            nested?.opt("id"),
        )
        return candidates.firstNotNullOfOrNull { item ->
            (item as? String)?.takeIf { E2eeAttachmentCrypto.isValidPartId(it) }
        }
    }

    companion object {
        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false)
            .followSslRedirects(false)
            .cache(null)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .build()
    }
}
