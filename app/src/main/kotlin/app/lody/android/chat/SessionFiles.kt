package app.lody.android.chat

import app.lody.android.designsystem.LodyIconButton as IconButton
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import app.lody.android.designsystem.lodyVerticalScrollbar
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.annotation.StringRes
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.lody.android.R
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodySize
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
    Pending("pending", R.string.chat_file_error_pending, readRetryable = false),
    Invalid("invalid", R.string.chat_file_error_download, readRetryable = false),
    NotText("not_text", R.string.files_error_binary, readRetryable = false),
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
    private val videoMimeByExtension = mapOf(
        "mp4" to "video/mp4",
        "m4v" to "video/mp4",
        "mov" to "video/quicktime",
        "webm" to "video/webm",
        "mkv" to "video/x-matroska",
        "avi" to "video/x-msvideo",
        "ogv" to "video/ogg",
    )

    /** The file's last path component; never empty, `.` or `..`. */
    fun safeName(fileName: String): String {
        val name = fileName.replace('\\', '/').substringAfterLast('/')
        return if (name.isEmpty() || name == "." || name == "..") "file" else name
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
 * Opens a conversation's files (iOS `LodyChatView.openAttachment`): Markdown in
 * [MarkdownAttachmentSheet], any other file downloaded and handed to an app that views it.
 */
@Stable
class SessionFileOpener internal constructor(
    private val context: Context,
    private val coroutines: CoroutineScope,
    private val reader: SessionFileReader,
    private val scope: RuntimeScope,
    private val sessionId: String,
) {
    /** The Markdown file the sheet shows. */
    var markdown by mutableStateOf<SessionFileRef?>(null)
    /** Files being downloaded for another app, by id. */
    var busy by mutableStateOf(emptySet<String>())
        private set

    fun open(file: SessionFileRef) {
        if (file.markdown) { markdown = file; return }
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

private data class MarkdownAttachmentBody(val file: File, val blocks: List<String>)

/**
 * iOS `ChatMarkdownAttachmentSheet`: a Markdown attachment rendered natively in a sheet, with
 * Save (a document the reader picks) and Share of the original file once it has loaded.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MarkdownAttachmentSheet(file: SessionFileRef, opener: SessionFileOpener, onDismiss: () -> Unit) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val context = LocalContext.current
    val coroutines = rememberCoroutineScope()
    val directory = remember(file) { SessionFiles.directory(context) }
    DisposableEffect(directory) { onDispose { directory.deleteRecursively() } }
    val loaded = rememberAutoRefresh(
        file,
        onError = { error ->
            val fileError = (error as? SessionFileFailure)?.error ?: SessionFileError.Download
            AutoRefreshOutcome.Failed(fileError, retryable = file.downloadable && error.isRetryableRead())
        },
    ) {
        val downloaded = opener.download(file, directory)
        val blocks = withContext(Dispatchers.Default) {
            SessionFiles.text(downloaded.readBytes())?.let(MarkdownBlockSplitter::split)
        }
        if (blocks == null) AutoRefreshOutcome.Failed(SessionFileError.NotText, retryable = false)
        else AutoRefreshOutcome.Ready(MarkdownAttachmentBody(downloaded, blocks))
    }
    val ready = (loaded.state as? AutoRefreshState.Ready)?.value
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(SessionFiles.mimeType(file))) { uri ->
        val source = ready?.file
        if (uri == null || source == null) return@rememberLauncherForActivityResult
        coroutines.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)?.use { output -> source.inputStream().use { it.copyTo(output) } } != null }.getOrDefault(false)
            }
            Toast.makeText(context, if (saved) R.string.chat_file_saved else R.string.chat_file_save_failed, Toast.LENGTH_SHORT).show()
        }
    }
    val body: @Composable (Modifier) -> Unit = { bodyModifier ->
        Column(bodyModifier) {
            Row(Modifier.fillMaxWidth().padding(start = TranscriptMargin, end = LodySpacing.sm, bottom = LodySpacing.sm), verticalAlignment = Alignment.CenterVertically) {
                Text(file.fileName, style = type.headline, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.weight(1f))
                IconButton(onClick = { save.launch(SessionFiles.safeName(file.fileName)) }, enabled = ready != null) {
                    Icon(LodyIcons.Download, contentDescription = stringResource(R.string.chat_file_save), tint = if (ready != null) colors.iconPrimary else colors.iconTertiary, modifier = Modifier.size(LodyIconSize.md))
                }
                IconButton(onClick = { ready?.let { SessionFiles.share(context, it.file, SessionFiles.mimeType(file)) } }, enabled = ready != null) {
                    Icon(LodyIcons.Share, contentDescription = stringResource(R.string.chat_file_share), tint = if (ready != null) colors.iconPrimary else colors.iconTertiary, modifier = Modifier.size(LodyIconSize.md))
                }
            }
            when (val current = loaded.state) {
                AutoRefreshState.Loading -> Box(Modifier.fillMaxWidth().padding(LodySpacing.xl), contentAlignment = Alignment.Center) {
                    LodyLoadingIndicator(Modifier.size(LodySize.controlLg))
                }
                is AutoRefreshState.Failed -> Column(Modifier.fillMaxWidth().padding(horizontal = TranscriptMargin, vertical = LodySpacing.lg), verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                    Text(stringResource(SessionFiles.message(current.error)), style = type.subhead, color = colors.textSecondary)
                }
                is AutoRefreshState.Ready -> if (current.value.blocks.isEmpty()) {
                    Text(stringResource(R.string.files_empty_file), style = type.subhead, color = colors.textSecondary, modifier = Modifier.padding(horizontal = TranscriptMargin, vertical = LodySpacing.lg))
                } else SelectionContainer {
                    val listState = rememberLazyListState()
                    LazyColumn(
                        Modifier.fillMaxWidth().lodyVerticalScrollbar(listState, bottomPadding = LodySpacing.xl),
                        state = listState,
                        contentPadding = PaddingValues(start = TranscriptMargin, end = TranscriptMargin, bottom = LodySpacing.xl),
                    ) {
                        val blocks = current.value.blocks
                        itemsIndexed(blocks) { index, block ->
                            val spacing = markdownBlockSpacing(blocks, index, trailingBottomDp = 8)
                            MarkdownBlock(block, Modifier.padding(top = spacing.topDp.dp, bottom = spacing.bottomDp.dp))
                        }
                    }
                }
            }
        }
    }
    app.lody.android.home.LodyAdaptiveSheet(
        onDismiss = onDismiss,
        style = app.lody.android.home.LodySheetStyle.Standard(skipPartiallyExpanded = false),
    ) { body(it) }
}
