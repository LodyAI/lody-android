package app.lody.android.chat

import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem as DropdownMenuItem
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.zIndex
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import app.lody.android.R
import app.lody.android.designsystem.LodyColors
import app.lody.android.designsystem.LodyElevations
import app.lody.android.designsystem.LodyIconButton
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.shadow
import app.lody.android.images.lodyImageLoader
import app.lody.android.images.readCachedOriginalBytes
import app.lody.android.runtime.TurnImage
import app.lody.android.runtime.TurnItem
import coil3.ImageLoader
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.compose.rememberConstraintsSizeResolver
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.size.Scale
import coil3.size.Size
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

/**
 * Images an agent sent in one turn (iOS `ChatImageCell` / `ChatImageStackCell`). One image is a
 * card at its own aspect ratio; several fan into a stack: swiping the top card left sends it to the
 * back, swiping right brings the previous one back, and a tap opens the full-screen viewer.
 */
@Composable
internal fun TurnImages(item: TurnItem.Images, modifier: Modifier = Modifier) {
    var viewer by rememberSaveable(item.id) { mutableStateOf<Int?>(null) }
    var top by rememberSaveable(item.id) { mutableIntStateOf(0) }
    Box(modifier.fillMaxWidth().padding(horizontal = TranscriptMargin, vertical = LodySpacing.sm)) {
        if (item.images.size == 1) SingleImage(item.images.first()) { viewer = 0 }
        else ImageStack(item.images, top.coerceIn(0, item.images.lastIndex), { top = it }) { viewer = it }
    }
    viewer?.let { start ->
        ImageViewer(item.images, start.coerceIn(0, item.images.lastIndex)) { last ->
            // The stack keeps the image the reader ended on at its top, like iOS.
            if (item.images.size > 1) top = last
            viewer = null
        }
    }
}

private val CardShape = RoundedCornerShape(16.dp)

@Composable
private fun SingleImage(image: TurnImage, onOpen: () -> Unit) {
    val sessionCtx = LocalSessionImageContext.current
    val haptics = LocalHapticFeedback.current
    val viewerItem = remember(image, sessionCtx) { turnImageViewerItem(image, sessionCtx) }
    var menuOpen by remember(image.id) { mutableStateOf(false) }
    BoxWithConstraints {
        val ratio = ((image.width ?: 4).toFloat() / (image.height ?: 3).toFloat()).coerceIn(0.1f, 10f)
        val side = min(240.dp, maxWidth * 0.84f)
        val size = if (ratio >= 1) Modifier.width(side).aspectRatio(ratio) else Modifier.width(side * ratio).aspectRatio(ratio)
        val label = stringResource(R.string.chat_image_label, image.fileName)
        Box {
            ImageCard(
                image,
                load = true,
                ContentScale.Fit,
                size.semantics { contentDescription = label },
                onOpen = onOpen,
                onLongPress = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    menuOpen = true
                },
            )
            ImageActionMenu(expanded = menuOpen, image = viewerItem, onDismiss = { menuOpen = false })
        }
    }
}

/** A user turn's uploaded picture, sized as iOS `ChatMessageAttachmentsCell`'s compact tile. */
@Composable
internal fun AttachmentImageTile(
    image: TurnImage,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onEditMessage: (() -> Unit)? = null,
) {
    val sessionCtx = LocalSessionImageContext.current
    val haptics = LocalHapticFeedback.current
    val viewerItem = remember(image, sessionCtx) { turnImageViewerItem(image, sessionCtx) }
    var menuOpen by remember(image.id) { mutableStateOf(false) }
    val label = stringResource(R.string.chat_image_label, image.fileName)
    Box(modifier) {
        ImageCard(
            image,
            load = true,
            ContentScale.Crop,
            Modifier
                .size(AttachmentTileWidth, AttachmentTileHeight)
                .semantics { contentDescription = label },
            compact = true,
            onOpen = onClick,
            onLongPress = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                menuOpen = true
            },
        )
        ImageActionMenu(
            expanded = menuOpen,
            image = viewerItem,
            onDismiss = { menuOpen = false },
            onEditMessage = onEditMessage,
        )
    }
}

// iOS sizes tiles from the grid: 76 pt high, about 112 pt wide on a 360 dp screen.
private val AttachmentTileWidth = 112.dp
private val AttachmentTileHeight = 76.dp

/**
 * A picture the device still holds from the picker: the same compact tile as [AttachmentImageTile],
 * drawn through Coil 3 while the upload is on its way (iOS `ChatImageCell`'s `localImageURI`).
 * Bytes that cannot be read hand the slot to [fallback], the name + kind chip.
 */
