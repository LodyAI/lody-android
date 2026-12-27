package app.lody.android.designsystem

import android.graphics.Shader
import android.os.Build
import android.view.View
import android.view.WindowManager
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.MenuItemColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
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
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The app's dropdown menu, a drop-in for Material's `DropdownMenu` (same anchor: the caller's
 * parent). It is a glass panel in a popup over the page, sampling the screen's [LocalLodyBackdrop];
 * below API 33 the same popup draws the app's overlay surface instead.
 *
 * Motion is synced from `afk-surf/comma`'s `GlassMenuMorph` and `ActionMenu`:
 * - When opened from a compact glass control (<= 64 dp) on API 33+, the glass morphs out of the
 *   anchor capsule on staggered dual-axis springs (tall first, then wide 16 ms later) with cubic
 *   corner tightening and rows sharpening from blurred/oversized into place, then narrows and draws
 *   back into the anchor on close.
 * - For larger anchors, nested submenus (custom [enterScale]), or API < 33, the panel pops on a
 *   spring scale with `smoothOut` / `softInOut` fade.
 */
@Composable
fun LodyDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    shape: Shape = RoundedCornerShape(LodyRadius.xl),
    /** Scale the glass panel grows from when not morphing; nested menus use [MenuSubmenuEnterScale]. */
    enterScale: Float = MenuDefaultEnterScale,
    /** Legacy override for nested menus' exit fade pacing; top-level uses `comma`'s spring + fade. */
    scaleMillis: Int = LodyMotion.baseMillis,
    alphaMillis: Int = LodyMotion.menuEnterMillis,
    /** The panel content's scroll position, so a caller can reset it when the menu reopens. */
    scrollState: ScrollState? = null,
    /**
     * Starts the panel's top at its anchor's top plus [offset]'s vertical part, rather than below
     * the anchor: the conversation More menu covers its header, and a submenu starts at the row
     * that opened it. The shadow room above shrinks to the visible frame, so the window manager
     * never pushes the panel away from its top.
     */
    topAligned: Boolean = false,
    /** Whether compact glass anchors morph into the menu droplet (`comma` `GlassMenuMorph`). */
    morphFromAnchor: Boolean = enterScale == MenuDefaultEnterScale,
    /** Inner vertical/horizontal padding around the menu items inside the glass panel. */
    contentPadding: PaddingValues = PaddingValues(vertical = LodySpacing.sm),
    /** Minimum width of the glass panel. */
    minWidth: Dp = MenuMinWidth,
    /** Overlay fill laid over the panel's glass surface (0 keeps pure glass). */
    fillAlpha: Float = 0f,
    /**
     * Input-adjacent menus may pass `false` while the IME is open so the host window retains
     * editor focus. In non-focusable mode the menu mounts a transparent scrim popup beneath the
     * panel to block outside-tap pass-through to the host window and registers host-side Back
     * dismissal (`PRIORITY_OVERLAY` on API 33+ plus `BackHandler`); callers supporting pre-IME
     * Back on API < 33 should also attach [dismissOnPreImeBack] to a focus ancestor of the editor.
     */
    focusable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    var mounted by remember { mutableStateOf(expanded) }
    var latchedFocusable by remember { mutableStateOf(focusable) }
    if (expanded && !mounted) {
        mounted = true
        latchedFocusable = focusable
    }
    if (!mounted) return

    val expandedNow by rememberUpdatedState(expanded)
    val onDismissNow by rememberUpdatedState(onDismissRequest)
    val dismissIfExpanded = remember {
        {
            if (expandedNow) onDismissNow()
        }
    }

    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val anchorView = LocalView.current
    val morphMaxAnchorPx = with(density) { MenuMorphMaxAnchor.roundToPx() }
    val morphBlurMaxPx = with(density) { MenuMorphBlurDp.toPx() }
    val canMorph = morphFromAnchor && lodyGlassSupported
    val nestedMenu = enterScale != MenuDefaultEnterScale

    var origin by remember { mutableStateOf(TransformOrigin(0.5f, 0f)) }
    var targetRoom by remember(offset, density, anchorView, topAligned) { mutableStateOf(MenuRoomPx.Zero) }
    var anchorStart by remember { mutableStateOf<Rect?>(null) }
    var panelSize by remember { mutableStateOf(Size.Zero) }

    val position = remember(offset, density, anchorView, topAligned, morphMaxAnchorPx) {
        GlassMenuPosition(
            offset = offset,
            maxRoom = MenuRoom,
            density = density,
            topAligned = topAligned,
            maxMorphAnchorPx = morphMaxAnchorPx,
            visibleBounds = { visibleBoundsInAnchorSpace(anchorView, it) },
            onOrigin = { origin = it },
            onRoom = { targetRoom = it },
            onAnchorStart = { anchorStart = it },
        )
    }

    val morphWide = remember { Animatable(0f) }
    val morphTall = remember { Animatable(0f) }
    val popupScale = remember { Animatable(enterScale) }
    val popupAlpha = remember { Animatable(0f) }
    var morphActive by remember { mutableStateOf(false) }

    LaunchedEffect(expanded) {
        if (!lodyAnimationsEnabled()) {
            if (expanded) {
                morphActive = false
                morphWide.snapTo(1f)
                morphTall.snapTo(1f)
                popupScale.snapTo(1f)
                popupAlpha.snapTo(1f)
            } else {
                morphActive = false
                morphWide.snapTo(0f)
                morphTall.snapTo(0f)
                popupScale.snapTo(enterScale)
                popupAlpha.snapTo(0f)
                mounted = false
            }
            return@LaunchedEffect
        }
        if (expanded) {
            // Wait for the first frame commit so the initial glass shader draw does not eat the
            // opening spring frames (matching `comma` `GlassMenuMorph.open`).
            withFrameNanos { }
            val useMorph = canMorph && anchorStart != null
            morphActive = useMorph
            if (useMorph) {
                popupScale.snapTo(1f)
                popupAlpha.snapTo(1f)
                coroutineScope {
                    launch { morphTall.animateTo(1f, LodySpring.menuMorphOpenTall()) }
                    launch {
                        delay(MenuMorphSpreadDelayMillis)
                        morphWide.animateTo(1f, LodySpring.menuMorphOpenWide())
                    }
                }
            } else {
                morphWide.snapTo(1f)
                morphTall.snapTo(1f)
                val scaleSpec = if (nestedMenu) LodySpring.snappy<Float>() else LodySpring.scale<Float>()
                coroutineScope {
                    launch { popupScale.animateTo(1f, scaleSpec) }
                    launch { popupAlpha.animateTo(1f, tween(alphaMillis, easing = LodyMotion.smoothOut)) }
                }
            }
        } else {
            if (morphActive && anchorStart != null) {
                coroutineScope {
                    launch { morphWide.animateTo(MenuMorphCloseNarrow, LodySpring.menuMorphCloseWide()) }
                    launch {
                        delay(MenuMorphDrawDelayMillis)
                        morphTall.animateTo(0f, LodySpring.menuMorphCloseTall())
                    }
                }
                morphWide.snapTo(0f)
                morphTall.snapTo(0f)
                morphActive = false
                mounted = false
            } else {
                val exitFade = if (nestedMenu) scaleMillis.coerceAtMost(LodyMotion.baseMillis) else LodyMotion.menuExitMillis
                coroutineScope {
                    launch { popupScale.animateTo(enterScale, LodySpring.snappy()) }
                    launch { popupAlpha.animateTo(0f, tween(exitFade, easing = LodyMotion.softInOut)) }
                }
                mounted = false
            }
        }
    }

    if (!latchedFocusable) {
        BackHandler(enabled = expanded) {
            dismissIfExpanded()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            DisposableEffect(anchorView, expanded) {
                if (!expanded) return@DisposableEffect onDispose {}
                val dispatcher = anchorView.findOnBackInvokedDispatcher()
                    ?: return@DisposableEffect onDispose {}
                val callback = OnBackInvokedCallback { dismissIfExpanded() }
                dispatcher.registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_OVERLAY,
                    callback,
                )
                onDispose {
                    dispatcher.unregisterOnBackInvokedCallback(callback)
                }
            }
        }
        val scrimPosition = remember(anchorView) {
            object : PopupPositionProvider {
                override fun calculatePosition(
                    anchorBounds: IntRect,
                    windowSize: IntSize,
                    layoutDirection: LayoutDirection,
                    popupContentSize: IntSize,
                ): IntOffset {
                    val bounds = visibleBoundsInAnchorSpace(anchorView, windowSize)
                    return IntOffset(bounds.left, bounds.top)
                }
            }
        }
        // Mounted before the panel popup so it sits strictly beneath the menu in WindowManager
        // order and absorbs host-area taps without stealing focus from the IME.
        Popup(
            popupPositionProvider = scrimPosition,
            onDismissRequest = null,
            properties = PopupProperties(
                focusable = false,
                dismissOnBackPress = false,
                dismissOnClickOutside = false,
                clippingEnabled = true,
            ),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .testTag("lody-dropdown-dismiss-scrim")
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            dismissIfExpanded()
                        }
                    },
            )
        }
    }

    Popup(popupPositionProvider = position, onDismissRequest = dismissIfExpanded, properties = PopupProperties(focusable = latchedFocusable)) {
        val panelScroll = scrollState ?: rememberScrollState()
        val clipPath = remember { Path() }
        val blurCache = remember { MorphBlurCache() }

        val targetCornerPx = remember(shape, panelSize, layoutDirection, density) {
            if (panelSize.minDimension <= 0f) {
                with(density) { LodyRadius.xl.toPx() }
            } else {
                when (val outline = shape.createOutline(panelSize, layoutDirection, density)) {
                    is Outline.Rounded -> outline.roundRect.topLeftCornerRadius.x
                    is Outline.Rectangle -> 0f
                    is Outline.Generic -> with(density) { LodyRadius.xl.toPx() }
                }
            }
        }

        val currentMorphRect: () -> Rect = {
            val start = anchorStart
            val end = Rect(Offset.Zero, panelSize)
            if (morphActive && start != null && panelSize.minDimension > 0f) {
                glassMenuMorphRect(start, end, morphWide.value, morphTall.value)
            } else {
                end
            }
        }
        val currentMorphCorner: () -> Float = {
            val rect = currentMorphRect()
            if (morphActive && anchorStart != null) {
                glassMenuMorphCorner(rect, targetCornerPx, morphWide.value)
            } else {
                targetCornerPx.coerceAtMost(rect.minDimension / 2f)
            }
        }

        val useDynamicGlass = canMorph && morphActive && anchorStart != null

        Layout(
            modifier = Modifier.pointerInput(Unit) { detectTapGestures { dismissIfExpanded() } },
            content = {
                // The caller's size first, as on Material's menu: an inner limit would centre a narrower panel in it.
                Box(
                    modifier = Modifier
                        .graphicsLayer {
                            if (morphActive && anchorStart != null) {
                                scaleX = 1f
                                scaleY = 1f
                                alpha = if (!expanded) {
                                    (morphTall.value / MenuMorphHandover).coerceIn(0f, 1f)
                                } else {
                                    1f
                                }
                            } else {
                                scaleX = popupScale.value
                                scaleY = popupScale.value
                                alpha = popupAlpha.value
                                transformOrigin = origin
                            }
                        }
                        .then(modifier)
                        .widthIn(min = minWidth)
                        .lodyFloatingSurface(
                            shape = shape,
                            fillAlpha = fillAlpha,
                            bounds = if (useDynamicGlass) currentMorphRect else null,
                            cornerRadiusPx = if (useDynamicGlass) currentMorphCorner else null,
                        )
                        .pointerInput(Unit) { detectTapGestures { } },
                    propagateMinConstraints = true,
                ) {
                    Column(
                        Modifier
                            .drawWithContent {
                                if (useDynamicGlass) {
                                    val rect = currentMorphRect()
                                    val corner = currentMorphCorner()
                                    clipPath.reset()
                                    clipPath.addRoundRect(RoundRect(rect, CornerRadius(corner, corner)))
                                    clipPath(clipPath) {
                                        this@drawWithContent.drawContent()
                                    }
                                } else {
                                    drawContent()
                                }
                            }
                            .graphicsLayer {
                                if (useDynamicGlass) {
                                    val w = morphWide.value
                                    val away = w.coerceIn(0f, 1f)
                                    val rise = if (!expanded) {
                                        (away - MenuMorphRowsGone) / (1f - MenuMorphRowsGone)
                                    } else {
                                        (away - MenuMorphRowsFrom) / (1f - MenuMorphRowsFrom)
                                    }
                                    alpha = rise.coerceIn(0f, 1f)
                                    val rowScale = (1f + MenuMorphRowsGrowth * (1f - w)).coerceAtLeast(0.5f)
                                    scaleX = rowScale
                                    scaleY = rowScale
                                    renderEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                        blurCache.forRadius(morphBlurMaxPx * (1f - away))
                                    } else {
                                        null
                                    }
                                } else {
                                    alpha = 1f
                                    scaleX = 1f
                                    scaleY = 1f
                                    renderEffect = null
                                }
                            }
                            .verticalScroll(panelScroll)
                            .padding(contentPadding)
                            .width(IntrinsicSize.Max),
                    ) {
                        content()
                    }
                }
            },
        ) { measurables, constraints ->
            val current = targetRoom
            val maxWidth = if (constraints.hasBoundedWidth) (constraints.maxWidth - current.horizontal).coerceAtLeast(0) else constraints.maxWidth
            val maxHeight = if (constraints.hasBoundedHeight) (constraints.maxHeight - current.vertical).coerceAtLeast(0) else constraints.maxHeight
            val panel = measurables.single().measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = maxWidth, maxHeight = maxHeight))
            val measuredSize = Size(panel.width.toFloat(), panel.height.toFloat())
            if (panelSize != measuredSize) panelSize = measuredSize
            position.appliedRoom = current
            layout(panel.width + current.horizontal, panel.height + current.vertical) {
                panel.place(current.left, current.top)
            }
        }
    }
}

