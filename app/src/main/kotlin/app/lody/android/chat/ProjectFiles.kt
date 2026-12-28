package app.lody.android.chat

import app.lody.android.designsystem.LodyIconButton as IconButton
import android.os.Build
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import app.lody.android.runtime.FileChunk
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import app.lody.android.designsystem.lodyVerticalScrollbar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import app.lody.android.runtime.CodeCollabCoverage
import app.lody.android.runtime.CodeCollabPaging
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodyScrollingFadingText
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.images.CachedProjectImage
import app.lody.android.images.ProjectImageCache
import app.lody.android.images.lodyImageLoader
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.DirectoryListing
import app.lody.android.runtime.FileContent
import app.lody.android.runtime.isRetryableRead
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.compose.rememberConstraintsSizeResolver
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Browse files (conversation More, iOS `FilesController` / `FileContentController`): the
 * session's local project folder by folder, a Markdown file rendered (with a Source toggle),
 * an HTML file sandboxed, and an image previewed through Coil from a process-local SWR cache.
 * Other files are listed but not opened yet. Pure path rules live here and are unit tested.
 */
internal object ProjectFiles {
    private val markdownExtensions = setOf("md", "markdown", "mdx")
    private val htmlExtensions = setOf("html", "htm")
    private val imageExtensions = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")
    // BitmapFactory gained HEIF in API 28 and AVIF in API 31, as `SessionAttachments.isImage`.
    private val api28ImageExtensions = setOf("heic", "heif")
    private val api31ImageExtensions = setOf("avif")
    private val videoExtensions = setOf("mp4", "m4v", "mov", "webm", "mkv", "avi", "ogv")
    private val bareDomainTlds = setOf("com", "org", "net", "io", "dev", "app", "co", "ai", "gov", "edu", "info")
    internal const val MAX_INLINE_CHUNKED_READ_BYTES = 5L * 1024 * 1024
    internal const val MAX_CHUNKED_DOWNLOAD_BYTES = 100L * 1024 * 1024

    /** Only a live local-project conversation can be browsed: `listDir` lists the local project. */
    fun browsable(session: CatalogSession?, creating: Boolean): Boolean =
        session != null && !creating && !session.archived && session.projectId.substringAfter(":local:", "").isNotEmpty() &&
            session.projectId.substringBefore(":local:").isNotEmpty()

    fun isMarkdown(path: String): Boolean = extension(path) in markdownExtensions

    fun isHtml(path: String): Boolean = extension(path) in htmlExtensions

    fun isPdf(path: String): Boolean = extension(path) == "pdf"

    fun isVideo(path: String): Boolean = extension(path) in videoExtensions

    /** Raster images the sheet decodes from the binary body the runtime returns. */
    fun isImage(path: String, sdkInt: Int = Build.VERSION.SDK_INT): Boolean {
        val ext = extension(path)
        return ext in imageExtensions ||
            (sdkInt >= Build.VERSION_CODES.P && ext in api28ImageExtensions) ||
            (sdkInt >= Build.VERSION_CODES.S && ext in api31ImageExtensions)
    }

    /** Files the sheet renders: Markdown natively, HTML in the sandboxed [HtmlFilePreview], images decoded. */
    fun isPreviewable(path: String): Boolean = isMarkdown(path) || isHtml(path) || isImage(path)

    /**
     * True when the bytes a background read brought back replaced the picture the sheet opened
     * with, so the header can say it updated. Both versions must exist: a first open and a file
     * that never decoded have nothing to replace.
     */
    fun imageReplaced(cachedVersion: Long?, shownVersion: Long?): Boolean =
        cachedVersion != null && shownVersion != null && shownVersion != cachedVersion

    /**
     * `example.com/readme.md` is an unschemed URL: a dotted first segment with a known TLD is
     * never a file path, as web `looksLikeBareDomain`.
     */
    fun looksLikeBareDomain(path: String): Boolean {
        if ('/' !in path) return false
        val first = path.substringBefore('/')
        return '.' in first && first.substringAfterLast('.').lowercase() in bareDomainTlds
    }

    private fun extension(path: String): String = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()

    fun join(folder: String, name: String): String = if (folder.isEmpty()) name else "$folder/$name"

    /**
     * A link in [from] resolved to a computer Markdown, HTML or image path, as iOS `openLink`:
     * query, fragment and `:line` / `:Lline` anchors dropped via [ChatFileLink.parse], `file://`
     * rewritten to its computer path, absolute and `~/` paths preserved, and relative links
     * resolved against [from]'s folder while retaining leading `..` segments for computer-side
     * authorization; web schemes and non-previewable files return null.
     */
    fun linkedFile(from: String, href: String): String? {
        val withoutQueryOrFragment = href.trim().substringBefore('#').substringBefore('?')
        val decoded = ChatFileLink.parse(withoutQueryOrFragment)?.path ?: return null
        val raw = when {
            decoded.startsWith('/') || Regex("^[A-Za-z]:/").containsMatchIn(decoded) || decoded == "~" || decoded.startsWith("~/") -> decoded
            else -> {
                val normalizedFrom = from.replace('\\', '/')
                val slash = normalizedFrom.lastIndexOf('/')
                if (slash < 0) decoded else normalizedFrom.substring(0, slash + 1) + decoded
            }
        }
        val prefix = Regex("^(?:[A-Za-z]:/|~/)").find(raw)?.value ?: if (raw.startsWith('/')) "/" else ""
        val parts = mutableListOf<String>()
        for (part in raw.removePrefix(prefix).split('/')) when (part) {
            "", "." -> Unit
            ".." -> when {
                parts.isNotEmpty() && parts.last() != ".." -> parts.removeAt(parts.lastIndex)
                prefix.isEmpty() -> parts += ".."
            }
            else -> parts += part
        }
        val resolved = prefix + parts.joinToString("/")
        return resolved.takeIf { parts.isNotEmpty() && isPreviewable(it) }
    }

    private data class FileErrorSpec(@StringRes val message: Int, val retryable: Boolean)

