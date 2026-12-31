package app.lody.android.chat

import android.graphics.Bitmap
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyMenuIcons
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTheme
import app.lody.android.images.CachedVideoCoverRequest
import app.lody.android.images.E2eeMemoryVideoCoverRequest
import app.lody.android.images.LocalVideoCoverRequest
import app.lody.android.images.LocalVideoDurationCache
import app.lody.android.images.lodyImageLoader
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal fun scaleDownVideoBitmap(bitmap: Bitmap, maxSide: Int): Bitmap? {
    val width = bitmap.width
    val height = bitmap.height
    if (width <= 0 || height <= 0) return null
    if (width <= maxSide && height <= maxSide) return bitmap
    val scale = maxSide.toFloat() / maxOf(width, height).toFloat()
    val targetWidth = (width * scale).toInt().coerceAtLeast(1)
    val targetHeight = (height * scale).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
}

internal val VideoAttachmentCardWidth = 224.dp
private val VideoAttachmentCardThumbHeight = 96.dp
private val VideoCardMetaVerticalPadding = 6.dp
private val VideoCardBadgeScrimAlpha = 0.55f
private val VideoCardDurationScrimAlpha = 0.65f
private val VideoCardSendingStrokeWidth = 1.5.dp

/**
 * Compact 224 dp video attachment card shared across Agent file shares, User turn video
 * attachments, and Outbox local video placeholders so sizes never jump on settlement.
 */
@Composable
internal fun VideoAttachmentCard(
    fileName: String,
    sizeBytes: Long?,
    mimeType: String?,
    modifier: Modifier = Modifier,
    localUri: Uri? = null,
    remoteCoverKey: RemoteVideoCoverKey? = null,
    isSending: Boolean = false,
) {
    val colors = LodyTheme.colors
    val context = LocalContext.current
    val shape = RoundedCornerShape(LodyRadius.lg)
    val ext = resolveVideoBadgeExtension(fileName, mimeType)
    val detail = listOfNotNull(
        ext.ifEmpty { null },
        sizeBytes?.takeIf { it > 0L }?.let { Formatter.formatShortFileSize(context, it) },
    ).joinToString(" · ")
    val openLabel = stringResource(R.string.chat_file_open, fileName)
    val sendingLabel = stringResource(R.string.chat_delivery_sending)
    val cardDescription = if (isSending) "$openLabel, $sendingLabel" else openLabel

    val initialReady = remember(remoteCoverKey?.id) {
        remoteCoverKey != null && SessionVideoCache.isReady(remoteCoverKey.id)
    }
    val isRemoteReady by remember(remoteCoverKey?.id) {
        if (remoteCoverKey == null) {
            kotlinx.coroutines.flow.flowOf(false)
        } else {
            SessionVideoCache.readyKeys
                .map { remoteCoverKey.id in it }
                .distinctUntilChanged()
        }
    }.collectAsState(initial = initialReady)

    val coverRequest = when {
        localUri != null -> remember(localUri, context) {
            ImageRequest.Builder(context)
                .data(LocalVideoCoverRequest(localUri))
                .diskCachePolicy(CachePolicy.DISABLED)
                .build()
        }
        remoteCoverKey is RemoteVideoCoverKey.Plaintext -> remember(remoteCoverKey.cacheKey, isRemoteReady, context) {
            ImageRequest.Builder(context)
                .data(CachedVideoCoverRequest(remoteCoverKey.cacheKey))
                .memoryCacheKey("video-cover:${remoteCoverKey.cacheKey}")
                .diskCachePolicy(CachePolicy.DISABLED)
                .build()
        }
        remoteCoverKey is RemoteVideoCoverKey.E2ee && isRemoteReady -> remember(remoteCoverKey.memoryKey, context) {
            ImageRequest.Builder(context)
                .data(E2eeMemoryVideoCoverRequest(remoteCoverKey.memoryKey))
                .memoryCacheKey(remoteCoverKey.memoryKey)
                .memoryCachePolicy(CachePolicy.READ_ONLY)
                .diskCachePolicy(CachePolicy.DISABLED)
                .networkCachePolicy(CachePolicy.DISABLED)
                .build()
        }
        else -> null
    }
    val painter = coverRequest?.let { req ->
        rememberAsyncImagePainter(
            model = req,
            imageLoader = lodyImageLoader(),
            contentScale = ContentScale.Crop,
        )
    }
    LaunchedEffect(painter, isRemoteReady) {
        if (isRemoteReady && painter != null && painter.state.value !is AsyncImagePainter.State.Success) {
            painter.restart()
        }
    }
    val painterState = painter?.state?.collectAsState()?.value
    val durationMs = if (painterState is AsyncImagePainter.State.Success) {
        when {
            localUri != null -> LocalVideoDurationCache.get(localUri.toString())
            remoteCoverKey != null -> LocalVideoDurationCache.get(remoteCoverKey.id)
            else -> null
        }
    } else {
        null
    }

    Column(
        modifier = modifier
            .width(VideoAttachmentCardWidth)
            .clip(shape)
            .background(colors.bgRaised, shape)
            .border(LodyStroke.default, colors.borderSubtle, shape)
            .semantics { contentDescription = cardDescription },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(VideoAttachmentCardThumbHeight)
                .background(colors.bgSunken),
        ) {
            if (painter != null) {
                Image(
                    painter = painter,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (ext.isNotEmpty()) {
                Text(
                    text = ext,
                    style = LodyTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(LodySpacing.sm)
                        .clip(RoundedCornerShape(LodyRadius.sm))
                        .background(Color.Black.copy(alpha = VideoCardBadgeScrimAlpha))
                        .padding(horizontal = LodySpacing.sm, vertical = LodySpacing.xxs),
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(LodySize.controlMd)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.5f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = LodyMenuIcons.PlayFill,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(LodyIconSize.md),
                )
            }
            if (durationMs != null && durationMs > 0L) {
                Text(
                    text = formatVideoDuration(durationMs),
                    style = LodyTheme.typography.caption.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(LodySpacing.sm)
                        .clip(RoundedCornerShape(LodyRadius.sm))
                        .background(Color.Black.copy(alpha = VideoCardDurationScrimAlpha))
                        .padding(horizontal = LodySpacing.sm, vertical = LodySpacing.xxs),
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LodySpacing.md, vertical = VideoCardMetaVerticalPadding),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
        ) {
            Text(
                text = fileName,
                style = LodyTheme.typography.callout.copy(fontWeight = FontWeight.Medium),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
            if (detail.isNotEmpty() || isSending) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (detail.isNotEmpty()) {
                        Text(
                            text = detail,
                            style = LodyTheme.typography.caption,
                            color = colors.textSecondary,
                            maxLines = 1,
                        )
                    } else {
                        Box(Modifier)
                    }
                    if (isSending) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(LodyIconSize.xs),
                            color = colors.textSecondary,
                            strokeWidth = VideoCardSendingStrokeWidth,
                            trackColor = Color.Transparent,
                        )
                    }
                }
            }
        }
    }
}

internal fun resolveVideoBadgeExtension(fileName: String, mimeType: String?): String {
    val ext = fileName.substringAfterLast('.', "").trim().uppercase()
    if (ext.isNotEmpty() && ext != fileName.uppercase()) return ext
    val sub = mimeType?.substringAfter('/', "")?.substringBefore(';')?.trim()?.uppercase().orEmpty()
    return when (sub) {
        "QUICKTIME" -> "MOV"
        "X-MATROSKA" -> "MKV"
        "X-MSVIDEO" -> "AVI"
        else -> sub
    }
}
