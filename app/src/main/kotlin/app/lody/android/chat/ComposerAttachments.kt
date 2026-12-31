package app.lody.android.chat

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.scale
import app.lody.android.R
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyMenuIcons
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.images.LocalVideoCoverRequest
import app.lody.android.images.LocalVideoDurationCache
import app.lody.android.images.lodyImageLoader
import app.lody.android.runtime.MessageQuoteCard
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.roundToInt

/** Matches iOS `ChatAttachmentBar.tileSide`. */
internal val ComposerAttachmentTileSide = 80.dp
/** Matches iOS `ChatAttachmentBar.compactTileSide` for quote-only strips. */
internal val ComposerCompactTileSide = 48.dp
private val AttachmentTileRadius = 10.dp
private val FileTileMaxWidth = 180.dp

internal fun composerQuoteTileHeight(hasAttachments: Boolean): Dp =
    if (hasAttachments) ComposerAttachmentTileSide else ComposerCompactTileSide

internal fun localAttachmentThumbKey(uri: Uri): String = "local-thumb:$uri"

internal fun localAttachmentFullKey(uri: Uri): String = "local-full:$uri"

/**
 * Cache-free helpers for local pending attachment images: upright EXIF bounds & decoding during
 * upload preparation (`SessionImagePreparation`) and raw byte reading for Copy/Share in
 * [PendingImageViewer]. UI thumbnails and full-screen display use Coil 3.
 */
internal object LocalAttachmentImages {
    const val THUMBNAIL_MAX_SIDE = 384
    const val FULL_MAX_SIDE = 4096
    const val ORIGINAL_BYTE_LIMIT = 32 * 1024 * 1024

    internal fun decodeBitmap(resolver: ContentResolver, uri: Uri, maxSide: Int): Bitmap? =
        decodeWithImageDecoder(resolver, uri, maxSide) ?: decodeWithBitmapFactory(resolver, uri, maxSide)

    suspend fun readBytes(resolver: ContentResolver, uri: Uri): ByteArray? = withContext(Dispatchers.IO) {
        try {
            resolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                while (out.size() <= ORIGINAL_BYTE_LIMIT) {
                    val count = input.read(buffer, 0, minOf(buffer.size, ORIGINAL_BYTE_LIMIT + 1 - out.size()))
                    if (count < 0) break
                    out.write(buffer, 0, count)
                }
                if (out.size() == 0 || out.size() > ORIGINAL_BYTE_LIMIT) null else out.toByteArray()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeWithImageDecoder(resolver: ContentResolver, uri: Uri, maxSide: Int): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        return try {
            val source = ImageDecoder.createSource(resolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val (targetW, targetH) = scaledDimensions(info.size.width, info.size.height, maxSide)
                if (targetW > 0 && targetH > 0) decoder.setTargetSize(targetW, targetH)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    // Fallback for API 26–27 (minSdk = 26) or URIs ImageDecoder rejects; InputStream constructor requires API 24+.
    @SuppressLint("ExifInterface")
    private fun decodeWithBitmapFactory(resolver: ContentResolver, uri: Uri, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxSide)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val scaled = if (maxOf(raw.width, raw.height) > maxSide) {
            val (tw, th) = scaledDimensions(raw.width, raw.height, maxSide)
            raw.scale(tw, th).also { if (it !== raw) raw.recycle() }
        } else {
            raw
        }
        val orientation = readExifOrientation(resolver, uri)
        val degrees = exifRotationDegrees(orientation)
        val flip = exifFlipHorizontal(orientation)
        return if (degrees == 0f && !flip) {
            scaled
        } else {
            val matrix = Matrix().apply {
                if (degrees != 0f) postRotate(degrees)
                if (flip) postScale(-1f, 1f)
            }
            Bitmap.createBitmap(scaled, 0, 0, scaled.width, scaled.height, matrix, true).also {
                if (it !== scaled) scaled.recycle()
            }
        }
    }

    @SuppressLint("ExifInterface")
    internal fun readExifOrientation(resolver: ContentResolver, uri: Uri): Int =
        resolver.openInputStream(uri)?.use {
            runCatching {
                ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL

    internal fun exifSwapsAxes(orientation: Int): Boolean =
        exifRotationDegrees(orientation).let { it == 90f || it == 270f }

    /**
     * Reads upright pixel dimensions after EXIF orientation without decoding full pixels.
     * Falls back to `ImageDecoder` header inspection on API 28+ for formats `BitmapFactory`
     * cannot decode (such as AVIF on API 31+).
     */
    internal fun measureUprightBounds(resolver: ContentResolver, uri: Uri): Pair<Int, Int>? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }
        if (opts.outWidth > 0 && opts.outHeight > 0) {
            val swapped = exifSwapsAxes(readExifOrientation(resolver, uri))
            return if (swapped) opts.outHeight to opts.outWidth else opts.outWidth to opts.outHeight
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        return try {
            var measured: Pair<Int, Int>? = null
            val source = ImageDecoder.createSource(resolver, uri)
            val sample = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                if (info.size.width > 0 && info.size.height > 0) {
                    measured = info.size.width to info.size.height
                }
                decoder.setTargetSize(1, 1)
            }
            sample.recycle()
            measured
        } catch (_: Throwable) {
            null
        }
    }

    internal fun computeInSampleSize(width: Int, height: Int, maxSide: Int): Int {
        if (width <= 0 || height <= 0 || maxSide <= 0) return 1
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= maxSide) sample *= 2
        return sample
    }

    internal fun scaledDimensions(width: Int, height: Int, maxSide: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0 || maxSide <= 0) return 0 to 0
        val longest = maxOf(width, height)
        if (longest <= maxSide) return width to height
        val scale = maxSide.toFloat() / longest.toFloat()
        return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
    }

    internal fun exifRotationDegrees(orientation: Int): Float = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_180,
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180f
        ExifInterface.ORIENTATION_TRANSPOSE,
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_TRANSVERSE,
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }

    internal fun exifFlipHorizontal(orientation: Int): Boolean =
        orientation == ExifInterface.ORIENTATION_FLIP_HORIZONTAL ||
            orientation == ExifInterface.ORIENTATION_FLIP_VERTICAL ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE
}

internal fun <T> imagePreviewSelection(
    items: List<T>,
    tappedId: String,
    idOf: (T) -> String,
    isImage: (T) -> Boolean,
): Pair<List<T>, Int>? {
    val images = items.filter(isImage)
    val index = images.indexOfFirst { idOf(it) == tappedId }
    return if (index >= 0) images to index else null
}

internal fun pendingImagePreviewSelection(
    attachments: List<PendingAttachment>,
    tappedId: String,
): Pair<List<PendingAttachment>, Int>? = imagePreviewSelection(attachments, tappedId, { it.id }, { it.image })

private sealed interface LocalCopyOutcome {
    data class Ready(val file: File) : LocalCopyOutcome
    data object TooLarge : LocalCopyOutcome
    data object Unavailable : LocalCopyOutcome
}

private fun openPendingFile(context: Context, item: PendingAttachment, scope: CoroutineScope) {
    val mime = SessionFiles.mimeType(SessionFileRef("", item.name, mimeType = item.mime.ifBlank { null }))
    fun launchUri(uri: Uri) {
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        view.clipData = ClipData.newRawUri(item.name, uri)
        try {
            context.startActivity(Intent.createChooser(view, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.chat_file_no_app, Toast.LENGTH_SHORT).show()
        }
    }
    fun copyAndLaunch() {
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = SessionFiles.directory(context).apply { mkdirs() }
                    val target = File(dir, SessionFiles.safeName(item.name))
                    var total = 0L
                    var tooLarge = false
                    val ok = context.contentResolver.openInputStream(item.uri)?.use { input ->
                        target.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                total += read
                                if (total > SessionAttachmentUploads.FILE_LIMIT) {
                                    tooLarge = true
                                    return@use false
                                }
                                output.write(buffer, 0, read)
                            }
                            true
                        }
                    } ?: false
                    when {
                        tooLarge -> {
                            target.delete()
                            LocalCopyOutcome.TooLarge
                        }
                        !ok || total <= 0L -> {
                            target.delete()
                            LocalCopyOutcome.Unavailable
                        }
                        else -> LocalCopyOutcome.Ready(target)
                    }
                }.getOrDefault(LocalCopyOutcome.Unavailable)
            }
            when (outcome) {
                is LocalCopyOutcome.Ready -> launchUri(SessionFiles.uri(context, outcome.file))
                LocalCopyOutcome.TooLarge -> Toast.makeText(context, R.string.chat_file_error_too_large, Toast.LENGTH_SHORT).show()
                LocalCopyOutcome.Unavailable -> Toast.makeText(context, R.string.chat_file_error_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }
    // A copied pick is a private cache file the chooser cannot read (and a bare `file://` would
    // trip StrictMode), so hand out the FileProvider copy instead. Picker URIs carry their grant.
    if (item.uri.scheme == "file") copyAndLaunch()
    else try {
        launchUri(item.uri)
    } catch (_: SecurityException) {
        copyAndLaunch()
    }
}