    private val filePreviewErrors = mapOf(
        "too_large" to FileErrorSpec(R.string.files_error_too_large, retryable = false),
        "file_not_found" to FileErrorSpec(R.string.files_error_not_found, retryable = false),
        "permission_denied" to FileErrorSpec(R.string.files_error_permission, retryable = false),
        "forbidden" to FileErrorSpec(R.string.files_error_permission, retryable = false),
        "session_archived" to FileErrorSpec(R.string.chat_error_session_archived, retryable = false),
        "path_not_allowed" to FileErrorSpec(R.string.files_error_path, retryable = false),
        "decode_error" to FileErrorSpec(R.string.files_error_decode, retryable = false),
        "machine_offline" to FileErrorSpec(R.string.files_error_machine_offline, retryable = true),
        "workspace_root_unavailable" to FileErrorSpec(R.string.files_error_workspace_root_unavailable, retryable = true),
        "session_not_found" to FileErrorSpec(R.string.files_error_session_not_found, retryable = false),
        "not_a_file" to FileErrorSpec(R.string.files_error_not_a_file, retryable = false),
        "invalid_path" to FileErrorSpec(R.string.files_error_invalid_path, retryable = false),
        "unsupported_protocol" to FileErrorSpec(R.string.files_error_unsupported_protocol, retryable = false),
        "transient_io" to FileErrorSpec(R.string.files_error_transient_io, retryable = true),
        "paid_plan_required" to FileErrorSpec(R.string.files_error_paid_plan_required, retryable = false),
        "file_changed" to FileErrorSpec(R.string.files_error_file_changed, retryable = false),
    )

    private fun specFor(codeOrMessage: String?): FileErrorSpec? {
        val raw = codeOrMessage?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        val normalized = raw.removePrefix("runtime_command_failed:")
        return filePreviewErrors[normalized]
            ?: filePreviewErrors.entries.firstOrNull { (code, _) -> code in normalized }?.value
    }

    /** Maps a `FilePreviewV3ErrorCode` or runtime/transport error string to its localized copy. */
    fun errorMessage(codeOrMessage: String?, fallback: Int = R.string.files_error_read): Int {
        val raw = codeOrMessage?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return fallback
        val normalized = raw.removePrefix("runtime_command_failed:")
        specFor(normalized)?.let { return it.message }
        return when {
            "machine_offline" in normalized ||
                "machine_unavailable" in normalized ||
                "not_connected" in normalized ||
                "disconnected" in normalized ||
                "offline" in normalized -> R.string.files_error_machine_offline
            "send_timeout" in normalized || "timeout" in normalized -> R.string.files_error_timeout
            "metadata_not_ready" in normalized || "not_ready" in normalized -> R.string.files_error_not_ready
            else -> fallback
        }
    }

    /** Classifies a thrown read/list exception (including [app.lody.android.runtime.RuntimeException]). */
    fun errorMessage(error: Throwable, fallback: Int = R.string.files_error_read): Int {
        for (candidate in errorCandidates(error)) {
            val mapped = errorMessage(candidate, fallback = 0)
            if (mapped != 0) return mapped
        }
        if (error is java.net.SocketTimeoutException || error.cause is java.net.SocketTimeoutException) {
            return R.string.files_error_timeout
        }
        return fallback
    }

    /** Whether a `FilePreviewV3ErrorCode` may recover on bounded retry / foreground return. */
    fun isRetryableCode(code: String?): Boolean = specFor(code)?.retryable ?: true

    /** Whether a thrown project-file read/list failure should auto-retry. */
    fun isRetryable(error: Throwable): Boolean {
        if (isPermissionDeniedCodeCollabFailure(error) || isSessionArchivedCodeCollabFailure(error) || isStaleCodeCollabFailure(error)) return false
        if (!error.isRetryableRead()) return false
        for (candidate in errorCandidates(error)) {
            specFor(candidate)?.let { return it.retryable }
        }
        return true
    }

    private fun errorCandidates(error: Throwable): Sequence<String> = sequenceOf(
        (error as? app.lody.android.runtime.RuntimeException)?.fault?.code,
        error.message,
        error.cause?.message,
    ).filterNotNull().filter { it.isNotBlank() }

    // Web `linkify-file-paths.ts`: one greedy run of path-ish characters, plus an optional
    // GitHub/VSCode/colon line suffix. Whitespace and CJK are excluded, so a candidate stops
    // at word and sentence boundaries.
    private val textCandidate = Regex(
        """(?:[A-Za-z]:[\\/]|~/|[\\/]{1,2}|\.{1,2}[\\/])?[A-Za-z0-9._-]+(?:[\\/][A-Za-z0-9._-]+)*(?:#L\d+(?:C\d+)?(?:-L?\d+(?:C\d+)?)?|:L?\d+(?:C\d+)?(?::\d+)?)?""",
    )
    private val trailingPunctuation = Regex("""[.,;:!?'")\]}>，。！？；：、）】」』》“”‘’]+$""")

    /**
     * Split prose into text and file-path segments, as web `splitTextIntoFilePathSegments`.
     * Only paths the native preview can open become links. Deliberately conservative: prose
     * needs a separator AND an extension, so `and/or`, `Math.max`, `Node.js`, URLs and
     * unpreviewable source paths stay text.
     */
    fun textSegments(text: String): List<TextPathSegment> {
        val segments = mutableListOf<TextPathSegment>()
        var cursor = 0
        for (match in textCandidate.findAll(text)) {
            val start = match.range.first
            // A candidate must start at a token boundary. Web only drops the tail after `@`, but
            // a wrong link opens the wrong file, so Android also rejects the tail of an unschemed
            // URL or port (`localhost:3000/a.png`), an email, `$HOME/a.md` or `~user/a.md`.
            // `~/` is part of the candidate, so a home-rooted path still links whole.
            if (start > 0 && continuesToken(text, start)) continue
            val path = stripTrailingPunctuation(match.value)
            if (path.isEmpty() || !isProsePath(path)) continue
            if (start > cursor) segments += TextPathSegment.Text(text.substring(cursor, start))
            segments += TextPathSegment.Path(path)
            cursor = start + path.length
        }
        if (cursor < text.length) segments += TextPathSegment.Text(text.substring(cursor))
        return segments
    }

