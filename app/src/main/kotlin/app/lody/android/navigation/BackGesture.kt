package app.lody.android.navigation

import android.os.Build
import android.view.RoundedCorner
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventHandler
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import app.lody.android.designsystem.LodyMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * Telegram's back motion (13.4.0 `ActionBarLayout`), as numbers. Pure so it can be unit tested.
 *
 * - System back gesture: the leaving page shrinks into a card (up to [SHIFT_DP], scale 0.9) and only
 *   slides off after release, 380 ms (cancel 320 ms), ease-out quint.
 * - Swipe anywhere on the page: the page follows the finger 1:1; a third of the width or a fling goes back.
 */
internal object BackMotion {
    const val THRESHOLD = 0.015f
    const val SHIFT_DP = 56f
    const val PIVOT_DP = 82f
    const val FALLBACK_CORNER_DP = 28f
    const val MIN_EDGE_DP = 24f
    /** Physical px/s, not density scaled, as Telegram. */
    const val FLING = 3500f
    const val SLOP_CM = 0.4f

    val STANDARD_DECELERATE = CubicBezierEasing(0f, 0f, 0f, 1f)
    val EASE_OUT_QUINT = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
    val ACCELERATE_DECELERATE = Easing { (cos((it + 1) * PI) / 2.0 + 0.5).toFloat() }

    /** System progress → page shift: wait out the 1.5 % threshold, then grow to [shift] by standard decelerate. */
    fun systemShift(progress: Float, shift: Float): Float =
        shift * STANDARD_DECELERATE.transform(restart(progress))

    private fun restart(progress: Float): Float = (max(0f, progress - THRESHOLD) / (1f - THRESHOLD)).coerceIn(0f, 1f)

    fun scale(inner: Float, shift: Float): Float = 1f - 0.1f * (inner / shift).coerceIn(0f, 1f)

    /** The card does not move while it shrinks: drawing subtracts the part of [inner] spent on the shrink. */
    fun systemTranslation(t: Float, inner: Float, shift: Float): Float = max(0f, t - inner.coerceIn(0f, shift))

    fun dim(inner: Float, width: Float): Float = 120f / 255f * ((width - inner) / width).coerceIn(0f, 0.8f)

    fun releaseMillis(back: Boolean, from: Float, width: Float, predictive: Boolean): Int =
        if (back) max(200f / width * abs(width - from), if (predictive) 380f else 50f).toInt()
        else max(320f / width * from, if (predictive) 320f else 120f).toInt()

    /** Released after the swipe started: far enough or fast enough goes back. */
    fun swipeGoesBack(dragged: Float, width: Float, vx: Float, vy: Float): Boolean =
        dragged >= width / 3f || (vx >= FLING && abs(vx) >= abs(vy))

    /** Released before the swipe started: a fast horizontal fling still starts it and goes back. */
    fun flingStarts(vx: Float, vy: Float): Boolean = vx >= FLING && vx > abs(vy)

    /** Starts once the finger moved [slop] to the right and three times more sideways than up or down. */
    fun swipeStarts(dx: Float, dy: Float, slop: Float): Boolean = dx >= slop && dx / 3f > abs(dy)

    enum class BackHandoffDecision { Pending, Claim, Yield }

    /**
     * Pure handoff decision for [handoffBackSwipeAtLeadingEdge] in `PointerEventPass.Initial`:
     * yields permanently if the finger moves vertically or toward the next page, and claims
     * once the finger moves in the back direction past [handoffSlop].
     */
    fun evaluateBackHandoff(
        eligible: Boolean,
        dx: Float,
        dy: Float,
        handoffSlop: Float,
        isRtl: Boolean,
    ): BackHandoffDecision {
        if (!eligible || isRtl) return BackHandoffDecision.Yield
        if (dx <= -handoffSlop && abs(dx) > abs(dy)) return BackHandoffDecision.Yield
        if (abs(dy) >= handoffSlop && abs(dy) >= abs(dx)) return BackHandoffDecision.Yield
        if (swipeStarts(dx, dy, handoffSlop)) return BackHandoffDecision.Claim
        return BackHandoffDecision.Pending
    }

    /** Uses the smaller of back slop and platform touch slop so handoff claims before child draggables. */
    fun handoffSlopPx(backSlop: Float, touchSlop: Float): Float = min(backSlop, touchSlop)
}

internal class BackSwipeHandoff {
    private var claimedPointerId: PointerId? = null

    fun claim(pointerId: PointerId) {
        claimedPointerId = pointerId
    }

    fun release(pointerId: PointerId) {
        if (claimedPointerId == pointerId) claimedPointerId = null
    }

