package app.lody.android.chat

import app.lody.android.designsystem.LodyIconButton as IconButton
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.lody.android.R
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyVerticalScrollbar
import app.lody.android.runtime.FileContent
import app.lody.android.runtime.RetryableReadFailure
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.isRetryableRead
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
) {
    val downloadable: Boolean get() = id.isNotEmpty() && (transport == null || transport == "r2")
    val markdown: Boolean get() = ProjectFiles.isMarkdown(fileName)
    internal val previewKind: SessionFilePreviewKind? get() = SessionFiles.previewKind(this)
    val video: Boolean get() = SessionFiles.isVideo(this)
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
    ;

    companion object {
        fun fromCode(code: String?): SessionFileError =
            entries.firstOrNull { it.code == code } ?: Download
    }
}

/** A session file that could not be downloaded; [error] declares its copy and read-retryability. */
class SessionFileFailure(val error: SessionFileError) : Exception(error.code), RetryableReadFailure {
    val code: String get() = error.code
    override val readRetryable: Boolean get() = error.readRetryable
}

/** Downloads one session file into [directory] with the verified account. */
fun interface SessionFileReader {
    suspend fun download(scope: RuntimeScope, sessionId: String, file: SessionFileRef, directory: File): File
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
        if (!file.downloadable) throw SessionFileFailure(if (file.id.isEmpty()) SessionFileError.Invalid else SessionFileError.Pending)
        val expected = file.sizeBytes
        if (expected != null && (expected <= 0 || expected > LIMIT)) throw SessionFileFailure(SessionFileError.TooLarge)
        fun segment(value: String) = SessionAttachmentUploads.segment(value)
        val url = "${app.lody.android.BackendEnvironment.worker}/api/workspaces/${segment(workspace)}/session-files/${segment(session)}/${segment(file.id)}"
        val request = Request.Builder().url(url).get().header("Authorization", "Bearer $token").build()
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
                directory.mkdirs()
                val target = File(directory, SessionFiles.safeName(file.fileName))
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
                if (count <= 0 || (expected != null && expected != count)) { target.delete(); throw SessionFileFailure(SessionFileError.Download) }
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
        "image/png",
        "image/jpeg",
        "image/jpg",
        "image/gif",
        "image/webp",
        "image/bmp",
        "image/x-ms-bmp",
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
        "application/json",
        "application/ld+json",
        "application/xml",
        "application/javascript",
        "application/x-javascript",
        "application/ecmascript",
        "application/typescript",
        "application/yaml",
        "application/x-yaml",
        "application/toml",
        "application/sql",
        "application/x-sh",
        "image/svg+xml",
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

    fun message(code: String?): Int = SessionFileError.fromCode(code).message

    fun message(error: SessionFileError?): Int = (error ?: SessionFileError.Download).message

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
    private val coroutines: CoroutineScope,
    private val reader: SessionFileReader,
    private val scope: RuntimeScope,
    private val sessionId: String,
) {
    /** The uploaded attachment currently previewed in [SessionFileAttachmentSheet]. */
    var preview by mutableStateOf<SessionFileRef?>(null)
    /** Files being downloaded for another app, by id. */
    var busy by mutableStateOf(emptySet<String>())
        private set

    fun open(file: SessionFileRef) {
        if (file.previewKind != null) { preview = file; return }
        if (file.id in busy) return
        if (!file.downloadable) { toast(SessionFiles.message("pending")); return }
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
            catch (error: Exception) { toast(SessionFiles.message((error as? SessionFileFailure)?.code)) }
            finally { busy = busy - file.id }
        }
    }

    suspend fun download(file: SessionFileRef, directory: File): File = reader.download(scope, sessionId, file, directory)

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

private sealed interface AttachmentPreviewBody {
    val file: File

    data class Markdown(
        override val file: File,
        val text: String,
        val blocks: List<String>,
        val lines: List<String>,
    ) : AttachmentPreviewBody

    data class Html(
        override val file: File,
        val text: String,
        val lines: List<String>,
    ) : AttachmentPreviewBody

