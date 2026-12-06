package app.lody.android.home

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowMetricsCalculator
import app.lody.android.designsystem.LodyBreakpoint

/**
 * Window presentation modes adapted from iOS `LodyHomeLayout` (`compact`, `tall`, `wide`, `book`)
 * plus Android's horizontal-hinge `Tabletop` posture. Unlike iOS (which uses `tall` for all
 * regular portrait windows), Android promotes `>=680dp` unfolded foldables to `Wide` so inner
 * square/portrait foldable displays keep a persistent collapsible sidebar beside the active chat.
 */
enum class HomeLayoutMode {
    /** Single-pane navigation stack: cover screen, standard phones, or compact-height windows. */
    Compact,
    /** Narrow regular portrait (`600..679dp` and `width < height`): full-width detail + overlay drawer. */
    Tall,
    /** Unfolded foldable, tablet, or wide window: persistent collapsible sidebar beside detail. */
    Wide,
    /** Half-opened vertical hinge (`FoldingFeature.Orientation.VERTICAL`): two panes aligned across the fold. */
    Book,
    /** Half-opened horizontal hinge (`FoldingFeature.Orientation.HORIZONTAL`): transcript above, composer below. */
    Tabletop,
}

enum class HingeOrientation { Vertical, Horizontal }

/** Pure display-independent snapshot of a Jetpack WindowManager [FoldingFeature]. */
data class HingeFeature(
    val orientation: HingeOrientation,
    val isSeparating: Boolean,
    val isHalfOpened: Boolean,
    val occludesContent: Boolean,
    val leftDp: Dp,
    val topDp: Dp,
    val rightDp: Dp,
    val bottomDp: Dp,
) {
    val widthDp: Dp get() = (rightDp - leftDp).coerceAtLeast(0.dp)
    val heightDp: Dp get() = (bottomDp - topDp).coerceAtLeast(0.dp)
}

/** Resolved layout metrics for the current window dimensions and foldable hinge state. */
data class AdaptiveHomeLayout(
    val mode: HomeLayoutMode,
    val widthDp: Dp,
    val heightDp: Dp,
    val sidebarWidthDp: Dp = 0.dp,
    val hingeLeadingDp: Dp = 0.dp,
    val hingeGapDp: Dp = 0.dp,
) {
    val isCompact: Boolean get() = mode == HomeLayoutMode.Compact
    val isTall: Boolean get() = mode == HomeLayoutMode.Tall
    val isWide: Boolean get() = mode == HomeLayoutMode.Wide
    val isBook: Boolean get() = mode == HomeLayoutMode.Book
    val isTabletop: Boolean get() = mode == HomeLayoutMode.Tabletop

    /** Multi-pane or overlay-drawer regular shell (everything except Compact phone and Tabletop). */
    val isRegular: Boolean get() = mode == HomeLayoutMode.Tall || mode == HomeLayoutMode.Wide || mode == HomeLayoutMode.Book

    /** Two panes sit side by side by default (`Wide` and `Book`). */
    val showsSideBySide: Boolean get() = mode == HomeLayoutMode.Wide || mode == HomeLayoutMode.Book

    companion object {
        val MinRegularHeight: Dp = 480.dp
        val WidePortraitThreshold: Dp = 680.dp
        val MinBookPaneWidth: Dp = 280.dp
        val MinTabletopPaneHeight: Dp = 200.dp
        val FoldableSidebarWidth: Dp = 288.dp
        val TabletSidebarWidth: Dp = 320.dp
        val TabletSidebarThreshold: Dp = 800.dp
        val OverlayDrawerWidth: Dp = 312.dp
    }
}

/**
 * Pure layout classifier for the current window size and foldable hinge (see [HomeLayoutMode]):
 * - Vertical separating hinge with two usable halves (`>= 280dp`) -> [HomeLayoutMode.Book]
 * - Horizontal separating hinge with two usable halves (`>= 200dp`) -> [HomeLayoutMode.Tabletop]
 * - Narrow width (`< 600dp`) or compact height (`< 480dp`) -> [HomeLayoutMode.Compact]
 * - Narrow portrait regular (`600..679dp`, `width < height`) -> [HomeLayoutMode.Tall]
 * - Unfolded portrait (`>= 680dp`), landscape regular (`>= 600dp`), or tablet -> [HomeLayoutMode.Wide]
 */
