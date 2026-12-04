package app.lody.android.designsystem

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.PixelCopy
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import app.lody.android.diagnostics.ComposerMotionProbeActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Floating surfaces are glass over the page under them: detail is washed out, the tone follows the
 * measured system curve (black lifts to about 0.52 by day) as the page changes, and a selection
 * inside reads darker than the glass around it.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class LodyGlassTest {
    private enum class Page { Stripes, Black, White }

    @Test fun floatingSurfaceIsGlassOverThePageUnderIt() {
        var page by mutableStateOf(Page.Stripes)
        var capsule = Rect.Zero
        var mark = Rect.Zero
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme(darkTheme = false) {
                        val backdrop = rememberLodyBackdrop(Color.White)
                        CompositionLocalProvider(LocalLodyBackdrop provides backdrop) {
                            Box(Modifier.fillMaxSize()) {
                                // The page must cover the whole screen, or the surface at the centre
                                // samples the window background beyond the rows.
                                BoxWithConstraints(Modifier.fillMaxSize().lodyBackdropSource(backdrop)) {
                                    val rows = (maxHeight / 4.dp).toInt() + 1
                                    Column(Modifier.fillMaxSize()) {
                                        repeat(rows) { row ->
                                            val color = when (page) {
                                                Page.Stripes -> if (row % 2 == 0) Color.Black else Color.White
                                                Page.Black -> Color.Black
                                                Page.White -> Color.White
                                            }
                                            Box(Modifier.fillMaxWidth().height(4.dp).background(color))
                                        }
                                    }
                                }
                                Box(
                                    Modifier.align(Alignment.Center).size(200.dp, 56.dp)
                                        .onGloballyPositioned { capsule = it.boundsInWindow() }
                                        .lodyFloatingCapsule(),
                                ) {
                                    Box(
                                        Modifier.align(Alignment.CenterStart).padding(start = 4.dp).size(48.dp)
                                            .onGloballyPositioned { mark = it.boundsInWindow() }
                                            .lodyFloatingSelection(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            val striped = capture(scenario)
            val center = capsule.center
            val x = center.x.toInt()
            assertTrue("Page outside the surface stays sharp", spread(striped, x, capsule.top.toInt() - 60, capsule.top.toInt() - 20) > 0.8f)
            assertTrue("Glass washes out fine detail", spread(striped, x, center.y.toInt() - 8, center.y.toInt() + 8) < 0.25f)

            scenario.onActivity { page = Page.Black }
            // The glass samples this frame's page; wait until the change is actually drawn.
            val blackShot = awaitPage(scenario, capsule.left.toInt() - 24, center.y.toInt()) { it < 0.05f }
            val black = luma(blackShot.getPixel(x, center.y.toInt()))
            val outsideBlack = luma(blackShot.getPixel(capsule.left.toInt() - 24, center.y.toInt()))
            assertTrue("Glass over black follows the page and lifts it to the measured tone ($black, page $outsideBlack)", black in 0.45f..0.6f)

            scenario.onActivity { page = Page.White }
            val white = awaitPage(scenario, capsule.left.toInt() - 24, center.y.toInt()) { it > 0.95f }
            val glass = luma(white.getPixel(x, center.y.toInt()))
            val selection = luma(white.getPixel(mark.center.x.toInt(), mark.center.y.toInt()))
            assertTrue("Glass over white holds it ($glass)", glass > 0.95f)
            assertTrue("A selection reads darker than its glass ($selection vs $glass)", selection < glass - 0.03f)
        }
    }

    /** A dropdown menu is a popup window, yet its glass samples the page it opens over. */
    @Test fun dropdownMenuIsGlassOverThePage() {
        var menu = androidx.compose.ui.geometry.Offset.Zero
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme(darkTheme = false) {
                        val backdrop = rememberLodyBackdrop(Color.White)
                        CompositionLocalProvider(LocalLodyBackdrop provides backdrop) {
                            Box(Modifier.fillMaxSize()) {
                                Box(Modifier.fillMaxSize().lodyBackdropSource(backdrop).background(Color.Black))
                                Box(Modifier.align(Alignment.Center).size(48.dp)) {
                                    LodyDropdownMenu(expanded = true, onDismissRequest = {}) {
                                        Box(Modifier.size(200.dp, 120.dp).onGloballyPositioned {
                                            menu = it.positionOnScreen() + androidx.compose.ui.geometry.Offset(it.size.width / 2f, it.size.height / 2f)
                                        })
                                    }
                                }
                            }
                        }
                    }
                }
            }
            // The menu is its own window, so read the screen rather than the activity's surface,
            // once its opening animation has run its frames.
            repeat(15) { capture(scenario) }
            val shot = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
            val black = luma(shot.getPixel(menu.x.toInt(), menu.y.toInt()))
            assertTrue("Menu glass tones the black page under it, not a flat page ($black at $menu)", black in 0.4f..0.65f)
        }
    }

    /**
     * Menus anchored within `MenuRoom` (28 dp) of the left or right screen edges must stay flush
     * with their anchor rather than being pushed inward by `WindowManager` clamping the shadow room.
     */
    @Test fun dropdownMenuAlignsWithAnchorsNearScreenEdges() {
        var leftAnchor = Rect.Zero
        var leftPanel = Rect.Zero
        var rightAnchor = Rect.Zero
        var rightPanel = Rect.Zero
        var showRight by mutableStateOf(false)
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme(darkTheme = true) {
                        Box(Modifier.fillMaxSize().padding(horizontal = LodyLayout.screenPaddingX, vertical = 72.dp)) {
                            Box(
                                Modifier.align(Alignment.BottomStart).size(180.dp, 36.dp)
                                    .onGloballyPositioned {
                                        val p = it.positionOnScreen()
                                        leftAnchor = Rect(p.x, p.y, p.x + it.size.width, p.y + it.size.height)
                                    },
                            ) {
                                LodyDropdownMenu(expanded = !showRight, onDismissRequest = {}, modifier = Modifier.width(320.dp)) {
                                    Box(Modifier.fillMaxWidth().height(120.dp).onGloballyPositioned {
                                        val p = it.positionOnScreen()
                                        leftPanel = Rect(p.x, p.y, p.x + it.size.width, p.y + it.size.height)
                                    })
                                }
                            }
                            Box(
                                Modifier.align(Alignment.BottomEnd).size(96.dp, 36.dp)
                                    .onGloballyPositioned {
                                        val p = it.positionOnScreen()
                                        rightAnchor = Rect(p.x, p.y, p.x + it.size.width, p.y + it.size.height)
                                    },
                            ) {
                                LodyDropdownMenu(expanded = showRight, onDismissRequest = {}, modifier = Modifier.width(200.dp)) {
                                    Box(Modifier.fillMaxWidth().height(100.dp).onGloballyPositioned {
                                        val p = it.positionOnScreen()
                                        rightPanel = Rect(p.x, p.y, p.x + it.size.width, p.y + it.size.height)
                                    })
                                }
                            }
                        }
                    }
                }
            }
            repeat(15) { capture(scenario) }
            val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
            assertTrue(
                "Left-edge menu aligns with anchor left (${leftPanel.left} vs ${leftAnchor.left})",
                kotlin.math.abs(leftPanel.left - leftAnchor.left) <= 2f,
            )
            assertTrue(
                "Left-edge menu keeps requested 320 dp width (${leftPanel.width} vs ${320f * density})",
                kotlin.math.abs(leftPanel.width - 320f * density) <= 2f,
            )

            scenario.onActivity { showRight = true }
            repeat(15) { capture(scenario) }
            assertTrue(
                "Right-edge menu aligns with anchor right (${rightPanel.right} vs ${rightAnchor.right})",
                kotlin.math.abs(rightPanel.right - rightAnchor.right) <= 2f,
            )
        }
    }

    /** Holding the tab bar and dragging selects the tab under the finger on release, once; a tap selects its tab. */
    @Test fun tabBarLensSelectsTheTabWhereTheFingerLifts() {
        val picks = mutableListOf<app.lody.android.home.HomeTab>()
        var selected by mutableStateOf(app.lody.android.home.HomeTab.Chats)
        var bar = Rect.Zero
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme(darkTheme = false) {
                        Box(Modifier.fillMaxSize()) {
                            Box(Modifier.align(Alignment.BottomCenter).onGloballyPositioned { bar = it.boundsInWindow() }) {
                                app.lody.android.home.HomeBottomBar(selected, collapsed = false, onSelect = { picks += it; selected = it }, onCreate = {})
                            }
                        }
                    }
                }
            }
            capture(scenario)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val density = instrumentation.targetContext.resources.displayMetrics.density
            val tabs = app.lody.android.home.HomeTab.entries
            // Mirror HomeBottomBar's layout: screen padding, then the capsule that leaves room for
            // the create button, as wide as the bar less its own height and the gap before it.
            val padding = LodyLayout.screenPaddingX.value * density
            val capsuleHeight = (LodySize.controlLg + LodySpacing.sm).value * density
            val gap = LodySpacing.md.value * density
            val inset = LodySpacing.xs.value * density
            val left = bar.left + padding
            val slot = (bar.width - padding * 2 - capsuleHeight - gap - inset * 2) / tabs.size
            fun center(index: Int) = left + inset + slot * (index + 0.5f)
            val y = bar.center.y
            val origin = IntArray(2)
            scenario.onActivity { it.window.decorView.getLocationOnScreen(origin) }
            fun send(action: Int, x: Float, down: Long, at: Long) {
                val event = android.view.MotionEvent.obtain(down, at, action, x + origin[0], y + origin[1], 0)
                instrumentation.sendPointerSync(event)
                event.recycle()
            }
            val start = android.os.SystemClock.uptimeMillis()
            val last = tabs.lastIndex
            send(android.view.MotionEvent.ACTION_DOWN, center(0), start, start)
            (1..10).forEach { step -> send(android.view.MotionEvent.ACTION_MOVE, center(0) + (center(last) - center(0)) * step / 10f, start, start + step * 16L) }
            send(android.view.MotionEvent.ACTION_UP, center(last), start, start + 200L)
            capture(scenario)
            assertTrue("A drag selects the tab where it ends, once ($picks)", picks == listOf(tabs[last]))

            val tap = android.os.SystemClock.uptimeMillis()
            val tapped = tabs.size - 2
            send(android.view.MotionEvent.ACTION_DOWN, center(tapped), tap, tap)
            send(android.view.MotionEvent.ACTION_UP, center(tapped), tap, tap + 50L)
            capture(scenario)
            assertTrue("A tap selects its tab ($picks)", picks == listOf(tabs[last], tabs[tapped]))
        }
    }

    /** Two sources on one backdrop are a misconfiguration; the inner one must not re-record the layer. */
    @Test fun nestedSourcesOnOneBackdropRender() {
        var page = Rect.Zero
        var inner = Rect.Zero
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme(darkTheme = false) {
                        val backdrop = rememberLodyBackdrop(Color.White)
                        CompositionLocalProvider(LocalLodyBackdrop provides backdrop) {
                            Box(
                                Modifier.fillMaxSize().lodyBackdropSource(backdrop)
                                    .onGloballyPositioned { page = it.boundsInWindow() },
                            ) {
                                Box(
                                    Modifier.fillMaxSize().padding(top = 96.dp).lodyBackdropSource(backdrop)
                                        .background(Color.Black)
                                        .onGloballyPositioned { inner = it.boundsInWindow() },
                                )
                            }
                        }
                    }
                }
            }
            val shot = capture(scenario)
            val x = shot.width / 2
            val black = luma(shot.getPixel(x, inner.center.y.toInt()))
            val white = luma(shot.getPixel(x, page.top.toInt() + 8))
            assertTrue("Inner source draws once ($black at ${inner.center})", black < 0.05f)
            assertTrue("Outer page stays ($white at ${page.top})", white > 0.95f)
        }
    }

    /** A surface inside the page's own source has no page to sample; it tones the flat page. */
    @Test fun surfaceInsideItsSourceTonesTheFlatPage() {
        var capsule = Rect.Zero
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme(darkTheme = false) {
                        val backdrop = rememberLodyBackdrop(Color.White)
                        CompositionLocalProvider(
                            LocalLodyBackdrop provides backdrop,
                            LocalLodyGlassPage provides Color.White,
                        ) {
                            Box(Modifier.fillMaxSize().lodyBackdropSource(backdrop).background(Color.Black)) {
                                Box(
                                    Modifier.align(Alignment.Center).size(200.dp, 56.dp)
                                        .onGloballyPositioned { capsule = it.boundsInWindow() }
                                        .lodyFloatingCapsule(),
                                )
                            }
                        }
                    }
                }
            }
            val shot = capture(scenario)
            val glass = luma(shot.getPixel(capsule.center.x.toInt(), capsule.center.y.toInt()))
            assertTrue("Glass inside its source tones the flat page, not the black page ($glass)", glass > 0.9f)
        }
    }

    /**
     * Swapping in a different backdrop instance for the same page keeps drawing that page.
     * Compose runs another placement pass after the modifier update and re-registers the source
     * itself, so this covers the rendered result, not the source node's eager registration.
     */
    @Test fun swappedBackdropKeepsDrawingThePage() {
        var other by mutableStateOf(false)
        var capsule = Rect.Zero
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme(darkTheme = false) {
                        // Two backdrops for one page; switching swaps the instance without moving it.
                        val first = rememberLodyBackdrop(Color.Black)
                        val second = rememberLodyBackdrop(Color.Black)
                        val backdrop = if (other) second else first
                        CompositionLocalProvider(
                            LocalLodyBackdrop provides backdrop,
                            // A flat page unlike either page colour, so a dropped source is visible.
                            LocalLodyGlassPage provides Color.Red,
                        ) {
                            Box(Modifier.fillMaxSize()) {
                                Box(Modifier.fillMaxSize().lodyBackdropSource(backdrop).background(Color.Black))
                                Box(
                                    Modifier.align(Alignment.Center).size(200.dp, 56.dp)
                                        .onGloballyPositioned { capsule = it.boundsInWindow() }
                                        .lodyFloatingCapsule(),
                                )
                            }
                        }
                    }
                }
            }
            capture(scenario)
            fun toned(): Float {
                val shot = capture(scenario)
                return luma(shot.getPixel(capsule.center.x.toInt(), capsule.center.y.toInt()))
            }
            val initial = toned()
            assertTrue("Glass tones the black page ($initial)", initial in 0.45f..0.6f)

            // Replacing the instance builds a new backdrop; the source must register with it.
            scenario.onActivity { other = true }
            capture(scenario)
            capture(scenario)
            val glass = toned()
            assertTrue("Glass samples the page after the backdrop changes ($glass)", glass in 0.45f..0.6f)
        }
    }

    /** Animated glass bounds tone the page inside the active rect without leaking past it. */
    @Test fun animatedBoundsGlassTonesOnlyInsideItsActiveRect() {
        var host = Rect.Zero
        var compact by mutableStateOf(false)
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme(darkTheme = false) {
                        val backdrop = rememberLodyBackdrop(Color.Black)
                        CompositionLocalProvider(LocalLodyBackdrop provides backdrop) {
                            Box(Modifier.fillMaxSize()) {
                                Box(Modifier.fillMaxSize().lodyBackdropSource(backdrop).background(Color.Black))
                                val density = androidx.compose.ui.platform.LocalDensity.current
                                val compactPx = with(density) { 48.dp.toPx() }
                                val expandedPx = with(density) { 220.dp.toPx() }
                                Box(
                                    Modifier.align(Alignment.Center).size(220.dp, 56.dp)
                                        .onGloballyPositioned { host = it.boundsInWindow() }
                                        .lodyFloatingCapsule(
                                            bounds = {
                                                val w = if (compact) compactPx else expandedPx
                                                Rect(0f, 0f, w, with(density) { 56.dp.toPx() })
                                            },
                                        ),
                                )
                            }
                        }
                    }
                }
            }
            val expanded = capture(scenario)
            val y = host.center.y.toInt()
            val leftX = (host.left + 32f).toInt()
            val rightX = (host.right - 32f).toInt()
            val expandedRight = luma(expanded.getPixel(rightX, y))
            assertTrue("Expanded bounds tone the trailing end ($expandedRight)", expandedRight in 0.45f..0.6f)

            scenario.onActivity { compact = true }
            val shrunk = awaitPage(scenario, rightX, y) { it < 0.1f }
            val shrunkLeft = luma(shrunk.getPixel(leftX, y))
            val shrunkRight = luma(shrunk.getPixel(rightX, y))
            assertTrue("Contracted bounds keep live glass on the leading end ($shrunkLeft)", shrunkLeft in 0.45f..0.6f)
            assertTrue("Contracted bounds leave the trailing area as the bare page ($shrunkRight)", shrunkRight < 0.1f)
        }
    }

    /** Captures until the page at [x], [y] matches [drawn]; a stale window frame is not the page. */
    private fun awaitPage(
        scenario: ActivityScenario<ComposerMotionProbeActivity>, x: Int, y: Int, drawn: (Float) -> Boolean,
    ): Bitmap {
        val deadline = android.os.SystemClock.uptimeMillis() + 5_000
        while (true) {
            val shot = capture(scenario)
            if (drawn(luma(shot.getPixel(x, y))) || android.os.SystemClock.uptimeMillis() > deadline) return shot
        }
    }

    private fun luma(p: Int) = (0.299f * AndroidColor.red(p) + 0.587f * AndroidColor.green(p) + 0.114f * AndroidColor.blue(p)) / 255f

    /** Luminance range along a vertical line of pixels. */
    private fun spread(bitmap: Bitmap, x: Int, top: Int, bottom: Int): Float {
        val values = (top until bottom).map { y -> luma(bitmap.getPixel(x, y)) }
        return values.max() - values.min()
    }

    /** Waits for two rendered frames, then copies the window's surface (RenderEffect is GPU-only). */
    private fun capture(scenario: ActivityScenario<ComposerMotionProbeActivity>): Bitmap {
        val framed = CountDownLatch(1)
        scenario.onActivity {
            Choreographer.getInstance().postFrameCallback {
                Choreographer.getInstance().postFrameCallback { framed.countDown() }
            }
        }
        assertTrue("Frames rendered", framed.await(5, TimeUnit.SECONDS))
        var bitmap: Bitmap? = null
        val copied = CountDownLatch(1)
        scenario.onActivity { activity ->
            val view = activity.window.decorView
            val target = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            PixelCopy.request(activity.window, target, { result ->
                if (result == PixelCopy.SUCCESS) bitmap = target
                copied.countDown()
            }, Handler(Looper.getMainLooper()))
        }
        assertTrue("Window copied", copied.await(5, TimeUnit.SECONDS))
        return checkNotNull(bitmap)
    }
}