    data class Image(
        override val file: File,
        val bitmap: ImageBitmap,
    ) : AttachmentPreviewBody

    data class Pdf(
        override val file: File,
        val pageCount: Int,
    ) : AttachmentPreviewBody

    data class Text(
        override val file: File,
        val text: String,
        val lines: List<String>,
    ) : AttachmentPreviewBody
}

/**
 * In-app sheet for uploaded session attachments (Markdown, HTML, images, PDF, text/code), aligned
 * with [ProjectFilesSheet]'s rendering and security boundaries, with Save to Files and Share of
 * the downloaded original once fetched.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionFileAttachmentSheet(file: SessionFileRef, opener: SessionFileOpener, onDismiss: () -> Unit) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val context = LocalContext.current
    val browser = LocalUriHandler.current
    val coroutines = rememberCoroutineScope()
    val kind = remember(file) { file.previewKind ?: SessionFilePreviewKind.Text }
    var source by remember(file) { mutableStateOf(false) }
    var downloadedFile by remember(file) { mutableStateOf<File?>(null) }
    val directory = remember(file) { SessionFiles.directory(context) }
    DisposableEffect(directory) { onDispose { directory.deleteRecursively() } }

    val loaded = rememberAutoRefresh(
        file,
        kind,
        onError = { error ->
            val fileError = (error as? SessionFileFailure)?.error ?: SessionFileError.Download
            AutoRefreshOutcome.Failed(fileError, retryable = file.downloadable && error.isRetryableRead())
        },
    ) {
        val downloaded = opener.download(file, directory)
        downloadedFile = downloaded
        decodeAttachmentPreview(downloaded, kind)
    }

    val ready = (loaded.state as? AutoRefreshState.Ready)?.value
    val originalFile = ready?.file ?: downloadedFile
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(SessionFiles.mimeType(file))) { uri ->
        val sourceFile = originalFile
        if (uri == null || sourceFile == null) return@rememberLauncherForActivityResult
        coroutines.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)?.use { output -> sourceFile.inputStream().use { it.copyTo(output) } } != null }.getOrDefault(false)
            }
            Toast.makeText(context, if (saved) R.string.chat_file_saved else R.string.chat_file_save_failed, Toast.LENGTH_SHORT).show()
        }
    }

    val externalLinks = remember(browser) {
        object : UriHandler {
            override fun openUri(uri: String) {
                if (Regex("^(https?|mailto):", RegexOption.IGNORE_CASE).containsMatchIn(uri)) {
                    runCatching { browser.openUri(uri) }
                }
            }
        }
    }

    val body: @Composable (Modifier) -> Unit = { bodyModifier ->
        Column(bodyModifier) {
            Row(Modifier.fillMaxWidth().padding(start = TranscriptMargin, end = LodySpacing.sm, bottom = LodySpacing.sm), verticalAlignment = Alignment.CenterVertically) {
                Text(file.fileName, style = type.headline, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.weight(1f))
                if (ready is AttachmentPreviewBody.Markdown || ready is AttachmentPreviewBody.Html) {
                    TextButton(onClick = { source = !source }) {
                        Text(stringResource(if (source) R.string.files_preview else R.string.files_source))
                    }
                }
                IconButton(onClick = { save.launch(SessionFiles.safeName(file.fileName)) }, enabled = originalFile != null) {
                    Icon(LodyIcons.Download, contentDescription = stringResource(R.string.chat_file_save), tint = if (originalFile != null) colors.iconPrimary else colors.iconTertiary, modifier = Modifier.size(LodyIconSize.md))
                }
                IconButton(onClick = { originalFile?.let { SessionFiles.share(context, it, SessionFiles.mimeType(file)) } }, enabled = originalFile != null) {
                    Icon(LodyIcons.Share, contentDescription = stringResource(R.string.chat_file_share), tint = if (originalFile != null) colors.iconPrimary else colors.iconTertiary, modifier = Modifier.size(LodyIconSize.md))
                }
            }
            when (val current = loaded.state) {
                AutoRefreshState.Loading -> Box(Modifier.fillMaxWidth().padding(LodySpacing.xl), contentAlignment = Alignment.Center) {
                    LodyLoadingIndicator(Modifier.size(LodySize.controlLg))
                }
                is AutoRefreshState.Failed -> Column(Modifier.fillMaxWidth().padding(horizontal = TranscriptMargin, vertical = LodySpacing.lg), verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                    Text(stringResource(SessionFiles.message(current.error)), style = type.subhead, color = colors.textSecondary)
                }
                is AutoRefreshState.Ready -> when (val content = current.value) {
                    is AttachmentPreviewBody.Markdown -> when {
                        source -> SelectableMonospaceLines(content.lines, Modifier.fillMaxSize())
                        content.blocks.isEmpty() -> EmptyAttachmentNotice()
                        else -> CompositionLocalProvider(LocalUriHandler provides externalLinks) {
                            SelectionContainer {
                                val listState = rememberLazyListState()
                                LazyColumn(
                                    Modifier.fillMaxWidth().lodyVerticalScrollbar(listState, bottomPadding = LodySpacing.xl),
                                    state = listState,
                                    contentPadding = PaddingValues(start = TranscriptMargin, end = TranscriptMargin, bottom = LodySpacing.xl),
                                ) {
                                    val blocks = content.blocks
                                    itemsIndexed(blocks) { index, block ->
                                        val spacing = markdownBlockSpacing(blocks, index, trailingBottomDp = 8)
                                        MarkdownBlock(block, Modifier.padding(top = spacing.topDp.dp, bottom = spacing.bottomDp.dp))
                                    }
                                }
                            }
                        }
                    }
                    is AttachmentPreviewBody.Html -> when {
                        source -> SelectableMonospaceLines(content.lines, Modifier.fillMaxSize())
                        else -> HtmlFilePreview(
                            path = SessionFiles.safeName(file.fileName),
                            html = content.text,
                            // Uploaded attachments are standalone R2 files; never allow them to read arbitrary computer paths.
                            readFile = { requested -> FileContent.Failed(requested, "file_not_found") },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    is AttachmentPreviewBody.Image -> Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(TranscriptMargin),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Image(
                            content.bitmap,
                            contentDescription = file.fileName,
                            modifier = Modifier.widthIn(max = content.bitmap.width.dp).fillMaxWidth(),
                            contentScale = ContentScale.FillWidth,
                        )
                    }
                    is AttachmentPreviewBody.Pdf -> PdfAttachmentViewer(
                        file = content.file,
                        pageCount = content.pageCount,
                        contentDescriptionPrefix = file.fileName,
                        modifier = Modifier.fillMaxSize(),
                    )
                    is AttachmentPreviewBody.Text -> when {
                        content.text.isEmpty() -> EmptyAttachmentNotice()
                        else -> SelectableMonospaceLines(content.lines, Modifier.fillMaxSize())
                    }
                }
            }
        }
    }

    app.lody.android.home.LodyAdaptiveSheet(
        onDismiss = onDismiss,
        style = app.lody.android.home.LodySheetStyle.Standard(skipPartiallyExpanded = true),
    ) { body(it) }
}

private suspend fun decodeAttachmentPreview(
    downloaded: File,
    kind: SessionFilePreviewKind,
): AutoRefreshOutcome<AttachmentPreviewBody, SessionFileError> = when (kind) {
    SessionFilePreviewKind.Markdown -> {
        if (downloaded.length() > SessionFiles.MAX_TEXT_PREVIEW_BYTES) {
            AutoRefreshOutcome.Failed(SessionFileError.PreviewTooLarge, retryable = false)
        } else {
            val decoded = withContext(Dispatchers.Default) {
                SessionFiles.text(downloaded.readBytes())?.let { text ->
                    AttachmentPreviewBody.Markdown(downloaded, text, MarkdownBlockSplitter.split(text), text.lines())
                }
            }
            if (decoded == null) AutoRefreshOutcome.Failed(SessionFileError.NotText, retryable = false)
            else AutoRefreshOutcome.Ready(decoded)
        }
    }
    SessionFilePreviewKind.Html -> {
        if (downloaded.length() > SessionFiles.MAX_TEXT_PREVIEW_BYTES) {
            AutoRefreshOutcome.Failed(SessionFileError.PreviewTooLarge, retryable = false)
        } else {
            val decoded = withContext(Dispatchers.Default) {
                SessionFiles.text(downloaded.readBytes())?.let { text ->
                    AttachmentPreviewBody.Html(downloaded, text, text.lines())
                }
            }
            if (decoded == null) AutoRefreshOutcome.Failed(SessionFileError.NotText, retryable = false)
            else AutoRefreshOutcome.Ready(decoded)
        }
    }
    SessionFilePreviewKind.Image -> {
        val image = withContext(Dispatchers.Default) { decodePreviewImageFile(downloaded) }
        if (image == null) AutoRefreshOutcome.Failed(SessionFileError.Decode, retryable = false)
        else AutoRefreshOutcome.Ready(AttachmentPreviewBody.Image(downloaded, image))
    }
    SessionFilePreviewKind.Pdf -> {
        val pageCount = withContext(Dispatchers.IO) { probePdfPageCount(downloaded) }
        if (pageCount == null || pageCount <= 0) AutoRefreshOutcome.Failed(SessionFileError.Decode, retryable = false)
        else AutoRefreshOutcome.Ready(AttachmentPreviewBody.Pdf(downloaded, pageCount))
    }
    SessionFilePreviewKind.Text -> {
        if (downloaded.length() > SessionFiles.MAX_TEXT_PREVIEW_BYTES) {
            AutoRefreshOutcome.Failed(SessionFileError.PreviewTooLarge, retryable = false)
        } else {
            val decoded = withContext(Dispatchers.Default) {
                SessionFiles.text(downloaded.readBytes())?.let { text ->
                    AttachmentPreviewBody.Text(downloaded, text, text.lines())
                }
            }
            if (decoded == null) AutoRefreshOutcome.Failed(SessionFileError.NotText, retryable = false)
            else AutoRefreshOutcome.Ready(decoded)
        }
    }
}

private fun probePdfPageCount(file: File): Int? = try {
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
        PdfRenderer(pfd).use { renderer -> renderer.pageCount }
    }
} catch (_: SecurityException) {
    null
} catch (_: IOException) {
    null
} catch (_: OutOfMemoryError) {
    null
}

@Composable
private fun EmptyAttachmentNotice() {
    Text(
        stringResource(R.string.files_empty_file),
        style = LodyTheme.typography.subhead,
        color = LodyTheme.colors.textSecondary,
        modifier = Modifier.padding(horizontal = TranscriptMargin, vertical = LodySpacing.lg),
    )
}

/**
 * Selectable monospace lines using bounded chunks from [wrapChunks] so minified single-line JSON,
 * HTML, or JS attachments never build an oversized `StaticLayout` on the main thread.
 */
