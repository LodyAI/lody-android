package app.lody.android.designsystem

import android.view.View
import android.view.WindowManager
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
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
 * [LocalLodyBackdrop]; the popup leaves room round the panel for the glass shadow within the
 * visible window bounds, and a tap in that room dismisses like a tap outside. [containerColor],
 * [tonalElevation], [shadowElevation] and [border] apply only to the Material menu used below
 * API 33.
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
    /** Scale the glass panel grows from; nested menus use a subtler scale than a top-level menu. */
    enterScale: Float = 0.8f,
    /** The panel's scale and fade durations; a nested panel opens slower than a top-level menu. */
    scaleMillis: Int = LodyMotion.baseMillis,
    alphaMillis: Int = LodyMotion.fastMillis,
    /** The panel content's scroll position; a nested panel reads it to stay level with its parent row. */
    scrollState: ScrollState? = null,
    /** A nested panel's top in screen pixels; when set it replaces [offset]'s vertical part. */
    panelTopPx: Int? = null,
    /** Room at the window's bottom a nested panel may use when its parent panel was inset. */
    bottomSlackPx: Int = 0,
    /** Reports the placed panel top in screen pixels, used to align a nested panel with its row. */
    onPanelTop: ((Int) -> Unit)? = null,
    /** Reports the top the position provider chose, before the window manager's inset shift. */
    onProviderTop: ((Int) -> Unit)? = null,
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
    val anchorView = LocalView.current
    var origin by remember { mutableStateOf(TransformOrigin(0.5f, 0f)) }
    var targetRoom by remember(offset, density, anchorView, panelTopPx, bottomSlackPx) { mutableStateOf(MenuRoomPx.Zero) }
    val position = remember(offset, density, anchorView, panelTopPx, bottomSlackPx) {
        GlassMenuPosition(
            offset = offset,
            maxRoom = MenuRoom,
            density = density,
            panelTopPx = panelTopPx,
            bottomSlackPx = bottomSlackPx,
            visibleBounds = { visibleBoundsInAnchorSpace(anchorView, it) },
            onProviderTop = onProviderTop,
            onOrigin = { origin = it },
            onRoom = { targetRoom = it },
        )
    }
    Popup(popupPositionProvider = position, onDismissRequest = onDismissRequest, properties = PopupProperties(focusable = true)) {
        val transition = rememberTransition(visible, label = "lody-menu")
        val scale by transition.animateFloat({ tween(scaleMillis, easing = LodyMotion.standard) }, label = "scale") { if (it) 1f else enterScale }
        val alpha by transition.animateFloat({ tween(alphaMillis) }, label = "alpha") { if (it) 1f else 0f }
        val panelScroll = scrollState ?: rememberScrollState()
        val popupView = LocalView.current
        var reportedTop by remember { mutableStateOf(Int.MIN_VALUE) }
        Layout(
            modifier = Modifier
                .onGloballyPositioned {
                    val callback = onPanelTop ?: return@onGloballyPositioned
                    val location = IntArray(2)
                    popupView.getLocationOnScreen(location)
                    val top = location[1] + position.appliedRoom.top
                    if (top != reportedTop) {
                        reportedTop = top
                        callback(top)
                    }
                }
                .pointerInput(onDismissRequest) { detectTapGestures { onDismissRequest() } },
            content = {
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
                        .verticalScroll(panelScroll)
                        .padding(vertical = LodySpacing.sm)
                        .width(IntrinsicSize.Max),
                ) {
                    content()
                }
            },
        ) { measurables, constraints ->
            val current = targetRoom
            val maxWidth = if (constraints.hasBoundedWidth) (constraints.maxWidth - current.horizontal).coerceAtLeast(0) else constraints.maxWidth
            val maxHeight = if (constraints.hasBoundedHeight) (constraints.maxHeight - current.vertical).coerceAtLeast(0) else constraints.maxHeight
            val panel = measurables.single().measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = maxWidth, maxHeight = maxHeight))
            position.appliedRoom = current
            layout(panel.width + current.horizontal, panel.height + current.vertical) {
                panel.place(current.left, current.top)
            }
        }
    }
}

internal val MenuRoom = 28.dp
private val MenuMinWidth = 112.dp
/** Between the anchor and the panel, above or below it. */
internal val MenuGap = 8.dp
internal val MenuMargin = 8.dp

/** The measured width of the conversation More menu, sized as iOS `UIMenu` sizes it by its widest row. */
internal val MenuWideWidth = 240.dp

/** A nested panel is this much wider than its parent and right-aligned, so it overhangs the start edge as iOS does. */
internal val MenuSubmenuOverhang = 8.dp

/** How far the parent menu dims while one of its submenus is presented, as a native `UIMenu` does. */
internal const val MenuParentDimAlpha = 0.45f

/** A nested panel grows in from a slightly smaller scale, softer than the top-level menu's 0.8. */
internal const val MenuSubmenuEnterScale = 0.92f

/** Per-edge transparent shadow room inside the popup window, in pixels. */
internal data class MenuRoomPx(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val horizontal: Int get() = left + right
    val vertical: Int get() = top + bottom

    companion object {
        val Zero = MenuRoomPx(0, 0, 0, 0)
    }
}

