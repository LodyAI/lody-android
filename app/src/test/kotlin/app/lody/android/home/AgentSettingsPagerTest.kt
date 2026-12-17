package app.lody.android.home

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.lody.android.designsystem.LodyTheme
import app.lody.android.navigation.BackGestureContent
import app.lody.android.navigation.pushTransition
import app.lody.android.navigation.rememberBackGesture
import app.lody.android.runtime.AgentProvider
import app.lody.android.runtime.AgentProviders
import app.lody.android.runtime.ProviderAction
import app.lody.android.runtime.ProviderCatalogEntry
import app.lody.android.runtime.ProviderMachine
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class AgentSettingsPagerTest {
    @get:Rule val compose = createComposeRule()

    private val scope = RuntimeScope("account", "workspace")
    private val catalog = listOf(ProviderCatalogEntry("codex", "Codex", "builtin", "codex"))

    private fun createState(
        machines: List<ProviderMachine>,
        providers: List<AgentProvider>,
    ): AgentSettingsState {
        var current = AgentProviders(machines, providers, emptyList(), catalog)
        val service = object : AgentProviderService {
            override suspend fun perform(scope: RuntimeScope, action: ProviderAction): AgentProviders = current
        }
        return AgentSettingsState(service, scope).also { runBlocking { it.refresh() } }
    }

    private fun hostPager(
        initialMachines: List<ProviderMachine>,
        initialProviders: List<AgentProvider>,
        onBack: () -> Unit,
        onStateReady: ((AgentSettingsState, (AgentProviders) -> Unit) -> Unit)? = null,
    ): Pair<() -> String, () -> Int> {
        var selectedId by mutableStateOf(initialMachines.first().id)
        var backCalls = 0
        compose.setContent {
            var snapshot by remember { mutableStateOf(AgentProviders(initialMachines, initialProviders, emptyList(), catalog)) }
            val state = remember {
                AgentSettingsState(
                    object : AgentProviderService {
                        override suspend fun perform(scope: RuntimeScope, action: ProviderAction): AgentProviders = snapshot
                    },
                    scope,
                )
            }
            LaunchedEffect(snapshot) {
                state.refresh()
            }
            onStateReady?.invoke(state) { next -> snapshot = next }
            val route = "agents"
            val gesture = rememberBackGesture(enabled = true, pages = { "agents" to "root" }) {
                backCalls++
                onBack()
            }
            LodyTheme {
                Box(Modifier.size(390.dp, 800.dp)) {
                    BackGestureContent(
                        route = route,
                        gesture = gesture,
                        isRoot = { it == "root" },
                        transitionSpec = { pushTransition(popping = false) },
                    ) { page ->
                        if (page == "root") {
                            Box(Modifier.fillMaxSize())
                        } else {
                            val currentMachines = state.snapshot?.machines.orEmpty()
                            val activeMachine = currentMachines.find { it.id == selectedId } ?: currentMachines.firstOrNull()
                            Box(Modifier.fillMaxSize().testTag("agent-page")) {
                                AgentListScreen(
                                    state = state,
                                    home = ChatListUiState(
                                        workspaceName = "Workspace",
                                        initial = "W",
                                        sync = HomeSyncState.Live,
                                        accountName = "Tester",
                                        timeline = emptyList(),
                                        snapshot = null,
                                        userId = "user",
                                        projects = emptyList(),
                                        placeholder = "",
                                        workspaces = emptyList(),
                                        workspaceId = "workspace",
                                    ),
                                    machine = activeMachine,
                                    cloudInfoMap = emptyMap(),
                                    readyCloudIds = emptySet(),
                                    canChange = activeMachine != null && state.canChange(activeMachine),
                                    onBack = {
                                        backCalls++
                                        onBack()
                                    },
                                    onSelectMachine = { selectedId = it },
                                    onAdd = {},
                                    onEditProvider = {},
                                    onUsage = {},
                                    onRefreshProvider = {},
                                    onDeleteProvider = {},
                                    onRetrySetup = {},
                                    onDeleteSetup = {},
                                )
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        return { selectedId } to { backCalls }
    }

    @Test fun multiMachinePage0SwipeRightTriggersBack() {
        val m1 = ProviderMachine("m1", "MacBook", "darwin", false, true, true)
        val m2 = ProviderMachine("m2", "Linux Box", "linux", false, true, true)
        val p1 = AgentProvider("p1", "m1", "Codex One", "", "builtin", "codex", "", emptyList(), false)
        val p2 = AgentProvider("p2", "m2", "Codex Two", "", "builtin", "codex", "", emptyList(), false)
        var popped = 0
        hostPager(listOf(m1, m2), listOf(p1, p2), onBack = { popped++ })

        compose.onNodeWithText("Codex One").assertIsDisplayed()
        compose.onNodeWithTag("agent-page").performTouchInput {
            down(Offset(100f, 450f))
            moveBy(Offset(40f, 0f), delayMillis = 16L)
            moveBy(Offset(200f, 0f), delayMillis = 16L)
            up()
        }
        compose.waitForIdle()
        assertEquals(1, popped)
    }

    @Test fun multiMachineSwipesBetweenPagesWithoutTriggeringBack() {
        val m1 = ProviderMachine("m1", "MacBook", "darwin", false, true, true)
        val m2 = ProviderMachine("m2", "Linux Box", "linux", false, true, true)
        val p1 = AgentProvider("p1", "m1", "Codex One", "", "builtin", "codex", "", emptyList(), false)
        val p2 = AgentProvider("p2", "m2", "Codex Two", "", "builtin", "codex", "", emptyList(), false)
        val (selectedId, backCalls) = hostPager(listOf(m1, m2), listOf(p1, p2), onBack = {})

        compose.onNodeWithText("Codex One").assertIsDisplayed()
        // Page 0 swipe left -> Page 1
        compose.onNodeWithTag("agent-page").performTouchInput {
            down(Offset(300f, 450f))
            moveBy(Offset(-220f, 0f), delayMillis = 32L)
            up()
        }
        compose.waitForIdle()
        assertEquals(0, backCalls())
        assertEquals("m2", selectedId())
        compose.onNodeWithText("Codex Two").assertIsDisplayed()

        // Page 1 swipe right -> Page 0 (does NOT trigger back)
        compose.onNodeWithTag("agent-page").performTouchInput {
            down(Offset(100f, 450f))
            moveBy(Offset(220f, 0f), delayMillis = 32L)
            up()
        }
        compose.waitForIdle()
        assertEquals(0, backCalls())
        assertEquals("m1", selectedId())
        compose.onNodeWithText("Codex One").assertIsDisplayed()
    }

    @Test fun cancellingBackSwipeOnPage0DoesNotPopOrSwitchToPage1() {
        val m1 = ProviderMachine("m1", "MacBook", "darwin", false, true, true)
        val m2 = ProviderMachine("m2", "Linux Box", "linux", false, true, true)
        val p1 = AgentProvider("p1", "m1", "Codex One", "", "builtin", "codex", "", emptyList(), false)
        val p2 = AgentProvider("p2", "m2", "Codex Two", "", "builtin", "codex", "", emptyList(), false)
        val (selectedId, backCalls) = hostPager(listOf(m1, m2), listOf(p1, p2), onBack = {})

        // Drag right past handoff slop, then drag back left past origin without releasing (below 1/3 width threshold).
        compose.onNodeWithTag("agent-page").performTouchInput {
            down(Offset(140f, 450f))
            moveBy(Offset(30f, 0f), delayMillis = 16L)
            moveBy(Offset(40f, 0f), delayMillis = 16L)
            moveBy(Offset(-60f, 0f), delayMillis = 16L)
            up()
        }
        compose.waitForIdle()
        assertEquals(0, backCalls())
        assertEquals("m1", selectedId())
        compose.onNodeWithText("Codex One").assertIsDisplayed()
    }

    @Test fun singleMachineSwipeRightTriggersBack() {
        val m1 = ProviderMachine("m1", "MacBook", "darwin", false, true, true)
        val p1 = AgentProvider("p1", "m1", "Codex Solo", "", "builtin", "codex", "", emptyList(), false)
        val (_, backCalls) = hostPager(listOf(m1), listOf(p1), onBack = {})

        compose.onNodeWithText("Codex Solo").assertIsDisplayed()
        compose.onNodeWithTag("agent-page").performTouchInput {
            down(Offset(100f, 450f))
            moveBy(Offset(40f, 0f), delayMillis = 16L)
            moveBy(Offset(200f, 0f), delayMillis = 16L)
            up()
        }
        compose.waitForIdle()
        assertEquals(1, backCalls())
    }

    @Test fun chipTapAndMachineReorderAnchorByMachineId() {
        val m1 = ProviderMachine("m1", "MacBook", "darwin", false, true, true)
        val m2 = ProviderMachine("m2", "Linux Box", "linux", false, true, true)
        val m3 = ProviderMachine("m3", "Cloud Dev", "linux", false, true, true)
        val p1 = AgentProvider("p1", "m1", "Codex One", "", "builtin", "codex", "", emptyList(), false)
        val p2 = AgentProvider("p2", "m2", "Codex Two", "", "builtin", "codex", "", emptyList(), false)
        val p3 = AgentProvider("p3", "m3", "Codex Three", "", "builtin", "codex", "", emptyList(), false)
        var updateSnapshot: ((AgentProviders) -> Unit)? = null

        val (selectedId, _) = hostPager(
            initialMachines = listOf(m1, m2, m3),
            initialProviders = listOf(p1, p2, p3),
            onBack = {},
            onStateReady = { _, setter -> updateSnapshot = setter },
        )

        // Tap chip 3 directly (skipping page 2)
        compose.onNodeWithText("Cloud Dev").performClick()
        compose.waitForIdle()
        assertEquals("m3", selectedId())
        compose.onNodeWithText("Codex Three").assertIsDisplayed()

        // Reorder machines in background refresh: m3 moves to index 0 -> pager stays anchored on m3
        compose.runOnIdle {
            updateSnapshot?.invoke(
                AgentProviders(
                    machines = listOf(m3, m1, m2),
                    providers = listOf(p1, p2, p3),
                    setups = emptyList(),
                    catalog = catalog,
                ),
            )
        }
        compose.waitForIdle()
        assertEquals("m3", selectedId())
        compose.onNodeWithText("Codex Three").assertIsDisplayed()
    }

    @Test fun reorderingABToBAAnchorsOnAWithoutSpuriousSelectMachine() {
        val m1 = ProviderMachine("m1", "MacBook", "darwin", false, true, true)
        val m2 = ProviderMachine("m2", "Linux Box", "linux", false, true, true)
        val p1 = AgentProvider("p1", "m1", "Codex One", "", "builtin", "codex", "", emptyList(), false)
        val p2 = AgentProvider("p2", "m2", "Codex Two", "", "builtin", "codex", "", emptyList(), false)
        val selectCalls = mutableListOf<String>()
        var updateSnapshot: ((AgentProviders) -> Unit)? = null

        compose.setContent {
            var selectedId by remember { mutableStateOf("m1") }
            var snapshot by remember { mutableStateOf(AgentProviders(listOf(m1, m2), listOf(p1, p2), emptyList(), catalog)) }
            val state = remember {
                AgentSettingsState(
                    object : AgentProviderService {
                        override suspend fun perform(scope: RuntimeScope, action: ProviderAction): AgentProviders = snapshot
                    },
                    scope,
                )
            }
            LaunchedEffect(snapshot) { state.refresh() }
            updateSnapshot = { next -> snapshot = next }

            val gesture = rememberBackGesture(enabled = true, pages = { "agents" to "root" }) {}
            LodyTheme {
                Box(Modifier.size(390.dp, 800.dp)) {
                    BackGestureContent(
                        route = "agents",
                        gesture = gesture,
                        isRoot = { it == "root" },
                        transitionSpec = { pushTransition(popping = false) },
                    ) {
                        val currentMachines = state.snapshot?.machines.orEmpty()
                        val activeMachine = currentMachines.find { it.id == selectedId } ?: currentMachines.firstOrNull()
                        AgentListScreen(
                            state = state,
                            home = ChatListUiState(
                                workspaceName = "Workspace",
                                initial = "W",
                                sync = HomeSyncState.Live,
                                accountName = "Tester",
                                timeline = emptyList(),
                                snapshot = null,
                                userId = "user",
                                projects = emptyList(),
                                placeholder = "",
                                workspaces = emptyList(),
                                workspaceId = "workspace",
                            ),
                            machine = activeMachine,
                            cloudInfoMap = emptyMap(),
                            readyCloudIds = emptySet(),
                            canChange = activeMachine != null && state.canChange(activeMachine),
                            onBack = {},
                            onSelectMachine = { id ->
                                selectCalls.add(id)
                                selectedId = id
                            },
                            onAdd = {},
                            onEditProvider = {},
                            onUsage = {},
                            onRefreshProvider = {},
                            onDeleteProvider = {},
                            onRetrySetup = {},
                            onDeleteSetup = {},
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Codex One").assertIsDisplayed()

        // Background refresh reorders [m1, m2] -> [m2, m1] while user is on m1 (index 0)
        compose.runOnIdle {
            updateSnapshot?.invoke(AgentProviders(listOf(m2, m1), listOf(p1, p2), emptyList(), catalog))
        }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), selectCalls)
        compose.onNodeWithText("Codex One").assertIsDisplayed()
    }

    @Test fun removingSelectedMachineAnchorsToRemainingMachineWithoutCrash() {
        val m1 = ProviderMachine("m1", "MacBook", "darwin", false, true, true)
        val m2 = ProviderMachine("m2", "Linux Box", "linux", false, true, true)
        val m3 = ProviderMachine("m3", "Cloud Dev", "linux", false, true, true)
        val p1 = AgentProvider("p1", "m1", "Codex One", "", "builtin", "codex", "", emptyList(), false)
        val p2 = AgentProvider("p2", "m2", "Codex Two", "", "builtin", "codex", "", emptyList(), false)
        val p3 = AgentProvider("p3", "m3", "Codex Three", "", "builtin", "codex", "", emptyList(), false)
        var updateSnapshot: ((AgentProviders) -> Unit)? = null

        val (selectedId, _) = hostPager(
            initialMachines = listOf(m1, m2, m3),
            initialProviders = listOf(p1, p2, p3),
            onBack = {},
            onStateReady = { _, setter -> updateSnapshot = setter },
        )

        compose.onNodeWithText("Cloud Dev").performClick()
        compose.waitForIdle()
        assertEquals("m3", selectedId())
        compose.onNodeWithText("Codex Three").assertIsDisplayed()

        // Background refresh removes the selected machine (page 2 of 3): page count shrinks to 2.
        compose.runOnIdle {
            updateSnapshot?.invoke(
                AgentProviders(
                    machines = listOf(m1, m2),
                    providers = listOf(p1, p2),
                    setups = emptyList(),
                    catalog = catalog,
                ),
            )
        }
        compose.waitForIdle()
        compose.onNodeWithText("Codex One").assertIsDisplayed()
        compose.onNodeWithText("Codex Three").assertDoesNotExist()
    }

    @Test fun nestedBackGestureContentPreservesOuterHandoffForAgentListRoot() {
        val m1 = ProviderMachine("m1", "MacBook", "darwin", false, true, true)
        val m2 = ProviderMachine("m2", "Linux Box", "linux", false, true, true)
        val p1 = AgentProvider("p1", "m1", "Codex One", "", "builtin", "codex", "", emptyList(), false)
        val p2 = AgentProvider("p2", "m2", "Codex Two", "", "builtin", "codex", "", emptyList(), false)
        var outerPopped = 0
        var selectedId by mutableStateOf("m1")

        compose.setContent {
            val state = remember {
                createState(listOf(m1, m2), listOf(p1, p2))
            }
            val outerGesture = rememberBackGesture(enabled = true, pages = { "SettingsAgents" to "SettingsRoot" }) {
                outerPopped++
            }
            val innerGesture = rememberBackGesture(enabled = false, pages = { null }) {}
            LodyTheme {
                Box(Modifier.size(390.dp, 800.dp)) {
                    // Outer SettingsNavigator (non-root)
                    BackGestureContent(
                        route = "SettingsAgents",
                        gesture = outerGesture,
                        isRoot = { it == "SettingsRoot" },
                        transitionSpec = { pushTransition(popping = false) },
                    ) { outerPage ->
                        if (outerPage == "SettingsRoot") {
                            Box(Modifier.fillMaxSize())
                        } else {
                            // Inner AgentSettingsScreen (root = AgentRoute.List)
                            BackGestureContent(
                                route = "AgentRouteList",
                                gesture = innerGesture,
                                isRoot = { it == "AgentRouteList" },
                                transitionSpec = { pushTransition(popping = false) },
                            ) {
                                val currentMachines = state.snapshot?.machines.orEmpty()
                                val activeMachine = currentMachines.find { it.id == selectedId } ?: currentMachines.firstOrNull()
                                Box(Modifier.fillMaxSize().testTag("nested-agent-page")) {
                                    AgentListScreen(
                                        state = state,
                                        home = ChatListUiState(
                                            workspaceName = "Workspace",
                                            initial = "W",
                                            sync = HomeSyncState.Live,
                                            accountName = "Tester",
                                            timeline = emptyList(),
                                            snapshot = null,
                                            userId = "user",
                                            projects = emptyList(),
                                            placeholder = "",
                                            workspaces = emptyList(),
                                            workspaceId = "workspace",
                                        ),
                                        machine = activeMachine,
                                        cloudInfoMap = emptyMap(),
                                        readyCloudIds = emptySet(),
                                        canChange = activeMachine != null && state.canChange(activeMachine),
                                        onBack = { outerPopped++ },
                                        onSelectMachine = { selectedId = it },
                                        onAdd = {},
                                        onEditProvider = {},
                                        onUsage = {},
                                        onRefreshProvider = {},
                                        onDeleteProvider = {},
                                        onRetrySetup = {},
                                        onDeleteSetup = {},
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()

        // 1) Page 0 swipe left -> Page 1 (does not trigger outer onBack)
        compose.onNodeWithTag("nested-agent-page").performTouchInput {
            down(Offset(300f, 450f))
            moveBy(Offset(-220f, 0f), delayMillis = 32L)
            up()
        }
        compose.waitForIdle()
        assertEquals(0, outerPopped)
        assertEquals("m2", selectedId)

        // 2) Page 1 swipe right -> Page 0 (does not trigger outer onBack)
        compose.onNodeWithTag("nested-agent-page").performTouchInput {
            down(Offset(100f, 450f))
            moveBy(Offset(220f, 0f), delayMillis = 32L)
            up()
        }
        compose.waitForIdle()
        assertEquals(0, outerPopped)
        assertEquals("m1", selectedId)

        // 3) Page 0 swipe right -> penetrates inner root and triggers outer SettingsNavigator onBack
        compose.onNodeWithTag("nested-agent-page").performTouchInput {
            down(Offset(100f, 450f))
            moveBy(Offset(40f, 0f), delayMillis = 16L)
            moveBy(Offset(200f, 0f), delayMillis = 16L)
            up()
        }
        compose.waitForIdle()
        assertEquals(1, outerPopped)
    }
}