@Composable
internal fun LocalAttachmentImageTile(
    uri: String,
    name: String,
    modifier: Modifier = Modifier,
    fallback: @Composable () -> Unit,
    onClick: () -> Unit,
    onEditMessage: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val parsed = remember(uri) { Uri.parse(uri) }
    val viewerItem = remember(parsed, name) {
        pendingAttachmentViewerItem(PendingAttachment(id = uri, uri = parsed, name = name, mime = "", size = 0L, image = true))
    }
    var menuOpen by remember(uri) { mutableStateOf(false) }
    val request = remember(parsed, context) {
        ImageRequest.Builder(context)
            .data(parsed)
            .size(LocalAttachmentImages.THUMBNAIL_MAX_SIDE, LocalAttachmentImages.THUMBNAIL_MAX_SIDE)
            .memoryCacheKey(localAttachmentThumbKey(parsed))
            .diskCachePolicy(CachePolicy.DISABLED)
            .build()
    }
    val painter = rememberAsyncImagePainter(
        model = request,
        imageLoader = lodyImageLoader(),
        contentScale = ContentScale.Crop,
    )
    val state by painter.state.collectAsState()
    if (state is AsyncImagePainter.State.Error) { fallback(); return }
    val ready = state is AsyncImagePainter.State.Success
    val label = stringResource(R.string.chat_image_label, name)
    val open = stringResource(R.string.chat_image_open)
    Box(modifier) {
        Box(
            Modifier
                .size(AttachmentTileWidth, AttachmentTileHeight)
                .clip(CardShape)
                .background(imageCardSurfaceColor(LodyTheme.colors))
                .border(0.5.dp, LodyTheme.colors.borderSubtle, CardShape)
                .semantics { contentDescription = label }
                .combinedClickable(
                    enabled = ready,
                    onClickLabel = open,
                    role = Role.Image,
                    onClick = onClick,
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        menuOpen = true
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Image(painter = painter, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (!ready) CircularProgressIndicator(Modifier.size(LodyIconSize.md), strokeWidth = 2.dp, color = LodyTheme.colors.iconSecondary)
        }
        ImageActionMenu(
            expanded = menuOpen,
            image = viewerItem,
            onDismiss = { menuOpen = false },
            onEditMessage = onEditMessage,
        )
    }
}

/**
 * In-memory image decoded from a tool-call content block (`StepBlock.Image`): renders inline in a
 * bounded rounded frame, opens [MediaImageViewer] on tap, and offers Copy / Save / Share on long press.
 */
@Composable
internal fun InlineBytesImage(
    id: String,
    fileName: String,
    mimeType: String,
    bytes: ByteArray,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val colors = LodyTheme.colors
    val viewerItem = remember(id, fileName, mimeType, bytes) {
        bytesImageViewerItem(id = id, fileName = fileName, mimeType = mimeType, bytes = bytes)
    }
    var viewerOpen by remember(id) { mutableStateOf(false) }
    var menuOpen by remember(id) { mutableStateOf(false) }
    val request = remember(id, bytes, context) {
        ImageRequest.Builder(context)
            .data(bytes)
            .size(LocalAttachmentImages.THUMBNAIL_MAX_SIDE, LocalAttachmentImages.THUMBNAIL_MAX_SIDE)
            .diskCachePolicy(CachePolicy.DISABLED)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .build()
    }
    val painter = rememberAsyncImagePainter(
        model = request,
        imageLoader = lodyImageLoader(),
        contentScale = ContentScale.Fit,
    )
    val state by painter.state.collectAsState()
    val ready = state is AsyncImagePainter.State.Success
    val failed = state is AsyncImagePainter.State.Error
    val label = stringResource(R.string.chat_image_label, fileName)
    val open = stringResource(R.string.chat_image_open)
    Box(modifier) {
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp, max = 280.dp)
                .clip(CardShape)
                .background(imageCardSurfaceColor(colors))
                .border(0.5.dp, colors.borderSubtle, CardShape)
                .semantics { contentDescription = label }
                .combinedClickable(
                    enabled = ready,
                    onClickLabel = open,
                    role = Role.Image,
                    onClick = { viewerOpen = true },
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        menuOpen = true
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painter,
                contentDescription = null,
                modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
                contentScale = ContentScale.Fit,
            )
            if (!ready && !failed) {
                CircularProgressIndicator(Modifier.size(LodyIconSize.md), strokeWidth = 2.dp, color = colors.iconSecondary)
            }
            if (failed) {
                Text(
                    stringResource(R.string.chat_image_failed),
                    modifier = Modifier.padding(LodySpacing.sm),
                    style = LodyTheme.typography.caption,
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        }
        ImageActionMenu(expanded = menuOpen, image = viewerItem, onDismiss = { menuOpen = false })
    }
    if (viewerOpen) {
        MediaImageViewer(listOf(viewerItem), start = 0) { viewerOpen = false }
    }
}

/** How many cards of a stack are drawn; the rest wait behind, loaded as they come up. */
private const val VisibleDepth = 3

/**
 * Opaque card fill for image placeholders and stacks (matching iOS opaque `.lodyInset`).
 * Compositing `bgSunken` onto `bgBase` preserves the single-card look while stopping stacked
 * cards and transparent PNGs from bleeding through each other.
 */
internal fun imageCardSurfaceColor(colors: LodyColors): Color =
    colors.bgSunken.compositeOver(colors.bgBase)

/** Only the top card of a fanned stack renders loading/failure chrome; back cards preload silently. */
internal fun imageStackShowsCardStatus(depth: Int): Boolean = depth == 0

@Composable
private fun ImageStack(images: List<TurnImage>, top: Int, onTop: (Int) -> Unit, onOpen: (Int) -> Unit) {
    val sessionCtx = LocalSessionImageContext.current
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val coroutines = rememberCoroutineScope()
    val count = images.size
    var topLoaded by remember(images, top) { mutableStateOf(false) }
    val onTopLoaded = remember(images, top) { { loaded: Boolean -> topLoaded = loaded } }
    var menuOpen by remember(images, top) { mutableStateOf(false) }
    val topViewerItem = remember(images[top], sessionCtx) { turnImageViewerItem(images[top], sessionCtx) }
    // Each card's own horizontal offset: the dragged top card, one leaving to the back, or the
    // previous one sliding back in from the right.
    val offsets = remember(images.map { it.id }) { images.associate { it.id to Animatable(0f) } }
    fun depth(index: Int) = (index - top + count) % count
    BoxWithConstraints {
        val cardWidth = min(220.dp, maxWidth * 0.7f)
        val portrait = images.count { (it.height ?: 3) > (it.width ?: 4) } * 2 > count
        val widthPx = with(density) { cardWidth.toPx() }
        val label = stringResource(R.string.chat_image_label, images[top].fileName)
        val page = stringResource(R.string.chat_image_page, top + 1, count)
        val next = stringResource(R.string.chat_image_next)
        val previous = stringResource(R.string.chat_image_previous)
        val open = stringResource(R.string.chat_image_open)
        fun move(delta: Int) {
            menuOpen = false
            val leaving = images[top].id
            val target = (top + delta + count) % count
            val arriving = images[target].id
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            coroutines.launch {
                if (delta > 0) {
                    // Thrown left: off the stack, then tucked in behind the rest.
                    offsets.getValue(leaving).animateTo(-widthPx * 1.1f, tween(140))
                    onTop(target)
                    offsets.getValue(leaving).animateTo(0f, spring(dampingRatio = 0.82f, stiffness = 300f))
                } else {
                    // Pulled right: the previous image slides back in over the stack.
                    onTop(target)
                    launch { offsets.getValue(leaving).animateTo(0f, spring(dampingRatio = 0.82f, stiffness = 300f)) }
                    offsets.getValue(arriving).snapTo(widthPx * 1.1f)
                    offsets.getValue(arriving).animateTo(0f, spring(dampingRatio = 0.82f, stiffness = 300f))
                }
            }
        }
        Column {
            Box(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp).width(cardWidth).aspectRatio(if (portrait) 3f / 4f else 4f / 3f)
                    .pointerInput(images.size, top) {
                        val tracker = VelocityTracker()
                        val card = offsets.getValue(images[top].id)
                        detectHorizontalDragGestures(
                            onDragStart = { tracker.resetTracking() },
                            onDragEnd = {
                                val velocity = tracker.calculateVelocity().x
                                val x = card.value
                                val commits = abs(x) > widthPx * 0.28f || abs(velocity) > 1200f
                                if (commits) move(if ((if (abs(velocity) > 1200f) velocity else x) < 0) 1 else -1)
                                else coroutines.launch { card.animateTo(0f, spring(dampingRatio = 0.82f, stiffness = 400f)) }
                            },
                            onDragCancel = { coroutines.launch { card.animateTo(0f) } },
                        ) { change, dx ->
                            change.consume()
                            tracker.addPosition(change.uptimeMillis, change.position)
                            coroutines.launch { card.snapTo(card.value + dx) }
                        }
                    }
                    .combinedClickable(
                        onClickLabel = open,
                        role = Role.Image,
                        onClick = { onOpen(top) },
                        onLongClick = if (topLoaded && sessionCtx != null) {
                            {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                menuOpen = true
                            }
                        } else {
                            null
                        },
                    )
                    .semantics {
                        contentDescription = label
                        stateDescription = page
                        customActions = listOf(
                            CustomAccessibilityAction(next) { move(1); true },
                            CustomAccessibilityAction(previous) { move(-1); true },
                        )
                    },
            ) {
                for ((index, image) in images.withIndex()) {
                    val depth = depth(index)
                    key(image.id) {
                        val animated by animateFloatAsState(depth.toFloat().coerceAtMost(VisibleDepth.toFloat()), spring(dampingRatio = 0.82f, stiffness = 300f), label = "depth")
                        val offset = offsets.getValue(image.id)
                        ImageCard(
                            image,
                            // Visible cards and the previous one load; deeper ones wait.
                            load = depth < VisibleDepth || depth == count - 1,
                            ContentScale.Crop,
                            Modifier.matchParentSize()
                                .zIndex(-depth.toFloat())
                                .graphicsLayer {
                                    val side = if (depth % 2 == 1) 1f else -1f
                                    val fan = animated
                                    translationX = side * fan * 9.dp.toPx() + offset.value
                                    translationY = fan * 2.dp.toPx() + abs(offset.value) * 0.06f
                                    rotationZ = side * fan * 4.5f + offset.value / widthPx * 12f
                                    val scale = 1f - fan * 0.04f
                                    scaleX = scale
                                    scaleY = scale
                                    alpha = if (depth < VisibleDepth || offset.value != 0f) 1f else (VisibleDepth - animated).coerceIn(0f, 1f)
                                }
                                .dropShadow(CardShape, LodyElevations.card.shadow()),
                            showStatus = imageStackShowsCardStatus(depth),
                            onLoaded = if (depth == 0) onTopLoaded else null,
                        )
                    }
                }
                ImageActionMenu(expanded = menuOpen, image = topViewerItem, onDismiss = { menuOpen = false })
            }
            Text(
                page,
                modifier = Modifier.width(cardWidth + 36.dp),
                style = LodyTheme.typography.caption,
                color = LodyTheme.colors.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Delay before surfacing the spinner so disk/memory cache hits never flash loading chrome. */
private const val LOADING_SPINNER_DELAY_MS = 150L

/** A rounded card that loads one thumbnail (with Coil fetcher disk reuse/fallback) and bounded Media backoff. */
@Composable
private fun ImageCard(
    image: TurnImage,
    load: Boolean,
    scale: ContentScale,
    modifier: Modifier,
    compact: Boolean = false,
    showStatus: Boolean = true,
    onOpen: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    onLoaded: ((Boolean) -> Unit)? = null,
) {
    val sessionCtx = LocalSessionImageContext.current
    val colors = LodyTheme.colors
    val context = LocalContext.current
    val imageLoader = lodyImageLoader()
    val sizeResolver = rememberConstraintsSizeResolver()
    var retryAttempt by remember(image.id, sessionCtx, load) { mutableIntStateOf(0) }

    val currentTargetData: Any?
    val painter: AsyncImagePainter?
    val painterState: AsyncImagePainter.State?
    if (sessionCtx != null && load) {
        val encrypted = image.isEncrypted
        val targetData: Any = remember(image, sessionCtx) {
            if (encrypted) sessionCtx.encryptedRequest(image) else sessionCtx.thumbnailUrl(image)
        }
        val thumbMemKey = remember(image.id, sessionCtx, encrypted) {
            if (encrypted) null else sessionCtx.thumbnailMemoryKey(image)
        }
        val thumbDiskKey = remember(image.id, sessionCtx, encrypted) {
            if (encrypted) null else sessionCtx.thumbnailDiskKey(image)
        }
        val request = remember(image, sessionCtx, targetData, context, sizeResolver) {
            ImageRequest.Builder(context)
                .data(targetData)
                .size(sizeResolver)
                // Always key decoded plaintext bitmap under thumbMemKey; encrypted images bypass
                // disk cache completely so plaintext never touches disk.
                .memoryCacheKey(thumbMemKey)
                .diskCacheKey(thumbDiskKey)
                .apply {
                    if (encrypted) {
                        diskCachePolicy(CachePolicy.DISABLED)
                        memoryCachePolicy(CachePolicy.DISABLED)
                    }
                }
                .build()
        }
        val activePainter = rememberAsyncImagePainter(
            model = request,
            imageLoader = imageLoader,
            contentScale = scale,
        )
        val activeState by activePainter.state.collectAsState()
        LaunchedEffect(activeState, targetData) {
            when (val state = activeState) {
                is AsyncImagePainter.State.Success -> retryAttempt = 0
                is AsyncImagePainter.State.Error -> if (state.result.request.data == targetData) {
                    when (val action = nextImageErrorAction(state.result.throwable, retryAttempt)) {
                        is ImageLoadErrorAction.RetryAfter -> {
                            delay(action.delayMs)
                            retryAttempt = action.nextAttempt
                            activePainter.restart()
                        }
                        is ImageLoadErrorAction.Fail -> Unit
                    }
                }
                else -> Unit
            }
        }
        currentTargetData = targetData
        painter = activePainter
        painterState = activeState
    } else {
        currentTargetData = null
        painter = null
        painterState = null
    }

    val errorState = (painterState as? AsyncImagePainter.State.Error)
        ?.takeIf { it.result.request.data == currentTargetData }
    val errorAction = errorState?.let { nextImageErrorAction(it.result.throwable, retryAttempt) }
    OnForegroundReturn {
        if (load && sessionCtx != null && errorAction is ImageLoadErrorAction.Fail && errorAction.retryable) {
            retryAttempt = 0
            painter?.restart()
        }
    }
    val failed = sessionCtx == null || errorAction is ImageLoadErrorAction.Fail
    val hasSuccess = painterState is AsyncImagePainter.State.Success
    LaunchedEffect(hasSuccess, onLoaded) { onLoaded?.invoke(hasSuccess) }
    val rawLoading = sessionCtx != null && load && !failed && !hasSuccess
    var showSpinner by remember(image.id, sessionCtx, load) { mutableStateOf(false) }
    LaunchedEffect(rawLoading) {
        if (rawLoading) {
            delay(LOADING_SPINNER_DELAY_MS)
            showSpinner = true
        } else {
            showSpinner = false
        }
    }

    val open = stringResource(R.string.chat_image_open)
    val action = if (onOpen != null && !(failed && compact)) {
        Modifier.combinedClickable(
            onClickLabel = open,
            role = Role.Image,
            onClick = onOpen,
            onLongClick = if (hasSuccess && onLongPress != null) onLongPress else null,
        )
    } else {
        Modifier
    }
    Box(
        modifier.clip(CardShape).background(imageCardSurfaceColor(colors)).border(0.5.dp, colors.borderSubtle, CardShape).then(action),
        contentAlignment = Alignment.Center,
    ) {
        if (painter != null) {
            Image(
                painter = painter,
                contentDescription = null,
                modifier = Modifier.fillMaxSize().then(sizeResolver),
                contentScale = scale,
            )
        }
        if (showStatus && showSpinner) CircularProgressIndicator(Modifier.size(LodyIconSize.md), strokeWidth = 2.dp, color = colors.iconSecondary)
        if (showStatus && failed) {
            if (compact) {
                Icon(LodyIcons.Alert, contentDescription = null, modifier = Modifier.size(LodyIconSize.lg), tint = colors.dangerDefault)
            } else {
                Text(
                    stringResource(R.string.chat_image_failed),
                    modifier = Modifier.padding(LodySpacing.sm),
                    style = LodyTheme.typography.caption, color = colors.textSecondary, textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** App-owned media backdrop: the soft dark canvas, never pure black. */
private val ViewerCanvas = Color(0xFF111113)

private interface ViewerImage {
    val id: String
    val fileName: String
    val available: Boolean
    val allowSave: Boolean
    val autoRetry: Boolean
    val declaredMime: String?
    val data: Any?
    val memoryCacheKey: String?
    val placeholderMemoryCacheKey: String?
    val diskCacheKey: String?
    val diskCachePolicy: CachePolicy
    suspend fun original(context: Context, imageLoader: ImageLoader): ByteArray?
}

private fun turnImageViewerItem(image: TurnImage, sessionCtx: SessionImageContext?): ViewerImage {
    val encrypted = image.isEncrypted
    return object : ViewerImage {
        override val id: String = image.id
        override val fileName: String = image.fileName
        override val available: Boolean = sessionCtx != null
        override val allowSave: Boolean = true
        override val autoRetry: Boolean = true
        override val declaredMime: String? = image.encryption?.mimeType
        override val data: Any? = sessionCtx?.let { ctx ->
            if (encrypted) ctx.encryptedRequest(image) else ctx.originalUrl(image)
        }
        override val memoryCacheKey: String? = if (encrypted) null else sessionCtx?.originalMemoryKey(image)
        override val placeholderMemoryCacheKey: String? = if (encrypted) null else sessionCtx?.thumbnailMemoryKey(image)
        override val diskCacheKey: String? = if (encrypted) null else sessionCtx?.originalDiskKey(image)
        override val diskCachePolicy: CachePolicy = if (encrypted) CachePolicy.DISABLED else CachePolicy.ENABLED
        override suspend fun original(context: Context, imageLoader: ImageLoader): ByteArray? {
            val ctx = sessionCtx ?: return null
            if (encrypted) {
                val request = ImageRequest.Builder(context.applicationContext)
                    .data(ctx.encryptedRequest(image))
                    .size(Size.ORIGINAL)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .build()
                val result = imageLoader.execute(request)
                if (result !is coil3.request.SuccessResult) return null
                return withContext(Dispatchers.Default) {
                    val bitmap = result.image.toBitmap()
                    java.io.ByteArrayOutputStream().use { out ->
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                        out.toByteArray()
                    }
                }
            }
            return readCachedOriginalBytes(
                context = context,
                imageLoader = imageLoader,
                url = ctx.originalUrl(image),
                diskCacheKey = ctx.originalDiskKey(image),
            )
        }
    }
}

private fun pendingAttachmentViewerItem(item: PendingAttachment): ViewerImage = object : ViewerImage {
    override val id: String = item.id
    override val fileName: String = item.name
    override val available: Boolean = true
    override val allowSave: Boolean = false
    override val autoRetry: Boolean = false
    override val declaredMime: String? = item.mime.ifBlank { null }
    override val data: Any = item.uri
    override val memoryCacheKey: String = localAttachmentFullKey(item.uri)
    override val placeholderMemoryCacheKey: String = localAttachmentThumbKey(item.uri)
    override val diskCacheKey: String? = null
    override val diskCachePolicy: CachePolicy = CachePolicy.DISABLED
    override suspend fun original(context: Context, imageLoader: ImageLoader): ByteArray? =
        LocalAttachmentImages.readBytes(context.contentResolver, item.uri)
}

private fun bytesImageViewerItem(id: String, fileName: String, mimeType: String, bytes: ByteArray): ViewerImage = object : ViewerImage {
    override val id: String = id
    override val fileName: String = fileName
    override val available: Boolean = bytes.isNotEmpty()
    override val allowSave: Boolean = true
    override val autoRetry: Boolean = false
    override val declaredMime: String = mimeType
    override val data: Any = bytes
    override val memoryCacheKey: String? = null
    override val placeholderMemoryCacheKey: String? = null
    override val diskCacheKey: String? = null
    override val diskCachePolicy: CachePolicy = CachePolicy.DISABLED
    override suspend fun original(context: Context, imageLoader: ImageLoader): ByteArray = bytes
}

@Composable
private fun ImageActionMenu(
    expanded: Boolean,
    image: ViewerImage?,
    onDismiss: () -> Unit,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    onEditMessage: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val imageLoader = lodyImageLoader()
    val coroutines = rememberCoroutineScope()
    DropdownMenu(expanded = expanded && image != null, onDismissRequest = onDismiss, offset = offset) {
        if (image != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_image_copy)) },
                leadingIcon = { Icon(LodyIcons.Copy, contentDescription = null, modifier = Modifier.size(LodyIconSize.md)) },
                onClick = { onDismiss(); ImageActions.run(context, imageLoader, image, ImageActions.Kind.COPY, coroutines) },
            )
            if (image.allowSave && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chat_image_save)) },
                    leadingIcon = { Icon(LodyIcons.Download, contentDescription = null, modifier = Modifier.size(LodyIconSize.md)) },
                    onClick = { onDismiss(); ImageActions.run(context, imageLoader, image, ImageActions.Kind.SAVE, coroutines) },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_image_share)) },
                leadingIcon = { Icon(LodyIcons.Share, contentDescription = null, modifier = Modifier.size(LodyIconSize.md)) },
                onClick = { onDismiss(); ImageActions.run(context, imageLoader, image, ImageActions.Kind.SHARE, coroutines) },
            )
            if (onEditMessage != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.message_edit)) },
                    leadingIcon = { Icon(LodyIcons.Edit, contentDescription = null, modifier = Modifier.size(LodyIconSize.md)) },
                    onClick = { onDismiss(); onEditMessage() },
                )
            }
        }
    }
}

