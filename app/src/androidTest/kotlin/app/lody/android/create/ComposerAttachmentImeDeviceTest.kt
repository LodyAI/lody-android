package app.lody.android.create

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lody.android.R
import app.lody.android.diagnostics.CreateSessionProbeActivity
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the actual new-chat page and popup in screen coordinates, without an account. */
@RunWith(AndroidJUnit4::class)
class ComposerAttachmentImeDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private fun find(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.text?.toString() == label || node.contentDescription?.toString() == label) return node
        for (index in 0 until node.childCount) {
            find(node.getChild(index), label)?.let { return it }
        }
        return null
    }

    // Like ChatTabsMenuTest, inspect popup windows as well as the active page.
    private fun roots(): List<AccessibilityNodeInfo> {
        val ui = instrumentation.uiAutomation
        return ui.windows.mapNotNull { it.root }.ifEmpty { listOfNotNull(ui.rootInActiveWindow) }
    }

    private fun awaitClickable(label: String): AccessibilityNodeInfo {
        instrumentation.waitForIdleSync()
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            roots().firstNotNullOfOrNull { clickable(it, label) }?.let { return it }
            SystemClock.sleep(100)
        }
        error("Missing clickable control: $label")
    }

    private fun awaitDismissed(label: String) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (roots().none { find(it, label) != null }) return
            SystemClock.sleep(100)
        }
        error("Attachment popup did not dismiss: $label")
    }

    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)

    private fun clickable(root: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        var node = find(root, label)
        while (node != null && !node.isClickable) node = node.parent
        return node
    }

    private fun editor(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.className?.toString() == "android.widget.EditText") return node
        for (index in 0 until node.childCount) {
            editor(node.getChild(index))?.let { return it }
        }
        return null
    }

    private fun tap(node: AccessibilityNodeInfo) {
        val rect = bounds(node)
        instrumentation.uiAutomation.executeShellCommand("input tap ${rect.centerX()} ${rect.centerY()}").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
    }

    @Test fun attachmentMenuPreservesVisibleIme() {
        val automation = instrumentation.uiAutomation
        // A non-focusable popup is separately touchable but is not the active window.
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val context = instrumentation.targetContext
        val attach = context.getString(R.string.create_attach)
        val photos = context.getString(R.string.chat_attach_photos)
        val files = context.getString(R.string.chat_attach_files)
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            awaitClickable(attach)
            tap(requireNotNull(roots().firstNotNullOfOrNull(::editor)))
            fun imeVisible(): Boolean {
                var visible = false
                scenario.onActivity { activity ->
                    visible = activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
                }
                return visible
            }
            val deadline = SystemClock.uptimeMillis() + 15_000
            while (!imeVisible() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
            assertTrue("Precondition: software keyboard is visible", imeVisible())
            tap(awaitClickable(attach))
            awaitClickable(photos)
            awaitClickable(files)
            // Wait for the popup morph and any unwanted IME transition to finish.
            SystemClock.sleep(1400)
            assertTrue("Opening the attachment menu must leave the keyboard visible", imeVisible())
            assertTrue("Attachment popup remains interactive", awaitClickable(photos).isEnabled)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            awaitDismissed(photos)
            assertTrue("Back dismisses the popup without hiding the keyboard", imeVisible())
        }
    }
}