/**
 * Intercepts Back key presses before the IME consumes them on API < 33 (and whenever predictive
 * back is disabled), allowing a non-focusable menu to dismiss without hiding the soft keyboard.
 * Attach this to a Compose focus ancestor of the active text field.
 */
@Composable
fun Modifier.dismissOnPreImeBack(
    enabled: Boolean,
    onDismiss: () -> Unit,
): Modifier {
    val enabledNow by rememberUpdatedState(enabled)
    val onDismissNow by rememberUpdatedState(onDismiss)
    val pendingDown = remember { booleanArrayOf(false) }
    LaunchedEffect(enabled) {
        if (!enabled) pendingDown[0] = false
    }
    return this.onPreInterceptKeyBeforeSoftKeyboard { event ->
        if (!enabledNow || event.key != Key.Back) return@onPreInterceptKeyBeforeSoftKeyboard false
        when (event.type) {
            KeyEventType.KeyDown -> {
                if (event.nativeKeyEvent.repeatCount == 0) pendingDown[0] = true
                true
            }
            KeyEventType.KeyUp -> {
                val shouldDismiss = pendingDown[0] && !event.nativeKeyEvent.isCanceled
                pendingDown[0] = false
                if (shouldDismiss) onDismissNow()
                true
            }
            else -> false
        }
    }
}

