package app.lody.android.diagnostics

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.designsystem.LodyTheme
import app.lody.android.home.ChatListUiState
import app.lody.android.home.GitHubProjectItem
import app.lody.android.home.HomeSyncState
import app.lody.android.home.ProjectGroupsScreen
import app.lody.android.home.ProjectSettingsService
import app.lody.android.home.ProjectVisibilityService
import app.lody.android.home.VisibilityRow
import app.lody.android.home.VisibilitySnapshot
import app.lody.android.runtime.CatalogProject
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.ProjectDefaultMcpServer
import app.lody.android.runtime.ProjectDefaultMcpState
import app.lody.android.runtime.ProjectHistoryItem
import app.lody.android.runtime.ProjectHistoryItemStatus
import app.lody.android.runtime.ProjectHistoryProviderRef
import app.lody.android.runtime.ProjectHistoryProviderState
import app.lody.android.runtime.ProjectHistorySyncSummary
import app.lody.android.runtime.ProjectSettingsAction
import app.lody.android.runtime.ProjectSettingsOutcome
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.WorktreeScriptConfig

/** Debug-only Settings › Projects fixture for interactive UI & screenshot verification. */
class ProjectSettingsProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = intent.getBooleanExtra("dark", false)
        val bars = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)

        val scope = RuntimeScope("u-owner", "ws-fixture")
        val workspace = Workspace(
            id = "ws-fixture",
            name = "Lody Team",
            slug = "lody-team",
            image = null,
            contentMode = WorkspaceContentMode.PLAINTEXT,
        )
        val sessions = (1..14).map { i ->
            CatalogSession(
                id = "s-mob-$i",
                machineId = "m1",
                projectId = "m1:local:same",
                title = "Session $i",
                status = "idle",
                archived = false,
                pinned = false,
                createdAt = "2026-12-10T10:00:00Z",
            )
        } + (1..3).map { i ->
            CatalogSession(
                id = "s-ds-$i",
                machineId = "m1",
                projectId = "m1:local:unregistered",
                title = "Design $i",
                status = "idle",
                archived = false,
                pinned = false,
                createdAt = "2026-12-10T09:00:00Z",
            )
        }
        val catalog = CatalogSnapshot(
            revision = 1L,
            projects = listOf(
                CatalogProject("m1:local:same", "m1", "lody-mobile", "/Users/leon/work/lody-mobile"),
                CatalogProject("m1:local:unregistered", "m1", "design-system", "/Users/leon/work/design-system"),
                CatalogProject("m2:local:same", "m2", "backend-api", "/Users/alice/backend-api"),
            ),
            sessions = sessions,
            machineIds = listOf("m1", "m2"),
            machineNames = mapOf("m1" to "Studio Mac", "m2" to "Alice MacBook"),
            machineOs = mapOf("m1" to "darwin", "m2" to "darwin"),
        )
        val home = ChatListUiState(
            workspaceName = workspace.name,
            initial = "L",
            sync = HomeSyncState.Live,
            accountName = "Leon",
            snapshot = catalog,
            userId = "u-owner",
            placeholder = "",
            workspaces = listOf(workspace),
            workspaceId = workspace.id,
        )
        val fixture = ProbeProjectSettingsFixture()

        setContent {
            LodyTheme(darkTheme = dark) {
                ProjectGroupsScreen(
                    home = home,
                    service = null,
                    scope = scope,
                    visibilityService = fixture,
                    store = null,
                    projectSettingsService = fixture,
                    onBack = { finish() },
                )
            }
        }
    }
}

private class ProbeProjectSettingsFixture : ProjectVisibilityService, ProjectSettingsService {
    private var snapshot = VisibilitySnapshot(
        userId = "u-owner",
        rows = listOf(
            VisibilityRow("m1", "same", "u-owner", sharedWithTeam = true, updatedAt = 1.0),
            VisibilityRow("m2", "same", "u-alice", sharedWithTeam = true, updatedAt = 1.0),
        ),
        ownedMachineIds = setOf("m1"),
        githubRepos = listOf(
            GitHubProjectItem(
                repoFullName = "LodyAI/lody",
                name = "lody",
                private = true,
                worktreeSetup = WorktreeScriptConfig(bash = "cp .env.example .env\npnpm install"),
                worktreeCleanup = WorktreeScriptConfig(bash = "rm -rf .turbo node_modules"),
            ),
            GitHubProjectItem(
                repoFullName = "LodyAI/skills",
                name = "skills",
                private = false,
            ),
        ),
    )

    private var setupConfig = WorktreeScriptConfig(
        bash = "cp .env.example .env\nexport NODE_ENV=development\npnpm install",
        timeoutMs = 120_000,
    )
    private var cleanupConfig = WorktreeScriptConfig(
        bash = "rm -rf node_modules/.cache",
    )

    private var mcpState = ProjectDefaultMcpState(
        servers = listOf(
            ProjectDefaultMcpServer(
                id = "mcp-github",
                name = "GitHub",
                transport = "http",
                description = "Issues, PRs & code search",
                connectionSummary = "https://api.githubcopilot.com/mcp",
                enabledByDefault = true,
                configured = true,
            ),
            ProjectDefaultMcpServer(
                id = "mcp-linear",
                name = "Linear",
                transport = "http",
                description = "Workspace issues",
                connectionSummary = "https://mcp.linear.app/sse",
                enabledByDefault = false,
                configured = true,
            ),
            ProjectDefaultMcpServer(
                id = "mcp-postgres",
                name = "Local Postgres",
                transport = "stdio",
                connectionSummary = "npx @modelcontextprotocol/server-postgres",
                enabledByDefault = false,
                configured = false,
            ),
        ),
        selectedIds = listOf("mcp-github", "mcp-linear"),
        customized = true,
        inheritingMachineDefault = false,
        canManage = true,
    )

