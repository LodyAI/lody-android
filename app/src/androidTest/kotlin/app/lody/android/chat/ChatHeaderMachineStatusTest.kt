package app.lody.android.chat

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lody.android.R
import app.lody.android.designsystem.LodyTheme
import app.lody.android.diagnostics.CreateSessionProbeActivity
import app.lody.android.runtime.CatalogSession
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatHeaderMachineStatusTest {
    @Test
    fun offlineWarningRendersInLightAndDarkAndTransitionsCleanly() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ui = instrumentation.uiAutomation
        val targetContext = instrumentation.targetContext
        val onlineWord = targetContext.getString(R.string.machine_online)
        val offlineWord = targetContext.getString(R.string.home_offline)
        val unknownWord = targetContext.getString(R.string.machine_status_unknown)
        val machineName = "LAPTOP-PP66IJ89-WSL2"
        val root = CatalogSession("tab-1", "m1", "p1", "ctypes 封装 onnxruntime_maa.dll", "idle", false, false, "")
        val online = mutableStateOf<Boolean?>(true)
        val dark = mutableStateOf(false)

        fun nodes(): List<AccessibilityNodeInfo> {
            val result = mutableListOf<AccessibilityNodeInfo>()
            fun visit(node: AccessibilityNodeInfo) {
                result += node
                for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
            }
            val roots = ui.windows.mapNotNull { it.root }.ifEmpty { listOfNotNull(ui.rootInActiveWindow) }
            roots.forEach(::visit)
            return result
        }

        fun findByDesc(expected: String): AccessibilityNodeInfo? =
            nodes().firstOrNull { it.contentDescription?.toString() == expected }

        fun findByText(expected: String): AccessibilityNodeInfo? =
            nodes().firstOrNull { it.text?.toString() == expected }

        fun waitUntil(message: String, timeoutMs: Long = 15_000L, predicate: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + timeoutMs
            while (SystemClock.uptimeMillis() < deadline) {
                if (predicate()) return
                SystemClock.sleep(50)
            }
            assertTrue(message, predicate())
        }

        fun countWarmWarningPixels(bitmap: Bitmap, bounds: android.graphics.Rect): Pair<Int, Int> {
            val left = bounds.left.coerceIn(0, bitmap.width - 1)
            val top = bounds.top.coerceIn(0, bitmap.height - 1)
            val right = bounds.right.coerceIn(left + 1, bitmap.width)
            val bottom = bounds.bottom.coerceIn(top + 1, bitmap.height)
            var count = 0
            var bestChroma = 0
            var peakRed = 0
            for (y in top until bottom) {
                for (x in left until right) {
                    val px = bitmap.getPixel(x, y)
                    val r = Color.red(px)
                    val g = Color.green(px)
                    val b = Color.blue(px)
                    val chroma = r - b
                    if (chroma >= 40 && r > g) {
                        count++
                        if (chroma > bestChroma) {
                            bestChroma = chroma
                            peakRed = r
                        }
                    }
                }
            }
            return count to peakRed
        }

        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme(darkTheme = dark.value) {
                        Surface(Modifier.fillMaxSize(), color = LodyTheme.colors.bgBase) {
                            Box(Modifier.fillMaxSize()) {
                                ChatHeader(
                                    title = root.title,
                                    tabs = listOf(root),
                                    closedTabs = emptyList(),
                                    currentId = root.id,
                                    creating = false,
                                    busy = null,
                                    onBack = {},
                                    onSelectTab = {},
                                    onNewTab = {},
                                    onChangeTab = { _, _ -> },
                                    machine = machineName,
                                    machineOnline = online.value,
                                    loadMachine = { MachinePanelData(owner = null, shared = false, online = online.value) },
                                )
                            }
                        }
                    }
                }
            }

            // 1. Online state (Light): neutral secondary color, no offline suffix.
            waitUntil("Online machine subtitle exposes accessible online status") {
                findByDesc("$machineName, $onlineWord") != null
            }
            assertNull("Online header must not show offline suffix", findByText("· $offlineWord"))
            val onlineRect = android.graphics.Rect().also { findByDesc("$machineName, $onlineWord")!!.getBoundsInScreen(it) }
            val onlineShot = requireNotNull(ui.takeScreenshot())
            val (onlineWarm, _) = countWarmWarningPixels(onlineShot, onlineRect)
            assertTrue("Online header must stay neutral (warmPixels=$onlineWarm)", onlineWarm == 0)

            // 2. Offline state (Light): warning yellow ink + explicit offline suffix.
            scenario.onActivity { online.value = false }
            waitUntil("Offline machine subtitle exposes accessible offline status") {
                findByDesc("$machineName, $offlineWord") != null
            }
            SystemClock.sleep(200)
            val offlineLightNode = requireNotNull(findByDesc("$machineName, $offlineWord"))
            val offlineLightRect = android.graphics.Rect().also { offlineLightNode.getBoundsInScreen(it) }
            val offlineLightShot = requireNotNull(ui.takeScreenshot())
            val (lightWarm, lightPeakRed) = countWarmWarningPixels(offlineLightShot, offlineLightRect)
            assertTrue("Light offline header must render warning ink (warmPixels=$lightWarm)", lightWarm > 20)

            // 3. Offline state (Dark): brighter dark-theme warning ink.
            scenario.onActivity { dark.value = true }
            SystemClock.sleep(300)
            val offlineDarkRect = android.graphics.Rect().also { findByDesc("$machineName, $offlineWord")!!.getBoundsInScreen(it) }
            val offlineDarkShot = requireNotNull(ui.takeScreenshot())
            val (darkWarm, darkPeakRed) = countWarmWarningPixels(offlineDarkShot, offlineDarkRect)
            assertTrue(
                "Dark offline header must adapt to brighter dark warning ink (darkWarm=$darkWarm lightPeakR=$lightPeakRed darkPeakR=$darkPeakRed)",
                darkWarm > 20 && darkPeakRed > lightPeakRed + 40,
            )

            // Tap header machine row to verify details popover shows Offline.
            var clickTarget = requireNotNull(findByDesc("$machineName, $offlineWord"))
            while (!clickTarget.isClickable && clickTarget.parent != null) {
                clickTarget = clickTarget.parent
            }
            assertTrue(
                "Tapping offline machine subtitle opens details popover",
                clickTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK),
            )
            waitUntil("Machine details popover shows Offline status") {
                findByText(offlineWord) != null
            }
            ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            waitUntil("Details popover dismisses") { findByText(offlineWord) == null }

            // 4. Unknown state (Dark): neutral secondary color, never claims offline.
            scenario.onActivity { online.value = null }
            waitUntil("Unknown machine subtitle exposes accessible unknown status") {
                findByDesc("$machineName, $unknownWord") != null
            }
            SystemClock.sleep(200)
            val unknownRect = android.graphics.Rect().also { findByDesc("$machineName, $unknownWord")!!.getBoundsInScreen(it) }
            val unknownShot = requireNotNull(ui.takeScreenshot())
            val (unknownWarm, _) = countWarmWarningPixels(unknownShot, unknownRect)
            assertTrue("Unknown header must stay neutral (warmPixels=$unknownWarm)", unknownWarm == 0)
        }
    }
}
