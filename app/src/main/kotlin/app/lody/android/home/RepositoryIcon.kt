package app.lody.android.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyTheme
import app.lody.android.images.lodyImageLoader
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest

/**
 * Web sidebar identity: the repository owner's cached avatar, gently muted unless [muted] is
 * false (Home's project group labels keep the original colours).
 */
@Composable
fun RepositoryIcon(repository: String?, size: Dp = LodyIconSize.sm, opacity: Float = 0.6f, muted: Boolean = true) {
    val url = repository?.let(ProjectCards::ownerAvatar)
    val modifier = Modifier.size(size).clip(RoundedCornerShape(size / 5))
    if (url == null) {
        Icon(LodyIcons.Github, contentDescription = null, tint = LodyTheme.colors.iconSecondary, modifier = modifier)
        return
    }
    val context = LocalContext.current
    val sizePx = with(LocalDensity.current) { size.roundToPx().coerceAtLeast(1) }
    val request = remember(url, sizePx, context) {
        ImageRequest.Builder(context)
            .data(url)
            .size(sizePx)
            .build()
    }
    val painter = rememberAsyncImagePainter(
        model = request,
        imageLoader = lodyImageLoader(),
        contentScale = ContentScale.Crop,
    )
    val state by painter.state.collectAsState()
    val filter = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0.55f) }) }
    Box(modifier) {
        if (state !is AsyncImagePainter.State.Success) {
            Icon(
                LodyIcons.Github,
                contentDescription = null,
                tint = LodyTheme.colors.iconSecondary,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Image(
            painter = painter,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
            alpha = if (muted) opacity else 1f,
            colorFilter = if (muted) filter else null,
        )
    }
}
