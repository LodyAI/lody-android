package app.lody.android.chat

import app.lody.android.designsystem.LodyIconButton as IconButton
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import app.lody.android.R
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodyScrollingFadingText
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.RetryableReadFailure
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.isRetryableRead
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** In-app preview modes supported by [SessionFileAttachmentSheet]. */
internal enum class SessionFilePreviewKind {
    Markdown,
    Html,
    Image,
    Pdf,
    Text,
}

/** Type-enforced pairing of an uploaded attachment and its resolved in-app preview mode. */
internal data class PreviewableSessionFile(
    val ref: SessionFileRef,
    val kind: SessionFilePreviewKind,
)

/**
 * A file a turn carries: an agent's shared file (`lody_upload_files`, web `SessionFileCard`) or
 * a user's attachment. Only uploaded files (`transport` absent or `r2`) can be downloaded.
 */
data class SessionFileRef(
    val id: String,
    val fileName: String,
    val storageSessionId: String? = null,
    val transport: String? = null,
    val sizeBytes: Long? = null,
    val mimeType: String? = null,
    val encryption: app.lody.android.e2ee.E2eeAttachmentManifest? = null,
) {
    val downloadable: Boolean get() = id.isNotEmpty() && (transport == null || transport == "r2")
    val isEncrypted: Boolean get() = encryption != null
    val markdown: Boolean get() = ProjectFiles.isMarkdown(fileName)
    val video: Boolean get() = SessionFiles.isVideo(this)
    internal fun asPreviewable(): PreviewableSessionFile? =
        SessionFiles.previewKind(this)?.let { PreviewableSessionFile(this, it) }
}

/**
 * Every session file failure reason, pairing its localized copy with read-retryability so error
 * text and backoff classification can never drift apart.
 */
enum class SessionFileError(
    val code: String,
    @StringRes val message: Int,
    val readRetryable: Boolean,
) {
    Unavailable("unavailable", R.string.chat_file_error_unavailable, readRetryable = false),
    Permission("permission", R.string.chat_file_error_permission, readRetryable = false),
    TooLarge("too_large", R.string.chat_file_error_too_large, readRetryable = false),
    PreviewTooLarge("preview_too_large", R.string.files_error_too_large, readRetryable = false),
    Pending("pending", R.string.chat_file_error_pending, readRetryable = false),
    Invalid("invalid", R.string.chat_file_error_download, readRetryable = false),
    NotText("not_text", R.string.files_error_binary, readRetryable = false),
    Decode("decode", R.string.files_error_decode, readRetryable = false),
    Download("download", R.string.chat_file_error_download, readRetryable = true),
}

/** A session file that could not be downloaded; [error] declares its copy and read-retryability. */
class SessionFileFailure(val error: SessionFileError) : Exception(error.code), RetryableReadFailure {
    val code: String get() = error.code
    override val readRetryable: Boolean get() = error.readRetryable
}

/** Result of resolving a remote video for [SessionVideoPlayer]. */
sealed interface ResolvedRemoteVideo {
    val file: File

    data class Cached(
        val cacheKey: String,
        val snapshot: coil3.disk.DiskCache.Snapshot,
        override val file: File,
    ) : ResolvedRemoteVideo

    data class Ephemeral(
        override val file: File,
        val e2eeCoverKey: String?,
    ) : ResolvedRemoteVideo
}

/** Cover key used by [VideoAttachmentCard] to observe backfill for a remote video. */
sealed interface RemoteVideoCoverKey {
    val id: String

    data class Plaintext(val cacheKey: String) : RemoteVideoCoverKey {
        override val id: String get() = cacheKey
    }

    data class E2ee(val memoryKey: String) : RemoteVideoCoverKey {
        override val id: String get() = memoryKey
    }
}

/** Downloads one session file into [directory] with the verified account. */
fun interface SessionFileReader {
    suspend fun download(scope: RuntimeScope, sessionId: String, file: SessionFileRef, directory: File): File

    suspend fun downloadVideo(
        scope: RuntimeScope,
        sessionId: String,
        file: SessionFileRef,
        directory: File,
    ): ResolvedRemoteVideo = ResolvedRemoteVideo.Ephemeral(download(scope, sessionId, file, directory), null)

    fun videoCoverKey(scope: RuntimeScope, sessionId: String, file: SessionFileRef): RemoteVideoCoverKey? = null
}

