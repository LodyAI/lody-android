package app.lody.android.chat

import android.app.Instrumentation
import android.app.UiAutomation
import android.graphics.Rect
import android.os.ParcelFileDescriptor.AutoCloseInputStream
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lody.android.R
import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.diagnostics.CreateSessionProbeActivity
import app.lody.android.runtime.CatalogSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ChatTabsMenuTest {
    private fun nodes(ui: UiAutomation): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) {
            result += node
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
        }
        ui.windows.mapNotNull { it.root }.forEach(::visit)
        if (result.isEmpty()) ui.rootInActiveWindow?.let(::visit)
        return result
    }

    private fun find(ui: UiAutomation, label: String): AccessibilityNodeInfo? =
        nodes(ui).firstOrNull {
            it.text?.toString() == label || it.contentDescription?.toString() == label
        }

    private fun waitFor(instrumentation: Instrumentation, ui: UiAutomation, label: String): AccessibilityNodeInfo {
        instrumentation.waitForIdleSync()
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            find(ui, label)?.let {
                SystemClock.sleep(150)
                return it
            }
            SystemClock.sleep(50)
        }
        return requireNotNull(find(ui, label)) { "Timed out waiting for '$label'" }
    }

    private fun tapAndWait(instrumentation: Instrumentation, ui: UiAutomation, label: String, expected: String) {
        var node = find(ui, label) ?: waitFor(instrumentation, ui, label)
        while (!node.isClickable && node.parent != null) node = node.parent
        assertTrue("Node '$label' is not clickable", node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        waitFor(instrumentation, ui, expected)
    }

    @Test fun singleConversationKeepsCreationAndClosedRecoveryInMore() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ui = instrumentation.uiAutomation
        val root = CatalogSession("root", "m", "p", "Current", "idle", false, false, "")
        val child = root.copy(id = "child", title = "Closed child", parentSessionId = "root", isTabClosed = true)
        val closed = mutableStateOf(listOf(child))
        val longTitle = "A conversation title that is much wider than the available header space ".repeat(4)
        val title = mutableStateOf(longTitle)
        val context = instrumentation.targetContext
        val more = context.getString(R.string.bar_more)
        val create = context.getString(R.string.chat_new_tab)
        val history = context.getString(R.string.chat_closed_tabs)
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        Box(Modifier.fillMaxSize()) {
                            ChatHeader(
                                title = title.value,
                                tabs = listOf(root),
                                closedTabs = closed.value,
                                currentId = "root",
                                creating = false,
                                busy = null,
                                onBack = {},
                                onSelectTab = {},
                                onNewTab = { title.value = "Created in current directory" },
                                onChangeTab = { id, isClosed ->
                                    if (id == "child" && !isClosed) {
                                        closed.value = emptyList()
                                        title.value = "Restored child"
                                    }
                                },
                            )
                        }
                    }
                }
            }
            waitFor(instrumentation, ui, more)
            val tabsLabel = context.resources.getQuantityString(R.plurals.chat_directory_tabs, 1, 1)
            assertNull(find(ui, tabsLabel))
            assertNotNull("The full overflowing title remains accessible", find(ui, longTitle))
            tapAndWait(instrumentation, ui, more, create)
            tapAndWait(instrumentation, ui, create, "Created in current directory")
            tapAndWait(instrumentation, ui, more, history)
            tapAndWait(instrumentation, ui, history, "Closed child")
            tapAndWait(instrumentation, ui, "Closed child", "Restored child")
            assertNotNull(find(ui, "Restored child"))
        }
    }

    @Test fun tappingFindWhileCopyIsOpenOnlyClosesCopy() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ui = instrumentation.uiAutomation
        val context = instrumentation.targetContext
        val more = context.getString(R.string.bar_more)
        val findLabel = context.getString(R.string.session_action_find)
        val copyLabel = context.getString(R.string.session_copy_title)
        val copyPath = context.getString(R.string.session_copy_path)
        val findInvoked = mutableStateOf(false)

        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        Box(Modifier.fillMaxSize()) {
                            ChatHeader(
                                title = if (findInvoked.value) "Find invoked" else "Current conversation",
                                tabs = emptyList(),
                                closedTabs = emptyList(),
                                currentId = "root",
                                creating = false,
                                busy = null,
                                onBack = {},
                                onSelectTab = {},
                                onNewTab = {},
                                onChangeTab = { _, _ -> },
                                actions = MoreActions(onFind = { findInvoked.value = true }, copy = CopyMenu()),
                            )
                        }
                    }
                }
            }

            tapAndWait(instrumentation, ui, more, findLabel)
            val bounds = Rect().also { waitFor(instrumentation, ui, findLabel).getBoundsInScreen(it) }
            tapAndWait(instrumentation, ui, copyLabel, copyPath)

            // Send a real touch so Android routes it through the submenu popup window.
            fun tapFind() {
                val command = "input tap ${bounds.centerX()} ${bounds.centerY()}"
                AutoCloseInputStream(ui.executeShellCommand(command)).use { it.readBytes() }
            }

            tapFind()
            val deadline = SystemClock.uptimeMillis() + 5_000
            while (find(ui, copyPath) != null && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(50)
            }
            assertNull("The Copy submenu closes", find(ui, copyPath))
            assertNotNull("The parent menu stays open", find(ui, findLabel))
            assertNull("The exposed row does not run", find(ui, "Find invoked"))

            // Verify the same coordinate activates Find once the submenu is gone.
            tapFind()
            waitFor(instrumentation, ui, "Find invoked")
        }
    }

    @Test fun swipeCloseHistoryBackAndRestore() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ui = instrumentation.uiAutomation
        val context = instrumentation.targetContext
        val closeLabel = context.getString(R.string.chat_close_tab)
        val closedTabsLabel = context.getString(R.string.chat_closed_tabs)
        val restoreLabel = context.getString(R.string.chat_restore_tab)
        val backLabel = context.getString(R.string.chat_back)
        val newTabLabel = context.getString(R.string.chat_new_tab)
        val noClosedTabsLabel = context.getString(R.string.chat_no_closed_tabs)

        val root = CatalogSession("root", "m", "p", "Current conversation", "idle", false, false, "")
        val child = root.copy(id = "child", title = "Second conversation", parentSessionId = "root")
        val rows = mutableStateOf(listOf(root, child))
        var selected: String? = null
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        Surface {
                            Box(Modifier.fillMaxSize().statusBarsPadding().padding(24.dp)) {
                                DropdownMenu(
                                    expanded = true,
                                    onDismissRequest = {},
                                    modifier = Modifier.heightIn(max = 420.dp),
                                    shape = RoundedCornerShape(ChatTabsPanelCornerRadius),
                                    contentPadding = PaddingValues(vertical = LodySpacing.xs),
                                    fillAlpha = LodyOpacity.glassMenuFill,
                                ) {
                                    ChatTabsMenu(
                                        tabs = rows.value.filter { !it.isTabClosed },
                                        closed = rows.value.filter { it.isTabClosed },
                                        currentId = "root",
                                        creating = false,
                                        busy = null,
                                        onSelect = { selected = it },
                                        onNew = {},
                                        onClose = { id ->
                                            rows.value = rows.value.map { if (it.id == id) it.copy(isTabClosed = true) else it }
                                        },
                                        onRestore = { id ->
                                            rows.value = rows.value.map { if (it.id == id) it.copy(isTabClosed = false) else it }
                                            selected = id
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            fun screenshot(name: String) {
                val bitmap = ui.takeScreenshot()
                File(context.cacheDir, "$name.png").outputStream().use {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            waitFor(instrumentation, ui, "Second conversation")
            screenshot("tabs-open")
            val bounds = Rect()
            find(ui, "Second conversation")!!.getBoundsInScreen(bounds)
            val rtl = context.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
            val dragDistance = (bounds.width() * 0.7f).coerceAtLeast(220f)
            val startX = if (rtl) bounds.left + bounds.width() * 0.15f else bounds.right - bounds.width() * 0.1f
            val deltaX = if (rtl) dragDistance else -dragDistance
            val down = SystemClock.uptimeMillis()
            val steps = 14
            for (i in 0..steps) {
                val action = when (i) {
                    0 -> MotionEvent.ACTION_DOWN
                    steps -> MotionEvent.ACTION_UP
                    else -> MotionEvent.ACTION_MOVE
                }
                val x = startX + deltaX * (i.toFloat() / steps)
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, bounds.centerY().toFloat(), 0)
                ui.injectInputEvent(event, true)
                event.recycle()
                SystemClock.sleep(20)
            }
            waitFor(instrumentation, ui, closeLabel)
            screenshot("tabs-swipe")
            tapAndWait(instrumentation, ui, closeLabel, closedTabsLabel)
            assertTrue(rows.value.first { it.id == "child" }.isTabClosed)
            assertFalse(rows.value.first().isTabClosed)
            tapAndWait(instrumentation, ui, closedTabsLabel, restoreLabel)
            screenshot("tabs-closed")
            tapAndWait(instrumentation, ui, backLabel, newTabLabel)
            tapAndWait(instrumentation, ui, closedTabsLabel, "Second conversation")
            tapAndWait(instrumentation, ui, "Second conversation", noClosedTabsLabel)
            assertEquals("child", selected)
            assertFalse(rows.value.any { it.isTabClosed })
        }
    }

    @Test fun statusActionsLiveInConversationStatusSubmenu() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ui = instrumentation.uiAutomation
        val root = CatalogSession("root", "m", "p", "Current", "idle", false, false, "")
        val events = mutableStateOf(emptyList<String>())
        val context = instrumentation.targetContext
        val more = context.getString(R.string.bar_more)
        val statusMenuLabel = context.getString(R.string.status_menu_title)
        val laterLabel = context.getString(R.string.status_later)
        val settleLabel = context.getString(R.string.status_action_settle)
        val focusLabel = context.getString(R.string.status_action_focus)
        val createLabel = context.getString(R.string.chat_new_tab)
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        Box(Modifier.fillMaxSize()) {
                            ChatHeader(
                                title = events.value.joinToString(",").ifEmpty { "Current" },
                                tabs = listOf(root),
                                closedTabs = emptyList(),
                                currentId = "root",
                                creating = false,
                                busy = null,
                                onBack = {},
                                onSelectTab = {},
                                onNewTab = {},
                                onChangeTab = { _, _ -> },
                                status = StatusMenu(
                                    later = true,
                                    settle = true,
                                    focus = true,
                                    onLater = { events.value = events.value + "later" },
                                    onSettle = { events.value = events.value + "settle" },
                                    onFocus = { events.value = events.value + "focus" },
                                ),
                            )
                        }
                    }
                }
            }
            waitFor(instrumentation, ui, more)
            tapAndWait(instrumentation, ui, more, statusMenuLabel)
            assertNull("Later must not appear directly in top-level More menu", find(ui, laterLabel))
            assertNull("Settle must not appear directly in top-level More menu", find(ui, settleLabel))
            assertNull("Move to Focus must not appear directly in top-level More menu", find(ui, focusLabel))
            val statusBounds = Rect()
            requireNotNull(find(ui, statusMenuLabel)).getBoundsInScreen(statusBounds)
            val createBounds = Rect()
            requireNotNull(find(ui, createLabel)).getBoundsInScreen(createBounds)
            assertTrue("New session must appear above Conversation status", createBounds.bottom <= statusBounds.top + 4)

            tapAndWait(instrumentation, ui, statusMenuLabel, laterLabel)
            assertNotNull(find(ui, settleLabel))
            assertNotNull(find(ui, focusLabel))
            tapAndWait(instrumentation, ui, settleLabel, "settle")
            assertEquals(listOf("settle"), events.value)
        }
    }
}
