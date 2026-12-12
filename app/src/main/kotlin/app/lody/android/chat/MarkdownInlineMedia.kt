package app.lody.android.chat

import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTheme
import app.lody.android.images.CachedProjectImage
import app.lody.android.images.ProjectImageCache
import app.lody.android.images.lodyImageLoader
import app.lody.android.runtime.FileContent
import app.lody.android.runtime.ReadBackoffPolicy
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.compose.rememberConstraintsSizeResolver
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.ast.getTextInNode

internal data class MarkdownImageNode(
    val destination: String,
    val alt: String,
)

internal enum class InlineMediaKind {
    Image,
    Video,
}

internal data class InlineMediaTarget(
    val kind: InlineMediaKind,
    val path: String,
    val alt: String,
    val rawDestination: String,
) {
    val displayTitle: String
        get() = alt.trim().ifEmpty { SessionFiles.safeName(path) }
}

/**
 * Extracts destination and alt text from a JetBrains Markdown `IMAGE` node (`![alt](destination)`).
 */
internal fun extractMarkdownImage(content: String, node: ASTNode): MarkdownImageNode? {
    if (node.type != MarkdownElementTypes.IMAGE) return null
    val link = node.findChildOfType(MarkdownElementTypes.INLINE_LINK) ?: node
    val destination = link.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)
        ?.getTextInNode(content)
        ?.toString()
        ?.trim()
        ?.removePrefix("<")
        ?.removeSuffix(">")
        ?.takeIf { it.isNotEmpty() }
        ?: return null
    val rawAlt = link.findChildOfType(MarkdownElementTypes.LINK_TEXT)
        ?.getTextInNode(content)
        ?.toString()
        ?.removePrefix("[")
        ?.removeSuffix("]")
        ?.trim()
        .orEmpty()
    return MarkdownImageNode(destination = destination, alt = rawAlt)
}

/**
 * Classifies a Markdown `![alt](dest)` image node for inline transcript rendering:
 * - Local computer raster images -> [InlineMediaKind.Image] (auto-loaded inline preview).
 * - Local computer videos -> [InlineMediaKind.Video] (lazy card; loaded and played on tap).
 * - Any other file or URL -> `null` (rendered as a file hyperlink or fallback text).
 */
internal fun classifyMarkdownImage(
    content: String,
    node: ASTNode,
    sdkInt: Int = android.os.Build.VERSION.SDK_INT,
): InlineMediaTarget? {
    val extracted = extractMarkdownImage(content, node) ?: return null
    val fileLink = ChatFileLink.parse(extracted.destination) ?: return null
    return when {
        ProjectFiles.isImage(fileLink.path, sdkInt) ->
            InlineMediaTarget(InlineMediaKind.Image, fileLink.path, extracted.alt, extracted.destination)
        ProjectFiles.isVideo(fileLink.path) ->
            InlineMediaTarget(InlineMediaKind.Video, fileLink.path, extracted.alt, extracted.destination)
        else -> null
    }
}

/** True when this AST node or any descendant is an inline computer image or video (`![...](path)`). */
internal fun ASTNode.containsInlineMedia(content: String): Boolean {
    if (type == MarkdownElementTypes.IMAGE && classifyMarkdownImage(content, this) != null) return true
    return children.any { it.containsInlineMedia(content) }
}

@Stable
internal class TranscriptMediaHost(
    val readFile: suspend (String) -> FileContent,
    val imageCachePrefix: String,
    val onOpenFile: (String) -> Unit,
    val onOpenImage: (path: String, bytes: ByteArray, cacheKey: String) -> Unit,
)

internal val LocalTranscriptMediaHost = staticCompositionLocalOf<TranscriptMediaHost?> { null }

@Composable
internal fun MarkdownInlineMediaCard(
    target: InlineMediaTarget,
    modifier: Modifier = Modifier,
) {
    when (target.kind) {
        InlineMediaKind.Image -> MarkdownInlineImageCard(target, modifier)
        InlineMediaKind.Video -> MarkdownInlineVideoCard(target, modifier)
    }
}