/**
 * Full-screen viewer (iOS `ChatImagePreview`): pages through the turn's images, pinch and
 * double-tap zoom, a tap toggles the controls, swiping down (or up) closes it, and a long press
 * offers Copy, Save and Share for the original image. [onDismiss] receives the last page.
 */
@Composable
internal fun ImageViewer(images: List<TurnImage>, start: Int, onDismiss: (Int) -> Unit) {
    val sessionCtx = LocalSessionImageContext.current
    val items = remember(images, sessionCtx) { images.map { turnImageViewerItem(it, sessionCtx) } }
    MediaImageViewer(items, start, onDismiss)
}

/** Full-screen viewer for picked local composer image attachments before upload. */
@Composable
internal fun PendingImageViewer(images: List<PendingAttachment>, start: Int, onDismiss: (Int) -> Unit) {
    val items = remember(images) { images.map(::pendingAttachmentViewerItem) }
    MediaImageViewer(items, start, onDismiss)
}

/** Full-screen viewer for an inline computer image decoded from `readFile` bytes, with Copy, Save and Share. */
@Composable
internal fun BytesImageViewer(
    bytes: ByteArray,
    fileName: String,
    cacheKey: String,
    onDismiss: () -> Unit,
) {
    val items = remember(bytes, fileName, cacheKey) {
        listOf(
            object : ViewerImage {
                override val id: String = cacheKey
                override val fileName: String = fileName
                override val available: Boolean = true
                override val allowSave: Boolean = true
                override val autoRetry: Boolean = false
                override val declaredMime: String? = SessionFiles.mimeType(SessionFileRef("", fileName))
                override val data: Any = bytes
                override val memoryCacheKey: String = cacheKey
                override val placeholderMemoryCacheKey: String = cacheKey
                override val diskCacheKey: String? = null
                override val diskCachePolicy: CachePolicy = CachePolicy.DISABLED
                override suspend fun original(context: Context, imageLoader: ImageLoader): ByteArray = bytes
            },
        )
    }
    MediaImageViewer(items, 0) { onDismiss() }
}