/**
 * Visible display frame expressed in the same coordinate space as [PopupPositionProvider]'s
 * `anchorBounds`: parent-window coordinates for top-level popups, and screen coordinates for
 * popups nested inside another popup window.
 */
private fun visibleBoundsInAnchorSpace(view: View, windowSize: IntSize): IntRect {
    val rect = android.graphics.Rect()
    view.getWindowVisibleDisplayFrame(rect)
    if (rect.width() <= 0 || rect.height() <= 0) {
        return IntRect(0, 0, windowSize.width, windowSize.height)
    }
    val root = view.rootView
    val isSubWindow = (root.layoutParams as? WindowManager.LayoutParams)?.let {
        it.type >= WindowManager.LayoutParams.FIRST_SUB_WINDOW
    } == true
    return if (isSubWindow) {
        IntRect(rect.left, rect.top, rect.right, rect.bottom)
    } else {
        val origin = IntArray(2)
        root.getLocationOnScreen(origin)
        IntRect(rect.left - origin[0], rect.top - origin[1], rect.right - origin[0], rect.bottom - origin[1])
    }
}

/**
 * Below the anchor at its start edge, [MenuGap] clear of it, moved to its end edge or above it when
 * the panel would leave the visible frame. Shadow room on each edge is capped to the space between
 * the panel and the visible frame so Android's `WindowManager` never clamps the popup window and
 * shifts the panel away from its anchor.
 */
internal class GlassMenuPosition(
    private val offset: DpOffset,
    private val maxRoom: Dp,
    private val density: Density,
    private val panelTopPx: Int? = null,
    private val bottomSlackPx: Int = 0,
    private val visibleBounds: (IntSize) -> IntRect = { IntRect(0, 0, it.width, it.height) },
    private val onProviderTop: ((Int) -> Unit)? = null,
    private val onOrigin: (TransformOrigin) -> Unit,
    private val onRoom: (MenuRoomPx) -> Unit = {},
) : PopupPositionProvider {
    /** Exact shadow room applied during the measurement that produced `popupContentSize`. */
    var appliedRoom: MenuRoomPx = MenuRoomPx.Zero
    private var requestedRoom: MenuRoomPx = MenuRoomPx.Zero

    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        with(density) {
            val maxPad = maxRoom.roundToPx()
            val margin = MenuMargin.roundToPx()
            val dx = offset.x.roundToPx()
            val dy = offset.y.roundToPx() + MenuGap.roundToPx()
            val applied = appliedRoom
            val width = (popupContentSize.width - applied.horizontal).coerceAtLeast(0)
            val height = (popupContentSize.height - applied.vertical).coerceAtLeast(0)
            val bounds = visibleBounds(windowSize)
            val marginX = margin.coerceAtMost(((bounds.width - width) / 2).coerceAtLeast(0))
            val minX = bounds.left + marginX
            val maxX = (bounds.right - marginX - width).coerceAtLeast(minX)
            val ltr = layoutDirection == LayoutDirection.Ltr
            val start = if (ltr) anchorBounds.left + dx else anchorBounds.right - width - dx
            val end = if (ltr) anchorBounds.right - width - dx else anchorBounds.left + dx
            val x = listOf(start, end).firstOrNull { it in minX..maxX } ?: start.coerceIn(minX, maxX)

            val marginY = margin.coerceAtMost(((bounds.height - height) / 2).coerceAtLeast(0))
            val minY = bounds.top + marginY
            val maxY = (bounds.bottom - marginY - height).coerceAtLeast(minY)
            val below = anchorBounds.bottom + dy
            val above = anchorBounds.top - dy - height
            val down = panelTopPx != null || below + height <= bounds.bottom - marginY || above < minY
            // A panel taller than the room below the anchor stays below it but moves up to the window's edge.
            // A nested panel sits at its parent row; [bottomSlackPx] returns room an inset parent window used.
            val y = if (panelTopPx != null) {
                val maxSubmenuY = (bounds.bottom - marginY - height + bottomSlackPx).coerceAtLeast(minY)
                panelTopPx.coerceIn(minY, maxSubmenuY)
            } else if (down) {
                below.coerceIn(minY, maxY)
            } else {
                above.coerceIn(minY, maxY)
            }
            onProviderTop?.invoke(y)

            val fitRoom = MenuRoomPx(
                left = (x - bounds.left).coerceIn(0, maxPad),
                top = (y - bounds.top).coerceIn(0, maxPad),
                right = (bounds.right - (x + width)).coerceIn(0, maxPad),
                bottom = (bounds.bottom - (y + height)).coerceIn(0, maxPad),
            )
            if (fitRoom != requestedRoom) {
                requestedRoom = fitRoom
                onRoom(fitRoom)
            }

            val pivotX = ((anchorBounds.center.x - x).toFloat() / width.coerceAtLeast(1)).coerceIn(0f, 1f)
            onOrigin(TransformOrigin(pivotX, if (down) 0f else 1f))
            return IntOffset(x - applied.left, y - applied.top)
        }
    }
}