    private var providers = listOf(
        ProjectHistoryProviderState(
            providerKey = "claude-code:claude",
            provider = ProjectHistoryProviderRef("claude-code", "claude"),
            label = "Claude Code",
            canSync = true,
            lastListedAt = 1_765_350_000_000L,
            sessions = listOf(
                ProjectHistoryItem(
                    acpSessionId = "acp-1",
                    title = "Refactor mobile project settings navigation",
                    updatedAt = "2026-12-10T14:20:00Z",
                    status = ProjectHistoryItemStatus.Available,
                ),
                ProjectHistoryItem(
                    acpSessionId = "acp-2",
                    title = "Fix worktree cleanup timeout on Windows",
                    updatedAt = "2026-12-10T12:05:00Z",
                    status = ProjectHistoryItemStatus.Available,
                ),
                ProjectHistoryItem(
                    acpSessionId = "acp-3",
                    title = "Add MCP default inheritance badges",
                    updatedAt = "2026-12-09T19:40:00Z",
                    importedSessionId = "sess-3",
                    status = ProjectHistoryItemStatus.SyncConflict,
                ),
                ProjectHistoryItem(
                    acpSessionId = "acp-4",
                    title = "Swift 6 concurrency cleanup in CloudRuntime",
                    updatedAt = "2026-12-08T09:15:00Z",
                    importedSessionId = "sess-4",
                    status = ProjectHistoryItemStatus.Imported,
                ),
            ),
        ),
        ProjectHistoryProviderState(
            providerKey = "codex:codex",
            provider = ProjectHistoryProviderRef("codex", "codex"),
            label = "Codex",
            canSync = true,
            lastListedAt = 1_765_340_000_000L,
            sessions = listOf(
                ProjectHistoryItem(
                    acpSessionId = "codex-1",
                    title = "Audit Android LodyGlass backdrop transitions",
                    updatedAt = "2026-12-10T11:30:00Z",
                    status = ProjectHistoryItemStatus.Available,
                ),
            ),
        ),
    )

    override suspend fun list(scope: RuntimeScope): VisibilitySnapshot = snapshot

    override suspend fun set(scope: RuntimeScope, row: VisibilityRow, shared: Boolean): VisibilitySnapshot {
        val nextRows = snapshot.rows.filterNot { it.key == row.key } + row.copy(sharedWithTeam = shared)
        snapshot = snapshot.copy(rows = nextRows)
        return snapshot
    }

    override suspend fun setGithubWorktree(
        scope: RuntimeScope,
        repoFullName: String,
        phase: String,
        config: WorktreeScriptConfig,
    ): VisibilitySnapshot {
        val nextRepos = snapshot.githubRepos.map { repo ->
            if (repo.repoFullName != repoFullName) repo
            else if (phase == "cleanup") repo.copy(worktreeCleanup = config)
            else repo.copy(worktreeSetup = config)
        }
        snapshot = snapshot.copy(githubRepos = nextRepos)
        return snapshot
    }

    override suspend fun perform(scope: RuntimeScope, action: ProjectSettingsAction): ProjectSettingsOutcome =
        when (action) {
            is ProjectSettingsAction.GetWorktree -> ProjectSettingsOutcome.Worktree("bash", setupConfig, cleanupConfig)
            is ProjectSettingsAction.SetWorktree -> {
                if (action.phase == "cleanup") cleanupConfig = action.config else setupConfig = action.config
                ProjectSettingsOutcome.WorktreeSaved(action.phase, action.config)
            }
            is ProjectSettingsAction.GetDefaultMcp -> ProjectSettingsOutcome.DefaultMcp(mcpState)
            is ProjectSettingsAction.SetDefaultMcp -> {
                mcpState = mcpState.copy(selectedIds = action.serverIds, customized = true)
                ProjectSettingsOutcome.DefaultMcp(mcpState)
            }
            is ProjectSettingsAction.GetHistory -> ProjectSettingsOutcome.History(providers)
            is ProjectSettingsAction.SyncHistory -> {
                val p = providers.firstOrNull { it.provider.cliType == action.provider.cliType } ?: providers.first()
                ProjectSettingsOutcome.HistorySynced(p)
            }
            is ProjectSettingsAction.ImportHistory -> {
                val ids = action.acpSessionIds.toSet()
                providers = providers.map { p ->
                    if (p.provider.cliType != action.provider.cliType) p
                    else p.copy(
                        sessions = p.sessions.map { item ->
                            if (item.acpSessionId !in ids) item
                            else item.copy(importedSessionId = "imported-${item.acpSessionId}", status = ProjectHistoryItemStatus.Imported)
                        },
                    )
                }
                val updated = providers.first { it.provider.cliType == action.provider.cliType }
                ProjectSettingsOutcome.HistoryImported(
                    provider = updated,
                    summary = ProjectHistorySyncSummary(updated.sessions.size, ids.size, 0, 0, 0, 0, emptyList()),
                )
            }
            is ProjectSettingsAction.ResolveHistoryConflict -> {
                providers = providers.map { p ->
                    if (p.provider.cliType != action.provider.cliType) p
                    else p.copy(
                        sessions = p.sessions.map { item ->
                            if (item.acpSessionId != action.acpSessionId) item
                            else item.copy(status = ProjectHistoryItemStatus.Imported)
                        },
                    )
                }
                val updated = providers.first { it.provider.cliType == action.provider.cliType }
                ProjectSettingsOutcome.HistoryConflictResolved(updated)
            }
            is ProjectSettingsAction.DeleteLocalProject -> ProjectSettingsOutcome.Deleted
            is ProjectSettingsAction.RenameLocalProject -> ProjectSettingsOutcome.Renamed(action.name)
        }
}
