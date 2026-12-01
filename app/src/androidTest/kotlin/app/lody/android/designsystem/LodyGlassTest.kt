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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
                                Column(Modifier.fillMaxSize().lodyBackdropSource(backdrop)) {
                                    repeat(120) { row ->
                                        val color = when (page) {
                                            Page.Stripes -> if (row % 2 == 0) Color.Black else Color.White
                                            Page.Black -> Color.Black
                                            Page.White -> Color.White
                                        }
                                        Box(Modifier.fillMaxWidth().height(4.dp).background(color))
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
            val black = luma(capture(scenario).getPixel(x, center.y.toInt()))
            assertTrue("Glass over black follows the page and lifts it to the measured tone ($black)", black in 0.45f..0.6f)

            scenario.onActivity { page = Page.White }
            val white = capture(scenario)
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
            val y = bar.center.y
            // The tabs share the capsule left of the create button; slots are thirds of it.
            val capsuleRight = bar.right - bar.height
            fun slot(i: Int) = bar.left + (capsuleRight - bar.left) * (i + 0.5f) / 3f
            val origin = IntArray(2)
            scenario.onActivity { it.window.decorView.getLocationOnScreen(origin) }
            fun send(action: Int, x: Float, down: Long, at: Long) {
                val event = android.view.MotionEvent.obtain(down, at, action, x + origin[0], y + origin[1], 0)
                instrumentation.sendPointerSync(event)
                event.recycle()
            }
            val start = android.os.SystemClock.uptimeMillis()
            send(android.view.MotionEvent.ACTION_DOWN, slot(0), start, start)
            (1..10).forEach { step -> send(android.view.MotionEvent.ACTION_MOVE, slot(0) + (slot(2) - slot(0)) * step / 10f, start, start + step * 16L) }
            send(android.view.MotionEvent.ACTION_UP, slot(2), start, start + 200L)
            capture(scenario)
            assertTrue("A drag selects the tab where it ends, once ($picks)", picks == listOf(app.lody.android.home.HomeTab.Settings))

            val tap = android.os.SystemClock.uptimeMillis()
            send(android.view.MotionEvent.ACTION_DOWN, slot(1), tap, tap)
            send(android.view.MotionEvent.ACTION_UP, slot(1), tap, tap + 50L)
            capture(scenario)
            assertTrue("A tap selects its tab ($picks)", picks == listOf(app.lody.android.home.HomeTab.Settings, app.lody.android.home.HomeTab.Schedules))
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
