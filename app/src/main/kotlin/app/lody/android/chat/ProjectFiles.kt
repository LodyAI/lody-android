package app.lody.android.chat

import app.lody.android.designsystem.LodyIconButton as IconButton
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.DirectoryListing
import app.lody.android.runtime.FileContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Browse files (conversation More, iOS `FilesController` / `FileContentController`): the
 * session's local project folder by folder, and a Markdown file rendered (with a Source toggle).
 * Other files are listed but not opened yet. Pure path rules live here and are unit tested.
 */
internal object ProjectFiles {
    private val markdownExtensions = setOf("md", "markdown", "mdx")

    /** Only a live local-project conversation can be browsed: `listDir` lists the local project. */
    fun browsable(session: CatalogSession?, creating: Boolean): Boolean =
        session != null && !creating && !session.archived && session.projectId.substringAfter(":local:", "").isNotEmpty() &&
            session.projectId.substringBefore(":local:").isNotEmpty()

    fun isMarkdown(path: String): Boolean = path.substringAfterLast('/').substringAfterLast('.', "").lowercase() in markdownExtensions

    fun isHtml(path: String): Boolean = path.substringAfterLast('/').substringAfterLast('.', "").lowercase() in setOf("html", "htm")

    /** Files the sheet renders: Markdown natively, HTML in the sandboxed [HtmlFilePreview]. */
    fun isPreviewable(path: String): Boolean = isMarkdown(path) || isHtml(path)

    fun join(folder: String, name: String): String = if (folder.isEmpty()) name else "$folder/$name"

    /**
     * A link in [from] resolved to a computer Markdown or HTML path, as iOS `openLink`: query,
     * fragment and `:line` / `:Lline` anchors dropped via [ChatFileLink.parse], `file://`
     * rewritten to its computer path, absolute and `~/` paths preserved, and relative links
     * resolved against [from]'s folder while retaining leading `..` segments for computer-side
     * authorization; web schemes and non-previewable files return null.
     */
    fun linkedMarkdown(from: String, href: String): String? {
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

    private val filePreviewErrors = mapOf(
        "too_large" to R.string.files_error_too_large,
        "file_not_found" to R.string.files_error_not_found,
        "permission_denied" to R.string.files_error_permission,
        "path_not_allowed" to R.string.files_error_path,
        "decode_error" to R.string.files_error_decode,
        "machine_offline" to R.string.files_error_machine_offline,
        "workspace_root_unavailable" to R.string.files_error_workspace_root_unavailable,
        "session_not_found" to R.string.files_error_session_not_found,
        "not_a_file" to R.string.files_error_not_a_file,
        "invalid_path" to R.string.files_error_invalid_path,
        "unsupported_protocol" to R.string.files_error_unsupported_protocol,
        "transient_io" to R.string.files_error_transient_io,
    )

    /** Maps a `FilePreviewV3ErrorCode` or runtime/transport error string to its localized copy. */
    fun errorMessage(codeOrMessage: String?, fallback: Int = R.string.files_error_read): Int {
        val raw = codeOrMessage?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return fallback
        val normalized = raw.removePrefix("runtime_command_failed:")
        filePreviewErrors[normalized]?.let { return it }
        filePreviewErrors.entries.firstOrNull { (code, _) -> code in normalized }?.let { return it.value }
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
        val candidates = sequenceOf(
            (error as? app.lody.android.runtime.RuntimeException)?.fault?.code,
            error.message,
            error.cause?.message,
        )
        for (candidate in candidates) {
            if (candidate.isNullOrBlank()) continue
            val mapped = errorMessage(candidate, fallback = 0)
            if (mapped != 0) return mapped
        }
        if (error is java.net.SocketTimeoutException || error.cause is java.net.SocketTimeoutException) {
            return R.string.files_error_timeout
        }
        return fallback
    }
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
    listDir: suspend (relativePath: String) -> DirectoryListing,
    readFile: suspend (path: String) -> FileContent,
    openExternal: (String) -> Unit,
    onDismiss: () -> Unit,
    startFile: String? = null,
) {
    val colors = LodyTheme.colors
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var stack by remember(startFile) { mutableStateOf(listOf(if (startFile != null) FilesPage.File(startFile) else FilesPage.Folder(""))) }
    BackHandler(enabled = stack.size > 1) { stack = stack.dropLast(1) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = colors.bgBase) {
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
            Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
                when (page) {
                    is FilesPage.Folder -> FolderPage(page.path, listDir, back) { stack = pages + it }
                    is FilesPage.File -> FilePage(page.path, readFile, back, openExternal) { stack = pages + FilesPage.File(it) }
                }
            }
        }
    }
}