    /** A character that can continue the token a candidate starts in; CJK stays a boundary. */
    private fun continuesToken(text: String, start: Int): Boolean {
        val previous = text[start - 1]
        if (previous == '@' || previous == '$' || previous == '~' || previous == '}' ||
            previous == '/' || previous == '\\' || previous == '.' || previous == '_' ||
            previous == '-' || previous in '0'..'9' || previous in 'a'..'z' || previous in 'A'..'Z'
        ) return true
        if (!previous.isLetterOrDigit()) return false
        // A non-ASCII path segment is not a boundary: `/Users/我/截图/v2.png` must not link its
        // `/v2.png` tail, while a CJK character ending prose (`见/tmp/a.png`) still is one.
        var index = start - 1
        while (index >= 0 && text[index].isLetterOrDigit()) index--
        if (index < 0) return false
        val beforeSegment = text[index]
        return beforeSegment == '/' || beforeSegment == '\\' || beforeSegment == '.' ||
            beforeSegment == '_' || beforeSegment == '-' ||
            beforeSegment in '0'..'9' || beforeSegment in 'a'..'z' || beforeSegment in 'A'..'Z'
    }

    private fun isProsePath(value: String): Boolean {
        val link = ChatFileLink.parse(value) ?: return false
        if (!link.isPreviewable || '/' !in link.path) return false
        val name = link.path.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        val hasExtension = dot > 0 && dot < name.length - 1
        return hasExtension && !looksLikeBareDomain(link.path)
    }

    private fun stripTrailingPunctuation(value: String): String =
        trailingPunctuation.find(value)?.let { value.substring(0, it.range.first) } ?: value
}

/** One run of prose or a detected file path, as web `FilePathTextSegment`. */
internal sealed interface TextPathSegment {
    data class Text(val value: String) : TextPathSegment
    data class Path(val path: String) : TextPathSegment
}

private sealed interface FilesPage {
    val path: String
    data class Folder(override val path: String) : FilesPage
    data class File(override val path: String) : FilesPage
}