/**
 * Mode-isolated [SessionFileReader] routing:
 * - `PLAINTEXT`: rejects encrypted manifests and downloads via [SessionFileHttp] with the account bearer.
 *   Videos cache into `media-cache` via [SessionVideoCache] when [context] is provided.
 * - `E2EE`: fails closed unless the workspace is unlocked in [e2eeStore] and [SessionFileRef.encryption]
 *   is valid, then streams & decrypts 4 MiB AES-256-GCM chunks via [EncryptedAttachmentHttp] into the
 *   caller-scoped ephemeral [directory] (never into `noBackupFilesDir` or shared disk caches).
 * - `UNKNOWN`: fails closed.
 */
internal class ModeAwareSessionFileReader(
    private val workspaceMode: (String) -> app.lody.android.auth.WorkspaceContentMode,
    private val pins: app.lody.android.auth.WorkspaceModePins?,
    private val e2eeReady: (String) -> Boolean,
    private val attachmentTokenProvider: suspend (workspaceId: String, forceRefresh: Boolean) -> String?,
    private val plaintextTokenProvider: suspend (RuntimeScope) -> String,
    private val plaintextHttp: SessionFileHttp = SessionFileHttp(),
    private val encryptedHttp: app.lody.android.e2ee.EncryptedAttachmentHttp = app.lody.android.e2ee.EncryptedAttachmentHttp(),
    private val context: Context? = null,
    private val authSnapshotProvider: () -> app.lody.android.auth.AuthSnapshot? = { null },
) : SessionFileReader {
    override fun videoCoverKey(scope: RuntimeScope, sessionId: String, file: SessionFileRef): RemoteVideoCoverKey? {
        if (!file.video || !file.downloadable) return null
        val storageSession = file.storageSessionId ?: sessionId
        return when (workspaceMode(scope.workspaceId)) {
            app.lody.android.auth.WorkspaceContentMode.PLAINTEXT ->
                if (file.isEncrypted) null
                else RemoteVideoCoverKey.Plaintext(
                    SessionVideoCache.plaintextVideoKey(scope.accountId, scope.workspaceId, storageSession, file.id),
                )
            app.lody.android.auth.WorkspaceContentMode.E2EE ->
                if (!file.isEncrypted) null
                else RemoteVideoCoverKey.E2ee(
                    SessionVideoCache.e2eeCoverMemoryKey(scope.accountId, scope.workspaceId, storageSession, file.id),
                )
            app.lody.android.auth.WorkspaceContentMode.UNKNOWN -> null
        }
    }

    override suspend fun downloadVideo(
        scope: RuntimeScope,
        sessionId: String,
        file: SessionFileRef,
        directory: File,
    ): ResolvedRemoteVideo {
        val storageSession = file.storageSessionId ?: sessionId
        return when (workspaceMode(scope.workspaceId)) {
            app.lody.android.auth.WorkspaceContentMode.PLAINTEXT -> {
                if (file.encryption != null) throw SessionFileFailure(SessionFileError.Invalid)
                val before = authSnapshotProvider()
                if (before == null ||
                    before.accountId != scope.accountId ||
                    scope.workspaceId !in before.plaintextWorkspaceIds
                ) {
                    throw SessionFileFailure(SessionFileError.Permission)
                }
                val appContext = context?.applicationContext
                if (appContext != null && file.downloadable) {
                    val cacheKey = SessionVideoCache.plaintextVideoKey(
                        scope.accountId,
                        scope.workspaceId,
                        storageSession,
                        file.id,
                    )
                    SessionVideoCache.openSnapshot(appContext, cacheKey)?.let { snapshot ->
                        SessionVideoCache.markReady(cacheKey)
                        return ResolvedRemoteVideo.Cached(cacheKey, snapshot, snapshot.data.toFile())
                    }
                    val token = plaintextTokenProvider(scope)
                    val editor = SessionVideoCache.openEditor(appContext, cacheKey)
                    if (editor != null) {
                        var committed = false
                        try {
                            plaintextHttp.downloadToFile(token, scope.workspaceId, storageSession, file, editor.data.toFile())
                            val after = authSnapshotProvider()
                            if (workspaceMode(scope.workspaceId) != app.lody.android.auth.WorkspaceContentMode.PLAINTEXT ||
                                after == null ||
                                after.epoch != before.epoch ||
                                after.accountId != before.accountId ||
                                after.token != before.token ||
                                scope.workspaceId !in after.plaintextWorkspaceIds
                            ) {
                                throw SessionFileFailure(SessionFileError.Permission)
                            }
                            val snapshot = editor.commitAndOpenSnapshot()
                            committed = true
                            if (snapshot != null) {
                                SessionVideoCache.markReady(cacheKey)
                                return ResolvedRemoteVideo.Cached(cacheKey, snapshot, snapshot.data.toFile())
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } finally {
                            if (!committed) runCatching { editor.abort() }
                        }
                    }
                    ResolvedRemoteVideo.Ephemeral(
                        plaintextHttp.download(token, scope.workspaceId, storageSession, file, directory),
                        e2eeCoverKey = null,
                    )
                } else {
                    val token = plaintextTokenProvider(scope)
                    ResolvedRemoteVideo.Ephemeral(
                        plaintextHttp.download(token, scope.workspaceId, storageSession, file, directory),
                        e2eeCoverKey = null,
                    )
                }
            }
            app.lody.android.auth.WorkspaceContentMode.E2EE -> {
                val downloaded = download(scope, sessionId, file, directory)
                val coverKey = SessionVideoCache.e2eeCoverMemoryKey(
                    scope.accountId,
                    scope.workspaceId,
                    storageSession,
                    file.id,
                )
                ResolvedRemoteVideo.Ephemeral(downloaded, e2eeCoverKey = coverKey)
            }
            app.lody.android.auth.WorkspaceContentMode.UNKNOWN ->
                throw SessionFileFailure(SessionFileError.Permission)
        }
    }

    override suspend fun download(scope: RuntimeScope, sessionId: String, file: SessionFileRef, directory: File): File {
        val storageSession = file.storageSessionId ?: sessionId
        return when (workspaceMode(scope.workspaceId)) {
            app.lody.android.auth.WorkspaceContentMode.PLAINTEXT -> {
                if (file.encryption != null) throw SessionFileFailure(SessionFileError.Invalid)
                val token = plaintextTokenProvider(scope)
                plaintextHttp.download(token, scope.workspaceId, storageSession, file, directory)
            }
            app.lody.android.auth.WorkspaceContentMode.E2EE -> {
                if (!e2eeReady(scope.workspaceId)) throw SessionFileFailure(SessionFileError.Permission)
                val manifest = file.encryption ?: throw SessionFileFailure(SessionFileError.Invalid)
                try {
                    encryptedHttp.downloadEncryptedToFile(
                        workspaceId = scope.workspaceId,
                        sessionId = storageSession,
                        manifest = manifest,
                        directory = directory,
                        pins = pins,
                        tokenProvider = { forceRefresh -> attachmentTokenProvider(scope.workspaceId, forceRefresh) },
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: SessionFileFailure) {
                    throw failure
                } catch (error: app.lody.android.e2ee.E2eeAttachmentException) {
                    val mapped = when {
                        error.code == "e2ee_attachment_http_401" || error.code == "e2ee_attachment_http_403" || error.code == "e2ee_attachment_unavailable" ->
                            SessionFileError.Permission
                        error.code == "e2ee_attachment_http_404" || error.code == "e2ee_attachment_http_410" ->
                            SessionFileError.Unavailable
                        error.code == "e2ee_attachment_invalid_manifest" || error.code == "e2ee_attachment_decrypt_failed" ->
                            SessionFileError.Invalid
                        error.readRetryable -> SessionFileError.Download
                        else -> SessionFileError.Invalid
                    }
                    throw SessionFileFailure(mapped)
                }
            }
            app.lody.android.auth.WorkspaceContentMode.UNKNOWN ->
                throw SessionFileFailure(SessionFileError.Permission)
        }
    }
}

/**
 * iOS `SessionAttachments.download`, natively: a GET to the fixed Worker session-files endpoint
 * with the account bearer, no redirects or cookies, at most 100 MiB and the listed size.
 */
internal class SessionFileHttp(
    private val callFactory: Call.Factory = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).build(),
) {
    suspend fun download(token: String, workspace: String, session: String, file: SessionFileRef, directory: File): File {
        directory.mkdirs()
        return downloadToFile(token, workspace, session, file, File(directory, SessionFiles.safeName(file.fileName)))
    }

    suspend fun downloadToFile(
        token: String,
        workspace: String,
        session: String,
        file: SessionFileRef,
        target: File,
    ): File {
        if (!file.downloadable) throw SessionFileFailure(if (file.id.isEmpty()) SessionFileError.Invalid else SessionFileError.Pending)
        val expected = file.sizeBytes
        if (expected != null && (expected <= 0 || expected > LIMIT)) throw SessionFileFailure(SessionFileError.TooLarge)
        fun segment(value: String) = SessionAttachmentUploads.segment(value)
        val url = "${app.lody.android.BackendEnvironment.worker}/api/workspaces/${segment(workspace)}/session-files/${segment(session)}/${segment(file.id)}"
        // Request unmodified raw bytes: OkHttp omits `Accept` by default, which causes Cloudflare's
        // edge proxy to inject its Web Analytics script into `text/html` attachments and fail the
        // exact-size integrity check.
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/octet-stream")
            .header("Cache-Control", "no-transform")
            .build()
        val call = callFactory.newCall(request)
        val response = suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(SessionFileFailure(SessionFileError.Download))
                override fun onResponse(call: Call, response: Response) = continuation.resume(response)
            })
        }
        return withContext(Dispatchers.IO) {
            response.use {
                when (it.code) {
                    200 -> Unit
                    404, 410 -> throw SessionFileFailure(SessionFileError.Unavailable)
                    401, 403 -> throw SessionFileFailure(SessionFileError.Permission)
                    408, 429, in 500..599 -> throw SessionFileFailure(SessionFileError.Download)
                    else -> throw SessionFileFailure(SessionFileError.Invalid)
                }
                val body = it.body
                if (body.contentLength() > LIMIT) throw SessionFileFailure(SessionFileError.TooLarge)
                target.parentFile?.mkdirs()
                var count = 0L
                try {
                    body.byteStream().use { input ->
                        target.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                count += read
                                if (count > LIMIT) throw SessionFileFailure(SessionFileError.TooLarge)
                                output.write(buffer, 0, read)
                            }
                        }
                    }
                } catch (failure: SessionFileFailure) {
                    target.delete(); throw failure
                } catch (_: IOException) {
                    target.delete(); throw SessionFileFailure(SessionFileError.Download)
                }
                if (count <= 0 || (expected != null && expected != count)) {
                    target.delete(); throw SessionFileFailure(SessionFileError.Download)
                }
                target
            }
        }
    }

    private companion object {
        const val LIMIT = 100L * 1024 * 1024
    }
}