@Composable
private fun MediaImageViewer(images: List<ViewerImage>, start: Int, onDismiss: (Int) -> Unit) {
    if (images.isNotEmpty()) {
        val pager = rememberPagerState(initialPage = start.coerceIn(0, images.lastIndex)) { images.size }
        Dialog(
            onDismissRequest = { onDismiss(pager.currentPage) },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            val context = LocalContext.current
            val imageLoader = lodyImageLoader()
            val coroutines = rememberCoroutineScope()
            val density = LocalDensity.current
            var chrome by remember { mutableStateOf(true) }
            var zoomed by remember { mutableStateOf(false) }
            var menuAt by remember { mutableStateOf<Offset?>(null) }
            val dragY = remember { Animatable(0f) }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val heightPx = with(density) { maxHeight.toPx() }
                val progress = (abs(dragY.value) / (heightPx * 0.5f)).coerceIn(0f, 1f)
                val closeThreshold = with(density) { 100.dp.toPx() }
                Box(
                    Modifier.fillMaxSize().background(ViewerCanvas.copy(alpha = 1f - progress))
                        .draggable(
                            rememberDraggableState { delta -> coroutines.launch { dragY.snapTo(dragY.value + delta) } },
                            Orientation.Vertical,
                            enabled = !zoomed,
                            onDragStopped = { velocity ->
                                coroutines.launch {
                                    if (abs(dragY.value) > closeThreshold || abs(velocity) > 1500f) {
                                        dragY.animateTo(if (dragY.value + velocity * 0.05f >= 0) heightPx else -heightPx, tween(180))
                                        onDismiss(pager.currentPage)
                                    } else {
                                        dragY.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = 500f))
                                    }
                                }
                            },
                        ),
                ) {
                    HorizontalPager(
                        pager,
                        Modifier.fillMaxSize().graphicsLayer {
                            translationY = dragY.value
                            val scale = 1f - progress * 0.3f
                            scaleX = scale
                            scaleY = scale
                        },
                        beyondViewportPageCount = 1,
                        userScrollEnabled = !zoomed,
                        pageSpacing = 16.dp,
                        key = { images[it].id },
                    ) { page ->
                        ZoomablePage(
                            images[page],
                            current = page == pager.currentPage,
                            onZoom = { if (page == pager.currentPage) zoomed = it },
                            onTap = { chrome = !chrome },
                            onLongPress = { menuAt = it },
                        )
                    }
                    AnimatedVisibility(chrome && progress == 0f, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
                        Row(
                            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = LodySpacing.sm, vertical = LodySpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ViewerButton(LodyIcons.Close, stringResource(R.string.chat_image_close)) { onDismiss(pager.currentPage) }
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                if (images.size > 1) {
                                    Text(
                                        stringResource(R.string.chat_image_page, pager.currentPage + 1, images.size),
                                        modifier = Modifier.clip(CircleShape).background(Color.Black.copy(alpha = 0.45f))
                                            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs),
                                        style = LodyTheme.typography.footnote, color = Color.White,
                                    )
                                }
                            }
                            ViewerButton(LodyIcons.Share, stringResource(R.string.chat_image_share)) {
                                images.getOrNull(pager.currentPage)?.let { image ->
                                    ImageActions.run(context, imageLoader, image, ImageActions.Kind.SHARE, coroutines)
                                }
                            }
                        }
                    }
                    // Long-press menu, anchored where the finger was.
                    val at = menuAt
                    Box(Modifier.offset { IntOffset(at?.x?.toInt() ?: 0, at?.y?.toInt() ?: 0) }.size(1.dp)) {
                        ImageActionMenu(
                            expanded = at != null,
                            image = images.getOrNull(pager.currentPage),
                            onDismiss = { menuAt = null },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ViewerButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    LodyIconButton(onClick = onClick) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(LodyIconSize.md))
        }
    }
}