/** Caches quantized blur RenderEffects during a menu morph so unchanged blur steps reuse the object. */
private class MorphBlurCache {
    private var lastPx = -1
    private var lastEffect: RenderEffect? = null

    fun forRadius(radiusPx: Float): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val quantized = if (radiusPx >= 1f) radiusPx.roundToInt() else 0
        if (quantized == lastPx) return lastEffect
        lastPx = quantized
        lastEffect = if (quantized >= 1) {
            android.graphics.RenderEffect
                .createBlurEffect(quantized.toFloat(), quantized.toFloat(), Shader.TileMode.DECAL)
                .asComposeRenderEffect()
        } else {
            null
        }
        return lastEffect
    }
}

/**
 * Interpolates a morphing menu's bounds between [start] and [end] with independent horizontal
 * ([wide]) and vertical ([tall]) spring progress (`comma` `glassMorphRect`), clamped to [end].
 */
internal fun glassMenuMorphRect(start: Rect, end: Rect, wide: Float, tall: Float): Rect {
    val left = (start.left + (end.left - start.left) * wide).coerceIn(end.left, end.right)
    val right = (start.right + (end.right - start.right) * wide).coerceIn(left, end.right)
    val top = (start.top + (end.top - start.top) * tall).coerceIn(end.top, end.bottom)
    val bottom = (start.bottom + (end.bottom - start.bottom) * tall).coerceIn(top, end.bottom)
    return Rect(left, top, right, bottom)
}