    fun isClaimed(pointerId: PointerId): Boolean = claimedPointerId == pointerId
}

private val LocalBackSwipeHandoff = staticCompositionLocalOf<BackSwipeHandoff?> { null }

/**
 * Takes the back gesture and the swipe on a page, draws the leaving page off by itself and only then pops.
 * Pages read [translation] and friends through [backPreview]; [BackGestureContent] keeps both pages composed.
 */
@Stable
class BackGesture internal constructor(
    private val scope: CoroutineScope,
    private val swipeInput: DirectNavigationEventInput,
    private val density: Float,
) {
    internal enum class Phase { Idle, Under, Leaving, Settling }

    internal var phase by mutableStateOf(Phase.Idle); private set
    internal var onPage = false; private set
    internal var fromLeft = true; private set
    internal var touchY = Float.NaN; private set
    // State: the drawing layers must redraw when these change.
    internal var leaving by mutableStateOf<Any?>(null); private set
    internal var arriving by mutableStateOf<Any?>(null); private set
    /** Set once the leaving page is off screen and [pop] ran; [BackGestureContent] then snaps and settles. */
    internal var popped by mutableStateOf(false); private set

    internal var pages: () -> Pair<Any, Any>? = { null }
    internal var pop: () -> Unit = {}
    internal var width: () -> Float = { 1f }

    private var translation by mutableFloatStateOf(0f)
    private val after = Animatable(0f)
    private var afterFrom = 0f
    private var afterTo = 0f
    private var innerTo = 0f
    private var running: Job? = null
    private var waiting: Job? = null
    /**
     * False while the arriving page is being composed again: its first frames take 40–60 ms (measured on
     * a 120 Hz phone), and a page moving meanwhile shows an empty dim underneath. The leaving page holds
     * still until the frames are back under budget, then catches up with the finger.
     */
    private var ready by mutableStateOf(true)
    private var startX = 0f
    private var swiping = false
    private val shift get() = BackMotion.SHIFT_DP * density

    internal val active get() = phase != Phase.Idle

    /** Registered on the app's dispatcher before the pages, so a page's own BackHandler still comes first. */
    internal val handler = object : NavigationEventHandler<Info>(Info, false) {
        override fun onBackStarted(event: NavigationEvent) = start(page = swiping, event)
        override fun onBackProgressed(event: NavigationEvent) = move(event)
        override fun onBackCompleted() {
            when {
                phase == Phase.Under && !onPage -> release(back = true)
                // The back key: no gesture came first, pop with the ordinary transition.
                phase == Phase.Idle -> pop()
            }
        }
        override fun onBackCancelled() { if (phase == Phase.Under && !onPage) release(back = false) }
    }

    // The page swipe goes through the app's dispatcher too, so the page's own back handling still comes first.
    internal fun swipeStart(event: NavigationEvent) { swiping = true; swipeInput.backStarted(event); swiping = false }
    internal fun swipeMove(event: NavigationEvent) = swipeInput.backProgressed(event)
    internal fun swipeEnd(back: Boolean) {
        val ours = phase == Phase.Under && onPage
        if (back) swipeInput.backCompleted() else swipeInput.backCancelled()
        if (ours) release(back)
    }

    private fun start(page: Boolean, event: NavigationEvent) {
        // A release still running owns the pages until it pops or settles.
        if (active) return
        val moved = pages()
        onPage = page
        fromLeft = page || event.swipeEdge != NavigationEvent.EDGE_RIGHT
        touchY = event.touchY
        startX = event.touchX
        translation = 0f
        leaving = moved?.first
        arriving = moved?.second
        phase = Phase.Under
        waiting?.cancel()
        ready = moved == null
        if (!ready) waiting = scope.launch {
            val first = withFrameNanos { it }
            var last = first
            while (true) {
                val now = withFrameNanos { it }
                if (now - last < SETTLED_FRAME_NANOS || now - first > MAX_WAIT_NANOS) break
                last = now
            }
            ready = true
        }
    }

    private fun move(event: NavigationEvent) {
        if (phase != Phase.Under) return
        translation = if (onPage) max(0f, event.touchX - startX) else BackMotion.systemShift(event.progress, shift)
    }

    private fun release(back: Boolean) {
        if (phase != Phase.Under) return
        waiting?.cancel()
        ready = true
        if (leaving == null) {
            reset()
            if (back) pop()
            return
        }
        // UNDISPATCHED: the start value is in place this frame.
        running = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val from = translation
            val w = width()
            val predictive = !onPage
            val to = if (back) w + if (predictive) shift else 0f else 0f
            afterFrom = from
            afterTo = to
            innerTo = if (back) w else 0f
            phase = if (back) Phase.Leaving else Phase.Settling
            try {
                after.snapTo(from)
                after.animateTo(to, tween(
                    BackMotion.releaseMillis(back, from, w, predictive),
                    easing = if (predictive) BackMotion.EASE_OUT_QUINT else BackMotion.ACCELERATE_DECELERATE,
                ))
            } finally {
                translation = after.value
                if (back) {
                    // The page is off screen: only now let the route change.
                    pop()
                    popped = true
                } else reset()
            }
        }
    }

    /** Called by [BackGestureContent] once the popped page left composition. */
    internal fun settled() = reset()

    private fun reset() {
        phase = Phase.Idle
        leaving = null
        arriving = null
        popped = false
    }

    /** The page's own shift (Telegram's `containerView` translation). */
    internal fun translation() = when (phase) {
        Phase.Idle -> 0f
        Phase.Under -> if (ready) translation else 0f
        else -> after.value
    }

    /**
     * Telegram's innerTranslationX: equal to the shift during the gesture; after release the same curve,
     * but ending at the width, so the dim under a leaving card stays until the last frame.
     */
    internal fun inner() = when (phase) {
        Phase.Idle, Phase.Under -> translation()
        else -> if (afterTo == afterFrom) innerTo
        else afterFrom + (after.value - afterFrom) * (innerTo - afterFrom) / (afterTo - afterFrom)
    }

    /** Scale and horizontal shift of the leaving page. */
    internal fun drawn(t: Float, inner: Float): Pair<Float, Float> =
        if (onPage) 1f to t
        else BackMotion.scale(inner, shift) to BackMotion.systemTranslation(t, inner, shift)

    internal object Info : NavigationEventInfo()

    private companion object {
        const val SETTLED_FRAME_NANOS = 20_000_000L
        const val MAX_WAIT_NANOS = 200_000_000L
    }
}

