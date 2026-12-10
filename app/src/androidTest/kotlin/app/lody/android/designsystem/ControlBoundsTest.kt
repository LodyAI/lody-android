package app.lody.android.designsystem

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.SideEffect
import android.graphics.Insets
import android.graphics.Rect
import android.view.DisplayCutout
import android.view.View
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalView
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalLayoutDirection
import app.lody.android.R
import app.lody.android.auth.Workspace
import app.lody.android.home.ChatListUiState
import app.lody.android.home.ChatRowDetail
import app.lody.android.home.HomeBottomBar
import app.lody.android.home.HomeGrouping
import app.lody.android.home.HomeHeader
import app.lody.android.home.HomeScope
import app.lody.android.home.HomeSyncState
import app.lody.android.home.SectionTitle
import app.lody.android.home.SettingsHome
import app.lody.android.home.HomeTab
import app.lody.android.home.ViewMenu
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.lody.android.diagnostics.ComposerMotionProbeActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Guards against native minimum touch targets expanding the existing composer/control row. */
@RunWith(AndroidJUnit4::class)
class ControlBoundsTest {
    @Test fun expressiveControlsKeepTheirExistingOccupiedBounds() {
        val laidOut = CountDownLatch(3)
        val sizes = arrayOfNulls<IntSize>(3)
        val positions = FloatArray(3)
        val expected = IntArray(3)
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                LodyTheme {
                    val density = LocalDensity.current
                    SideEffect {
                        expected[0] = with(density) { LodySize.controlSm.roundToPx() }
                        expected[1] = with(density) { LodySize.controlLg.roundToPx() }
                        expected[2] = expected[1]
                    }
                    fun bounds(index: Int) = Modifier.onGloballyPositioned {
                        sizes[index] = it.size
                        positions[index] = it.positionInRoot().x
                        laidOut.countDown()
                    }
                    Row {
                        LodyFilledIconButton({}, bounds(0).size(LodySize.controlSm)) {
                            Icon(LodyIcons.Send, null, Modifier.size(LodyIconSize.sm))
                        }
                        LodyIconButton({}, bounds(1)) {
                            Icon(LodyIcons.Plus, null, Modifier.size(LodyIconSize.md))
                        }
                        LodyFilledIconButton({}, bounds(2).size(LodySize.controlLg), enabled = false) {
                            Icon(LodyIcons.Compose, null, Modifier.size(LodyIconSize.lg))
                        }
                    }
                }
            } }
            assertTrue("All controls laid out", laidOut.await(5, TimeUnit.SECONDS))
            expected.forEachIndexed { i, size -> assertEquals("Control $i keeps its bounds", IntSize(size, size), sizes[i]) }
            assertEquals("Small send control does not displace its neighbor", expected[0].toFloat(), positions[1] - positions[0], 0.5f)
            assertEquals("No implicit spacing is added", expected[1].toFloat(), positions[2] - positions[1], 0.5f)
        }
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test fun homeBottomBarReservesTheLargerOfNavigationAndCutoutInsets() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ready = CountDownLatch(1)
        var composeView: View? = null
        var baseHeight = 0
        var expectedHeight = -1
        var actualHeight = -1
        var measured = CountDownLatch(1)
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                LodyTheme {
                    val density = LocalDensity.current
                    val view = LocalView.current
                    SideEffect {
                        composeView = view
                        baseHeight = with(density) {
                            (LodySize.controlLg + LodySpacing.sm).roundToPx() + LodySpacing.xs.roundToPx() * 2
                        }
                        ready.countDown()
                    }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                        Box(Modifier.onGloballyPositioned {
                            actualHeight = it.size.height
                            if (actualHeight == expectedHeight) measured.countDown()
                        }) {
                            HomeBottomBar(HomeTab.Chats, collapsed = false, onSelect = {}, onCreate = {})
                        }
                    }
                }
            } }
            assertTrue("Home bar composed", ready.await(5, TimeUnit.SECONDS))
            // Insets are synthetic pixels; no device model, keyboard or navigation setting is assumed.
            for ((navigation, cutout) in listOf(24 to 80, 96 to 40, 0 to 0)) {
                val laidOut = CountDownLatch(1)
                instrumentation.runOnMainSync {
                    expectedHeight = baseHeight + maxOf(navigation, cutout)
                    measured = laidOut
                    composeView!!.dispatchApplyWindowInsets(WindowInsets.Builder()
                        .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, navigation))
                        .setVisible(WindowInsets.Type.navigationBars(), true)
                        .setDisplayCutout(DisplayCutout(Insets.of(0, 0, 0, cutout), null, null, null, null))
                        .build())
                }
                assertTrue("Home bar uses max(nav=$navigation, cutout=$cutout) without accumulating padding: expected $expectedHeight, got $actualHeight",
                    laidOut.await(5, TimeUnit.SECONDS))
            }
        }
    }

    /** Bottom navigation tabs show icons only while preserving TalkBack names, order, selection and collapse behavior. */
    @Test fun homeBottomBarShowsOnlyIconsWithAccessibleLabelsAndSelection() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ui = instrumentation.uiAutomation
        val context = instrumentation.targetContext
        val labels = HomeTab.entries.associateWith { context.getString(it.label) }
        val newChatLabel = context.getString(R.string.home_new_chat)
        val newScheduleLabel = context.getString(R.string.schedules_new)
        val ready = CountDownLatch(1)
        var selected by mutableStateOf(HomeTab.Chats)
        var collapsed by mutableStateOf(false)
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                LodyTheme {
                    SideEffect { ready.countDown() }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                        HomeBottomBar(
                            selected = selected,
                            collapsed = collapsed,
                            onSelect = { selected = it },
                            adds = selected == HomeTab.Schedules,
                            onCreate = {},
                        )
                    }
                }
            } }
            assertTrue("HomeBottomBar composed", ready.await(5, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()

            val allTabNodes = HomeTab.entries.map { tab -> waitForNode(instrumentation, ui, labels.getValue(tab)) }
            val allTexts = collectAccessibilityNodes(ui).mapNotNull { it.text?.toString()?.takeIf(String::isNotBlank) }
            assertTrue("Bottom bar must not render visible text labels, found: $allTexts", allTexts.isEmpty())

            val bounds = allTabNodes.map { Rect().also(it::getBoundsInScreen) }
            for (i in 0 until bounds.lastIndex) {
                assertTrue("Tab $i sits left of tab ${i + 1}", bounds[i].centerX() < bounds[i + 1].centerX())
                assertTrue("Tab $i aligns vertically with tab ${i + 1}", abs(bounds[i].top - bounds[i + 1].top) <= 1)
                assertTrue("Tab $i matches tab ${i + 1} height", abs(bounds[i].height() - bounds[i + 1].height()) <= 1)
            }

            assertTrue("Chats starts selected", waitForNode(instrumentation, ui, labels.getValue(HomeTab.Chats)).isSelected)
            assertFalse("Today starts unselected", waitForNode(instrumentation, ui, labels.getValue(HomeTab.Today)).isSelected)
            waitForNode(instrumentation, ui, newChatLabel)

            for (target in listOf(HomeTab.Today, HomeTab.Schedules, HomeTab.Settings, HomeTab.Chats)) {
                assertTrue(waitForClickableNode(instrumentation, ui, labels.getValue(target)).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                val selectDeadline = SystemClock.uptimeMillis() + 5000
                while (SystemClock.uptimeMillis() < selectDeadline) {
                    if (selected == target && waitForNode(instrumentation, ui, labels.getValue(target)).isSelected) break
                    instrumentation.waitForIdleSync()
                    SystemClock.sleep(50)
                }
                assertEquals(target, selected)
                assertTrue("$target becomes selected", waitForNode(instrumentation, ui, labels.getValue(target)).isSelected)
                for (other in HomeTab.entries.filter { it != target }) {
                    assertFalse("$other is unselected when $target is active", waitForNode(instrumentation, ui, labels.getValue(other)).isSelected)
                }
                waitForNode(instrumentation, ui, if (target == HomeTab.Schedules) newScheduleLabel else newChatLabel)
            }

            scenario.onActivity { collapsed = true }
            instrumentation.waitForIdleSync()
            val deadline = SystemClock.uptimeMillis() + 5000
            while (SystemClock.uptimeMillis() < deadline) {
                val present = collectAccessibilityNodes(ui).mapNotNull { it.contentDescription?.toString() }.toSet()
                if (labels.getValue(HomeTab.Chats) in present && labels.getValue(HomeTab.Settings) !in present) break
                instrumentation.waitForIdleSync()
                SystemClock.sleep(50)
            }
            val collapsedChats = waitForNode(instrumentation, ui, labels.getValue(HomeTab.Chats))
            assertTrue("Collapsed bar keeps active Chats selected", collapsedChats.isSelected)
            val collapsedDescriptions = collectAccessibilityNodes(ui).mapNotNull { it.contentDescription?.toString() }.toSet()
            for (inactive in listOf(HomeTab.Today, HomeTab.Schedules, HomeTab.Settings)) {
                assertFalse("Collapsed bar hides $inactive from accessibility", labels.getValue(inactive) in collapsedDescriptions)
            }
            val collapsedTexts = collectAccessibilityNodes(ui).mapNotNull { it.text?.toString()?.takeIf(String::isNotBlank) }
            assertTrue("Collapsed bottom bar must not render visible text, found: $collapsedTexts", collapsedTexts.isEmpty())
        }
    }

    /** A pin section's ⋯ menu must not make its label taller than a status tier's label. */
    @Test fun sectionMenuKeepsGroupLabelHeightAndOpens() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val laidOut = CountDownLatch(2)
        val opened = CountDownLatch(1)
        val heights = IntArray(2)
        var menuCenter = floatArrayOf(0f, 0f)
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                LodyTheme {
                    val density = LocalDensity.current
                    fun bounds(index: Int) = Modifier.onGloballyPositioned {
                        heights[index] = it.size.height
                        if (index == 1) {
                            val origin = it.positionOnScreen()
                            val inset = with(density) { (LodySpacing.xs + 24.dp).toPx() }
                            menuCenter = floatArrayOf(origin.x + it.size.width - inset, origin.y + it.size.height / 2f)
                        }
                        laidOut.countDown()
                    }
                    Column {
                        Box(bounds(0)) { SectionTitle("Focus", collapsed = true, count = 3) }
                        Box(bounds(1)) {
                            SectionTitle("Pinned", collapsed = true, count = 3, menu = { SideEffect { opened.countDown() } })
                        }
                    }
                }
            } }
            assertTrue("Both labels laid out", laidOut.await(5, TimeUnit.SECONDS))
            assertEquals("A label with a menu keeps the plain label height", heights[0], heights[1])
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                instrumentation.sendPointerSync(MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, menuCenter[0], menuCenter[1], 0))
            }
            assertTrue("The label menu opens", opened.await(5, TimeUnit.SECONDS))
        }
    }

    /** Preferences and workspace General keep single-line row metrics and navigation without subtitles. */
    @Test fun settingsPreferencesAndGeneralUseSingleLineRows() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ui = instrumentation.uiAutomation
        val context = instrumentation.targetContext
        val preferencesLabel = context.getString(R.string.settings_preferences)
        val generalLabel = context.getString(R.string.settings_workspace_general)
        val agentsLabel = context.getString(R.string.settings_agents)
        val workspaceHeading = context.getString(R.string.home_settings_workspace)
        val workspaces = listOf(Workspace("w1", "Baseline Workspace"), Workspace("w2", "Second Workspace"))
        val state = ChatListUiState(
            workspaceName = "Baseline Workspace",
            initial = "B",
            sync = HomeSyncState.Live,
            accountName = "Settings Preview",
            timeline = emptyList(),
            snapshot = null,
            userId = "u1",
            projects = emptyList(),
            placeholder = "",
            workspaces = workspaces,
            workspaceId = "w1",
            accountEmail = "baseline@example.test",
        )
        fun descendantTexts(root: AccessibilityNodeInfo): List<String> {
            val texts = mutableListOf<String>()
            fun visit(node: AccessibilityNodeInfo) {
                node.text?.toString()?.takeIf { it.isNotBlank() }?.let(texts::add)
                for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
            }
            visit(root)
            return texts
        }
        val openedPreferences = CountDownLatch(1)
        val openedGeneral = CountDownLatch(1)
        val composed = CountDownLatch(1)
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                LodyTheme {
                    SideEffect { composed.countDown() }
                    SettingsHome(
                        state = state,
                        padding = PaddingValues(),
                        onSelectWorkspace = {},
                        onSignOut = {},
                        onAgents = {},
                        onPreferences = { openedPreferences.countDown() },
                        onRoles = {},
                        onShortcuts = {},
                        onGitHub = {},
                        onProjects = {},
                        onMembers = {},
                        onUsage = {},
                        onAbout = {},
                        onGeneral = { openedGeneral.countDown() },
                    )
                }
            } }
            assertTrue("SettingsHome composed", composed.await(5, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()

            val preferencesRow = waitForClickableNode(instrumentation, ui, preferencesLabel)
            val generalRow = waitForClickableNode(instrumentation, ui, generalLabel)
            val agentsRow = waitForClickableNode(instrumentation, ui, agentsLabel)
            assertEquals(listOf(preferencesLabel), descendantTexts(preferencesRow))
            assertEquals(listOf(generalLabel), descendantTexts(generalRow))
            val preferencesBounds = Rect().also(preferencesRow::getBoundsInScreen)
            val generalBounds = Rect().also(generalRow::getBoundsInScreen)
            val agentsBounds = Rect().also(agentsRow::getBoundsInScreen)
            assertEquals("Preferences matches single-line Agents row height", agentsBounds.height(), preferencesBounds.height())
            assertEquals("General matches single-line Agents row height", agentsBounds.height(), generalBounds.height())

            assertTrue(preferencesRow.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            assertTrue("Preferences row still triggers navigation", openedPreferences.await(5, TimeUnit.SECONDS))

            assertTrue(generalRow.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            assertTrue("General row triggers workspace general navigation", openedGeneral.await(5, TimeUnit.SECONDS))
        }
    }

    /** Home top bar keeps symmetric 16 dp margins, 44 dp unclipped capsules, Filter-before-Search, and a live ViewMenu. */
    @Test fun homeTopBarCapsulesAndViewMenuAlignWithIos() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ui = instrumentation.uiAutomation
        val context = instrumentation.targetContext
        val accountLabel = context.getString(R.string.home_account)
        val viewLabel = context.getString(R.string.home_view)
        val searchLabel = context.getString(R.string.home_search)
        val scopeHeading = context.getString(R.string.home_view_scope)
        val teamLabel = context.getString(R.string.home_scope_team)
        val groupingHeading = context.getString(R.string.home_view_grouping)
        val timeLabel = context.getString(R.string.home_grouping_time)
        val detailsHeading = context.getString(R.string.home_view_details)
        val branchLabel = context.getString(R.string.home_view_branch)
        val archivedLabel = context.getString(R.string.home_view_archived)
        val state = ChatListUiState(
            workspaceName = "Baseline Workspace",
            initial = "B",
            sync = HomeSyncState.Live,
            accountName = "TopBar Preview",
            timeline = emptyList(),
            snapshot = null,
            userId = "u1",
            projects = emptyList(),
            placeholder = "",
            workspaces = listOf(Workspace("w1", "Baseline Workspace")),
            workspaceId = "w1",
            accountEmail = "baseline@example.test",
        )
        var touchTargetPx = 0
        var barHeightPx = 0
        var marginPx = 0
        var capsulePadPx = 0
        var safeTopPx = 0
        var safeLeftPx = 0
        var safeRightPx = 0
        var rootLeft = 0
        var rootRight = 0
        var headerHeight = 0
        var latestScope = HomeScope.Mine
        var latestGrouping = HomeGrouping.Status
        var latestDetails = setOf(ChatRowDetail.PullRequest)
        var latestArchived = false
        val ready = CountDownLatch(1)
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                LodyTheme {
                    val density = LocalDensity.current
                    val direction = LocalLayoutDirection.current
                    val safe = androidx.compose.foundation.layout.WindowInsets.safeDrawing
                    SideEffect {
                        touchTargetPx = with(density) { LodySize.touchTarget.roundToPx() }
                        barHeightPx = with(density) { (LodySize.touchTarget + LodySpacing.sm).roundToPx() }
                        marginPx = with(density) { LodyLayout.screenPaddingX.roundToPx() }
                        capsulePadPx = with(density) { LodySpacing.xxs.roundToPx() }
                        safeTopPx = safe.getTop(density)
                        safeLeftPx = safe.getLeft(density, direction)
                        safeRightPx = safe.getRight(density, direction)
                        ready.countDown()
                    }
                    var scope by remember { mutableStateOf(HomeScope.Mine) }
                    var grouping by remember { mutableStateOf(HomeGrouping.Status) }
                    var details by remember { mutableStateOf(setOf(ChatRowDetail.PullRequest)) }
                    var archived by remember { mutableStateOf(false) }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .onGloballyPositioned {
                                rootLeft = it.positionOnScreen().x.roundToInt()
                                rootRight = rootLeft + it.size.width
                            },
                    ) {
                        Box(Modifier.onGloballyPositioned { headerHeight = it.size.height }) {
                            HomeHeader(
                                state = state,
                                syncShown = null,
                                onSearch = {},
                                onSelectWorkspace = {},
                            ) { expanded, onDismiss ->
                                ViewMenu(
                                    expanded = expanded,
                                    onDismiss = onDismiss,
                                    scope = scope,
                                    onSelectScope = { scope = it; latestScope = it },
                                    grouping = grouping,
                                    onSelectGrouping = { grouping = it; latestGrouping = it },
                                    details = details,
                                    onToggle = { detail ->
                                        details = if (detail in details) details - detail else details + detail
                                        latestDetails = details
                                    },
                                    archived = archived,
                                    onArchived = { archived = it; latestArchived = it },
                                )
                            }
                        }
                    }
                }
            } }
            assertTrue("HomeHeader composed", ready.await(5, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()

            val workspaceNode = waitForNode(instrumentation, ui, "$accountLabel, ${state.workspaceName}")
            val filterNode = waitForNode(instrumentation, ui, viewLabel)
            val searchNode = waitForNode(instrumentation, ui, searchLabel)
            val workspaceBounds = Rect().also(workspaceNode::getBoundsInScreen)
            val filterBounds = Rect().also(filterNode::getBoundsInScreen)
            val searchBounds = Rect().also(searchNode::getBoundsInScreen)

            assertTrue("Top bar height is 52 dp", abs((headerHeight - safeTopPx) - barHeightPx) <= 2)
            assertTrue("Workspace capsule height is 44 dp", abs(workspaceBounds.height() - touchTargetPx) <= 1)
            assertTrue("Filter button height stays within 44 dp capsule", abs(filterBounds.height() - touchTargetPx) <= 1)
            assertTrue("Search button height stays within 44 dp capsule", abs(searchBounds.height() - touchTargetPx) <= 1)
            assertTrue("Filter aligns vertically with workspace capsule", abs(filterBounds.top - workspaceBounds.top) <= 1)
            assertTrue("Filter sits strictly left of Search", filterBounds.centerX() < searchBounds.centerX())

            val leftMargin = workspaceBounds.left - rootLeft - safeLeftPx
            val rightMargin = rootRight - safeRightPx - (searchBounds.right + capsulePadPx)
            assertTrue("Leading margin is 16 dp (got $leftMargin vs $marginPx)", abs(leftMargin - marginPx) <= 2)
            assertTrue("Trailing margin is 16 dp (got $rightMargin vs $marginPx)", abs(rightMargin - marginPx) <= 2)
            assertTrue("Horizontal margins are symmetric", abs(leftMargin - rightMargin) <= 2)

            assertTrue(filterNode.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            waitForNode(instrumentation, ui, scopeHeading)
            waitForNode(instrumentation, ui, groupingHeading)
            waitForNode(instrumentation, ui, detailsHeading)
            waitForNode(instrumentation, ui, archivedLabel)

            assertTrue(waitForClickableNode(instrumentation, ui, teamLabel).performAction(AccessibilityNodeInfo.ACTION_CLICK))
            instrumentation.waitForIdleSync()
            assertEquals(HomeScope.Team, latestScope)
            waitForNode(instrumentation, ui, archivedLabel)

            assertTrue(waitForClickableNode(instrumentation, ui, timeLabel).performAction(AccessibilityNodeInfo.ACTION_CLICK))
            instrumentation.waitForIdleSync()
            assertEquals(HomeGrouping.Time, latestGrouping)
            waitForNode(instrumentation, ui, archivedLabel)

            assertTrue(waitForClickableNode(instrumentation, ui, branchLabel).performAction(AccessibilityNodeInfo.ACTION_CLICK))
            instrumentation.waitForIdleSync()
            assertTrue(ChatRowDetail.Branch in latestDetails)
            waitForNode(instrumentation, ui, archivedLabel)

            assertTrue(waitForClickableNode(instrumentation, ui, archivedLabel).performAction(AccessibilityNodeInfo.ACTION_CLICK))
            instrumentation.waitForIdleSync()
            assertTrue(latestArchived)
            waitForNode(instrumentation, ui, archivedLabel)
        }
    }

    private fun collectAccessibilityNodes(ui: android.app.UiAutomation): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) {
            result += node
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
        }
        val roots = ui.windows.mapNotNull { it.root }.ifEmpty { listOfNotNull(ui.rootInActiveWindow) }
        roots.forEach(::visit)
        return result
    }

    private fun waitForNode(instrumentation: android.app.Instrumentation, ui: android.app.UiAutomation, label: String): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 5000
        while (SystemClock.uptimeMillis() < deadline) {
            collectAccessibilityNodes(ui).firstOrNull {
                it.text?.toString() == label || it.contentDescription?.toString() == label
            }?.let { return it }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(50)
        }
        fail("Missing $label; visible texts: ${collectAccessibilityNodes(ui).mapNotNull { it.text?.toString() }}")
        error("unreachable")
    }

    private fun waitForClickableNode(instrumentation: android.app.Instrumentation, ui: android.app.UiAutomation, label: String): AccessibilityNodeInfo {
        var node = waitForNode(instrumentation, ui, label)
        while (!node.isClickable && node.parent != null) node = node.parent
        assertTrue("$label row must be clickable", node.isClickable)
        return node
    }

}