/**
 * Cubic corner radius easing for a morphing glass menu (`comma` `GlassMenuMorph`): stays capsule-
 * round through most of the spread and tightens into [targetRadiusPx] at the end.
 */
internal fun glassMenuMorphCorner(rect: Rect, targetRadiusPx: Float, wide: Float): Float {
    val away = wide.coerceIn(0f, 1f)
    val round = min(rect.width, rect.height) / 2f
    return (round + (targetRadiusPx - round) * away * away * away).coerceIn(0f, round)
}

/**
 * Computes a compact anchor's starting rect in the menu panel's own coordinates, or null when the
 * anchor is larger than a compact glass control and should use the plain spring popup instead.
 */
internal fun glassMenuMorphAnchorStart(
    anchorBounds: IntRect,
    panelLeft: Int,
    panelTop: Int,
    panelWidth: Int,
    panelHeight: Int,
    maxAnchorPx: Int,
): Rect? {
    if (panelWidth <= 0 || panelHeight <= 0) return null
    if (anchorBounds.width <= 0 || anchorBounds.height <= 0) return null
    if (anchorBounds.width > maxAnchorPx || anchorBounds.height > maxAnchorPx) return null
    if (anchorBounds.width > panelWidth || anchorBounds.height > panelHeight) return null
    val w = anchorBounds.width.toFloat()
    val h = anchorBounds.height.toFloat()
    val left = (anchorBounds.left - panelLeft).toFloat().coerceIn(0f, (panelWidth - w).coerceAtLeast(0f))
    val top = (anchorBounds.top - panelTop).toFloat().coerceIn(0f, (panelHeight - h).coerceAtLeast(0f))
    return Rect(left, top, left + w, top + h)
}

