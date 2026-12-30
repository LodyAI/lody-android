package app.lody.android.create

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.TextFieldValue
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lody.android.R
import app.lody.android.chat.ChatComposer
import app.lody.android.designsystem.LodyTheme
import app.lody.android.diagnostics.ComposerMotionProbeActivity
import app.lody.android.diagnostics.CreateSessionProbeActivity
import app.lody.android.home.LocalLodyWindowMetrics
import app.lody.android.home.LodyWindowMetrics
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the actual new-chat and conversation composers and popups in screen coordinates. */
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

    private fun awaitEditor(): AccessibilityNodeInfo {
        instrumentation.waitForIdleSync()
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            roots().firstNotNullOfOrNull(::editor)?.let { return it }
            SystemClock.sleep(100)
        }
        error("Missing composer EditText")
    }

    private fun awaitDismissed(label: String) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (roots().none { find(it, label) != null }) return
            SystemClock.sleep(100)
        }
        error("Attachment popup did not dismiss: $label")
    }

    private fun awaitEditorTextContains(expected: String) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            val text = roots().firstNotNullOfOrNull(::editor)?.text?.toString().orEmpty()
            if (text.contains(expected)) return
            SystemClock.sleep(100)
        }
        error("Composer editor did not receive typed text '$expected'")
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

    private fun tapPoint(x: Int, y: Int) {
        instrumentation.uiAutomation.executeShellCommand("input tap $x $y").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
    }

    private fun tap(node: AccessibilityNodeInfo) {
        val rect = bounds(node)
        tapPoint(rect.centerX(), rect.centerY())
    }

    private fun withInteractiveWindows(block: () -> Unit) {
        val automation = instrumentation.uiAutomation
        val previous = automation.serviceInfo
        val previousFlags = previous?.flags
        if (previous != null) {
            // A non-focusable popup is separately touchable but is not the active window.
            previous.flags = previous.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = previous
        }
        try {
            block()
        } finally {
            if (previous != null && previousFlags != null) {
                previous.flags = previousFlags
                automation.serviceInfo = previous
            }
        }
    }

    private fun <A : android.app.Activity> imeVisible(scenario: ActivityScenario<A>): Boolean {
        var visible = false
        scenario.onActivity { activity ->
            visible = ViewCompat.getRootWindowInsets(activity.window.decorView)
                ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        return visible
    }

    private fun <A : android.app.Activity> awaitImeVisible(scenario: ActivityScenario<A>) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (!imeVisible(scenario) && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
        assertTrue("Precondition: software keyboard is visible", imeVisible(scenario))
    }

    @Test fun createSessionAttachmentMenuPreservesVisibleImeAndBlocksPassThrough() = withInteractiveWindows {
        val context = instrumentation.targetContext
        val attach = context.getString(R.string.create_attach)
        val photos = context.getString(R.string.chat_attach_photos)
        val files = context.getString(R.string.chat_attach_files)
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            awaitClickable(attach)
            tap(awaitEditor())
            awaitImeVisible(scenario)

            // Open the menu while the keyboard is up.
            val attachButton = awaitClickable(attach)
            val attachBounds = bounds(attachButton)
            tap(attachButton)
            awaitClickable(photos)
            awaitClickable(files)
            SystemClock.sleep(800)
            assertTrue("Opening the attachment menu must leave the keyboard visible", imeVisible(scenario))
            assertTrue("Editor must retain focus while menu is open", awaitEditor().isFocused)
            assertTrue("Attachment popup remains interactive", awaitClickable(photos).isEnabled)

            // Tapping outside on empty canvas dismisses only the menu, not the keyboard.
            val topSafeY = (bounds(awaitClickable(photos)).top / 2).coerceAtLeast(180)
            tapPoint(attachBounds.centerX(), topSafeY)
            awaitDismissed(photos)
            SystemClock.sleep(400)
            assertTrue("Outside tap must dismiss menu without hiding keyboard", imeVisible(scenario))
            assertTrue("Outside tap must keep editor focused", awaitEditor().isFocused)

            // Re-open, then tap `+` again: must dismiss and NOT pass through to reopen.
            tap(awaitClickable(attach))
            awaitClickable(photos)
            tapPoint(attachBounds.centerX(), attachBounds.centerY())
            awaitDismissed(photos)
            SystemClock.sleep(400)
            assertTrue("Second `+` tap must not reopen the popup", roots().none { find(it, photos) != null })
            assertTrue("Second `+` tap must preserve keyboard", imeVisible(scenario))

            // Re-open, then press Back: dismisses popup without hiding keyboard and allows typing.
            tap(awaitClickable(attach))
            awaitClickable(photos)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            awaitDismissed(photos)
            assertTrue("Back dismisses the popup without hiding the keyboard", imeVisible(scenario))
            assertTrue("Editor retains focus after Back", awaitEditor().isFocused)
            instrumentation.sendStringSync("ok")
            awaitEditorTextContains("ok")
        }
    }

    @Test fun focusedChatComposerSurvivesMovingBetweenCompactAndSplitPanes() {
        val compact = LodyWindowMetrics(412f, 915f)
        val split = LodyWindowMetrics(915f, 412f)
        var metrics by mutableStateOf(compact)
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        // As in HomeActivity, keep the same conversation while its parent changes.
                        val pane = remember {
                            movableContentOf {
                                var draft by remember { mutableStateOf(TextFieldValue()) }
                                ChatComposer(
                                    prompt = draft, onPromptChange = { draft = it }, onFocusChange = {},
                                    enabled = true, agentCliType = "builtin", agentType = "codex",
                                    roleEmoji = null, roleName = null, agentName = "Codex", face = emptyList(),
                                    mode = null, modeLabel = null, plan = false, fast = false, onRunConfig = {},
                                    stoppable = false, stopping = false, attachments = emptyList(),
                                    onPickPhotos = {}, onPickFiles = {}, onRemoveAttachment = {},
                                    onSend = {}, onStop = {},
                                )
                            }
                        }
                        CompositionLocalProvider(LocalLodyWindowMetrics provides metrics) {
                            if (metrics.layout.isRegular) {
                                Row(Modifier.statusBarsPadding()) { pane() }
                            } else {
                                Box(Modifier.statusBarsPadding()) { pane() }
                            }
                        }
                    }
                }
            }
            tap(awaitEditor())
            awaitImeVisible(scenario)
            instrumentation.sendStringSync("draft")
            awaitEditorTextContains("draft")

            fun moveTo(target: LodyWindowMetrics) {
                scenario.onActivity { metrics = target }
                // Main-thread idle alone can still expose the previous frame's focused node.
                instrumentation.uiAutomation.waitForIdle(500, 10_000)
                assertTrue("Editor lost focus in ${target.layout}", awaitEditor().isFocused)
                awaitImeVisible(scenario)
            }

            moveTo(split)
            instrumentation.sendStringSync("x")
            awaitEditorTextContains("draftx")
            moveTo(compact)
            instrumentation.sendStringSync("y")
            awaitEditorTextContains("draftxy")
        }
    }

    @Test fun chatComposerAttachmentMenuPreservesVisibleIme() = withInteractiveWindows {
        val context = instrumentation.targetContext
        val attach = context.getString(R.string.create_attach)
        val photos = context.getString(R.string.chat_attach_photos)
        val files = context.getString(R.string.chat_attach_files)
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            tap(awaitEditor())
            awaitImeVisible(scenario)

            val attachButton = awaitClickable(attach)
            val attachBounds = bounds(attachButton)
            tap(attachButton)
            awaitClickable(photos)
            awaitClickable(files)
            SystemClock.sleep(800)
            assertTrue("Opening chat attachment menu must leave keyboard visible", imeVisible(scenario))
            assertTrue("Chat editor must retain focus while menu is open", awaitEditor().isFocused)

            // Second `+` tap dismisses without reopening.
            tapPoint(attachBounds.centerX(), attachBounds.centerY())
            awaitDismissed(photos)
            SystemClock.sleep(400)
            assertTrue("Second `+` tap in chat composer must stay dismissed", roots().none { find(it, photos) != null })
            assertTrue("Keyboard remains visible after dismissing chat menu", imeVisible(scenario))

            // Re-open and dismiss with Back.
            tap(awaitClickable(attach))
            awaitClickable(photos)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            awaitDismissed(photos)
            assertTrue("Back dismisses chat attachment popup without hiding keyboard", imeVisible(scenario))
            assertTrue("Chat editor retains focus after Back", awaitEditor().isFocused)
        }
    }
}