/** One viewer page: the thumbnail at once, then the original; zoom 1–5×, panning only when zoomed. */
@Composable
private fun ZoomablePage(image: ViewerImage, current: Boolean, onZoom: (Boolean) -> Unit, onTap: () -> Unit, onLongPress: (Offset) -> Unit) {
    val context = LocalContext.current
    val imageLoader = lodyImageLoader()
    val data = image.data
    var retryAttempt by remember(image.id, data) { mutableIntStateOf(0) }
    val painter: AsyncImagePainter?
    val state: AsyncImagePainter.State?
    if (image.available && data != null) {
        val request = remember(image.id, data, context, imageLoader) {
            ImageRequest.Builder(context)
                .data(data)
                .size(LocalAttachmentImages.FULL_MAX_SIDE, LocalAttachmentImages.FULL_MAX_SIDE)
                .scale(Scale.FIT)
                .apply {
                    image.memoryCacheKey?.let { memoryCacheKey(it) }
                    image.diskCacheKey?.let { diskCacheKey(it) }
                    diskCachePolicy(image.diskCachePolicy)
                    image.placeholderMemoryCacheKey?.let { placeholderKey ->
                        placeholderMemoryCacheKey(placeholderKey)
                        error { imageLoader.memoryCache?.get(MemoryCache.Key(placeholderKey))?.image }
                    }
                }
                .build()
        }
        val activePainter = rememberAsyncImagePainter(
            model = request,
            imageLoader = imageLoader,
            contentScale = ContentScale.Fit,
        )
        val activeState by activePainter.state.collectAsState()
        LaunchedEffect(activeState, data, image.autoRetry) {
            when (val currentState = activeState) {
                is AsyncImagePainter.State.Success -> retryAttempt = 0
                is AsyncImagePainter.State.Error -> if (image.autoRetry && currentState.result.request.data == data) {
                    when (val action = nextImageErrorAction(currentState.result.throwable, retryAttempt)) {
                        is ImageLoadErrorAction.RetryAfter -> {
                            delay(action.delayMs)
                            retryAttempt = action.nextAttempt
                            activePainter.restart()
                        }
                        is ImageLoadErrorAction.Fail -> Unit
                    }
                }
                else -> Unit
            }
        }
        painter = activePainter
        state = activeState
    } else {
        painter = null
        state = null
    }
    val errorState = (state as? AsyncImagePainter.State.Error)
        ?.takeIf { it.result.request.data == data }
    val errorAction = if (image.autoRetry && errorState != null) {
        nextImageErrorAction(errorState.result.throwable, retryAttempt)
    } else {
        null
    }
    OnForegroundReturn {
        if (image.available && image.autoRetry && errorAction is ImageLoadErrorAction.Fail && errorAction.retryable) {
            retryAttempt = 0
            painter?.restart()
        }
    }
    val hasImage = state?.painter != null
    val terminalError = errorState != null && (!image.autoRetry || errorAction is ImageLoadErrorAction.Fail)
    val failed = !image.available || (terminalError && !hasImage)
    val rawLoading = image.available && !failed && !hasImage && !terminalError
    var showSpinner by remember(image.id, data) { mutableStateOf(false) }
    LaunchedEffect(rawLoading) {
        if (rawLoading) {
            delay(LOADING_SPINNER_DELAY_MS)
            showSpinner = true
        } else {
            showSpinner = false
        }
    }

    var scale by remember(image.id) { mutableFloatStateOf(1f) }
    var offset by remember(image.id) { mutableStateOf(Offset.Zero) }
    LaunchedEffect(current) { if (!current) { scale = 1f; offset = Offset.Zero } }
    LaunchedEffect(scale > 1.01f) { onZoom(scale > 1.01f) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        fun clamp(value: Offset, zoom: Float) = Offset(
            value.x.coerceIn(-width * (zoom - 1) / 2, width * (zoom - 1) / 2),
            value.y.coerceIn(-height * (zoom - 1) / 2, height * (zoom - 1) / 2),
        )
        val transform = rememberTransformableState { zoom, pan, _ ->
            scale = (scale * zoom).coerceIn(1f, 5f)
            offset = if (scale > 1.01f) clamp(offset + pan * scale, scale) else Offset.Zero
        }
        Box(
            Modifier.fillMaxSize()
                .pointerInput(image.id, hasImage) {
                    detectTapGestures(
                        onDoubleTap = { point ->
                            if (scale > 1.01f) { scale = 1f; offset = Offset.Zero }
                            else { scale = 2.5f; offset = clamp((Offset(width / 2, height / 2) - point) * 1.5f, 2.5f) }
                        },
                        onTap = { onTap() },
                        onLongPress = { point -> if (hasImage) onLongPress(point) },
                    )
                }
                .transformable(transform, canPan = { scale > 1.01f }),
            contentAlignment = Alignment.Center,
        ) {
            if (painter != null) {
                Image(
                    painter = painter,
                    contentDescription = image.fileName,
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
                    },
                    contentScale = ContentScale.Fit,
                )
            }
            if (showSpinner) CircularProgressIndicator(color = Color.White)
            if (failed) {
                Text(
                    stringResource(R.string.chat_image_failed),
                    modifier = Modifier.padding(LodySpacing.lg),
                    style = LodyTheme.typography.body, color = Color.White,
                )
            }
        }
    }
}