internal val MenuRoom = 28.dp
private val MenuMinWidth = 112.dp
/** Between the anchor and the panel, above or below it. */
internal val MenuGap = 8.dp
internal val MenuMargin = 8.dp
/** Default pop scale when a menu is not morphing from a compact glass anchor (`comma` `ActionMenu`). */
private const val MenuDefaultEnterScale = 0.9f
private val MenuMorphMaxAnchor = 64.dp
private val MenuMorphBlurDp = 8.dp
private const val MenuMorphRowsFrom = 0.2f
private const val MenuMorphRowsGone = 0.7f
private const val MenuMorphRowsGrowth = 0.6f
private const val MenuMorphSpreadDelayMillis = 16L
private const val MenuMorphDrawDelayMillis = 20L
private const val MenuMorphCloseNarrow = -0.12f
private const val MenuMorphHandover = 0.12f

/** A menu row's glyph, sized for a native `UIMenu` image rather than a toolbar icon. */
private val MenuIconSize = 20.dp

/** A menu row's height; a native `UIMenu` row is shorter than Material's 48dp list item. */
internal val LodyMenuItemHeight = 44.dp

/**
 * Menu item colors matching iOS `UIMenu` and `afk-surf/comma`'s `ActionMenu`: icons share the
 * primary label ink instead of Material 3's muted `onSurfaceVariant` grey.
 */
@Composable
fun lodyMenuItemColors(): MenuItemColors = lodyMenuItemColors(LodyTheme.colors)

