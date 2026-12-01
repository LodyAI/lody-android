package app.lody.android.chat

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lody.android.designsystem.LodyTheme
import app.lody.android.diagnostics.CreateSessionProbeActivity
import app.lody.android.runtime.CatalogSession
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConversationTitleTest {
    @Test
    fun overflowingTitleScrollsResetsOnTabChangeAndShortTitleSkipsScrollContainer() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ui = instrumentation.uiAutomation
        val root = CatalogSession("tab-1", "m", "p", "Current", "idle", false, false, "")
        val longTitle = "A conversation title that is much wider than the available header space ".repeat(4)
        val title = mutableStateOf(longTitle)
        val currentId = mutableStateOf("tab-1")

        fun nodes(): List<AccessibilityNodeInfo> {
            val result = mutableListOf<AccessibilityNodeInfo>()
            fun visit(node: AccessibilityNodeInfo) {
                result += node
                for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
            }
            ui.rootInActiveWindow?.let(::visit)
            return result
        }

        fun find(label: String): AccessibilityNodeInfo? =
            nodes().firstOrNull { it.text?.toString() == label || it.contentDescription?.toString() == label }

        fun scrollableFor(label: String): AccessibilityNodeInfo? {
            var node: AccessibilityNodeInfo? = find(label)
            while (node != null && !node.isScrollable) {
                node = node.parent
            }
            return node
        }

        fun waitUntil(message: String, timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + timeoutMs
            while (SystemClock.uptimeMillis() < deadline) {
                if (predicate()) return
                SystemClock.sleep(50)
            }
            assertTrue(message, predicate())
        }

        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        Box(Modifier.fillMaxSize()) {
                            ChatHeader(
                                title = title.value,
                                tabs = listOf(root),
                                closedTabs = emptyList(),
                                currentId = currentId.value,
                                creating = false,
                                busy = null,
                                onBack = {},
                                onSelectTab = {},
                                onNewTab = {},
                                onChangeTab = { _, _ -> },
                            )
                        }
                    }
                }
            }

            waitUntil("Full overflowing title is exposed in accessibility semantics") {
                find(longTitle) != null
            }
            waitUntil("Overflowing title exposes forward-only scroll container") {
                val container = scrollableFor(longTitle) ?: return@waitUntil false
                container.actionList.contains(AccessibilityAction.ACTION_SCROLL_FORWARD) &&
                    !container.actionList.contains(AccessibilityAction.ACTION_SCROLL_BACKWARD)
            }

            val initialScrollable = requireNotNull(scrollableFor(longTitle))
            assertTrue(
                "Performing forward scroll advances the title",
                initialScrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD),
            )
            waitUntil("Scrolled title exposes backward scroll action") {
                scrollableFor(longTitle)?.actionList?.contains(AccessibilityAction.ACTION_SCROLL_BACKWARD) == true
            }

            scenario.onActivity { currentId.value = "tab-2" }
            waitUntil("Switching tab resets title scroll offset to the start") {
                val container = scrollableFor(longTitle) ?: return@waitUntil false
                container.actionList.contains(AccessibilityAction.ACTION_SCROLL_FORWARD) &&
                    !container.actionList.contains(AccessibilityAction.ACTION_SCROLL_BACKWARD)
            }

            scenario.onActivity { title.value = "Short title" }
            waitUntil("Short title renders in header") { find("Short title") != null }
            val shortTitleNode = requireNotNull(find("Short title"))
            var ancestor: AccessibilityNodeInfo? = shortTitleNode
            while (ancestor != null) {
                assertFalse("Short title must not have a scrollable ancestor", ancestor.isScrollable)
                assertNotEquals(
                    "Short title must not expose HorizontalScrollView semantics",
                    "android.widget.HorizontalScrollView",
                    ancestor.className?.toString(),
                )
                ancestor = ancestor.parent
            }
        }
    }
}