/** Longer than any release animation; the transition is only ever seeked to 0 while held. */
private const val HOLD_MS = 1500

/** Keeps both pages as they are while the gesture holds them, the arriving one underneath; the pages draw themselves. */
private fun <T> AnimatedContentTransitionScope<T>.hold(): ContentTransform =
    (fadeIn(tween(HOLD_MS, easing = LinearEasing), initialAlpha = 1f) togetherWith
        fadeOut(tween(HOLD_MS, easing = LinearEasing), targetAlpha = 1f))
        .apply { targetContentZIndex = -1f }
        .using(null)

/**
 * A back gesture on the app's dispatcher. Call it before composing the pages: their own BackHandlers
 * register later and so come first. [pages] names the leaving and the arriving page, null when there is
 * nothing to go back to; [onBack] pops.
 */
@Composable
fun rememberBackGesture(enabled: Boolean, pages: () -> Pair<Any, Any>?, onBack: () -> Unit): BackGesture {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val width by rememberUpdatedState(LocalWindowInfo.current.containerSize.width.toFloat())
    val dispatcher = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
    val swipeInput = remember { DirectNavigationEventInput() }
    val gesture = remember(density) { BackGesture(scope, swipeInput, density) }
    val pagesNow by rememberUpdatedState(pages)
    val onBackNow by rememberUpdatedState(onBack)
    gesture.pages = { pagesNow() }
    gesture.pop = { onBackNow() }
    gesture.width = { width }
    DisposableEffect(dispatcher, swipeInput) {
        dispatcher?.addInput(swipeInput)
        onDispose { dispatcher?.removeInput(swipeInput) }
    }
    DisposableEffect(dispatcher, gesture) {
        dispatcher?.addHandler(gesture.handler)
        onDispose { gesture.handler.remove() }
    }
    val on = enabled || gesture.active
    SideEffect { gesture.handler.isBackEnabled = on }
    return gesture
}

/** The push and pop slide every pushed page uses. */
fun <T> AnimatedContentTransitionScope<T>.pushTransition(popping: Boolean): ContentTransform {
    val motion = tween<IntOffset>(LodyMotion.slowMillis)
    return if (popping) {
        (slideInHorizontally(motion) { -it / 4 } + fadeIn(tween(LodyMotion.baseMillis))) togetherWith
            slideOutHorizontally(motion) { it }
    } else {
        slideInHorizontally(motion) { it } togetherWith
            (slideOutHorizontally(motion) { -it / 4 } + fadeOut(tween(LodyMotion.baseMillis)))
    }.using(null) // Full-screen pages; IME resizing must not animate the route's size again.
}

