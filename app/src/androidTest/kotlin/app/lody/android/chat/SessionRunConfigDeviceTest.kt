package app.lody.android.chat

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lody.android.LodyApplication
import app.lody.android.R
import app.lody.android.create.CreateSessionScreen
import app.lody.android.create.CreationService
import app.lody.android.designsystem.LodyTheme
import app.lody.android.diagnostics.CreateSessionProbeActivity
import app.lody.android.runtime.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end Android Compose verification on the real `ChatScreen` and `CreateSessionScreen`
 * entry points: reproduces a Desktop-created session with `medium` reasoning effort while the
 * provider capability probe reports `defaultEffort = "low"`, verifies `Medium` displays without
 * sending, verifies interactive picker updates live, and verifies no artificial "Default" / "默认"
 * placeholder appears in either composer sheet.
 */
@RunWith(AndroidJUnit4::class)
class SessionRunConfigDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val ui get() = instrumentation.uiAutomation
    private val targetContext get() = instrumentation.targetContext

    private val testScope = RuntimeScope("test-run-config-account", "test-run-config-ws")

    private val codexCapability = CreationCapability(
        machineId = "m1",
        cliType = "builtin",
        agentType = "codex",
        models = listOf(
            CreationChoice("gpt-5-mini", "GPT-5 Mini"),
            CreationChoice("gpt-5.4", "GPT-5.4"),
        ),
        modes = listOf(
            CreationChoice("read-only", "Read only"),
            CreationChoice("agent-auto-review", "Auto"),
        ),
        efforts = mapOf(
            "gpt-5-mini" to listOf("low", "medium"),
            "gpt-5.4" to listOf("low", "medium", "high"),
        ),
        agentConfigId = "a-codex",
        defaultModelId = "gpt-5-mini",
        defaultEfforts = listOf("low", "medium", "high"),
        defaultEffort = "low",
        switches = listOf(
            CreationConfigOption("collaboration_mode", "collaboration_mode", "select", "default", listOf("default", "plan"), name = "Collaboration"),
            CreationConfigOption("fast-mode", null, "boolean", false, name = "Fast"),
            CreationConfigOption("web_search", null, "boolean", false, name = "Web search"),
        ),
        fastModes = mapOf("gpt-5-mini" to false, "gpt-5.4" to true),
        effortOption = CreationSelectOption(
            id = "reasoning_effort",
            name = "Reasoning effort",
            category = "thought_level",
            currentValue = "low",
            options = listOf(
                CreationChoice("low", "Low"),
                CreationChoice("medium", "Medium"),
                CreationChoice("high", "High"),
            ),
        ),
        extraSelectOptions = listOf(
            CreationSelectOption(
                id = "verbosity",
                name = "Verbosity",
                category = null,
                currentValue = "balanced",
                options = listOf(
                    CreationChoice("concise", "Concise"),
                    CreationChoice("balanced", "Balanced"),
                    CreationChoice("detailed", "Detailed"),
                ),
            ),
        ),
    )

    private val testOptions = CreationOptions(
        agents = listOf(
            CreationAgent("a-codex", "Codex", "m1", "builtin", "codex"),
            CreationAgent("a-claude", "Claude", "m1", "builtin", "claude"),
        ),
        capabilities = listOf(codexCapability),
        availability = "online",
        onlineMachineIds = setOf("m1"),
    )

    private fun fakeCreationService(): CreationService = object : CreationService {
        override suspend fun cachedOptions(scope: RuntimeScope, projectId: String?): CreationOptions = testOptions
        override suspend fun options(scope: RuntimeScope, projectId: String?): CreationOptions = testOptions
        override fun observeOptions(scope: RuntimeScope): Flow<CreationOptions?> = flowOf(testOptions)
        override suspend fun cachedRoles(scope: RuntimeScope): List<AgentRole> = emptyList()
        override suspend fun roles(scope: RuntimeScope): List<AgentRole> = emptyList()
        override fun observeRoles(scope: RuntimeScope): Flow<List<AgentRole>?> = flowOf(emptyList())
        override suspend fun mcpCatalog(scope: RuntimeScope): McpCatalog = McpCatalog()
        override fun observeMcpCatalog(scope: RuntimeScope): Flow<McpCatalog?> = flowOf(McpCatalog())
    }

    private fun allNodes(): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) {
            result += node
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
        }
        val roots = ui.windows.mapNotNull { it.root }.ifEmpty { listOfNotNull(ui.rootInActiveWindow) }
        roots.forEach(::visit)
        return result
    }

    private fun waitForNode(
        description: String,
        timeoutMs: Long = 10_000L,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            allNodes().firstOrNull(predicate)?.let { return it }
            SystemClock.sleep(50)
        }
        val dump = allNodes().mapNotNull { n ->
            val t = n.text?.toString()
            val d = n.contentDescription?.toString()
            if (t != null || d != null) "text=$t desc=$d" else null
        }.distinct().joinToString(" | ")
        throw AssertionError("Timed out waiting for $description. Visible nodes: $dump")
    }

    private fun clickNode(node: AccessibilityNodeInfo) {
        var current: AccessibilityNodeInfo? = node
        while (current != null && !current.isClickable) current = current.parent
        assertNotNull("Expected clickable ancestor for ${node.text ?: node.contentDescription}", current)
        assertTrue("Click failed for ${node.text ?: node.contentDescription}", current!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        SystemClock.sleep(300)
    }

    private fun assertNoDefaultPlaceholderVisible(context: String) {
        val defaultWord = targetContext.getString(R.string.create_default)
        val offenders = allNodes().filter { node ->
            val text = node.text?.toString()?.trim()
            text != null && (text.equals(defaultWord, ignoreCase = true) || text == "默认" || text.equals("Default", ignoreCase = true))
        }
        assertTrue(
            "$context: unexpected Default/默认 placeholder visible: ${offenders.map { it.text }}",
            offenders.isEmpty(),
        )
    }

    private class FakeSessionRuntime(
        override val scope: RuntimeScope,
        private val options: CreationOptions,
        private val eventsFlow: MutableSharedFlow<RuntimeEmission>,
        private val watchStarted: CompletableDeferred<Unit>,
    ) : CloudRuntime {
        private val mutableState = MutableStateFlow(RuntimeStatus(phase = RuntimePhase.READY, generation = 1))
        override val state: StateFlow<RuntimeStatus> = mutableState.asStateFlow()
        override val events: Flow<RuntimeEmission> = eventsFlow.asSharedFlow()
        override suspend fun start() {}
        override suspend fun stop() {}
        override suspend fun setActive(active: Boolean) {}
        override suspend fun execute(command: RuntimeCommand): RuntimeResult = when (command) {
            is RuntimeCommand.WatchSession -> {
                watchStarted.complete(Unit)
                RuntimeResult.Accepted
            }
            is RuntimeCommand.CloseSession -> RuntimeResult.Accepted
            is RuntimeCommand.GetCreationOptions -> RuntimeResult.Options(options)
            is RuntimeCommand.ListAgentRoles -> RuntimeResult.Roles(emptyList())
            is RuntimeCommand.ListMcpCatalog -> RuntimeResult.McpCatalog(McpCatalog())
            else -> RuntimeResult.Accepted
        }
    }

    @Test
    fun desktopCreatedMediumEffortSessionDisplaysMediumWithoutSendingAndUpdatesLiveOnPick() {
        val sessionId = "desktop-medium-session"
        val runtimeEvents = MutableSharedFlow<RuntimeEmission>(extraBufferCapacity = 16)
        val watchStarted = CompletableDeferred<Unit>()
        val owner = RuntimeOwner({ FakeSessionRuntime(it, testOptions, runtimeEvents, watchStarted) }, Dispatchers.Main.immediate)
        val repository = ChatRepository(owner)
        val session = CatalogSession(
            id = sessionId,
            machineId = "m1",
            projectId = "github:lody/app",
            title = "Desktop Medium Session",
            status = "idle",
            archived = false,
            pinned = false,
            createdAt = "2026-12-09T05:00:00Z",
            cliType = "builtin",
            agentType = "codex",
            agentConfigId = "a-codex",
            modelName = "GPT-5.4",
        )

        val app = targetContext.applicationContext as LodyApplication
        val previousCreation = app.creation
        try {
            runBlocking(Dispatchers.Main.immediate) { owner.activate(testScope) }
            app.creation = fakeCreationService()

            ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        LodyTheme {
                            ChatScreen(
                                repository = repository,
                                scope = testScope,
                                id = sessionId,
                                context = ChatContext(
                                    title = session.title,
                                    session = session,
                                    machineName = "MacBook Pro",
                                    agentConfigName = "Codex",
                                    machineCapabilities = mapOf("sessionAgentSwitch" to 1),
                                ),
                                onBack = {},
                            )
                        }
                    }
                }

                // Wait until ChatRepository.observe has subscribed and issued WatchSession.
                runBlocking { withTimeout(15_000L) { watchStarted.await() } }

                // Before live snapshot arrives, verify no fake "Low" effort is announced on the composer.
                val runConfigPrefix = targetContext.getString(R.string.chat_run_config)
                val preSyncButton = waitForNode("pre-sync composer button") {
                    it.contentDescription?.toString()?.startsWith(runConfigPrefix) == true
                }
                assertFalse(
                    "Before sync arrives, composer must not show probe default Low: ${preSyncButton.contentDescription}",
                    preSyncButton.contentDescription?.toString()?.contains("Low") == true,
                )

                // Emit live snapshot from Desktop session (GPT-5.4 + Medium effort + Auto mode + Concise verbosity).
                assertTrue(
                    runtimeEvents.tryEmit(
                        RuntimeEmission(
                            generation = 1,
                            event = RuntimeEvent.SessionUpdated(
                                SessionSnapshot(
                                    id = sessionId,
                                    status = "live",
                                    messages = listOf(
                                        SessionMessage("u1", "user", "Explain this diff", streaming = false, metadata = mapOf("modeId" to "agent-auto-review")),
                                        SessionMessage("a1", "assistant", "Done.", streaming = false, metadata = mapOf("modelId" to "gpt-5.4", "name" to "GPT-5.4", "thoughtLevel" to "medium")),
                                    ),
                                    composer = RunChoice(
                                        modelId = "gpt-5.4",
                                        modeId = "agent-auto-review",
                                        effort = "medium",
                                        configOptionValues = mapOf("verbosity" to "concise", "web_search" to true),
                                    ),
                                    composerTurnKey = "turn:u1",
                                ),
                            ),
                        ),
                    ),
                )

                // Without sending any message, the composer immediately exposes GPT-5.4 and Medium (not Low).
                val syncedButton = waitForNode("composer showing Medium without send") {
                    val desc = it.contentDescription?.toString().orEmpty()
                    desc.startsWith(runConfigPrefix) && desc.contains("GPT-5.4") && desc.contains("Medium")
                }
                assertFalse(
                    "Composer must not show Low when session is Medium: ${syncedButton.contentDescription}",
                    syncedButton.contentDescription?.toString()?.contains("Low") == true,
                )

                // Open the bottom RunConfigSheet and verify every row + dropdown has zero "Default" / "默认" entries.
                clickNode(syncedButton)

                waitForNode("RunConfigSheet GPT-5.4") { it.text?.toString() == "GPT-5.4" }
                waitForNode("RunConfigSheet Medium") { it.text?.toString() == "Medium" }
                waitForNode("RunConfigSheet Auto") { it.text?.toString() == "Auto" }
                waitForNode("RunConfigSheet Concise") { it.text?.toString() == "Concise" }
                assertNoDefaultPlaceholderVisible("ChatScreen RunConfigSheet collapsed rows")

                // Expand Model, Mode, and Verbosity dropdowns and verify no Default / 默认.
                clickNode(waitForNode("Model row") { it.text?.toString() == targetContext.getString(R.string.create_model) })
                waitForNode("Model GPT-5 Mini option") { it.text?.toString() == "GPT-5 Mini" }
                assertNoDefaultPlaceholderVisible("ChatScreen Model dropdown")

                clickNode(waitForNode("Mode row") { it.text?.toString() == targetContext.getString(R.string.create_mode) })
                waitForNode("Mode Read only option") { it.text?.toString() == "Read only" }
                assertNoDefaultPlaceholderVisible("ChatScreen Mode dropdown")

                clickNode(waitForNode("Verbosity row") { it.text?.toString() == "Verbosity" })
                waitForNode("Verbosity Detailed option") { it.text?.toString() == "Detailed" }
                assertNoDefaultPlaceholderVisible("ChatScreen Verbosity dropdown")

                // Expand Reasoning dropdown, verify no Default / 默认, then select "High" and verify sheet + composer update live.
                clickNode(waitForNode("Reasoning row") { it.text?.toString() == targetContext.getString(R.string.create_effort) })
                val highOption = waitForNode("Reasoning High option") { it.text?.toString() == "High" }
                assertNoDefaultPlaceholderVisible("ChatScreen Reasoning dropdown")
                clickNode(highOption)

                waitForNode("RunConfigSheet updated to High") { it.text?.toString() == "High" }
                ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                val edited = waitForNode("composer updated to High") {
                    val desc = it.contentDescription?.toString().orEmpty()
                    desc.startsWith(runConfigPrefix) && desc.contains("GPT-5.4") && desc.contains("High")
                }

                clickNode(edited)
                clickNode(waitForNode("Agent row") { it.text?.toString() == targetContext.getString(R.string.create_agent) })
                clickNode(waitForNode("Claude option") { it.text?.toString() == "Claude" })
                ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                clickNode(waitForNode("staged switch") {
                    it.contentDescription?.toString() == targetContext.getString(R.string.session_switch_warning)
                })
                waitForNode("context warning") { it.text?.toString() == targetContext.getString(R.string.session_switch_message) }
                clickNode(waitForNode("undo") { it.text?.toString() == targetContext.getString(R.string.session_switch_revert) })
                waitForNode("restored provider") { it.contentDescription?.toString()?.contains("GPT-5.4") == true }
            }
        } finally {
            app.creation = previousCreation
            runBlocking(Dispatchers.Main.immediate) { owner.clear() }
        }
    }

    @Test
    fun createSessionRunConfigSheetHasNoDefaultPlaceholderAndDoesNotCarryProbeLowAcrossModels() {
        val catalog = CatalogSnapshot(
            revision = 1,
            projects = emptyList(),
            sessions = emptyList(),
            machineIds = listOf("m1"),
            machineNames = mapOf("m1" to "MacBook Pro"),
        )

        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        CreateSessionScreen(
                            snapshot = catalog,
                            repository = fakeCreationService(),
                            runtimeScope = testScope,
                            onSubmit = {},
                            onBack = {},
                        )
                    }
                }
            }

            // Open RunConfigSheet from the CreateSessionScreen composer chip.
            val chip = waitForNode("create run-config chip") {
                it.text?.toString()?.contains("GPT-5 Mini") == true
            }
            clickNode(chip)

            waitForNode("Create sheet GPT-5 Mini") { it.text?.toString() == "GPT-5 Mini" }
            waitForNode("Create sheet Low") { it.text?.toString() == "Low" }
            waitForNode("Create sheet Balanced") { it.text?.toString() == "Balanced" }
            assertNoDefaultPlaceholderVisible("CreateSessionScreen initial RunConfigSheet")

            // Switch model from GPT-5 Mini to GPT-5.4: Reasoning must not show Default/默认 or carry GPT-5 Mini's Low.
            clickNode(waitForNode("Create Model row") { it.text?.toString() == targetContext.getString(R.string.create_model) })
            clickNode(waitForNode("Create GPT-5.4 option") { it.text?.toString() == "GPT-5.4" })

            waitForNode("Create sheet unresolved dash after model switch") { it.text?.toString() == "—" }
            assertNoDefaultPlaceholderVisible("CreateSessionScreen after switching model")
        }
    }
}