private sealed interface Loaded<out T> {
    data object Loading : Loaded<Nothing>
    data object Failed : Loaded<Nothing>
    data class Ready<T>(val value: T) : Loaded<T>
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
        Column(Modifier.weight(1f)) {
            Text(title, style = type.headline, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            if (subtitle.isNotEmpty()) Text(subtitle, style = type.caption, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.StartEllipsis)
        }
        trailing()
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(LodySpacing.xl), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun Notice(text: String, retry: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth().padding(horizontal = TranscriptMargin, vertical = LodySpacing.lg), verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
        Text(text, style = LodyTheme.typography.subhead, color = LodyTheme.colors.textSecondary)
        if (retry != null) TextButton(onClick = retry) { Text(stringResource(R.string.files_retry)) }
    }
}

@Composable
private fun FolderPage(path: String, listDir: suspend (String) -> DirectoryListing, back: (() -> Unit)?, open: (FilesPage) -> Unit) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    var attempt by remember(path) { mutableIntStateOf(0) }
    var state by remember(path) { mutableStateOf<Loaded<DirectoryListing>>(Loaded.Loading) }
    var error by remember(path) { mutableStateOf<Int?>(null) }
    LaunchedEffect(path, attempt) {
        state = Loaded.Loading
        error = null
        state = try { Loaded.Ready(listDir(path)) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            error = ProjectFiles.errorMessage(failure, fallback = R.string.files_error_folder)
            Loaded.Failed
        }
    }
    val title = if (path.isEmpty()) stringResource(R.string.files_title) else path.substringAfterLast('/')
    PageHeader(title, path.substringBeforeLast('/', ""), back)
    when (val current = state) {
        Loaded.Loading -> Centered { LodyLoadingIndicator(Modifier.size(LodyIconSize.md), color = colors.iconTertiary) }
        Loaded.Failed -> Notice(stringResource(error ?: R.string.files_error_folder)) { attempt++ }
        is Loaded.Ready -> {
            val entries = current.value.entries
            if (entries.isEmpty()) { Notice(stringResource(R.string.files_empty_folder), null); return }
            LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = LodySpacing.xl)) {
                itemsIndexed(entries, key = { _, entry -> (if (entry.directory) "d:" else "f:") + entry.name }) { index, entry ->
                    val segment = when {
                        entries.size == 1 -> Segment.Only
                        index == 0 -> Segment.First
                        index == entries.lastIndex -> Segment.Last
                        else -> Segment.Middle
                    }
                    val target = ProjectFiles.join(path, entry.name)
                    val opens = entry.directory || ProjectFiles.isMarkdown(entry.name)
                    Row(
                        Modifier.cardSegment(segment).fillMaxWidth().heightIn(min = 48.dp)
                            .then(if (opens) Modifier.clickable(role = Role.Button) { open(if (entry.directory) FilesPage.Folder(target) else FilesPage.File(target)) } else Modifier)
                            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        val ink = if (opens) colors.textPrimary else colors.textTertiary
                        Icon(if (entry.directory) LodyIcons.Folder else LodyIcons.File, contentDescription = null,
                            tint = if (opens) colors.iconSecondary else colors.iconTertiary, modifier = Modifier.size(LodyIconSize.sm))
                        Text(entry.name, style = type.subhead, color = ink, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.weight(1f))
                        if (opens) Icon(LodyIcons.Forward, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.xs))
                    }
                }
                item(key = "footer") {
                    val notes = listOfNotNull(
                        stringResource(R.string.files_truncated).takeIf { current.value.truncated },
                        stringResource(R.string.files_markdown_only).takeIf { entries.any { !it.directory && !ProjectFiles.isMarkdown(it.name) } },
                    )
                    if (notes.isNotEmpty()) Text(notes.joinToString("\n"), style = type.caption, color = colors.textTertiary,
                        modifier = Modifier.padding(horizontal = TranscriptMargin + LodySpacing.md, vertical = LodySpacing.sm))
                }
            }
        }
    }
}

