package app.lody.android.diagnostics

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import app.lody.android.create.*
import app.lody.android.designsystem.*
import app.lody.android.runtime.*
import kotlinx.coroutines.delay

/** Offline UI fixture: production page, deterministic service, no account or network access. */
class CreateSessionProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val presenceMode = intent.getStringExtra("presence")
        val branchMode = intent.getStringExtra("branches")
        val refresh = ProviderRefreshFixture()
        val service = object : CreationService {
            override suspend fun refreshableAgents(scope: RuntimeScope, machineId: String) =
                if (presenceMode == "refresh" && machineId == "machine") setOf("agent") else emptySet()
            override fun agentRefreshProgress(scope: RuntimeScope) = refresh.progress
            override suspend fun refreshAgent(scope: RuntimeScope, machineId: String, agentConfigId: String) =
                refresh.run(machineId, agentConfigId)
            override suspend fun cachedBranches(scope: RuntimeScope, repo: String) =
                if (branchMode == "cold") null else BranchCache(BranchPage(listOf("main", "feature/cached"), "main"), "feature/cached")
            override suspend fun branches(scope: RuntimeScope, repo: String, page: Int): BranchPage {
                delay(12000)
                check(branchMode != "failed") { "fixture_offline" }
                return BranchPage(listOf("main", "feature/cached", "feature/refreshed"), "main")
            }
            override suspend fun options(scope: RuntimeScope, projectId: String?) = if (presenceMode == "refresh") {
                val model = if (refresh.refreshed) "GPT-5.4" else "GPT-5.3-Codex"
                val effort = if (refresh.refreshed) "high" else "medium"
                val mode = if (refresh.refreshed) CreationChoice("read-only", "Read only") else CreationChoice("agent-auto-review", "Auto review")
                CreationOptions(
                    listOf(CreationAgent("agent", "Codex", "machine", "builtin", "codex"),
                        CreationAgent("claude", "Claude Code", "machine", "builtin", "claude")),
                    listOf(CreationCapability("machine", "builtin", "codex", listOf(CreationChoice(model, model)),
                        listOf(mode), mapOf(model to listOf(effort)), defaultModelId = model, defaultEffort = effort,
                        modeOption = CreationSelectOption("mode", "Mode", "mode", mode.id, listOf(mode)))),
                    onlineMachineIds = setOf("machine"),
                )
            } else CreationOptions(
                listOf(CreationAgent("agent", "Fixture assistant", "machine", "builtin", "fixture")),
                listOf(CreationCapability("machine", "builtin", "fixture", listOf(CreationChoice("model", "Fixture model")), listOf(CreationChoice("auto", "Automatic")), mapOf("model" to listOf("low", "high")))),
                onlineMachineIds = if (presenceMode == "mixed") setOf("machine", "empty") else null,
            )
        }
        val baseCatalog = CatalogSnapshot(1, if (branchMode == null) emptyList() else listOf(CatalogProject("github:Fixture/Repo", "", "Fixture/Repo", "")), emptyList(), listOf("machine"), mapOf("machine" to "Fixture computer"))
        val catalog = if (presenceMode == "mixed") baseCatalog.copy(
            machineIds = listOf("offline", "machine", "empty", "offline2"),
            machineNames = mapOf("offline" to "Offline desktop", "machine" to "Online computer", "empty" to "Online without assistants", "offline2" to "Offline server"),
        ) else baseCatalog
        setContent {
            LodyTheme {
                val chatScope = RuntimeScope("fixture", "workspace")
                val applicationOwner = application as app.lody.android.LodyApplication
                val chat = remember { app.lody.android.chat.ChatRepository(applicationOwner.runtimeOwner) }
                var submitted by remember { mutableStateOf<CreateRequest?>(null) }
                val entries by applicationOwner.sessionOutbox.state.collectAsState()
                val request = submitted
                if (request == null) {
                    CreateSessionScreen(catalog, service, chatScope,
                        onSubmit = { choice ->
                            // The application outbox owns the write, as in the real app.
                            applicationOwner.sessionOutbox.submitCreation(chatScope, choice)
                            submitted = choice
                        },
                        onBack = { finish() })
                } else {
                    val session = entries[applicationOwner.sessionOutbox.key(chatScope, request.sessionId)]?.optimisticSession
                        ?: CatalogSession(request.sessionId, request.machineId, request.projectId ?: "${request.machineId}:unassigned", request.optimisticTitle, "idle", false, false, "")
                    app.lody.android.chat.ChatScreen(chat, chatScope, request.sessionId,
                        app.lody.android.chat.ChatContext(session.title, session = session),
                        onBack = { finish() })
                }
            }
        }
    }
}
