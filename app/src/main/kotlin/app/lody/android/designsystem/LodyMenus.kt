package app.lody.android.designsystem

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MenuDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

/**
 * The app's dropdown menu, a drop-in for Material's `DropdownMenu` (same anchor: the caller's
 * parent). On API 33+ it is a glass panel in a popup over the page, sampling the screen's
 * [LocalLodyBackdrop]; the popup leaves room round the panel for the glass shadow, and a tap in
 * that room dismisses like a tap outside. [containerColor], [tonalElevation], [shadowElevation]
 * and [border] apply only to the Material menu used below API 33.
 */
@Composable
fun LodyDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    shape: Shape = RoundedCornerShape(LodyRadius.xl),
    containerColor: Color = LodyTheme.colors.bgOverlay,
    tonalElevation: Dp = 0.dp,
    shadowElevation: Dp = MenuDefaults.ShadowElevation,
    border: BorderStroke? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!lodyGlassSupported) {
        DropdownMenu(expanded, onDismissRequest, modifier, offset, shape = shape, containerColor = containerColor,
            tonalElevation = tonalElevation, shadowElevation = shadowElevation, border = border, content = content)
        return
    }
    val visible = remember { MutableTransitionState(false) }
    visible.targetState = expanded
    if (!visible.currentState && !visible.targetState) return
    val density = LocalDensity.current
    val room = MenuRoom
    var origin by remember { mutableStateOf(TransformOrigin(0.5f, 0f)) }
    val position = remember(offset, density) { GlassMenuPosition(offset, room, density) { origin = it } }
    Popup(popupPositionProvider = position, onDismissRequest = onDismissRequest, properties = PopupProperties(focusable = true)) {
        val transition = rememberTransition(visible, label = "lody-menu")
        val scale by transition.animateFloat({ tween(LodyMotion.baseMillis, easing = LodyMotion.standard) }, label = "scale") { if (it) 1f else 0.8f }
        val alpha by transition.animateFloat({ tween(LodyMotion.fastMillis) }, label = "alpha") { if (it) 1f else 0f }
        Box(Modifier.pointerInput(onDismissRequest) { detectTapGestures { onDismissRequest() } }.padding(room)) {
            // The caller's size first, as on Material's menu: an inner limit would centre a narrower panel in it.
            Column(
                Modifier
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        this.alpha = alpha
                        transformOrigin = origin
                    }
                    .then(modifier)
                    .widthIn(min = MenuMinWidth)
                    .lodyFloatingSurface(shape)
                    .pointerInput(Unit) { detectTapGestures { } }
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = LodySpacing.sm)
                    .width(IntrinsicSize.Max),
                content = content,
            )
        }
    }
}

private val MenuRoom = 28.dp
private val MenuMinWidth = 112.dp
/** Between the anchor and the panel, above or below it. */
private val MenuGap = 8.dp
private val MenuMargin = 8.dp

/**
 * Below the anchor at its start edge, [MenuGap] clear of it, moved to its end edge or above it when
 * the panel would leave the window; the popup's [room] round the panel is not counted.
 */
private class GlassMenuPosition(
    private val offset: DpOffset,
    private val room: Dp,
    private val density: Density,
    private val onOrigin: (TransformOrigin) -> Unit,
) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        with(density) {
            val pad = room.roundToPx()
            val margin = MenuMargin.roundToPx()
            val dx = offset.x.roundToPx()
            val dy = offset.y.roundToPx() + MenuGap.roundToPx()
            val width = popupContentSize.width - pad * 2
            val height = popupContentSize.height - pad * 2
            val ltr = layoutDirection == LayoutDirection.Ltr
            val start = if (ltr) anchorBounds.left + dx else anchorBounds.right - width - dx
            val end = if (ltr) anchorBounds.right - width - dx else anchorBounds.left + dx
            val x = listOf(start, end).firstOrNull { it >= margin && it + width <= windowSize.width - margin }
                ?: start.coerceIn(margin, (windowSize.width - margin - width).coerceAtLeast(margin))
            val below = anchorBounds.bottom + dy
            val above = anchorBounds.top - dy - height
            val down = below + height <= windowSize.height - margin || above < margin
            val y = if (down) below.coerceAtMost((windowSize.height - margin - height).coerceAtLeast(margin)) else above
            val pivotX = ((anchorBounds.center.x - x).toFloat() / width.coerceAtLeast(1)).coerceIn(0f, 1f)
            onOrigin(TransformOrigin(pivotX, if (down) 0f else 1f))
            return IntOffset(x - pad, y - pad)
        }
    }
}