/**
 * A near full-screen sheet, the same shape as [FilesSheet]: a folder lists its folders and files
 * as one card of ruled rows; a folder or Markdown file slides in, the back arrow or system Back
 * slides back. Links in a rendered file open other Markdown files here and web links in the browser.
 * With [startFile] (a transcript file link) the sheet opens on that file instead of the root folder.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProjectFilesSheet(
    listDir: suspend (relativePath: String, cursor: String?, limit: Int?) -> DirectoryListing,
    readFile: suspend (path: String) -> FileContent,
    readFileChunk: (suspend (path: String, offset: Long, revision: String?) -> FileChunk)? = null,
    imageCachePrefix: String,
    openExternal: (String) -> Unit,
    onDismiss: () -> Unit,
    startFile: String? = null,
    sessionKey: String = imageCachePrefix,
) {
    var stack by remember(sessionKey, startFile) { mutableStateOf(listOf(if (startFile != null) FilesPage.File(startFile) else FilesPage.Folder(""))) }
    app.lody.android.home.LodyAdaptiveSheet(
        onDismiss = onDismiss,
        style = app.lody.android.home.LodySheetStyle.Standard(skipPartiallyExpanded = true),
    ) { bodyModifier ->
        // Registered inside the panel body so nested Back pops subfolders before closing the Inspector.
        BackHandler(enabled = stack.size > 1) { stack = stack.dropLast(1) }
        AnimatedContent(
            targetState = stack,
            transitionSpec = {
                val forward = targetState.size >= initialState.size
                (slideInHorizontally { width -> if (forward) width / 3 else -width / 3 } + fadeIn())
                    .togetherWith(slideOutHorizontally { width -> if (forward) -width / 3 else width / 3 } + fadeOut())
            },
            contentKey = { it.size to it.last() },
            label = "project-files",
        ) { pages ->
            val page = pages.last()
            val back: (() -> Unit)? = if (pages.size > 1) ({ stack = pages.dropLast(1) }) else null
            Column(bodyModifier) {
                when (page) {
                    is FilesPage.Folder -> FolderPage(sessionKey, page.path, listDir, back) { stack = pages + it }
                    is FilesPage.File -> FilePage(page.path, readFile, readFileChunk, imageCachePrefix, back, openExternal) { stack = pages + FilesPage.File(it) }
                }
            }
        }
    }
}

@Composable
private fun PageHeader(title: String, subtitle: String, back: (() -> Unit)?, trailing: @Composable () -> Unit = {}) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Row(
        Modifier.fillMaxWidth().padding(start = if (back == null) TranscriptMargin else 0.dp, end = TranscriptMargin, bottom = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (back != null) IconButton(onClick = back) {
            Icon(LodyIcons.Back, contentDescription = stringResource(R.string.chat_files_back), tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.md))
        }
        Column(
            Modifier.weight(1f).padding(end = LodySpacing.xs),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
        ) {
            LodyScrollingFadingText(
                text = title,
                style = type.headline,
                color = colors.textPrimary,
                modifier = Modifier.fillMaxWidth(),
            )
            if (subtitle.isNotEmpty()) {
                LodyScrollingFadingText(
                    text = subtitle,
                    style = type.caption,
                    color = colors.textTertiary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        trailing()
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(LodySpacing.xl), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun Notice(text: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = TranscriptMargin, vertical = LodySpacing.lg), verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
        Text(text, style = LodyTheme.typography.subhead, color = LodyTheme.colors.textSecondary)
    }
}

private val directoryEntryComparator =
    compareBy<app.lody.android.runtime.DirectoryEntry> { !it.directory }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }

@Composable
private fun FolderPage(
    sessionKey: String,
    path: String,
    listDir: suspend (relativePath: String, cursor: String?, limit: Int?) -> DirectoryListing,
    back: (() -> Unit)?,
    open: (FilesPage) -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val scopeKey = "$sessionKey:$path"
    val coroutineScope = rememberCoroutineScope()
    var pageGeneration by remember(scopeKey) { mutableIntStateOf(0) }
    var pagedState by remember(scopeKey) { mutableStateOf<PagedListState<app.lody.android.runtime.DirectoryEntry>?>(null) }
    var loadMoreJob by remember(scopeKey) { mutableStateOf<Job?>(null) }
    DisposableEffect(scopeKey) {
        onDispose { loadMoreJob?.cancel(); loadMoreJob = null }
    }
    val loaded = rememberAutoRefresh(
        scopeKey,
        onError = { failure ->
            AutoRefreshOutcome.Failed(
                ProjectFiles.errorMessage(failure, fallback = R.string.files_error_folder),
                retryable = ProjectFiles.isRetryable(failure),
            )
        },
    ) {
        loadMoreJob?.cancel()
        loadMoreJob = null
        val listing = listDir(path, null, CodeCollabPaging.DEFAULT_LIMIT)
        pageGeneration += 1
        val initial = PagedListReducer.initial(
            scopeKey = scopeKey,
            generation = pageGeneration,
            items = listing.entries,
            nextCursor = listing.nextCursor,
            coverage = listing.coverage,
            truncated = listing.truncated,
        )
        pagedState = initial
        AutoRefreshOutcome.Ready(initial)
    }
    fun loadMore() {
        val current = pagedState ?: return
        val generation = current.generation
        val (started, cursor) = PagedListReducer.beginLoadMore(current, scopeKey, generation)
        if (cursor == null) return
        pagedState = started
        loadMoreJob?.cancel()
        loadMoreJob = coroutineScope.launch {
            try {
                val next = listDir(path, cursor, CodeCollabPaging.DEFAULT_LIMIT)
                pagedState = pagedState?.let { latest ->
                    PagedListReducer.applyNextPage(
                        state = latest,
                        expectedScopeKey = scopeKey,
                        expectedGeneration = generation,
                        requestedCursor = cursor,
                        pageItems = next.entries,
                        nextCursor = next.nextCursor,
                        coverage = next.coverage,
                        truncated = next.truncated,
                        keySelector = { it.directory to it.name },
                        comparator = directoryEntryComparator,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                val loadError = when {
                    isPermissionDeniedCodeCollabFailure(error) -> LoadMoreError.PermissionDenied
                    isStaleCodeCollabFailure(error) -> LoadMoreError.Stale
                    else -> LoadMoreError.Failed(
                        ProjectFiles.errorMessage(error, fallback = R.string.code_collab_load_more_failed),
                        retryable = ProjectFiles.isRetryable(error),
                    )
                }
                pagedState = pagedState?.let { latest ->
                    PagedListReducer.failLoadMore(latest, scopeKey, generation, cursor, loadError)
                }
            }
        }
    }
    val title = if (path.isEmpty()) stringResource(R.string.files_title) else path.substringAfterLast('/')
    PageHeader(title, path.substringBeforeLast('/', ""), back)
    when (val current = loaded.state) {
        AutoRefreshState.Loading -> Centered { LodyLoadingIndicator(Modifier.size(LodySize.controlLg)) }
        is AutoRefreshState.Failed -> Notice(stringResource(current.error))
        is AutoRefreshState.Ready -> {
            val active = pagedState?.takeIf { it.scopeKey == scopeKey } ?: current.value
            if (active.loadMoreError is LoadMoreError.PermissionDenied) {
                Notice(stringResource(R.string.files_error_permission))
                return
            }
            val entries = active.items
            if (entries.isEmpty() && !active.hasMore) { Notice(stringResource(R.string.files_empty_folder)); return }
            val dirListState = rememberLazyListState()
            val statusCaption = when {
                active.truncated && !active.hasMore && active.coverage == null -> R.string.files_truncated
                active.isLimited -> R.string.code_collab_list_limited
                else -> null
            }
            LazyColumn(
                Modifier.fillMaxWidth().lodyVerticalScrollbar(dirListState, bottomPadding = LodySpacing.xl),
                state = dirListState,
                contentPadding = PaddingValues(bottom = LodySpacing.xl),
            ) {
                itemsIndexed(entries, key = { _, entry -> (if (entry.directory) "d:" else "f:") + entry.name }) { index, entry ->
                    val segment = when {
                        entries.size == 1 -> Segment.Only
                        index == 0 -> Segment.First
                        index == entries.lastIndex -> Segment.Last
                        else -> Segment.Middle
                    }
                    val target = ProjectFiles.join(path, entry.name)
                    Row(
                        Modifier.cardSegment(segment).fillMaxWidth().heightIn(min = 48.dp)
                            .clickable(role = Role.Button) { open(if (entry.directory) FilesPage.Folder(target) else FilesPage.File(target)) }
                            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        Icon(if (entry.directory) LodyIcons.Folder else LodyIcons.File, contentDescription = null,
                            tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
                        Text(entry.name, style = type.subhead, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.weight(1f))
                        Icon(LodyIcons.Forward, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.xs))
                    }
                }
                item(key = "footer") {
                    CodeCollabPagingFooter(
                        hasMore = active.hasMore,
                        loadingMore = active.loadingMore,
                        loadMoreError = active.loadMoreError,
                        statusCaption = statusCaption,
                        staleMessage = R.string.code_collab_list_stale,
                        onLoadMore = ::loadMore,
                        onReload = { loadMoreJob?.cancel(); loadMoreJob = null; loaded.refresh() },
                    )
                }
                item(key = "nav-inset") { NavigationBarSpacer() }
            }
        }
    }
}

private val inlineBinaryMimeByExtension = mapOf(
    "png" to "image/png",
    "jpg" to "image/jpeg",
    "jpeg" to "image/jpeg",
    "gif" to "image/gif",
    "webp" to "image/webp",
    "bmp" to "image/bmp",
    "heic" to "image/heic",
    "heif" to "image/heif",
    "avif" to "image/avif",
    "ico" to "image/x-icon",
    "pdf" to "application/pdf",
    "woff" to "font/woff",
    "woff2" to "font/woff2",
    "ttf" to "font/ttf",
    "otf" to "font/otf",
    "mp4" to "video/mp4",
    "m4v" to "video/x-m4v",
    "mov" to "video/quicktime",
    "webm" to "video/webm",
    "mkv" to "video/x-matroska",
    "avi" to "video/x-msvideo",
    "ogv" to "video/ogg",
)

private fun inferBinaryMimeType(path: String): String? {
    val ext = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
    if (ext.isEmpty()) return null
    return inlineBinaryMimeByExtension[ext]
        ?: runCatching { MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(ext) }.getOrNull()
}

private fun decodeChunkBase64(data: String): ByteArray? = try {
    Base64.getDecoder().decode(data)
} catch (_: IllegalArgumentException) {
    null
}

/**
 * Unified computer file read for in-memory preview consumers (inline Markdown media, HTML
 * subresources, etc.): tries single-shot `readFile` first (1 RTT) and transparently falls back
 * to chunked `readFileChunk` up to [maxBytes] (default 5 MiB) when the machine returns
 * `too_large` (such as any file > 64 KiB over Code Collab v3).
 */
