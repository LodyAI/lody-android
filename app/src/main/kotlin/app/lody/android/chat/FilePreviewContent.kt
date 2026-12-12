package app.lody.android.chat

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import app.lody.android.R
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyVerticalScrollbar
import app.lody.android.images.CachedProjectImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.media.MediaPlayer
import android.text.format.Formatter
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/** Only HTTP(S) and mailto links opened from previewed Markdown leave the app. */
internal val SafeExternalUrlRegex = Regex("^(https?|mailto):", RegexOption.IGNORE_CASE)

/** Preview bodies that offer a Source / Preview toggle in their sheet header. */
internal sealed interface SourceToggleable {
    val lines: List<String>
}

/**
 * Single rendered preview representation shared by [ProjectFilesSheet] and
 * [SessionFileAttachmentSheet]. Type invariants:
 * - Only [Markdown] and [Html] implement [SourceToggleable].
 * - [Html] carries its [HtmlResourceLoader] policy (`Isolated` vs `Project`).
 * - [Pdf] carries an already-open, non-empty [PdfDocumentSession] (`pageCount > 0`).
 */
internal sealed interface FilePreviewBody {
    data class Markdown(
        val text: String,
        val blocks: List<String>,
        override val lines: List<String>,
    ) : FilePreviewBody, SourceToggleable

    data class Html(
        val path: String,
        val text: String,
        override val lines: List<String>,
        val resources: HtmlResourceLoader,
    ) : FilePreviewBody, SourceToggleable

    data class Image(
        val bitmap: ImageBitmap,
        val contentDescription: String,
    ) : FilePreviewBody

    /**
     * A project-file image kept as encoded [image] bytes in the process-local cache: Coil decodes
     * it, so a reopened preview paints before the background read returns and a changed file swaps
     * in under [cacheKey]'s new version.
     */
    data class CachedImage(
        val image: CachedProjectImage,
        val cacheKey: String,
        val contentDescription: String,
    ) : FilePreviewBody

    data class Pdf(
        val session: PdfDocumentSession,
        val contentDescriptionPrefix: String,
    ) : FilePreviewBody

    data class Text(
        val text: String,
        val lines: List<String>,
    ) : FilePreviewBody

    data class Video(
        val file: File,
        val fileName: String,
        val mimeType: String,
        val onSave: (() -> Unit)? = null,
        val onShare: (() -> Unit)? = null,
    ) : FilePreviewBody

    data class BinaryFile(
        val file: File,
        val fileName: String,
        val byteCount: Long,
        val mimeType: String,
        val onSave: (() -> Unit)? = null,
        val onShare: (() -> Unit)? = null,
    ) : FilePreviewBody
}

/**
 * Shared body renderer for both [ProjectFilesSheet] and [SessionFileAttachmentSheet].
 * Keeps Markdown, sandboxed HTML, EXIF-corrected images, lazy PDF pages, and bounded monospace
 * source/text rendering aligned in one place.
 */
