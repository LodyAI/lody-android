package app.lody.android.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodyTheme
import app.lody.android.images.lodyImageLoader
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest

/**
 * Display-only avatar images (user avatar, workspace logo) backed by the shared Coil 3 pipeline
 * (HTTPS-only, no credentials or cookies, HTTP cache control, fail-closed size limit); failures leave
 * the [fallback] monogram in place.
 */
@Composable
fun Avatar(url: String?, fallback: String, size: Dp, modifier: Modifier = Modifier, shape: Shape = CircleShape) {
    val colors = LodyTheme.colors
    val targetUrl = url?.takeIf { it.isNotBlank() }
    Box(modifier.size(size).clip(shape).background(colors.fillSecondary), contentAlignment = Alignment.Center) {
        if (targetUrl != null) {
            val context = LocalContext.current
            val sizePx = with(LocalDensity.current) { size.roundToPx().coerceAtLeast(1) }
            val request = remember(targetUrl, sizePx, context) {
                ImageRequest.Builder(context)
                    .data(targetUrl)
                    .size(sizePx)
                    .build()
            }
            val painter = rememberAsyncImagePainter(
                model = request,
                imageLoader = lodyImageLoader(),
                contentScale = ContentScale.Crop,
            )
            val state by painter.state.collectAsState()
            if (state !is AsyncImagePainter.State.Success) {
                Text(fallback.take(1).uppercase(), style = LodyTheme.typography.subhead, color = colors.textPrimary)
            }
            Image(
                painter = painter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size),
            )
        } else {
            Text(fallback.take(1).uppercase(), style = LodyTheme.typography.subhead, color = colors.textPrimary)
        }
    }
}

/** Workspaces read as rounded squares (web's workspace avatar); people as circles. */
val WorkspaceAvatarShape: Shape = RoundedCornerShape(LodyRadius.md)