internal object SessionFiles {
    /** Cap for in-memory UTF-8 text/Markdown/HTML preview so multi-megabyte logs never OOM; Save & Share remain enabled. */
    internal const val MAX_TEXT_PREVIEW_BYTES = 8L * 1024 * 1024

    private val videoMimeByExtension = mapOf(
        "mp4" to "video/mp4",
        "m4v" to "video/mp4",
        "mov" to "video/quicktime",
        "webm" to "video/webm",
        "mkv" to "video/x-matroska",
        "avi" to "video/x-msvideo",
        "ogv" to "video/ogg",
    )

    private val rasterImageMimeTypes = setOf(
        "image/png", "image/jpeg", "image/jpg", "image/gif", "image/webp", "image/bmp", "image/x-ms-bmp",
    )
    private val api28ImageMimeTypes = setOf("image/heic", "image/heif")
    private val api31ImageMimeTypes = setOf("image/avif")

    private val textPreviewExtensions = setOf(
        "txt", "log", "json", "jsonl", "ndjson", "yaml", "yml", "xml", "svg", "csv", "tsv",
        "toml", "ini", "cfg", "conf", "env", "properties", "sh", "bash", "zsh", "fish", "ps1", "bat",
        "kt", "kts", "java", "swift", "m", "mm", "py", "js", "mjs", "cjs", "ts", "tsx", "jsx",
        "css", "scss", "sass", "less", "sql", "graphql", "gql", "rs", "go", "c", "h", "cpp", "cxx",
        "cc", "hpp", "cs", "rb", "php", "dart", "lua", "r", "pl", "ex", "exs", "erl", "hs", "scala",
        "groovy", "gradle", "diff", "patch", "tf", "hcl", "proto", "dockerfile", "makefile", "cmake",
        "gitignore", "editorconfig",
    )