@Composable
private fun SelectableMonospaceLines(lines: List<String>, modifier: Modifier = Modifier) {
    val colors = LodyTheme.colors
    val code = LodyTheme.typography.footnote.copy(fontFamily = LodyTheme.typography.code.fontFamily)
    val truncatedHint = stringResource(R.string.chat_diff_line_truncated)
    val displayRows = remember(lines, truncatedHint) {
        buildList(lines.size) {
            for (line in lines) {
                val chunks = wrapChunks(line)
                if (chunks.size <= MaxWrapChunks) {
                    addAll(chunks)
                } else {
                    for (i in 0 until MaxWrapChunks - 1) add(chunks[i])
                    add(truncatedHint)
                }
            }
        }
    }
    val listState = rememberLazyListState()
    SelectionContainer(modifier) {
        LazyColumn(
            Modifier.fillMaxSize().lodyVerticalScrollbar(listState, bottomPadding = LodySpacing.xl),
            state = listState,
            contentPadding = PaddingValues(start = TranscriptMargin, end = TranscriptMargin, bottom = LodySpacing.xl),
        ) {
            itemsIndexed(displayRows) { _, row ->
                Text(row, style = code, color = colors.textPrimary)
            }
        }
    }
}

/** Serializes [PdfRenderer] access (one open page at a time) and closes cleanly after in-flight renders. */
private class PdfDocumentSession(file: File) {
    private val mutex = Mutex()
    private var descriptor: ParcelFileDescriptor? = try {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    } catch (_: Exception) {
        null
    }
    private var renderer: PdfRenderer? = descriptor?.let { pfd ->
        try {
            PdfRenderer(pfd)
        } catch (_: Exception) {
            runCatching { pfd.close() }
            descriptor = null
            null
        }
    }
    private var closed = false