internal suspend fun readComputerFileContent(
    path: String,
    readFile: suspend (String) -> FileContent,
    readFileChunk: (suspend (path: String, offset: Long, revision: String?) -> FileChunk)?,
    maxBytes: Long = ProjectFiles.MAX_INLINE_CHUNKED_READ_BYTES,
): FileContent {
    val single = readFile(path)
    if (single !is FileContent.Failed || single.code != "too_large" || readFileChunk == null) {
        return single
    }
    var offset = 0L
    var expectedRevision: String? = null
    var expectedSize: Long? = null
    val buffer = ByteArrayOutputStream()
    while (true) {
        coroutineContext.ensureActive()
        when (val chunk = readFileChunk(path, offset, expectedRevision)) {
            is FileChunk.Failed -> {
                val effective = if (chunk.code == "unsupported_protocol") "too_large" else chunk.code
                return FileContent.Failed(path, effective)
            }
            is FileChunk.Ok -> {
                if (chunk.sizeBytes < 0L || chunk.sizeBytes > maxBytes) {
                    return FileContent.Failed(path, "too_large")
                }
                if (expectedRevision != null && expectedRevision != chunk.revision) {
                    return FileContent.Failed(path, "file_changed")
                }
                if (expectedSize != null && expectedSize != chunk.sizeBytes) {
                    return FileContent.Failed(path, "file_changed")
                }
                if (chunk.offset != offset) {
                    return FileContent.Failed(path, "decode_error")
                }
                val bytes = decodeChunkBase64(chunk.data)
                    ?: return FileContent.Failed(path, "decode_error")
                if (offset + bytes.size > chunk.sizeBytes) {
                    return FileContent.Failed(path, "file_changed")
                }
                if (offset + bytes.size > maxBytes) {
                    return FileContent.Failed(path, "too_large")
                }
                expectedRevision = chunk.revision
                expectedSize = chunk.sizeBytes
                if (bytes.isNotEmpty()) {
                    buffer.write(bytes)
                    offset += bytes.size
                }
                if (offset >= chunk.sizeBytes) break
                if (bytes.isEmpty()) return FileContent.Failed(path, "file_changed")
            }
        }
    }
    val bytes = buffer.toByteArray()
    val forceBinary = ProjectFiles.isImage(path) || ProjectFiles.isVideo(path) || ProjectFiles.isPdf(path)
    if (!forceBinary && !bytes.contains(0.toByte())) {
        val text = SessionFiles.text(bytes)
        if (text != null) {
            return FileContent.Text(path, text, bytes.size.toLong())
        }
    }
    return FileContent.Binary(
        path = path,
        bytes = bytes.size.toLong(),
        mimeType = inferBinaryMimeType(path),
        base64 = Base64.getEncoder().encodeToString(bytes),
    )
}

private sealed interface ComputerFileDownload {
    data class Ready(val file: File, val textContent: String?, val binaryBytes: ByteArray?, val mimeType: String?) : ComputerFileDownload
    data class Failed(val code: String) : ComputerFileDownload
}

/**
 * Downloads one session computer file into [directory], using `file/preview` first (1 RTT, Free
 * and Paid plans up to 5 MiB binary / 10 MiB text) and falling back to chunked `file/download-chunk`
 * (up to 100 MiB on Paid plans) whenever the machine answers `too_large`.
 */
private suspend fun downloadComputerFile(
    path: String,
    readFile: suspend (String) -> FileContent,
    readFileChunk: (suspend (path: String, offset: Long, revision: String?) -> FileChunk)?,
    directory: File,
): ComputerFileDownload {
    val fileName = SessionFiles.safeName(path)
    return when (val file = readFile(path)) {
        is FileContent.Text -> {
            val saved = withContext(Dispatchers.IO) {
                directory.mkdirs()
                File(directory, fileName).apply { writeText(file.text, Charsets.UTF_8) }
            }
            ComputerFileDownload.Ready(saved, textContent = file.text, binaryBytes = null, mimeType = null)
        }
        is FileContent.Binary -> {
            val bytes = withContext(Dispatchers.Default) {
                try {
                    android.util.Base64.decode(file.base64, android.util.Base64.DEFAULT)
                } catch (_: IllegalArgumentException) {
                    null
                }
            } ?: return ComputerFileDownload.Failed("decode_error")
            val saved = withContext(Dispatchers.IO) {
                directory.mkdirs()
                File(directory, fileName).apply { writeBytes(bytes) }
            }
            ComputerFileDownload.Ready(saved, textContent = null, binaryBytes = bytes, mimeType = file.mimeType)
        }
        is FileContent.Failed -> {
            if (file.code != "too_large" || readFileChunk == null) {
                return ComputerFileDownload.Failed(file.code)
            }
            downloadChunkedComputerFile(path, fileName, readFileChunk, directory)
        }
    }
}