@Composable
internal fun FilePreviewContent(
    body: FilePreviewBody,
    source: Boolean,
    uriHandler: UriHandler,
    modifier: Modifier = Modifier,
    onCachedImageDecoded: (Long) -> Unit = {},
) {
    if (source && body is SourceToggleable) {
        SelectableMonospaceLines(body.lines, modifier)
        return
    }
    when (body) {
        is FilePreviewBody.Markdown -> when {
            body.blocks.isEmpty() -> PreviewEmptyNotice()
            else -> CompositionLocalProvider(LocalUriHandler provides uriHandler) {
                val listState = rememberLazyListState()
                SelectionContainer(modifier) {
                    LazyColumn(
                        Modifier.fillMaxSize().lodyVerticalScrollbar(listState, bottomPadding = LodySpacing.xl),
                        state = listState,
                        contentPadding = PaddingValues(start = TranscriptMargin, end = TranscriptMargin, bottom = LodySpacing.xl),
                    ) {
                        val blocks = body.blocks
                        itemsIndexed(blocks) { index, block ->
                            val spacing = markdownBlockSpacing(blocks, index, trailingBottomDp = 8)
                            MarkdownBlock(block, Modifier.padding(top = spacing.topDp.dp, bottom = spacing.bottomDp.dp))
                        }
                        item(key = "nav-inset") { NavigationBarSpacer() }
                    }
                }
            }
        }
        is FilePreviewBody.Html -> HtmlFilePreview(
            path = body.path,
            html = body.text,
            resources = body.resources,
            modifier = modifier,
        )
        is FilePreviewBody.CachedImage -> ProjectFileImage(
            image = body.image,
            cacheKey = body.cacheKey,
            contentDescription = body.contentDescription,
            onDecoded = onCachedImageDecoded,
        )
        is FilePreviewBody.Image -> Column(
            modifier.verticalScroll(rememberScrollState()).padding(TranscriptMargin).navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(
                body.bitmap,
                contentDescription = body.contentDescription,
                // Cap at the image's logical size, as web `maxWidth: 100%`: a small
                // image is not stretched to the sheet, a large one fits its width.
                modifier = Modifier.widthIn(max = body.bitmap.width.dp).fillMaxWidth(),
                contentScale = ContentScale.FillWidth,
            )
        }
        is FilePreviewBody.Pdf -> PdfAttachmentViewer(
            session = body.session,
            contentDescriptionPrefix = body.contentDescriptionPrefix,
            modifier = modifier,
        )
        is FilePreviewBody.Text -> when {
            body.text.isEmpty() -> PreviewEmptyNotice()
            else -> SelectableMonospaceLines(body.lines, modifier)
        }
        is FilePreviewBody.Video -> VideoFilePreview(
            file = body.file,
            fileName = body.fileName,
            mimeType = body.mimeType,
            onSave = body.onSave,
            onShare = body.onShare,
            modifier = modifier,
        )
        is FilePreviewBody.BinaryFile -> BinaryFileActionsPreview(
            file = body.file,
            fileName = body.fileName,
            byteCount = body.byteCount,
            mimeType = body.mimeType,
            onSave = body.onSave,
            onShare = body.onShare,
            modifier = modifier,
        )
    }
}

@Composable
private fun VideoFilePreview(
    file: File,
    fileName: String,
    mimeType: String,
    onSave: (() -> Unit)?,
    onShare: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val uri = remember(file) { SessionFiles.uri(context, file) }
    var playbackFailed by remember(file) { mutableStateOf(false) }

    if (playbackFailed) {
        BinaryFileActionsPreview(
            file = file,
            fileName = fileName,
            byteCount = file.length(),
            mimeType = mimeType,
            onSave = onSave,
            onShare = onShare,
            modifier = modifier,
        )
        return
    }

    var videoViewRef by remember(file) { mutableStateOf<VideoView?>(null) }
    DisposableEffect(file) {
        onDispose {
            videoViewRef?.stopPlayback()
            videoViewRef = null
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .navigationBarsPadding(),
        contentAlignment = Alignment.Center,
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                VideoView(ctx).apply {
                    videoViewRef = this
                    val controller = MediaController(ctx)
                    controller.setAnchorView(this)
                    setMediaController(controller)
                    setVideoURI(uri)
                    setOnPreparedListener { player ->
                        player.isLooping = false
                        start()
                    }
                    setOnErrorListener { _, _, _ ->
                        playbackFailed = true
                        true
                    }
                }
            },
        )
    }
}