    suspend fun renderPage(index: Int, maxSidePx: Int = 1440): Pair<ImageBitmap, Float>? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val active = renderer?.takeIf { !closed } ?: return@withLock null
            if (index !in 0 until active.pageCount) return@withLock null
            try {
                active.openPage(index).use { page ->
                    val pageWidth = page.width.coerceAtLeast(1)
                    val pageHeight = page.height.coerceAtLeast(1)
                    val ratio = pageWidth.toFloat() / pageHeight.toFloat()
                    val (targetW, targetH) = if (pageWidth >= pageHeight) {
                        val w = maxSidePx.coerceAtLeast(1)
                        val h = (w / ratio).toInt().coerceAtLeast(1)
                        w to h
                    } else {
                        val h = (maxSidePx * 1.4f).toInt().coerceAtMost(2048).coerceAtLeast(1)
                        val w = (h * ratio).toInt().coerceIn(1, maxSidePx)
                        val adjustedH = (w / ratio).toInt().coerceAtLeast(1)
                        w to adjustedH
                    }
                    val bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(AndroidColor.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap.asImageBitmap() to ratio
                }
            } catch (_: OutOfMemoryError) {
                null
            } catch (_: Exception) {
                null
            }
        }
    }

    fun closeAsync() {
        CoroutineScope(Dispatchers.IO).launch {
            mutex.withLock {
                if (closed) return@withLock
                closed = true
                runCatching { renderer?.close() }
                runCatching { descriptor?.close() }
                renderer = null
                descriptor = null
            }
        }
    }
}