/**
 * Horizontal attachment strip in both composers (iOS `ChatAttachmentBar` / `CKAttachmentStrip`):
 * images render as 80×80 dp cropped thumbnails opening [PendingImageViewer] on tap; files render
 * as 80 dp tall tiles opening via `ACTION_VIEW`; quote cards follow in the same row (48 dp tall
 * when quote-only, 80 dp tall when mixed with attachments).
 */
@Composable
internal fun ComposerAttachmentStrip(
    attachments: List<PendingAttachment>,
    onRemoveAttachment: (String) -> Unit,
    modifier: Modifier = Modifier,
    removeEnabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    quotes: List<MessageQuoteCard> = emptyList(),
    onOpenQuote: (MessageQuoteCard) -> Unit = {},
    onRemoveQuote: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val coroutines = rememberCoroutineScope()
    var previewingImageId by remember { mutableStateOf<String?>(null) }
    var playingVideo by remember { mutableStateOf<VideoPlayerTarget.Local?>(null) }

    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(attachments, key = { it.id }) { item ->
            if (item.image) {
                ComposerImageTile(
                    item = item,
                    removeEnabled = removeEnabled,
                    onPreview = { previewingImageId = item.id },
                    onRemove = { onRemoveAttachment(item.id) },
                    modifier = Modifier.animateItem(),
                )
            } else if (item.isVideo) {
                ComposerVideoTile(
                    item = item,
                    removeEnabled = removeEnabled,
                    onOpen = { playingVideo = VideoPlayerTarget.Local(item.uri, item.name, item.mime) },
                    onRemove = { onRemoveAttachment(item.id) },
                    modifier = Modifier.animateItem(),
                )
            } else {
                ComposerFileTile(
                    item = item,
                    removeEnabled = removeEnabled,
                    onOpen = { openPendingFile(context, item, coroutines) },
                    onRemove = { onRemoveAttachment(item.id) },
                    modifier = Modifier.animateItem(),
                )
            }
        }
        val quoteTileHeight = composerQuoteTileHeight(hasAttachments = attachments.isNotEmpty())
        items(quotes, key = { "quote:${it.id}" }) { card ->
            QuoteCardChip(
                card = card,
                onOpen = { onOpenQuote(card) },
                onRemove = { onRemoveQuote(card.id) },
                modifier = Modifier.animateItem(),
                height = quoteTileHeight,
                openEnabled = removeEnabled,
                removeEnabled = removeEnabled,
            )
        }
    }

    previewingImageId?.let { tappedId ->
        val selection = pendingImagePreviewSelection(attachments, tappedId)
        if (selection == null) {
            LaunchedEffect(tappedId) { previewingImageId = null }
        } else {
            PendingImageViewer(selection.first, selection.second) { previewingImageId = null }
        }
    }
    playingVideo?.let { target ->
        SessionVideoPlayer(target = target, opener = null) { playingVideo = null }
    }
}