@Composable
private fun MarkdownInlineImageCard(
    target: InlineMediaTarget,
    modifier: Modifier = Modifier,
) {
    val host = LocalTranscriptMediaHost.current
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val shape = RoundedCornerShape(LodyRadius.lg)

    if (host == null) {
        InlineMediaPlaceholderCard(
            title = target.displayTitle,
            subtitle = SessionFiles.safeName(target.path),
            isError = false,
            modifier = modifier,
            onClick = null,
        )
        return
    }

    val cacheKey = remember(target.path, host.imageCachePrefix) { host.imageCachePrefix + target.path }
    val cached = remember(cacheKey) { ProjectImageCache.shared.get(cacheKey) }
    val loaded = rememberAutoRefresh(
        target.path,
        host.imageCachePrefix,
        initial = cached,
        policy = ReadBackoffPolicy.Media,
        onError = { failure ->
            AutoRefreshOutcome.Failed(
                ProjectFiles.errorMessage(failure),
                retryable = ProjectFiles.isRetryable(failure),
            )
        },
    ) {
        when (val file = host.readFile(target.path)) {
            is FileContent.Binary -> {
                val stored = withContext(Dispatchers.Default) {
                    val bytes = try {
                        Base64.decode(file.base64, Base64.DEFAULT)
                    } catch (_: IllegalArgumentException) {
                        null
                    }
                    bytes?.takeIf { it.isNotEmpty() }?.let { ProjectImageCache.shared.store(cacheKey, it) }
                }
                if (stored != null) AutoRefreshOutcome.Ready(stored)
                else AutoRefreshOutcome.Failed(R.string.files_error_decode, retryable = false)
            }
            is FileContent.Text -> AutoRefreshOutcome.Failed(R.string.files_error_decode, retryable = false)
            is FileContent.Failed -> AutoRefreshOutcome.Failed(
                ProjectFiles.errorMessage(file.code),
                retryable = ProjectFiles.isRetryableCode(file.code),
            )
        }
    }

    when (val current = loaded.state) {
        AutoRefreshState.Loading -> {
            Box(
                modifier = modifier
                    .widthIn(max = 300.dp)
                    .fillMaxWidth()
                    .height(180.dp)
                    .clip(shape)
                    .background(colors.bgRaised)
                    .border(LodyStroke.default, colors.borderSubtle, shape)
                    .clickable(role = Role.Button) { host.onOpenFile(target.path) }
                    .padding(LodySpacing.md),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    LodyLoadingIndicator(Modifier.size(LodySize.controlMd))
                    Text(
                        text = target.displayTitle,
                        style = type.caption,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        is AutoRefreshState.Failed -> {
            InlineMediaPlaceholderCard(
                title = target.displayTitle,
                subtitle = stringResource(current.error),
                isError = true,
                modifier = modifier,
                onClick = { host.onOpenFile(target.path) },
            )
        }
        is AutoRefreshState.Ready -> {
            val image = current.value
            val context = LocalContext.current
            val imageLoader = lodyImageLoader()
            val sizeResolver = rememberConstraintsSizeResolver()
            val versionKey = remember(cacheKey, image.version) { "$cacheKey#${image.version}" }
            val request = remember(versionKey, image, context, sizeResolver) {
                ImageRequest.Builder(context)
                    .data(image.bytes)
                    .memoryCacheKey(versionKey)
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .size(sizeResolver)
                    .build()
            }
            val painter = rememberAsyncImagePainter(
                model = request,
                imageLoader = imageLoader,
                contentScale = ContentScale.Fit,
            )
            val painterState by painter.state.collectAsState()
            if (painterState is AsyncImagePainter.State.Error) {
                InlineMediaPlaceholderCard(
                    title = target.displayTitle,
                    subtitle = stringResource(R.string.files_error_decode),
                    isError = true,
                    modifier = modifier,
                    onClick = { host.onOpenFile(target.path) },
                )
                return
            }
            val intrinsic = painter.intrinsicSize
            val maxWidth = if (intrinsic.isSpecified && intrinsic.width > 0f) {
                with(LocalDensity.current) { intrinsic.width.toDp().coerceIn(160.dp, 360.dp) }
            } else {
                320.dp
            }
            Box(
                modifier = modifier
                    .widthIn(max = maxWidth)
                    .fillMaxWidth()
                    .heightIn(min = 100.dp, max = 320.dp)
                    .clip(shape)
                    .background(colors.bgRaised)
                    .border(LodyStroke.default, colors.borderSubtle, shape)
                    .clickable(role = Role.Image) {
                        host.onOpenImage(target.path, image.bytes, versionKey)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painter,
                    contentDescription = target.displayTitle,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 100.dp, max = 320.dp)
                        .then(sizeResolver),
                    contentScale = ContentScale.Fit,
                )
            }
        }
    }
}

@Composable
private fun MarkdownInlineVideoCard(
    target: InlineMediaTarget,
    modifier: Modifier = Modifier,
) {
    val host = LocalTranscriptMediaHost.current
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val shape = RoundedCornerShape(LodyRadius.lg)
    val ext = remember(target.path) {
        target.path.substringAfterLast('/').substringAfterLast('.', "").uppercase().ifEmpty { "VIDEO" }
    }

    Box(
        modifier = modifier
            .widthIn(max = 320.dp)
            .fillMaxWidth()
            .height(176.dp)
            .clip(shape)
            .background(colors.bgRaised)
            .border(LodyStroke.default, colors.borderSubtle, shape)
            .then(
                if (host != null) {
                    Modifier.clickable(role = Role.Button) { host.onOpenFile(target.path) }
                } else {
                    Modifier
                },
            )
            .padding(LodySpacing.md),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .clip(RoundedCornerShape(LodyRadius.sm))
                .background(colors.bgSunken)
                .padding(horizontal = LodySpacing.sm, vertical = LodySpacing.xxs),
        ) {
            Text(
                text = ext,
                style = type.caption,
                color = colors.textSecondary,
                maxLines = 1,
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(bottom = 24.dp)
                .size(52.dp)
                .clip(CircleShape)
                .background(colors.bgSunken),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = LodyIcons.Play,
                contentDescription = target.displayTitle,
                tint = colors.iconPrimary,
                modifier = Modifier.size(LodyIconSize.md),
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = target.displayTitle,
                style = type.subhead,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
            Text(
                text = stringResource(R.string.files_video_tap_to_play),
                style = type.caption,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun InlineMediaPlaceholderCard(
    title: String,
    subtitle: String,
    isError: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)?,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val shape = RoundedCornerShape(LodyRadius.lg)
    Box(
        modifier = modifier
            .widthIn(max = 300.dp)
            .fillMaxWidth()
            .heightIn(min = 96.dp)
            .clip(shape)
            .background(colors.bgRaised)
            .border(LodyStroke.default, colors.borderSubtle, shape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(LodySpacing.md),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            Icon(
                imageVector = if (isError) LodyIcons.Alert else LodyIcons.Image,
                contentDescription = null,
                tint = if (isError) colors.iconSecondary else colors.iconTertiary,
                modifier = Modifier.size(LodyIconSize.md),
            )
            Text(
                text = title,
                style = type.subhead,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            if (subtitle.isNotEmpty()) {
                Text(
                    text = subtitle,
                    style = type.caption,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