    private val extensionlessTextNames = setOf(
        "makefile", "dockerfile", "jenkinsfile", "procfile", "license", "readme",
        "changelog", "brewfile", "gemfile", "podfile", "rakefile",
    )

    private val textPreviewMimeTypes = setOf(
        "application/json", "application/ld+json", "application/xml", "application/javascript",
        "application/x-javascript", "application/ecmascript", "application/typescript",
        "application/yaml", "application/x-yaml", "application/toml", "application/sql",
        "application/x-sh", "image/svg+xml",
    )

    /** The file's last path component; never empty, `.` or `..`. */
    fun safeName(fileName: String): String {
        val name = fileName.replace('\\', '/').substringAfterLast('/')
        return if (name.isEmpty() || name == "." || name == "..") "file" else name
    }

    /**
     * Resolves the in-app preview renderer for an uploaded session file, aligning HTML/Markdown/image
     * support with [ProjectFiles] and extending native preview to PDF and plain text/code files.
     * Videos, audio, archives, and unknown binaries return null and open via the system chooser.
     */
    fun previewKind(file: SessionFileRef, sdkInt: Int = Build.VERSION.SDK_INT): SessionFilePreviewKind? {
        val name = file.fileName.replace('\\', '/').substringAfterLast('/')
        val lowerName = name.lowercase()
        val ext = lowerName.substringAfterLast('.', "").takeIf { '.' in lowerName }.orEmpty()
        val declared = file.mimeType?.substringBefore(';')?.trim()?.lowercase()
        return when {
            ProjectFiles.isMarkdown(name) || declared == "text/markdown" || declared == "text/x-markdown" ->
                SessionFilePreviewKind.Markdown
            ProjectFiles.isHtml(name) || declared == "text/html" || declared == "application/xhtml+xml" ->
                SessionFilePreviewKind.Html
            ext == "pdf" || declared == "application/pdf" ->
                SessionFilePreviewKind.Pdf
            ProjectFiles.isImage(name, sdkInt) || isDecodableRasterImageMime(declared, sdkInt) ->
                SessionFilePreviewKind.Image
            ext in textPreviewExtensions ||
                lowerName in extensionlessTextNames ||
                (declared != null && (declared.startsWith("text/") || declared in textPreviewMimeTypes)) ->
                SessionFilePreviewKind.Text
            else -> null
        }
    }