@Composable
private fun ComposerVideoTile(
    item: PendingAttachment,
    removeEnabled: Boolean,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colors = LodyTheme.colors
    val tileShape = RoundedCornerShape(AttachmentTileRadius)
    val previewLabel = stringResource(R.string.chat_attach_preview, item.name)
    val removeLabel = stringResource(R.string.chat_attach_remove_named, item.name)
    val request = remember(item.uri, context) {
        ImageRequest.Builder(context)
            .data(LocalVideoCoverRequest(item.uri))
            .diskCachePolicy(CachePolicy.DISABLED)
            .build()
    }
    val painter = rememberAsyncImagePainter(
        model = request,
        imageLoader = lodyImageLoader(),
        contentScale = ContentScale.Crop,
    )
    val state by painter.state.collectAsState()
    if (state is AsyncImagePainter.State.Error) {
        ComposerFileTile(
            item = item,
            removeEnabled = removeEnabled,
            onOpen = onOpen,
            onRemove = onRemove,
            modifier = modifier,
        )
        return
    }
    val duration = if (state is AsyncImagePainter.State.Success) {
        LocalVideoDurationCache.get(item.uri.toString())
    } else {
        null
    }

    Box(
        modifier
            .size(ComposerAttachmentTileSide)
            .clip(tileShape)
            .background(colors.bgSunken)
            .border(LodyStroke.default, colors.borderSubtle, tileShape)
            .clickable(onClickLabel = previewLabel, role = Role.Button, onClick = onOpen)
            .semantics { contentDescription = previewLabel },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painter,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
        Box(
            modifier = Modifier
                .size(LodySize.controlSm)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.5f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                LodyMenuIcons.PlayFill,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(LodyIconSize.sm),
            )
        }
        if (duration != null && duration > 0L) {
            Text(
                text = formatVideoDuration(duration),
                style = LodyTheme.typography.micro.copy(fontFeatureSettings = "tnum"),
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(LodySpacing.xs)
                    .clip(RoundedCornerShape(LodyRadius.xs))
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = LodySpacing.xs, vertical = LodySpacing.xxs),
            )
        }
        TileRemoveButton(
            label = removeLabel,
            enabled = removeEnabled,
            badgeAlpha = 0.55f,
            onRemove = onRemove,
            modifier = Modifier.align(Alignment.TopEnd),
        )
    }
}

@Composable
private fun ComposerImageTile(
    item: PendingAttachment,
    removeEnabled: Boolean,
    onPreview: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colors = LodyTheme.colors
    val tileShape = RoundedCornerShape(AttachmentTileRadius)
    val previewLabel = stringResource(R.string.chat_attach_preview, item.name)
    val removeLabel = stringResource(R.string.chat_attach_remove_named, item.name)
    val retryLabel = stringResource(R.string.chat_image_retry)

    val memKey = remember(item.uri) { localAttachmentThumbKey(item.uri) }
    val request = remember(item.uri, context) {
        ImageRequest.Builder(context)
            .data(item.uri)
            .size(LocalAttachmentImages.THUMBNAIL_MAX_SIDE, LocalAttachmentImages.THUMBNAIL_MAX_SIDE)
            .memoryCacheKey(memKey)
            .diskCachePolicy(CachePolicy.DISABLED)
            .build()
    }
    val painter = rememberAsyncImagePainter(
        model = request,
        imageLoader = lodyImageLoader(),
        contentScale = ContentScale.Crop,
    )
    val state by painter.state.collectAsState()
    val failed = state is AsyncImagePainter.State.Error
    val loading = !failed && state !is AsyncImagePainter.State.Success
    // A failed thumbnail retries on tap; it must not open a viewer that cannot load it either.
    val tap = if (failed) {
        Modifier.clickable(onClickLabel = retryLabel, role = Role.Button) { painter.restart() }
    } else {
        Modifier.clickable(onClickLabel = previewLabel, role = Role.Image, onClick = onPreview)
    }

    Box(
        modifier
            .size(ComposerAttachmentTileSide)
            .clip(tileShape)
            .background(colors.fillSecondary)
            .border(0.5.dp, colors.borderSubtle, tileShape)
            .then(tap)
            .semantics { contentDescription = if (failed) retryLabel else previewLabel },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painter,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(LodyIconSize.md),
                strokeWidth = 2.dp,
                color = colors.iconSecondary,
            )
        }
        if (failed) {
            Icon(
                LodyIcons.Image,
                contentDescription = null,
                tint = colors.iconSecondary,
                modifier = Modifier.size(LodyIconSize.lg),
            )
        }
        TileRemoveButton(
            label = removeLabel,
            enabled = removeEnabled,
            badgeAlpha = 0.55f,
            onRemove = onRemove,
            modifier = Modifier.align(Alignment.TopEnd),
        )
    }
}