fun resolveAdaptiveHomeLayout(
    widthDp: Dp,
    heightDp: Dp,
    hinge: HingeFeature? = null,
): AdaptiveHomeLayout {
    if (widthDp <= 0.dp || heightDp <= 0.dp) {
        return AdaptiveHomeLayout(HomeLayoutMode.Compact, widthDp.coerceAtLeast(0.dp), heightDp.coerceAtLeast(0.dp))
    }

    if (hinge != null && hinge.isSeparating) {
        when (hinge.orientation) {
            HingeOrientation.Vertical -> {
                val leftPane = hinge.leftDp
                val rightPane = widthDp - hinge.rightDp
                if (heightDp >= AdaptiveHomeLayout.MinRegularHeight &&
                    leftPane >= AdaptiveHomeLayout.MinBookPaneWidth &&
                    rightPane >= AdaptiveHomeLayout.MinBookPaneWidth
                ) {
                    return AdaptiveHomeLayout(
                        mode = HomeLayoutMode.Book,
                        widthDp = widthDp,
                        heightDp = heightDp,
                        sidebarWidthDp = leftPane,
                        hingeLeadingDp = leftPane,
                        hingeGapDp = hinge.widthDp,
                    )
                }
            }
            HingeOrientation.Horizontal -> {
                val topPane = hinge.topDp
                val bottomPane = heightDp - hinge.bottomDp
                if (topPane >= AdaptiveHomeLayout.MinTabletopPaneHeight &&
                    bottomPane >= AdaptiveHomeLayout.MinTabletopPaneHeight
                ) {
                    return AdaptiveHomeLayout(
                        mode = HomeLayoutMode.Tabletop,
                        widthDp = widthDp,
                        heightDp = heightDp,
                        hingeLeadingDp = topPane,
                        hingeGapDp = hinge.heightDp,
                    )
                }
            }
        }
    }

    if (widthDp < LodyBreakpoint.medium || heightDp < AdaptiveHomeLayout.MinRegularHeight) {
        return AdaptiveHomeLayout(HomeLayoutMode.Compact, widthDp, heightDp)
    }

    if (widthDp < AdaptiveHomeLayout.WidePortraitThreshold && widthDp < heightDp) {
        return AdaptiveHomeLayout(
            mode = HomeLayoutMode.Tall,
            widthDp = widthDp,
            heightDp = heightDp,
            sidebarWidthDp = AdaptiveHomeLayout.OverlayDrawerWidth,
        )
    }

    val sidebarWidth = if (widthDp >= AdaptiveHomeLayout.TabletSidebarThreshold) {
        AdaptiveHomeLayout.TabletSidebarWidth
    } else {
        AdaptiveHomeLayout.FoldableSidebarWidth
    }
    return AdaptiveHomeLayout(
        mode = HomeLayoutMode.Wide,
        widthDp = widthDp,
        heightDp = heightDp,
        sidebarWidthDp = sidebarWidth,
    )
}

internal fun FoldingFeature.toHingeFeature(density: Density): HingeFeature = with(density) {
    HingeFeature(
        orientation = if (orientation == FoldingFeature.Orientation.VERTICAL) {
            HingeOrientation.Vertical
        } else {
            HingeOrientation.Horizontal
        },
        isSeparating = isSeparating,
        isHalfOpened = state == FoldingFeature.State.HALF_OPENED,
        occludesContent = occlusionType == FoldingFeature.OcclusionType.FULL,
        leftDp = bounds.left.toDp(),
        topDp = bounds.top.toDp(),
        rightDp = bounds.right.toDp(),
        bottomDp = bounds.bottom.toDp(),
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Observes window bounds and Jetpack WindowManager [FoldingFeature] postures reactively. Hosts
 * declare size `configChanges` (see `HomeActivity` in the manifest) so folding, unfolding and
 * resizing recompose in place instead of recreating the Activity.
 */
@Composable
fun rememberAdaptiveHomeLayout(): AdaptiveHomeLayout {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val density = LocalDensity.current
    val windowInfo = LocalWindowInfo.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var detectedHinge by remember(activity) { mutableStateOf<HingeFeature?>(null) }
    LaunchedEffect(activity, lifecycleOwner, density) {
        if (activity == null) return@LaunchedEffect
        val tracker = WindowInfoTracker.getOrCreate(activity)
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            tracker.windowLayoutInfo(activity).collect { info ->
                val feature = info.displayFeatures
                    .filterIsInstance<FoldingFeature>()
                    .firstOrNull { it.isSeparating }
                detectedHinge = feature?.toHingeFeature(density)
            }
        }
    }

    val containerSize = windowInfo.containerSize
    val fallbackBounds = if (containerSize.width <= 0 || containerSize.height <= 0) {
        activity?.let { WindowMetricsCalculator.getOrCreate().computeCurrentWindowMetrics(it).bounds }
    } else null
    val widthPx = if (containerSize.width > 0) containerSize.width else (fallbackBounds?.width() ?: 0)
    val heightPx = if (containerSize.height > 0) containerSize.height else (fallbackBounds?.height() ?: 0)
    val widthDp = with(density) { widthPx.toDp() }
    val heightDp = with(density) { heightPx.toDp() }

    val hinge = detectedHinge
    return remember(widthDp, heightDp, hinge) {
        resolveAdaptiveHomeLayout(widthDp, heightDp, hinge)
    }
}