internal fun lodyMenuItemColors(colors: LodyColors): MenuItemColors = MenuItemColors(
    textColor = colors.textPrimary,
    leadingIconColor = colors.textPrimary,
    trailingIconColor = colors.textPrimary,
    disabledTextColor = colors.textDisabled,
    disabledLeadingIconColor = colors.iconDisabled,
    disabledTrailingIconColor = colors.iconDisabled,
)

/**
 * The app's dropdown menu item, a drop-in for Material's `DropdownMenuItem`: uses primary ink for
 * leading/trailing icons (matching `afk-surf/comma`'s `ActionMenu` and iOS `UIMenu`) and paints
 * the theme's flat pressed-ink highlight instead of Material's expanding dark ripple.
 */
@Composable
fun LodyDropdownMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    enabled: Boolean = true,
    colors: MenuItemColors = lodyMenuItemColors(),
    contentPadding: PaddingValues = MenuDefaults.DropdownMenuItemContentPadding,
    interactionSource: MutableInteractionSource? = null,
) {
    val resolvedInteraction = interactionSource ?: remember { MutableInteractionSource() }
    DropdownMenuItem(
        text = text,
        onClick = onClick,
        modifier = modifier.indication(resolvedInteraction, LocalIndication.current),
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        enabled = enabled,
        colors = colors,
        contentPadding = contentPadding,
        interactionSource = resolvedInteraction,
    )
}

/**
 * A menu row's icon as iOS draws it in a `UIMenu`: a 20dp glyph in the row's label colour, where
 * Material's default would be a larger glyph in the muted `onSurfaceVariant` grey.
 */
@Composable
fun LodyMenuIcon(
    image: ImageVector,
    contentDescription: String? = null,
    tint: Color = LodyTheme.colors.textPrimary,
) {
    Icon(image, contentDescription, Modifier.size(MenuIconSize), tint = tint)
}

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
 * the panel would leave the visible frame; with [topAligned] the panel starts at the anchor's top
 * plus the offset's vertical part instead, covering what the anchor sits on (a submenu starts at
 * the row that opened it). Shadow room on each edge is capped to the space between the panel and
 * the visible frame so Android's `WindowManager` never clamps the popup window and shifts the panel
 * away from its anchor.
 */
internal class GlassMenuPosition(
    private val offset: DpOffset,
    private val maxRoom: Dp,
    private val density: Density,
    private val topAligned: Boolean = false,
    private val maxMorphAnchorPx: Int = 0,
    private val visibleBounds: (IntSize) -> IntRect = { IntRect(0, 0, it.width, it.height) },
    private val onOrigin: (TransformOrigin) -> Unit,
    private val onRoom: (MenuRoomPx) -> Unit = {},
    private val onAnchorStart: (Rect?) -> Unit = {},
) : PopupPositionProvider {
    /** Exact shadow room applied during the measurement that produced `popupContentSize`. */
    var appliedRoom: MenuRoomPx = MenuRoomPx.Zero
    private var requestedRoom: MenuRoomPx = MenuRoomPx.Zero
    private var reportedAnchorStart: Rect? = null
    private var anchorStartReported = false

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
            val down = topAligned || below + height <= bounds.bottom - marginY || above < minY
            // A panel taller than the room below the anchor stays below it but moves up to the window's edge.
            val y = if (topAligned) {
                // The menu covers its header, as the conversation More menu does on iOS; a
                // submenu's offset drops its top to the row that opened it.
                (anchorBounds.top + offset.y.roundToPx()).coerceIn(minY, maxY)
            } else if (down) {
                below.coerceIn(minY, maxY)
            } else {
                above.coerceIn(minY, maxY)
            }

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
            if (maxMorphAnchorPx > 0) {
                val startRect = glassMenuMorphAnchorStart(anchorBounds, x, y, width, height, maxMorphAnchorPx)
                if (!anchorStartReported || startRect != reportedAnchorStart) {
                    anchorStartReported = true
                    reportedAnchorStart = startRect
                    onAnchorStart(startRect)
                }
            }
            return IntOffset(x - applied.left, y - applied.top)
        }
    }
}