@Composable
private fun PdfAttachmentViewer(
    file: File,
    pageCount: Int,
    contentDescriptionPrefix: String,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val session = remember(file) { PdfDocumentSession(file) }
    DisposableEffect(session) {
        onDispose { session.closeAsync() }
    }
    val listState = rememberLazyListState()
    val pageShape = RoundedCornerShape(LodyRadius.sm)
    LazyColumn(
        modifier.lodyVerticalScrollbar(listState, bottomPadding = LodySpacing.xl),
        state = listState,
        contentPadding = PaddingValues(horizontal = TranscriptMargin, vertical = LodySpacing.sm),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        items(count = pageCount, key = { it }) { index ->
            val rendered by produceState<Pair<ImageBitmap, Float>?>(initialValue = null, session, index) {
                value = session.renderPage(index)
            }
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
            ) {
                val page = rendered
                if (page != null) {
                    Image(
                        bitmap = page.first,
                        contentDescription = "$contentDescriptionPrefix (${index + 1}/$pageCount)",
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(page.second.coerceIn(0.25f, 4f))
                            .clip(pageShape)
                            .border(LodyStroke.default, colors.borderSubtle, pageShape),
                        contentScale = ContentScale.FillWidth,
                    )
                } else {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(0.75f)
                            .clip(pageShape)
                            .background(colors.bgRaised, pageShape)
                            .border(LodyStroke.default, colors.borderSubtle, pageShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        LodyLoadingIndicator(Modifier.size(LodySize.controlMd))
                    }
                }
                Text(
                    "${index + 1} / $pageCount",
                    style = type.caption,
                    color = colors.textTertiary,
                )
            }
        }
    }
}
