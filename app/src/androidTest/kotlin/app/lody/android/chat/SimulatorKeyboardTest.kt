package app.lody.android.chat

import android.graphics.Rect
import android.os.SystemClock
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.lody.android.R
import app.lody.android.designsystem.LodyTheme
import app.lody.android.diagnostics.CreateSessionProbeActivity
import app.lody.android.runtime.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test

class SimulatorKeyboardTest {
    @Test fun browserShowsConnectingBeforeTheComputerRepliesAndKeepsFailuresInPlace() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ui = instrumentation.uiAutomation
        val context = instrumentation.targetContext
        val reply = CompletableDeferred<BrowserPreviewReply>()
        val failureRendered = CountDownLatch(1)
        fun shown(text: String, node: AccessibilityNodeInfo? = ui.rootInActiveWindow): Boolean {
            if (node == null) return false
            if (node.text?.toString() == text || node.contentDescription?.toString() == text) return true
            return (0 until node.childCount).any { shown(text, node.getChild(it)) }
        }
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            try {
                ui.executeAndWaitForEvent({
                    scenario.onActivity { activity -> activity.setContent {
                        val scope = rememberCoroutineScope()
                        val panel = remember {
                            BrowserPreviewPanel(scope, PreviewCache(scope), RuntimeScope("user", "workspace"), "session")
                        }
                        androidx.compose.runtime.LaunchedEffect(panel) {
                            panel.open("localhost:3000", {}) { reply.await() }
                        }
                        if (panel.failure != null) androidx.compose.runtime.SideEffect { failureRendered.countDown() }
                        LodyTheme {
                            if (panel.visible) BrowserPreviewPage(
                                label = "localhost:3000", entry = panel.entry, failure = panel.failure,
                                onRetry = {}, onInsert = null, stopping = false, onRegenerate = {},
                                onStop = {}, onCopy = {}, onClose = panel::close,
                            )
                        }
                    } }
                }, { shown(context.getString(R.string.preview_phase_connecting)) }, 15000)
            } catch (error: Throwable) {
                // End the loading animation so ActivityScenario can reach idle during teardown.
                reply.complete(BrowserPreviewReply(error = "failed"))
                throw error
            }
            assertFalse(reply.isCompleted)
            reply.complete(BrowserPreviewReply(error = "failed", message = "Fixture unavailable"))
            // Updating the dialog in place need not produce a window accessibility event.
            assertTrue(failureRendered.await(15, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            if (android.os.Build.VERSION.SDK_INT >= 34) ui.clearCache()
            assertTrue(shown("Fixture unavailable"))
            assertTrue(shown(context.getString(R.string.chat_retry)))
            assertTrue(shown(context.getString(R.string.preview_close)))
        }
    }

    @Test fun unavailableGuestKeyboardShowsAnErrorAndLeavesTheHostImeClosed() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ui = instrumentation.uiAutomation
        val context = instrumentation.targetContext
        val toggle = context.getString(R.string.preview_ctl_toggle_keyboard)
        val unavailable = context.getString(R.string.preview_control_unavailable)
        fun find(text: String, node: AccessibilityNodeInfo? = ui.rootInActiveWindow): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.text?.toString() == text || node.contentDescription?.toString() == text) return node
            for (index in 0 until node.childCount) {
                find(text, node.getChild(index))?.let { return it }
            }
            return null
        }
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            ui.executeAndWaitForEvent({
                scenario.onActivity { activity -> activity.setContent {
                    val scope = rememberCoroutineScope()
                    val session = remember {
                        DevicePreviewSession(DevicePlatform.IOS, { command ->
                            when (command) {
                                DeviceCommand.Devices -> DeviceControlReply(true, devices = listOf(
                                    PreviewDevice("phone", "Fixture phone", "iOS", "iPhone", "Booted", true)))
                                is DeviceCommand.Status -> DeviceControlReply(true, preview =
                                    DevicePreviewState("op", "phone", "ready", "remote", "https://offline.invalid"))
                                else -> error("Unexpected lifecycle request")
                            }
                        }, scope)
                    }
                    LodyTheme { DevicePreviewPage(session) {} }
                } }
            }, { find(toggle) != null }, 10000)
            val bounds = Rect()
            requireNotNull(find(toggle)).getBoundsInScreen(bounds)
            ui.executeShellCommand("input tap ${bounds.centerX()} ${bounds.centerY()}").use {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
            }
            val deadline = SystemClock.uptimeMillis() + 5000
            while (find(unavailable) == null && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)
            assertNotNull("Disconnected viewer must explain the failed action", find(unavailable))
            scenario.onActivity { activity ->
                assertFalse(activity.window.decorView.rootWindowInsets.isVisible(WindowInsets.Type.ime()))
            }
        }
    }
}