@Composable
private fun ComposerFileTile(
    item: PendingAttachment,
    removeEnabled: Boolean,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val previewLabel = stringResource(R.string.chat_attach_preview, item.name)
    val removeLabel = stringResource(R.string.chat_attach_remove_named, item.name)

    val ref = SessionFileRef("", item.name, mimeType = item.mime.ifBlank { null })
    val icon = SessionFiles.icon(ref)
    val detail = if (item.size > 0L) Formatter.formatShortFileSize(context, item.size) else null

    ComposerTextTile(
        icon = icon,
        title = item.name,
        subtitle = detail,
        contentDescription = previewLabel,
        clickLabel = previewLabel,
        removeLabel = removeLabel,
        removeEnabled = removeEnabled,
        onOpen = onOpen,
        onRemove = onRemove,
        modifier = modifier,
        height = ComposerAttachmentTileSide,
    )
}

/**
 * Shared compact/standard text tile for non-image items in [ComposerAttachmentStrip]
 * (files and quote cards), matching iOS `CKAttachmentStrip.tile(_:)`.
 */
@Composable
internal fun ComposerTextTile(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    contentDescription: String,
    clickLabel: String,
    removeLabel: String,
    removeEnabled: Boolean,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = ComposerAttachmentTileSide,
    openEnabled: Boolean = true,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val tileShape = RoundedCornerShape(AttachmentTileRadius)

    Box(
        modifier
            .heightIn(min = height)
            .widthIn(min = ComposerAttachmentTileSide, max = FileTileMaxWidth)
            .clip(tileShape)
            .background(colors.fillSecondary)
            .clickable(enabled = openEnabled, onClickLabel = clickLabel, role = Role.Button, onClick = onOpen)
            .semantics { this.contentDescription = contentDescription },
    ) {
        Row(
            Modifier
                .align(Alignment.CenterStart)
                .padding(start = 10.dp, end = LodySize.controlSm)
                .clearAndSetSemantics {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = colors.iconSecondary,
                modifier = Modifier.size(LodyIconSize.sm),
            )
            Column(Modifier.weight(1f, fill = false)) {
                Text(
                    title,
                    style = type.subhead,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = type.caption,
                        color = colors.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        TileRemoveButton(
            label = removeLabel,
            enabled = removeEnabled,
            badgeAlpha = 0.38f,
            onRemove = onRemove,
            modifier = Modifier.align(Alignment.TopEnd),
        )
    }
}

@Composable
private fun TileRemoveButton(
    label: String,
    enabled: Boolean,
    badgeAlpha: Float,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val baseConfig = LocalViewConfiguration.current
    // Keep the hit box to 32 dp at the corner so tapping the center of an 80 dp tile opens preview instead of removing.
    val compactConfig = remember(baseConfig) {
        object : ViewConfiguration by baseConfig {
            override val minimumTouchTargetSize: DpSize = DpSize.Zero
        }
    }
    CompositionLocalProvider(LocalViewConfiguration provides compactConfig) {
        Box(
            modifier
                .size(LodySize.controlSm)
                .alpha(if (enabled) 1f else LodyOpacity.muted)
                .clickable(enabled = enabled, role = Role.Button) {
                    haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                    onRemove()
                }
                .semantics { contentDescription = label },
            contentAlignment = Alignment.TopEnd,
        ) {
            Box(
                Modifier
                    .padding(top = LodySpacing.xs, end = LodySpacing.xs)
                    .size(LodySize.badge)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = badgeAlpha)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    LodyIcons.Close,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(10.dp),
                )
            }
        }
    }
}