internal fun imageExtensionForMime(mime: String): String = when (mime.substringBefore(';').trim().lowercase()) {
    "image/jpeg", "image/jpg" -> "jpg"
    "image/webp" -> "webp"
    "image/gif" -> "gif"
    "image/heic" -> "heic"
    "image/heif" -> "heif"
    "image/avif" -> "avif"
    "image/bmp", "image/x-ms-bmp" -> "bmp"
    else -> "png"
}

/** Copy, save and share always use the original bytes, shared through the app's FileProvider. */
private object ImageActions {
    enum class Kind { COPY, SAVE, SHARE }

    fun run(
        context: Context,
        imageLoader: ImageLoader,
        image: ViewerImage,
        kind: Kind,
        scope: kotlinx.coroutines.CoroutineScope,
    ) {
        if (!image.available) { toast(context, R.string.chat_image_unavailable); return }
        scope.launch {
            val bytes = try { image.original(context, imageLoader) } catch (error: CancellationException) { throw error } catch (_: Exception) { null }
            if (bytes == null) { toast(context, R.string.chat_image_unavailable); return@launch }
            val mime = mime(bytes, image.fileName, image.declaredMime)
            when (kind) {
                Kind.COPY -> {
                    val uri = withContext(Dispatchers.IO) { file(context, image.fileName, bytes, mime) }
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard.setPrimaryClip(ClipData.newUri(context.contentResolver, image.fileName, uri))
                    // Android 13+ confirms clipboard writes itself.
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) toast(context, R.string.chat_image_copied)
                }
                Kind.SAVE -> {
                    val saved = withContext(Dispatchers.IO) { save(context, image.fileName, bytes, mime) }
                    toast(context, if (saved) R.string.chat_image_saved else R.string.chat_image_save_failed)
                }
                Kind.SHARE -> {
                    val uri = withContext(Dispatchers.IO) { file(context, image.fileName, bytes, mime) }
                    val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    send.clipData = ClipData.newRawUri(image.fileName, uri)
                    context.startActivity(Intent.createChooser(send, null))
                }
            }
        }
    }

    private fun toast(context: Context, text: Int) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    private fun mime(bytes: ByteArray, fileName: String, declaredMime: String?): String {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val probed = bounds.outMimeType?.substringBefore(';')?.trim()?.lowercase()
        if (!probed.isNullOrEmpty()) return if (probed == "image/jpg") "image/jpeg" else probed
        val declared = declaredMime?.substringBefore(';')?.trim()?.lowercase()
        if (!declared.isNullOrEmpty() && declared.startsWith("image/")) {
            return if (declared == "image/jpg") "image/jpeg" else declared
        }
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "avif" -> "image/avif"
            "bmp" -> "image/bmp"
            else -> "image/png"
        }
    }

    private fun name(fileName: String, mime: String): String {
        val extension = imageExtensionForMime(mime)
        val base = fileName.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]"), "_").take(64).ifBlank { "image" }
        return "$base.$extension"
    }

    /** A private cache copy behind `res/xml/shared_images.xml`; replaced on every action. */
    private fun file(context: Context, fileName: String, bytes: ByteArray, mime: String): Uri {
        val directory = File(context.cacheDir, "shared-images").apply { mkdirs() }
        directory.listFiles()?.forEach { it.delete() }
        val file = File(directory, name(fileName, mime))
        file.writeBytes(bytes)
        return FileProvider.getUriForFile(context, "${context.packageName}.images", file)
    }

    /** Android 10+: MediaStore needs no storage permission for the app's own new images. */
    private fun save(context: Context, fileName: String, bytes: ByteArray, mime: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name(fileName, mime))
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Lody")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        return try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: throw java.io.IOException("stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            true
        } catch (_: Exception) {
            resolver.delete(uri, null, null)
            false
        }
    }
}