    /** Shared file-tile / file-card glyph across [AgentFileCard] and [ComposerFileTile]. */
    fun icon(file: SessionFileRef, sdkInt: Int = Build.VERSION.SDK_INT): ImageVector = when {
        isVideo(file) -> LodyIcons.Play
        previewKind(file, sdkInt) == SessionFilePreviewKind.Image -> LodyIcons.Image
        previewKind(file, sdkInt) in setOf(SessionFilePreviewKind.Markdown, SessionFilePreviewKind.Html, SessionFilePreviewKind.Text) -> LodyIcons.FileCode
        else -> LodyIcons.File
    }

    private fun isDecodableRasterImageMime(mime: String?, sdkInt: Int): Boolean {
        if (mime == null) return false
        return mime in rasterImageMimeTypes ||
            (sdkInt >= Build.VERSION_CODES.P && mime in api28ImageMimeTypes) ||
            (sdkInt >= Build.VERSION_CODES.S && mime in api31ImageMimeTypes)
    }

    fun isVideo(file: SessionFileRef): Boolean {
        val declared = file.mimeType?.substringBefore(';')?.trim()?.lowercase()
        if (declared != null && declared.startsWith("video/")) return true
        val ext = file.fileName.substringAfterLast('.', "").lowercase()
        return ext in videoMimeByExtension
    }

    fun mimeType(file: SessionFileRef): String {
        val declared = file.mimeType?.substringBefore(';')?.trim()?.lowercase()
        if (declared != null && '/' in declared && declared != "application/octet-stream") {
            return declared
        }
        val ext = file.fileName.substringAfterLast('.', "").lowercase()
        return videoMimeByExtension[ext]
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }

    /** UTF-8 text, or null when the bytes are not valid UTF-8 (the sheet then reports a failure). */
    fun text(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) { null }

    /**
     * A fresh private cache directory behind `res/xml/shared_images.xml` (`session-files/`). Copies
     * handed to another app outlive this page, so ones older than a day are removed here.
     */
    fun directory(context: Context): File {
        val root = File(context.cacheDir, "session-files")
        val stale = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        root.listFiles()?.filter { it.lastModified() < stale }?.forEach { it.deleteRecursively() }
        return File(root, UUID.randomUUID().toString())
    }

    /** Deletes all downloaded/transited session files under `cacheDir/session-files` and `media-cache`. */
    fun clearCache(context: Context) {
        runCatching { File(context.cacheDir, "session-files").deleteRecursively() }
        SessionVideoCache.clear(context)
    }

    fun uri(context: Context, file: File) = FileProvider.getUriForFile(context, "${context.packageName}.images", file)