private suspend fun downloadChunkedComputerFile(
    path: String,
    fileName: String,
    readFileChunk: suspend (path: String, offset: Long, revision: String?) -> FileChunk,
    directory: File,
): ComputerFileDownload {
    val target = withContext(Dispatchers.IO) {
        directory.mkdirs()
        File(directory, fileName)
    }
    var offset = 0L
    var expectedRevision: String? = null
    var expectedSize: Long? = null
    try {
        withContext(Dispatchers.IO) {
            FileOutputStream(target).use { output ->
                while (true) {
                    coroutineContext.ensureActive()
                    when (val chunk = readFileChunk(path, offset, expectedRevision)) {
                        is FileChunk.Failed -> {
                            val effective = if (chunk.code == "unsupported_protocol") "too_large" else chunk.code
                            throw ChunkedDownloadAbort(effective)
                        }
                        is FileChunk.Ok -> {
                            if (chunk.sizeBytes < 0L || chunk.sizeBytes > ProjectFiles.MAX_CHUNKED_DOWNLOAD_BYTES) {
                                throw ChunkedDownloadAbort("too_large")
                            }
                            if (expectedRevision != null && expectedRevision != chunk.revision) {
                                throw ChunkedDownloadAbort("file_changed")
                            }
                            if (expectedSize != null && expectedSize != chunk.sizeBytes) {
                                throw ChunkedDownloadAbort("file_changed")
                            }
                            if (chunk.offset != offset) {
                                throw ChunkedDownloadAbort("decode_error")
                            }
                            val bytes = decodeChunkBase64(chunk.data)
                                ?: throw ChunkedDownloadAbort("decode_error")
                            if (offset + bytes.size > chunk.sizeBytes) {
                                throw ChunkedDownloadAbort("file_changed")
                            }
                            expectedRevision = chunk.revision
                            expectedSize = chunk.sizeBytes
                            if (bytes.isNotEmpty()) {
                                output.write(bytes)
                                offset += bytes.size
                            }
                            if (offset >= chunk.sizeBytes) break
                            if (bytes.isEmpty()) throw ChunkedDownloadAbort("file_changed")
                        }
                    }
                }
            }
        }
        return ComputerFileDownload.Ready(target, textContent = null, binaryBytes = null, mimeType = null)
    } catch (cancelled: CancellationException) {
        withContext(Dispatchers.IO) { target.delete() }
        throw cancelled
    } catch (abort: ChunkedDownloadAbort) {
        withContext(Dispatchers.IO) { target.delete() }
        return ComputerFileDownload.Failed(abort.code)
    }
}

private class ChunkedDownloadAbort(val code: String) : Exception(code)

private data class LoadedProjectFile(
    val body: FilePreviewBody,
    val diskFile: File? = null,
    val mimeType: String,
)