@Composable
private fun BinaryFileActionsPreview(
    file: File,
    fileName: String,
    byteCount: Long,
    mimeType: String,
    onSave: (() -> Unit)?,
    onShare: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val formattedSize = remember(byteCount, context) {
        if (byteCount > 0L) Formatter.formatShortFileSize(context, byteCount) else ""
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = TranscriptMargin, vertical = LodySpacing.xl)
            .navigationBarsPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
            modifier = Modifier.widthIn(max = 360.dp),
        ) {
            Icon(
                imageVector = LodyIcons.File,
                contentDescription = null,
                tint = colors.iconSecondary,
                modifier = Modifier.size(44.dp),
            )
            Text(
                text = fileName,
                style = type.headline,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.MiddleEllipsis,
                textAlign = TextAlign.Center,
            )
            val description = buildString {
                append(stringResource(R.string.files_binary_unavailable))
                if (formattedSize.isNotEmpty()) {
                    append("\n")
                    append(formattedSize)
                }
            }
            Text(
                text = description,
                style = type.subhead,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(LodySpacing.xs))
            Button(
                onClick = {
                    val uri = SessionFiles.uri(context, file)
                    val intent = Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, mimeType)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    intent.clipData = ClipData.newRawUri(file.name, uri)
                    try {
                        context.startActivity(Intent.createChooser(intent, null))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, R.string.chat_file_no_app, Toast.LENGTH_SHORT).show()
                    }
                },
            ) {
                Icon(LodyIcons.ExternalLink, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm))
                Spacer(Modifier.size(LodySpacing.xs))
                Text(stringResource(R.string.files_open_with))
            }
            if (onSave != null || onShare != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                    if (onSave != null) {
                        OutlinedButton(onClick = onSave) {
                            Icon(LodyIcons.Download, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm))
                            Spacer(Modifier.size(LodySpacing.xs))
                            Text(stringResource(R.string.chat_file_save))
                        }
                    }
                    if (onShare != null) {
                        OutlinedButton(onClick = onShare) {
                            Icon(LodyIcons.Share, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm))
                            Spacer(Modifier.size(LodySpacing.xs))
                            Text(stringResource(R.string.chat_file_share))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PreviewEmptyNotice() {
    Text(
        stringResource(R.string.files_empty_file),
        style = LodyTheme.typography.subhead,
        color = LodyTheme.colors.textSecondary,
        modifier = Modifier.padding(horizontal = TranscriptMargin, vertical = LodySpacing.lg),
    )
}

/**
 * Selectable monospace lines chunked through [wrapChunks] and capped at [MaxWrapChunks] per line
 * so minified single-line JSON, HTML, or source files never build an oversized `StaticLayout` ANR
 * on the main thread (shared by `ProjectFilesSheet` Source view and `SessionFileAttachmentSheet`).
 */
@Composable
internal fun SelectableMonospaceLines(lines: List<String>, modifier: Modifier = Modifier) {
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
            item(key = "nav-inset") { NavigationBarSpacer() }
        }
    }
}

/**
 * Single safe raster image decoder for file previews (in-memory RPC bytes and downloaded disk files).
 * `ImageDecoder` (API 28+) decodes HEIF/AVIF and applies EXIF orientation; the `BitmapFactory`
 * fallback applies EXIF orientation itself. All decodes cap the longest side at [MAX_SIDE] and
 * catch `OutOfMemoryError` so a compressed huge image never kills the process.
 */
internal object PreviewImageDecoder {
    private const val MAX_SIDE = 4096

    sealed interface Source {
        data class Bytes(val data: ByteArray) : Source
        data class DiskFile(val file: File) : Source
    }