    fun share(context: Context, file: File, mime: String) {
        val uri = uri(context, file)
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(file.name, uri)
        context.startActivity(Intent.createChooser(send, null))
    }
}

/**
 * Opens a conversation's uploaded files (iOS `LodyChatView.openAttachment`): Markdown, HTML,
 * images, PDF, and text/code files in [SessionFileAttachmentSheet]; other files downloaded and
 * handed to an external app that views them.
 */
@Stable
class SessionFileOpener internal constructor(
    private val context: Context,
    internal val coroutines: CoroutineScope,
    private val reader: SessionFileReader,
    private val scope: RuntimeScope,
    private val sessionId: String,
) {
    /** The uploaded attachment currently previewed in [SessionFileAttachmentSheet]. */
    internal var preview by mutableStateOf<PreviewableSessionFile?>(null)
    /** The uploaded video attachment currently opened in [SessionVideoPlayer]. */
    var videoPreview by mutableStateOf<SessionFileRef?>(null)
    /** Files being downloaded for another app, by id. */
    var busy by mutableStateOf(emptySet<String>())
        private set

    fun open(file: SessionFileRef) {
        if (file.video) {
            if (!file.downloadable) { toast(SessionFileError.Pending.message); return }
            videoPreview = file
            return
        }
        file.asPreviewable()?.let { preview = it; return }
        if (file.id in busy) return
        if (!file.downloadable) { toast(SessionFileError.Pending.message); return }
        busy = busy + file.id
        coroutines.launch {
            try {
                val downloaded = download(file, SessionFiles.directory(context))
                val uri = SessionFiles.uri(context, downloaded)
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, SessionFiles.mimeType(file))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                view.clipData = ClipData.newRawUri(downloaded.name, uri)
                try { context.startActivity(Intent.createChooser(view, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                catch (_: ActivityNotFoundException) { toast(R.string.chat_file_no_app) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { toast(((error as? SessionFileFailure)?.error ?: SessionFileError.Download).message) }
            finally { busy = busy - file.id }
        }
    }

    suspend fun download(file: SessionFileRef, directory: File): File = reader.download(scope, sessionId, file, directory)

    internal suspend fun downloadVideo(file: SessionFileRef, directory: File): ResolvedRemoteVideo =
        reader.downloadVideo(scope, sessionId, file, directory)

    internal fun videoCoverKey(file: SessionFileRef): RemoteVideoCoverKey? =
        reader.videoCoverKey(scope, sessionId, file)

    private fun toast(text: Int) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
}

@Composable
fun rememberSessionFileOpener(reader: SessionFileReader, scope: RuntimeScope, sessionId: String): SessionFileOpener {
    val context = LocalContext.current
    val coroutines = rememberCoroutineScope()
    return remember(reader, scope, sessionId) { SessionFileOpener(context, coroutines, reader, scope, sessionId) }
}

/** The conversation's file opener; null outside a conversation (previews, probes). */
val LocalSessionFiles = staticCompositionLocalOf<SessionFileOpener?> { null }

/**
 * Downloaded attachment plus its local preview result. Wrapping [file] alongside [preview] ensures
 * Save to Files and Share stay enabled even when preview decoding fails (e.g. > 8 MiB log or
 * password-protected PDF), and prevents [rememberAutoRefresh] from retrying an already-completed
 * download.
 */
internal data class LoadedAttachment(
    val file: File,
    val preview: AttachmentPreviewResult,
)

internal sealed interface AttachmentPreviewResult {
    data class Ready(val body: FilePreviewBody) : AttachmentPreviewResult
    data class Unavailable(val error: SessionFileError) : AttachmentPreviewResult
}

/**
 * Owns cleanup ordering for one [SessionFileAttachmentSheet] visit:
 * - Closes any open [PdfDocumentSession] on `Dispatchers.IO` BEFORE deleting [directory].
 * - Keeps [directory] alive if the user tapped Share (external target reads via `FileProvider`
 *   after sheet dismissal; cleaned by the 24h TTL in [SessionFiles.directory]) or while an async
 *   SAF Save copy is still writing.
 */
internal class AttachmentSheetResources(
    private val directory: File,
    private val scope: CoroutineScope,
) {
    private var disposed = false
    private var shared = false
    private var activeSaves = 0
    private var pdf: PdfDocumentSession? = null

    fun attachPdf(session: PdfDocumentSession) {
        val old = pdf
        if (disposed) {
            scope.launch { session.close() }
            return
        }
        pdf = session
        if (old != null && old !== session) scope.launch { old.close() }
    }

    fun markShared() {
        shared = true
    }

    fun launchSave(copy: suspend () -> Unit) {
        activeSaves++
        scope.launch {
            try {
                copy()
            } finally {
                activeSaves--
                if (disposed && activeSaves == 0 && !shared) {
                    withContext(Dispatchers.IO) { directory.deleteRecursively() }
                }
            }
        }
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        val closingPdf = pdf
        pdf = null
        scope.launch {
            closingPdf?.close()
            if (!shared && activeSaves == 0) {
                withContext(Dispatchers.IO) { directory.deleteRecursively() }
            }
        }
    }
}

/**
 * In-app sheet for uploaded session attachments (Markdown, HTML, images, PDF, text/code), aligned
 * with [ProjectFilesSheet]'s rendering and security boundaries, with Save to Files and Share of
 * the downloaded original once fetched.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SessionFileAttachmentSheet(
    target: PreviewableSessionFile,
    opener: SessionFileOpener,
    onDismiss: () -> Unit,
) {
    val file = target.ref
    val kind = target.kind
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val context = LocalContext.current
    val browser = LocalUriHandler.current
    var source by remember(target) { mutableStateOf(false) }
    val directory = remember(target) { SessionFiles.directory(context) }
    val resources = remember(directory, opener) { AttachmentSheetResources(directory, opener.coroutines) }
    DisposableEffect(resources) { onDispose { resources.dispose() } }

    val loaded = rememberAutoRefresh(
        target,
        onError = { error ->
            val fileError = (error as? SessionFileFailure)?.error ?: SessionFileError.Download
            AutoRefreshOutcome.Failed(fileError, retryable = file.downloadable && error.isRetryableRead())
        },
    ) {
        val downloaded = opener.download(file, directory)
        val result = decodeAttachmentPreview(downloaded, file.fileName, kind)
        val pdfSession = ((result as? AttachmentPreviewResult.Ready)?.body as? FilePreviewBody.Pdf)?.session
        if (pdfSession != null) resources.attachPdf(pdfSession)
        AutoRefreshOutcome.Ready(LoadedAttachment(downloaded, result))
    }

    val loadedValue = (loaded.state as? AutoRefreshState.Ready)?.value
    val readyBody = (loadedValue?.preview as? AttachmentPreviewResult.Ready)?.body
    var imageViewerOpen by remember(target) { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(SessionFiles.mimeType(file))) { uri ->
        val sourceFile = loadedValue?.file ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        resources.launchSave {
            val saved = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)?.use { output -> sourceFile.inputStream().use { it.copyTo(output) } } != null }.getOrDefault(false)
            }
            Toast.makeText(context, if (saved) R.string.chat_file_saved else R.string.chat_file_save_failed, Toast.LENGTH_SHORT).show()
        }
    }

    val externalLinks = remember(browser) {
        object : UriHandler {
            override fun openUri(uri: String) {
                if (SafeExternalUrlRegex.containsMatchIn(uri)) runCatching { browser.openUri(uri) }
            }
        }
    }

    val body: @Composable (Modifier) -> Unit = { bodyModifier ->
        Column(bodyModifier) {
            Row(Modifier.fillMaxWidth().padding(start = TranscriptMargin, end = LodySpacing.sm, bottom = LodySpacing.sm), verticalAlignment = Alignment.CenterVertically) {
                LodyScrollingFadingText(
                    text = file.fileName,
                    style = type.headline,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f).padding(end = LodySpacing.xs),
                )
                if (readyBody is SourceToggleable) {
                    TextButton(onClick = { source = !source }) {
                        Text(stringResource(if (source) R.string.files_preview else R.string.files_source))
                    }
                }
                val hasFile = loadedValue != null
                IconButton(onClick = { save.launch(SessionFiles.safeName(file.fileName)) }, enabled = hasFile) {
                    Icon(LodyIcons.Download, contentDescription = stringResource(R.string.chat_file_save), tint = if (hasFile) colors.iconPrimary else colors.iconTertiary, modifier = Modifier.size(LodyIconSize.md))
                }
                IconButton(
                    onClick = {
                        loadedValue?.file?.let {
                            resources.markShared()
                            SessionFiles.share(context, it, SessionFiles.mimeType(file))
                        }
                    },
                    enabled = hasFile,
                ) {
                    Icon(LodyIcons.Share, contentDescription = stringResource(R.string.chat_file_share), tint = if (hasFile) colors.iconPrimary else colors.iconTertiary, modifier = Modifier.size(LodyIconSize.md))
                }
            }
            when (val current = loaded.state) {
                AutoRefreshState.Loading -> Box(Modifier.fillMaxWidth().padding(LodySpacing.xl), contentAlignment = Alignment.Center) {
                    LodyLoadingIndicator(Modifier.size(LodySize.controlLg))
                }
                is AutoRefreshState.Failed -> AttachmentErrorNotice(current.error)
                is AutoRefreshState.Ready -> when (val preview = current.value.preview) {
                    is AttachmentPreviewResult.Unavailable -> AttachmentErrorNotice(preview.error)
                    is AttachmentPreviewResult.Ready -> {
                        val canOpenImage = preview.body is FilePreviewBody.Image
                        FilePreviewContent(
                            body = preview.body,
                            source = source,
                            uriHandler = externalLinks,
                            modifier = Modifier.fillMaxSize(),
                            onImageClick = if (canOpenImage) ({ imageViewerOpen = true }) else null,
                        )
                    }
                }
            }
        }
    }

    app.lody.android.home.LodyAdaptiveSheet(
        onDismiss = onDismiss,
        style = app.lody.android.home.LodySheetStyle.Standard(skipPartiallyExpanded = true),
    ) { body(it) }

    if (imageViewerOpen && readyBody is FilePreviewBody.Image && loadedValue != null) {
        FileImageViewer(
            file = loadedValue.file,
            fileName = file.fileName,
            mimeType = SessionFiles.mimeType(file),
            onDismiss = { imageViewerOpen = false },
        )
    }
}

@Composable
private fun AttachmentErrorNotice(error: SessionFileError) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = TranscriptMargin, vertical = LodySpacing.lg),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Text(stringResource(error.message), style = LodyTheme.typography.subhead, color = LodyTheme.colors.textSecondary)
    }
}

private sealed interface Utf8ReadResult {
    data class Ok(val text: String) : Utf8ReadResult
    data class Failed(val error: SessionFileError) : Utf8ReadResult
}

private suspend fun readUtf8Preview(downloaded: File): Utf8ReadResult {
    val bytes = withContext(Dispatchers.IO) {
        if (downloaded.length() > SessionFiles.MAX_TEXT_PREVIEW_BYTES) null else downloaded.readBytes()
    } ?: return Utf8ReadResult.Failed(SessionFileError.PreviewTooLarge)
    val text = withContext(Dispatchers.Default) { SessionFiles.text(bytes) }
        ?: return Utf8ReadResult.Failed(SessionFileError.NotText)
    return Utf8ReadResult.Ok(text)
}

internal suspend fun decodeAttachmentPreview(
    downloaded: File,
    fileName: String,
    kind: SessionFilePreviewKind,
): AttachmentPreviewResult = when (kind) {
    SessionFilePreviewKind.Markdown, SessionFilePreviewKind.Html, SessionFilePreviewKind.Text -> {
        when (val utf8 = readUtf8Preview(downloaded)) {
            is Utf8ReadResult.Failed -> AttachmentPreviewResult.Unavailable(utf8.error)
            is Utf8ReadResult.Ok -> withContext(Dispatchers.Default) {
                val text = utf8.text
                val body = when (kind) {
                    SessionFilePreviewKind.Markdown -> FilePreviewBody.Markdown(text, MarkdownBlockSplitter.split(text), text.lines())
                    SessionFilePreviewKind.Html -> FilePreviewBody.Html(SessionFiles.safeName(fileName), text, text.lines(), HtmlResourceLoader.Isolated)
                    SessionFilePreviewKind.Text -> FilePreviewBody.Text(text, text.lines())
                }
                AttachmentPreviewResult.Ready(body)
            }
        }
    }
    SessionFilePreviewKind.Image -> {
        val image = withContext(Dispatchers.IO) { PreviewImageDecoder.decode(PreviewImageDecoder.Source.DiskFile(downloaded)) }
        if (image == null) AttachmentPreviewResult.Unavailable(SessionFileError.Decode)
        else AttachmentPreviewResult.Ready(FilePreviewBody.Image(image, fileName))
    }
    SessionFilePreviewKind.Pdf -> {
        val session = PdfDocumentSession.open(downloaded)
        if (session == null) AttachmentPreviewResult.Unavailable(SessionFileError.Decode)
        else AttachmentPreviewResult.Ready(FilePreviewBody.Pdf(session, fileName))
    }
}