private data class MarkdownFile(val blocks: List<String>, val lines: List<String>, val text: String)

@Composable
private fun FilePage(path: String, readFile: suspend (String) -> FileContent, back: (() -> Unit)?, openExternal: (String) -> Unit, openFile: (String) -> Unit) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    var attempt by remember(path) { mutableIntStateOf(0) }
    var source by remember(path) { mutableStateOf(false) }
    var state by remember(path) { mutableStateOf<Loaded<MarkdownFile>>(Loaded.Loading) }
    var error by remember(path) { mutableStateOf<Int?>(null) }
    val html = remember(path) { ProjectFiles.isHtml(path) }
    LaunchedEffect(path, attempt) {
        state = Loaded.Loading
        error = null
        state = try {
            when (val file = readFile(path)) {
                is FileContent.Text -> Loaded.Ready(withContext(Dispatchers.Default) {
                    MarkdownFile(if (html) emptyList() else MarkdownBlockSplitter.split(file.text), file.text.lines(), file.text)
                })
                is FileContent.Binary -> { error = R.string.files_error_binary; Loaded.Failed }
                is FileContent.Failed -> { error = ProjectFiles.errorMessage(file.code); Loaded.Failed }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = ProjectFiles.errorMessage(failure); Loaded.Failed }
    }
    PageHeader(path.substringAfterLast('/'), path.substringBeforeLast('/', ""), back) {
        if (state is Loaded.Ready) TextButton(onClick = { source = !source }) {
            Text(stringResource(if (source) R.string.files_preview else R.string.files_source))
        }
    }
    val links = remember(path, openExternal, openFile) {
        object : UriHandler {
            override fun openUri(uri: String) {
                val linked = ProjectFiles.linkedMarkdown(path, uri)
                when {
                    linked != null -> openFile(linked)
                    Regex("^(https?|mailto):", RegexOption.IGNORE_CASE).containsMatchIn(uri) -> openExternal(uri)
                }
            }
        }
    }
    when (val current = state) {
        Loaded.Loading -> Centered { LodyLoadingIndicator(Modifier.size(LodyIconSize.md), color = colors.iconTertiary) }
        Loaded.Failed -> Notice(stringResource(error ?: R.string.files_error_read)) { attempt++ }
        is Loaded.Ready -> if (source) {
            val code = type.footnote.copy(fontFamily = type.code.fontFamily)
            SelectionContainer {
                LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = TranscriptMargin, end = TranscriptMargin, bottom = LodySpacing.xl)) {
                    itemsIndexed(current.value.lines) { _, line -> Text(line, style = code, color = colors.textPrimary) }
                }
            }
        } else if (html) {
            HtmlFilePreview(path, current.value.text, readFile, Modifier.fillMaxSize())
        } else if (current.value.blocks.isEmpty()) {
            Notice(stringResource(R.string.files_empty_file), null)
        } else CompositionLocalProvider(LocalUriHandler provides links) {
            SelectionContainer {
                LazyColumn(
                    Modifier.fillMaxWidth(),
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
