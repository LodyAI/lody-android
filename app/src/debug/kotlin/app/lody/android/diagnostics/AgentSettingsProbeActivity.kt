package app.lody.android.diagnostics

import android.content.res.Configuration
import android.os.Bundle
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.designsystem.LodyTheme
import app.lody.android.home.*
import app.lody.android.runtime.*
import java.util.Locale

/** Synthetic native settings acceptance, without credentials, runtime or network calls. */
class AgentSettingsProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val showcase = intent.getBooleanExtra("quotaShowcase", false)
        val machines = if (showcase) {
            listOf(
                ProviderMachine("online", "MacBook Pro", "darwin", false, true, true),
                ProviderMachine("other", "Workstation", "linux", false, true, true),
            )
        } else {
            listOf(
                ProviderMachine("online", "Studio computer", "darwin", false, true, true, supportsCodexProfiles = true),
                ProviderMachine("other", "Second computer", "linux", false, true, true),
                ProviderMachine("empty", "Empty computer", "linux", false, true, true),
                ProviderMachine("readonly", "Shared computer", "linux", true, true, false),
                ProviderMachine("offline", "Offline computer", "linux", false, false, false),
            )
        }
        var stored = if (showcase) {
            AgentProviders(
                machines,
                listOf(
                    AgentProvider("antigravity", "online", "Antigravity", "", "builtin", "antigravity", "", emptyList(), false),
                    AgentProvider("claude", "online", "Claude", "", "builtin", "claude", "", emptyList(), false),
                    AgentProvider("codex", "online", "Codex", "", "builtin", "codex", "", emptyList(), false),
                    AgentProvider("deepseek", "online", "DeepSeek Harness", "", "builtin", "deepseek", "", emptyList(), false),
                    AgentProvider("grok", "online", "Grok", "", "builtin", "grok", "", emptyList(), false),
                    AgentProvider("kimi", "online", "Kimi Code", "", "builtin", "kimi", "", emptyList(), false),
                ),
                emptyList(),
                listOf(
                    ProviderCatalogEntry("antigravity", "antigravity", "builtin", "antigravity"),
                    ProviderCatalogEntry("claude", "Claude Code", "builtin", "claude"),
                    ProviderCatalogEntry("codex", "Codex", "builtin", "codex"),
                    ProviderCatalogEntry("deepseek", "DeepSeek Harness", "builtin", "deepseek"),
                    ProviderCatalogEntry("grok", "Grok", "builtin", "grok"),
                    ProviderCatalogEntry("kimi", "Kimi Code", "builtin", "kimi"),
                ),
            )
        } else {
            AgentProviders(machines, listOf(
                AgentProvider("shared-provider", "readonly", "Shared assistant", "", "builtin", "codex", "", emptyList(), true),
                AgentProvider("pi-provider", "online", "Pi", "", "builtin", "pi", "", emptyList(), false),
                AgentProvider("other-provider", "other", "Other machine assistant", "", "builtin", "codex", "", emptyList(), false),
                AgentProvider("codex", "online", "Codex", "", "builtin", "codex", "", emptyList(), false),
                AgentProvider("custom", "online", "Custom assistant", "Keep this prompt", "custom", "custom-custom", "agent", listOf("--path", "/a folder"), false),
            ), listOf(ProviderSetup("setup", "online", "Claude", "claude", "failed", 1, true, true, "setup_failed")), listOf(
                ProviderCatalogEntry("codex", "Codex", "builtin", "codex"),
                ProviderCatalogEntry("custom", "Custom", "custom", "custom"),
            ))
        }
        val usageSnapshot = if (showcase) {
            CatalogSnapshot(
                revision = 1,
                projects = emptyList(),
                sessions = emptyList(),
                machineIds = machines.map { it.id },
                agentUsage = mapOf(
                    "online" to ProviderUsage(
                        configs = listOf(
                            ProviderUsageConfig("antigravity", "antigravity", eligible = true, rateLimitsAvailable = true),
                            ProviderUsageConfig("codex", "codex", eligible = true, rateLimitsAvailable = true),
                            ProviderUsageConfig("kimi", "kimi", eligible = true, rateLimitsAvailable = true),
                        ),
                        quotas = listOf(
                            ProviderQuota(
                                "antigravity", "antigravity",
                                UsageQuota(null, listOf(
                                    UsageWindow(null, usedPercent = 3.0, duration = 18_000.0, resetsAt = null),
                                    UsageWindow(null, usedPercent = 8.0, duration = 604_800.0, resetsAt = null),
                                    UsageWindow(null, usedPercent = 1.0, duration = 86_400.0, resetsAt = null),
                                    UsageWindow(null, usedPercent = 0.0, duration = 2_592_000.0, resetsAt = null),
                                )),
                            ),
                            ProviderQuota(
                                "codex", "codex",
                                UsageQuota(null, listOf(
                                    UsageWindow(null, usedPercent = 93.0, duration = 604_800.0, resetsAt = null),
                                    UsageWindow(null, usedPercent = 23.0, duration = 18_000.0, resetsAt = null),
                                )),
                            ),
                            ProviderQuota(
                                "kimi", "kimi",
                                UsageQuota(null, listOf(
                                    UsageWindow(null, usedPercent = 100.0, duration = 18_000.0, resetsAt = null),
                                    UsageWindow(null, usedPercent = 89.0, duration = 604_800.0, resetsAt = null),
                                    UsageWindow(null, usedPercent = 15.0, duration = 86_400.0, resetsAt = null),
                                )),
                            ),
                        ),
                    ),
                ),
            )
        } else {
            null
        }
        var authentication: ProviderAuthState? = null
        val refresh = ProviderRefreshFixture()
        val service = object : AgentProviderService {
            override fun refreshProgress(scope: RuntimeScope) = refresh.progress
            override suspend fun refreshModels(scope: RuntimeScope, machineId: String, id: String) = refresh.run(machineId, id)
            override suspend fun operation(scope: RuntimeScope, machineId: String, id: String?, action: String, cliType: String?, agentType: String?) = ProviderOperation(action, true,
                if (action.startsWith("binary")) "installed" else null, if (action == "pi-extension-scan") listOf(ProviderChoice("/synthetic/extension", "Fixture extension")) else emptyList(), "1.0-fixture", null, null, null)
            override suspend fun detail(scope: RuntimeScope, machineId: String, id: String) = ProviderDetail(id, machineId, "fixture-revision", "Synthetic provider", listOf("EXAMPLE_TOKEN"), emptyMap(), emptyMap(), emptyList(), emptyMap(), null, null,
                ProviderCapabilities(models = listOf(ProviderChoice("fixture-model", "Fixture model"))), true, false, false, supportsPiExtensions = id == "pi-provider", supportsRateLimitsRefresh = true)
            override suspend fun probe(scope: RuntimeScope, machineId: String, id: String) = ProviderProbe(true, false, ProviderCapabilities(models = listOf(ProviderChoice("fixture-model", "Fixture model"))))
            override suspend fun auth(scope: RuntimeScope, request: ProviderAuthRequest): ProviderAuthState {
                val previous = authentication
                authentication = when (request.action) {
                    "start" -> if (request.methodId == null) ProviderAuthState(request.flowId, "method-required", listOf(ProviderChoice("fixture", "Fixture sign in")), emptyList(), null, null, null, false, null)
                        else {
                            check(request.flowId != previous?.flowId) { "Final method selection requires a fresh flow" }
                            ProviderAuthState(request.flowId, "input-required", emptyList(), listOf(ProviderAuthField("fixture-key", "Example key", "secret", true, emptyList())), "fixture-interaction", null, null, false, null)
                        }
                    "submit" -> {
                        check(request.interactionId == "fixture-interaction" && request.values?.get("fixture-key") == "synthetic-key")
                        previous!!.copy(status = "authenticated", fields = emptyList())
                    }
                    "cancel" -> previous!!.copy(status = "cancelled")
                    else -> previous!!
                }
                return authentication!!
            }

            override suspend fun perform(scope: RuntimeScope, action: ProviderAction): AgentProviders {
                stored = when (action) {
                    ProviderAction.List, is ProviderAction.ListMachine -> stored
                    is ProviderAction.Save -> stored.copy(providers = stored.providers.filterNot { it.id == action.id } + action.fields.let {
                        AgentProvider(action.id, action.machineId, it.name, it.prompt, it.cliType, it.agentType, it.command, it.args, false)
                    })
                    is ProviderAction.Delete -> stored.copy(providers = stored.providers.filterNot { it.id == action.base.id })
                    is ProviderAction.Refresh -> stored.copy(authRequired = true)
                    is ProviderAction.RetrySetup -> stored.copy(setups = stored.setups.map { if (it.id == action.setup.id) it.copy(status = "queued", canRetry = false, failureCode = null) else it })
                    is ProviderAction.DeleteSetup -> stored.copy(setups = stored.setups.filterNot { it.id == action.setup.id })
                }
                return stored
            }
        }
        val dark = if (intent.hasExtra("dark")) intent.getBooleanExtra("dark", false) else null
        val localeTag = intent.getStringExtra("locale")
        setContent {
            val baseConfig = LocalConfiguration.current
            val localizedContext = if (!localeTag.isNullOrBlank()) {
                val localizedConfig = Configuration(baseConfig).apply {
                    setLocales(LocaleList(Locale.forLanguageTag(localeTag)))
                }
                LocalContext.current.createConfigurationContext(localizedConfig)
            } else {
                LocalContext.current
            }
            val localizedConfig = if (!localeTag.isNullOrBlank()) {
                Configuration(baseConfig).apply {
                    setLocales(LocaleList(Locale.forLanguageTag(localeTag)))
                }
            } else {
                baseConfig
            }
            CompositionLocalProvider(
                LocalConfiguration provides localizedConfig,
                LocalContext provides localizedContext,
            ) {
                LodyTheme(darkTheme = dark ?: androidx.compose.foundation.isSystemInDarkTheme()) {
                    val workspace = Workspace("workspace", "Example workspace", contentMode = WorkspaceContentMode.PLAINTEXT)
                    val home = ChatListUiState(accountName = "Alex Example", accountEmail = "alex@example.invalid", workspaceName = workspace.name,
                        initial = "E", sync = HomeSyncState.Live, snapshot = usageSnapshot, userId = "fixture",
                        placeholder = "", workspaces = listOf(workspace), workspaceId = workspace.id)
                    var tab by remember { mutableStateOf(HomeTab.Settings) }
                    var page by remember {
                        mutableStateOf(if (intent.getBooleanExtra("agents", true)) SettingsPage.Agents else SettingsPage.Root)
                    }
                    ChatListScreen(
                        state = home,
                        onSelectWorkspace = {},
                        onSignOut = {},
                        onOpenChat = {},
                        onNewChat = {},
                        settingsDeps = SettingsDependencies(agentProviders = service),
                        scope = RuntimeScope("fixture", workspace.id),
                        hostMode = HomeListHostMode.Compact(tab, { tab = it }, page, { page = it }),
                    )
                }
            }
        }
    }
}