/**
 * [AnimatedContent] over [route] that the back gesture can hold: while a gesture runs, the arriving page
 * stays composed under the leaving one, and once the leaving page is off screen the route snaps.
 * Every page gets [backPreview]; pages that are not [isRoot] also get [swipeBack].
 */
@Suppress("UNCHECKED_CAST")
@Composable
fun <T : Any> BackGestureContent(
    route: T,
    gesture: BackGesture,
    isRoot: (T) -> Boolean,
    transitionSpec: AnimatedContentTransitionScope<T>.() -> ContentTransform,
    modifier: Modifier = Modifier,
    label: String = "BackGestureContent",
    content: @Composable (T) -> Unit,
) {
    val state = remember { SeekableTransitionState(route) }
    val held = gesture.arriving.takeIf { gesture.leaving == state.currentState } as T?
    val popped = gesture.popped
    LaunchedEffect(route, held, popped) {
        when {
            popped -> { state.snapTo(route); gesture.settled() }
            held != null -> state.seekTo(0f, held)
            // A cancelled gesture: drop the page that was held underneath.
            state.currentState == route -> if (state.targetState != route) state.snapTo(route)
            else -> state.animateTo(route)
        }
    }
    val transition = rememberTransition(state, label)
    val parentHandoff = LocalBackSwipeHandoff.current
    val handoff = remember(gesture) { BackSwipeHandoff() }
    val swipe = Modifier.swipeBack(gesture, handoff)
    transition.AnimatedContent(
        modifier,
        transitionSpec = { if (gesture.active) hold() else transitionSpec() },
        contentKey = { it },
    ) { page ->
        val root = isRoot(page)
        // The swipe sits outside the page's moving layer: measured inside it, the finger would count the
        // page's own shift twice (on device the page then followed at half speed).
        Box(Modifier.fillMaxSize().then(if (root) Modifier else swipe).backPreview(gesture, page)) {
            CompositionLocalProvider(LocalBackSwipeHandoff provides if (root) parentHandoff else handoff) {
                content(page)
            }
        }
    }
}

/** Draws a page for the gesture: the leaving page scales, moves and rounds; the arriving page dims. */
@Composable
private fun Modifier.backPreview(gesture: BackGesture, id: Any): Modifier {
    val corner = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        LocalView.current.rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat()
    } else null
    return drawWithContent {
        drawContent()
        // Read phase before comparing ids: returning before any State read would never redraw this layer.
        if (gesture.phase == BackGesture.Phase.Idle || id != gesture.arriving) return@drawWithContent
        val dim = BackMotion.dim(gesture.inner(), size.width)
        if (dim > 0f) drawRect(Color.Black.copy(alpha = dim))
    }.graphicsLayer {
        if (gesture.phase == BackGesture.Phase.Idle || id != gesture.leaving) return@graphicsLayer
        val t = gesture.translation()
        if (t <= 0f) return@graphicsLayer
        val (scale, x) = gesture.drawn(t, gesture.inner())
        val pivot = BackMotion.PIVOT_DP.dp.toPx() / size.width
        val y = gesture.touchY.takeIf { !it.isNaN() }?.let { it / size.height } ?: 0.5f
        transformOrigin = TransformOrigin(if (gesture.fromLeft) 1f - pivot else pivot, y.coerceIn(0f, 1f))
        scaleX = scale
        scaleY = scale
        translationX = x
        shape = RoundedCornerShape(corner ?: BackMotion.FALLBACK_CORNER_DP.dp.toPx())
        clip = true
    }
}

/**
 * Explicit opt-in for horizontal pagers on pushed pages: claims leading-edge back swipes in
 * `PointerEventPass.Initial` before the child pager's draggable can consume them, and keeps
 * consuming the pointer until release so cancelling back never flips the pager forward.
 */