@Composable
private fun FilePage(
    path: String,
    readFile: suspend (String) -> FileContent,
    readFileChunk: (suspend (path: String, offset: Long, revision: String?) -> FileChunk)?,
    imageCachePrefix: String,
    back: (() -> Unit)?,
    openExternal: (String) -> Unit,
    openFile: (String) -> Unit,
) {
    val context = LocalContext.current
    val coroutines = rememberCoroutineScope()
    val colors = LodyTheme.colors
    var source by remember(path) { mutableStateOf(false) }
    val isMarkdown = remember(path) { ProjectFiles.isMarkdown(path) }
    val isHtml = remember(path) { ProjectFiles.isHtml(path) }
    val isImage = remember(path) { ProjectFiles.isImage(path) }
    val isPdf = remember(path) { ProjectFiles.isPdf(path) }
    val isVideo = remember(path) { ProjectFiles.isVideo(path) }
    val fileName = remember(path) { SessionFiles.safeName(path) }
    val defaultMime = remember(path) { SessionFiles.mimeType(SessionFileRef("", fileName)) }
    val imageCacheKey = remember(path, imageCachePrefix) { imageCachePrefix + path }
    val directory = remember(path) { SessionFiles.directory(context) }
    val resources = remember(directory, coroutines) { AttachmentSheetResources(directory, coroutines) }
    DisposableEffect(resources) { onDispose { resources.dispose() } }

    // The version already on screen when the sheet opens. A later, different version replaced it.
    val cachedImage = remember(imageCacheKey, isImage) {
        if (isImage) ProjectImageCache.shared.get(imageCacheKey) else null
    }
    var pendingSaveFile by remember(path) { mutableStateOf<File?>(null) }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(defaultMime)) { uri ->
        val sourceFile = pendingSaveFile ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        resources.launchSave {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { output ->
                        sourceFile.inputStream().use { it.copyTo(output) }
                    } != null
                }.getOrDefault(false)
            }
            Toast.makeText(context, if (saved) R.string.chat_file_saved else R.string.chat_file_save_failed, Toast.LENGTH_SHORT).show()
        }
    }
    val triggerSave: (File) -> Unit = { disk ->
        pendingSaveFile = disk
        saveLauncher.launch(fileName)
    }
    val triggerShare: (File, String) -> Unit = { disk, mime ->
        resources.markShared()
        SessionFiles.share(context, disk, mime)
    }

    val loaded = rememberAutoRefresh(
        path,
        imageCachePrefix,
        initial = cachedImage?.let {
            LoadedProjectFile(
                body = FilePreviewBody.CachedImage(it, imageCacheKey, fileName),
                diskFile = null,
                mimeType = defaultMime,
            )
        },
        // Images stay on screen while this open silently re-reads the computer's file, so a
        // changed screenshot swaps in and an unchanged one costs no decode or spinner.
        refreshWhileReady = isImage,
        onError = { failure ->
            AutoRefreshOutcome.Failed(ProjectFiles.errorMessage(failure), retryable = ProjectFiles.isRetryable(failure))
        },
    ) {
        when (val downloaded = downloadComputerFile(path, readFile, readFileChunk, directory)) {
            is ComputerFileDownload.Failed -> AutoRefreshOutcome.Failed(
                ProjectFiles.errorMessage(downloaded.code),
                retryable = ProjectFiles.isRetryableCode(downloaded.code),
            )
            is ComputerFileDownload.Ready -> {
                val disk = downloaded.file
                val mime = downloaded.mimeType?.takeIf { it.isNotBlank() && it != "application/octet-stream" } ?: defaultMime
                val body: FilePreviewBody? = when {
                    isVideo -> FilePreviewBody.Video(
                        file = disk,
                        fileName = fileName,
                        mimeType = mime,
                        onSave = { triggerSave(disk) },
                        onShare = { triggerShare(disk, mime) },
                    )
                    isImage -> {
                        val bytes = downloaded.binaryBytes
                        if (bytes != null && bytes.isNotEmpty()) {
                            val cached = withContext(Dispatchers.Default) { ProjectImageCache.shared.store(imageCacheKey, bytes) }
                            FilePreviewBody.CachedImage(cached, imageCacheKey, fileName)
                        } else {
                            val decoded = withContext(Dispatchers.IO) {
                                PreviewImageDecoder.decode(PreviewImageDecoder.Source.DiskFile(disk))
                            }
                            if (decoded != null) FilePreviewBody.Image(decoded, fileName)
                            else FilePreviewBody.BinaryFile(disk, fileName, disk.length(), mime, { triggerSave(disk) }, { triggerShare(disk, mime) })
                        }
                    }
                    isPdf -> {
                        val pdfSession = PdfDocumentSession.open(disk)
                        if (pdfSession != null) {
                            resources.attachPdf(pdfSession)
                            FilePreviewBody.Pdf(pdfSession, fileName)
                        } else {
                            FilePreviewBody.BinaryFile(disk, fileName, disk.length(), mime, { triggerSave(disk) }, { triggerShare(disk, mime) })
                        }
                    }
                    downloaded.textContent != null -> withContext(Dispatchers.Default) {
                        val text = downloaded.textContent
                        val readSubresource: suspend (String) -> FileContent = { resourcePath ->
                            readComputerFileContent(resourcePath, readFile, readFileChunk)
                        }
                        when {
                            isHtml -> FilePreviewBody.Html(path, text, text.lines(), HtmlResourceLoader.Project(readSubresource))
                            isMarkdown -> FilePreviewBody.Markdown(text, MarkdownBlockSplitter.split(text), text.lines())
                            else -> FilePreviewBody.Text(text, text.lines())
                        }
                    }
                    else -> {
                        val textCandidate = if (disk.length() <= SessionFiles.MAX_TEXT_PREVIEW_BYTES) {
                            withContext(Dispatchers.IO) {
                                val raw = disk.readBytes()
                                if (raw.contains(0.toByte())) null else SessionFiles.text(raw)
                            }
                        } else null
                        if (textCandidate != null) {
                            withContext(Dispatchers.Default) {
                                val readSubresource: suspend (String) -> FileContent = { resourcePath ->
                                    readComputerFileContent(resourcePath, readFile, readFileChunk)
                                }
                                when {
                                    isHtml -> FilePreviewBody.Html(path, textCandidate, textCandidate.lines(), HtmlResourceLoader.Project(readSubresource))
                                    isMarkdown -> FilePreviewBody.Markdown(textCandidate, MarkdownBlockSplitter.split(textCandidate), textCandidate.lines())
                                    else -> FilePreviewBody.Text(textCandidate, textCandidate.lines())
                                }
                            }
                        } else {
                            FilePreviewBody.BinaryFile(disk, fileName, disk.length(), mime, { triggerSave(disk) }, { triggerShare(disk, mime) })
                        }
                    }
                }
                if (body != null) AutoRefreshOutcome.Ready(LoadedProjectFile(body, disk, mime))
                else AutoRefreshOutcome.Failed(R.string.files_error_read, retryable = false)
            }
        }
    }
    var decodedImageVersion by remember(path) { mutableStateOf<Long?>(null) }
    var showImageUpdated by remember(path) { mutableStateOf(false) }
    var imageViewerOpen by remember(path, imageCachePrefix) { mutableStateOf(false) }
    LaunchedEffect(loaded.state) {
        val ready = (loaded.state as? AutoRefreshState.Ready<LoadedProjectFile>)?.value
        val canOpenImage = ready != null && (ready.body is FilePreviewBody.CachedImage || (ready.body is FilePreviewBody.Image && ready.diskFile != null))
        if (!canOpenImage) imageViewerOpen = false
    }
    LaunchedEffect(decodedImageVersion) {
        showImageUpdated = false
        if (ProjectFiles.imageReplaced(cachedImage?.version, decodedImageVersion)) {
            showImageUpdated = true
            delay(ImageUpdatedHintMs)
            showImageUpdated = false
        }
    }
    PageHeader(fileName, path.substringBeforeLast('/', ""), back) {
        val readyFile = (loaded.state as? AutoRefreshState.Ready<LoadedProjectFile>)?.value
        val ready = readyFile?.body
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (ready is SourceToggleable) {
                TextButton(onClick = { source = !source }) {
                    Text(stringResource(if (source) R.string.files_preview else R.string.files_source))
                }
            } else if (isImage) {
                AnimatedVisibility(
                    visible = showImageUpdated,
                    enter = fadeIn() + expandHorizontally(),
                    exit = fadeOut() + shrinkHorizontally(),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    ImageUpdatedBadge()
                }
            }
            val disk = readyFile?.diskFile
            if (disk != null) {
                IconButton(onClick = { triggerSave(disk) }) {
                    Icon(LodyIcons.Download, contentDescription = stringResource(R.string.chat_file_save), tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.md))
                }
                IconButton(onClick = { triggerShare(disk, readyFile.mimeType) }) {
                    Icon(LodyIcons.Share, contentDescription = stringResource(R.string.chat_file_share), tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.md))
                }
            }
        }
    }
    val links = remember(path, openExternal, openFile) {
        object : UriHandler {
            override fun openUri(uri: String) {
                val linked = ProjectFiles.linkedFile(path, uri)
                when {
                    linked != null -> openFile(linked)
                    SafeExternalUrlRegex.containsMatchIn(uri) -> openExternal(uri)
                }
            }
        }
    }
    when (val current = loaded.state) {
        AutoRefreshState.Loading -> Centered { LodyLoadingIndicator(Modifier.size(LodySize.controlLg)) }
        is AutoRefreshState.Failed -> Notice(stringResource(current.error))
        is AutoRefreshState.Ready -> {
            val ready = current.value
            val body = ready.body
            val canOpenImage = body is FilePreviewBody.CachedImage || (body is FilePreviewBody.Image && ready.diskFile != null)
            FilePreviewContent(
                body,
                source,
                links,
                Modifier.fillMaxSize(),
                onCachedImageDecoded = { decodedImageVersion = it },
                onImageClick = if (canOpenImage) ({ imageViewerOpen = true }) else null,
            )
            if (imageViewerOpen) {
                when {
                    body is FilePreviewBody.CachedImage -> BytesImageViewer(
                        bytes = body.image.bytes,
                        fileName = body.contentDescription,
                        cacheKey = "${body.cacheKey}#${body.image.version}",
                        onDismiss = { imageViewerOpen = false },
                    )
                    body is FilePreviewBody.Image && ready.diskFile != null -> FileImageViewer(
                        file = ready.diskFile,
                        fileName = fileName,
                        mimeType = ready.mimeType,
                        onDismiss = { imageViewerOpen = false },
                    )
                }
            }
        }
    }
}