    fun decode(source: Source): ImageBitmap? {
        if (source is Source.Bytes && source.data.isEmpty()) return null
        return try {
            (decodeWithImageDecoder(source) ?: decodeWithBitmapFactory(source))?.asImageBitmap()
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun decodeWithImageDecoder(source: Source): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        return try {
            val decoderSource = when (source) {
                is Source.Bytes -> ImageDecoder.createSource(ByteBuffer.wrap(source.data))
                is Source.DiskFile -> ImageDecoder.createSource(source.file)
            }
            ImageDecoder.decodeBitmap(decoderSource) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val (width, height) = LocalAttachmentImages.scaledDimensions(info.size.width, info.size.height, MAX_SIDE)
                if (width > 0 && height > 0) decoder.setTargetSize(width, height)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    @SuppressLint("ExifInterface")
    private fun decodeWithBitmapFactory(source: Source): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        when (source) {
            is Source.Bytes -> BitmapFactory.decodeByteArray(source.data, 0, source.data.size, bounds)
            is Source.DiskFile -> BitmapFactory.decodeFile(source.file.path, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > MAX_SIDE || bounds.outHeight / sample > MAX_SIDE) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = when (source) {
            is Source.Bytes -> BitmapFactory.decodeByteArray(source.data, 0, source.data.size, options)
            is Source.DiskFile -> BitmapFactory.decodeFile(source.file.path, options)
        } ?: return null
        return applyExifOrientation(decoded, readExifOrientation(source))
    }

    @SuppressLint("ExifInterface")
    private fun readExifOrientation(source: Source): Int = runCatching {
        when (source) {
            is Source.Bytes -> ByteArrayInputStream(source.data).use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
            is Source.DiskFile ->
                ExifInterface(source.file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val degrees = LocalAttachmentImages.exifRotationDegrees(orientation)
        val flip = LocalAttachmentImages.exifFlipHorizontal(orientation)
        if (degrees == 0f && !flip) return bitmap
        val matrix = Matrix().apply {
            if (degrees != 0f) postRotate(degrees)
            if (flip) postScale(-1f, 1f)
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
            if (it !== bitmap) bitmap.recycle()
        }
    }
}

/**
 * Single-owner, `Mutex`-serialized PDF rendering session.
 *
 * Invariants:
 * - Always constructed via [open] on `Dispatchers.IO`, which opens the FD + `PdfRenderer` once and
 *   guarantees `pageCount > 0` (corrupt, encrypted, or 0-page PDFs return `null` cleanly).
 * - `PdfRenderer` allows only one `Page` open at a time and is not thread-safe; [renderPage] and
 *   [close] serialize all access under [mutex].
 * - Callers must await [close] before deleting the backing cache file.
 */
internal class PdfDocumentSession private constructor(
    private val descriptor: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
) {
    private val mutex = Mutex()
    private var closed = false
    val pageCount: Int = renderer.pageCount

    init {
        require(pageCount > 0)
    }

    suspend fun renderPage(index: Int, maxSidePx: Int = 1440): Pair<ImageBitmap, Float>? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (closed || index !in 0 until pageCount) return@withLock null
            try {
                renderer.openPage(index).use { page ->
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
                    val bitmap = createBitmap(targetW, targetH)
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

    suspend fun close() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (closed) return@withLock
            closed = true
            runCatching { renderer.close() }
            runCatching { descriptor.close() }
        }
    }

    companion object {
        suspend fun open(file: File): PdfDocumentSession? = withContext(Dispatchers.IO) {
            val descriptor = try {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            } catch (_: Exception) {
                return@withContext null
            }
            val renderer = try {
                PdfRenderer(descriptor)
            } catch (_: SecurityException) {
                runCatching { descriptor.close() }
                return@withContext null
            } catch (_: IOException) {
                runCatching { descriptor.close() }
                return@withContext null
            } catch (_: OutOfMemoryError) {
                runCatching { descriptor.close() }
                return@withContext null
            }
            if (renderer.pageCount <= 0) {
                runCatching { renderer.close() }
                runCatching { descriptor.close() }
                return@withContext null
            }
            PdfDocumentSession(descriptor, renderer)
        }
    }
}

@Composable
private fun PdfAttachmentViewer(
    session: PdfDocumentSession,
    contentDescriptionPrefix: String,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val listState = rememberLazyListState()
    val pageShape = RoundedCornerShape(LodyRadius.sm)
    val pageCount = session.pageCount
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
        item(key = "nav-inset") { NavigationBarSpacer() }
    }
}