@Composable
internal fun Modifier.handoffBackSwipeAtLeadingEdge(
    canSwipeBack: () -> Boolean,
): Modifier {
    val direction = LocalLayoutDirection.current
    if (direction == LayoutDirection.Rtl) return this
    val handoff = LocalBackSwipeHandoff.current ?: return this
    val screen = LocalDensity.current
    val isRtl = false
    val insets = WindowInsets.systemGestures
    val least = with(screen) { BackMotion.MIN_EDGE_DP.dp.toPx() }
    val left by rememberUpdatedState(max(least, insets.getLeft(screen, direction).toFloat()))
    val right by rememberUpdatedState(max(least, insets.getRight(screen, direction).toFloat()))
    val canBack by rememberUpdatedState(canSwipeBack)
    val windowWidth by rememberUpdatedState(LocalWindowInfo.current.containerSize.width.toFloat())
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    fun screenPos(local: Offset): Offset =
        coordinates?.takeIf { it.isAttached }?.localToRoot(local) ?: local

    return onPlaced { coordinates = it }.pointerInput(handoff, isRtl) {
        val backSlop = BackMotion.SLOP_CM / 2.54f * density * 160f
        val slop = BackMotion.handoffSlopPx(backSlop, viewConfiguration.touchSlop)
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val downRoot = screenPos(down.position)
            val maxEdgeWidth = if (windowWidth > 0f) windowWidth else size.width.toFloat()
            var eligible = downRoot.x >= left && downRoot.x <= maxEdgeWidth - right && canBack()
            if (!eligible) return@awaitEachGesture
            var claimed = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) {
                        if (claimed) change.consume()
                        break
                    }
                    if (claimed) {
                        change.consume()
                        continue
                    }
                    val root = screenPos(change.position)
                    when (BackMotion.evaluateBackHandoff(eligible, root.x - downRoot.x, root.y - downRoot.y, slop, isRtl)) {
                        BackMotion.BackHandoffDecision.Claim -> {
                            claimed = true
                            handoff.claim(down.id)
                            change.consume()
                        }
                        BackMotion.BackHandoffDecision.Yield -> {
                            eligible = false
                            break
                        }
                        BackMotion.BackHandoffDecision.Pending -> Unit
                    }
                }
            } finally {
                if (claimed) handoff.release(down.id)
            }
        }
    }
}

/**
 * Swipe back from anywhere on a pushed page. The screen edges stay with the system gesture, and a drag a
 * child consumed first (a horizontal list, a code block, a slider) is not a back. Put it before
 * [backPreview] in the chain, outside the layer that moves the page.
 */
@Composable
private fun Modifier.swipeBack(gesture: BackGesture, handoff: BackSwipeHandoff? = null): Modifier {
    val screen = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val insets = WindowInsets.systemGestures
    val least = with(screen) { BackMotion.MIN_EDGE_DP.dp.toPx() }
    val left by rememberUpdatedState(max(least, insets.getLeft(screen, direction).toFloat()))
    val right by rememberUpdatedState(max(least, insets.getRight(screen, direction).toFloat()))
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    // Measure in screen coordinates, whatever the page around this modifier does.
    fun screenX(local: Offset) = coordinates?.takeIf { it.isAttached }?.localToRoot(local)?.x ?: local.x
    return onPlaced { coordinates = it }.pointerInput(gesture, handoff) {
        val slop = BackMotion.SLOP_CM / 2.54f * density * 160f
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (!gesture.handler.isBackEnabled || gesture.active) return@awaitEachGesture
            val downX = screenX(down.position)
            if (downX < left || downX > size.width - right) return@awaitEachGesture
            val velocity = VelocityTracker().apply { addPosition(down.uptimeMillis, Offset(downX, down.position.y)) }
            var tracking = false
            var finished = false
            var from = downX
            fun event(x: Float, y: Float) = NavigationEvent(
                swipeEdge = NavigationEvent.EDGE_LEFT,
                progress = ((x - from) / size.width).coerceIn(0f, 1f), touchX = x, touchY = y,
            )
            fun begin(x: Float, y: Float) { tracking = true; from = x; gesture.swipeStart(event(x, y)) }
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    val x = screenX(change.position)
                    velocity.addPosition(change.uptimeMillis, Offset(x, change.position.y))
                    if (!change.pressed) {
                        val v = velocity.calculateVelocity()
                        if (!tracking && BackMotion.flingStarts(v.x, v.y) && !change.isConsumed && !gesture.active) {
                            begin(x, change.position.y)
                            finished = true
                            gesture.swipeEnd(back = true)
                        } else if (tracking) {
                            finished = true
                            gesture.swipeEnd(back = BackMotion.swipeGoesBack(x - from, size.width.toFloat(), v.x, v.y))
                        }
                        break
                    }
                    if (!tracking) {
                        val claimed = handoff?.isClaimed(down.id) == true
                        if ((!claimed && change.isConsumed) || gesture.active) break
                        val dx = x - downX
                        val dy = change.position.y - down.position.y
                        if (claimed || BackMotion.swipeStarts(dx, dy, slop)) begin(x, change.position.y) else continue
                    }
                    change.consume()
                    gesture.swipeMove(event(x, change.position.y))
                }
            } finally {
                if (tracking && !finished) gesture.swipeEnd(back = false)
            }
        }
    }
}