/** A short-lived status pill shown while a background read has just replaced the image on screen. */
@Composable
private fun ImageUpdatedBadge() {
    val colors = LodyTheme.colors
    Row(
        Modifier
            .background(colors.successSubtle, RoundedCornerShape(LodyRadius.full))
            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        Box(Modifier.size(LodySize.dot).background(colors.successDefault, CircleShape))
        Text(
            stringResource(R.string.files_image_updated),
            style = LodyTheme.typography.caption,
            color = colors.successOnSubtle,
            maxLines = 1,
        )
    }
}

/** Delay before surfacing the spinner so a memory-cache hit or quick decode never flashes chrome. */
private const val ImageSpinnerDelayMs = 150L

/** How long the header says an image was replaced after a background read swaps in new bytes. */
private const val ImageUpdatedHintMs = 1500L

/**
 * Draws a project-file image through Coil from the bytes [CachedProjectImage] holds. Bytes instead
 * of a runtime URL keep the read under `ProjectFiles`' own stale-while-revalidate cache, while Coil
 * still applies EXIF orientation, animated formats and the sheet's measured width. The explicit
 * memory key lets a reopened preview draw the already-decoded bitmap before the background read
 * returns; a changed file gets a fresh version key and decodes again. [onDecoded] reports the
 * version once its decoded bitmap is on screen, so the sheet only says "Updated" for a picture the
 * reader can actually see.
 */
@Composable
internal fun ProjectFileImage(
    image: CachedProjectImage,
    cacheKey: String,
    contentDescription: String,
    onDecoded: (Long) -> Unit,
    onClick: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val imageLoader = lodyImageLoader()
    val sizeResolver = rememberConstraintsSizeResolver()
    val versionKey = remember(cacheKey, image.version) { "$cacheKey#${image.version}" }
    // The first version this sheet drew is the previous bitmap when a background read reports a
    // changed file; using it as the placeholder keeps the old picture visible while the new bytes
    // decode instead of blanking the sheet.
    val firstVersionKey = remember { versionKey }
    val placeholderKey = firstVersionKey.takeIf { it != versionKey }
    val request = remember(versionKey, image, context, sizeResolver) {
        ImageRequest.Builder(context)
            .data(image.bytes)
            .memoryCacheKey(versionKey)
            .apply { if (placeholderKey != null) placeholderMemoryCacheKey(placeholderKey) }
            .diskCachePolicy(CachePolicy.DISABLED)
            .size(sizeResolver)
            .build()
    }
    val painter = rememberAsyncImagePainter(
        model = request,
        imageLoader = imageLoader,
        contentScale = ContentScale.FillWidth,
    )
    val painterState by painter.state.collectAsState()
    var showSpinner by remember(image.version) { mutableStateOf(false) }
    LaunchedEffect(painterState) {
        val settled = painterState is AsyncImagePainter.State.Success || painterState is AsyncImagePainter.State.Error
        if (settled) {
            showSpinner = false
            if (painterState is AsyncImagePainter.State.Success) onDecoded(image.version)
        } else {
            delay(ImageSpinnerDelayMs)
            showSpinner = painterState !is AsyncImagePainter.State.Success && painterState !is AsyncImagePainter.State.Error
        }
    }
    if (painterState is AsyncImagePainter.State.Error) {
        Notice(stringResource(R.string.files_error_decode))
        return
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val intrinsic = painter.intrinsicSize
        val maxWidth = if (intrinsic.isSpecified) with(LocalDensity.current) { intrinsic.width.toDp() } else null
        val openLabel = stringResource(R.string.chat_image_open)
        val canClick = painterState is AsyncImagePainter.State.Success || painterState.painter != null
        val clickModifier = if (onClick != null) {
            Modifier.clickable(
                enabled = canClick,
                onClickLabel = openLabel,
                role = Role.Image,
                onClick = onClick,
            )
        } else {
            Modifier
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(TranscriptMargin).navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(
                painter,
                contentDescription = contentDescription,
                // Cap at the image's logical size, as web `maxWidth: 100%`: a small image is not
                // stretched to the sheet, a large one fits its width.
                modifier = (if (maxWidth != null) Modifier.widthIn(max = maxWidth) else Modifier)
                    .fillMaxWidth()
                    .then(sizeResolver)
                    .then(clickModifier),
                contentScale = ContentScale.FillWidth,
            )
        }
        if (showSpinner) LodyLoadingIndicator(Modifier.size(LodySize.controlLg))
    }
}
