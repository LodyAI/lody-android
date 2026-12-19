package app.lody.android.runtime

import app.lody.android.home.GitHubProjectItem
import app.lody.android.home.ProjectSettingsHelpers
import app.lody.android.home.ProjectVisibilityCloud
import app.lody.android.home.ProjectVisibilityFailure
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectSettingsJsonTest {
    @Test fun worktreeRequestAndResultRoundTripBothFlatAndWireShapes() {
        val getReq = ProjectSettingsJson.request(ProjectSettingsAction.GetWorktree("m1", "p1"))
        assertEquals("getWorktree", getReq.getString("action"))
        assertEquals("m1", getReq.getString("machineId"))
        assertEquals("p1", getReq.getString("localProjectId"))

        val setReq = ProjectSettingsJson.request(
            ProjectSettingsAction.SetWorktree(
                machineId = "m1",
                localProjectId = "p1",
                phase = "setup",
                config = WorktreeScriptConfig(bash = "pnpm install", timeoutMs = 60_000),
            ),
        )
        assertEquals("setWorktree", setReq.getString("action"))
        assertEquals("setup", setReq.getString("phase"))
        assertEquals("pnpm install", setReq.getJSONObject("config").getString("bash"))
        assertEquals(60_000, setReq.getJSONObject("config").getInt("timeoutMs"))

        val wireJson = WorktreeScriptConfig(bash = "pnpm install", powershell = "pnpm i").toWireScriptsJson()
        assertEquals("pnpm install", wireJson.getJSONObject("scripts").getString("bash"))
        assertEquals("pnpm i", wireJson.getJSONObject("scripts").getString("powershell"))

        val payload = JSONObject()
            .put("outcome", "worktree")
            .put("shell", "powershell")
            .put("setup", JSONObject().put("powershell", "pnpm install").put("timeoutMs", 30_000))
            .put("cleanup", JSONObject().put("scripts", JSONObject().put("bash", "rm -rf dist")))
        val decoded = ProjectSettingsJson.result(payload) as ProjectSettingsOutcome.Worktree
        assertEquals("powershell", decoded.shell)
        assertEquals("pnpm install", decoded.setup.powershell)
        assertEquals(30_000, decoded.setup.timeoutMs)
        assertEquals("rm -rf dist", decoded.cleanup.bash)
    }

    @Test fun defaultMcpRequestAndResultDecodeScopeInheritanceAndServerFlags() {
        val req = ProjectSettingsJson.request(
            ProjectSettingsAction.SetDefaultMcp(
                projectKind = "github",
                repoFullName = "LodyAI/lody",
                serverIds = listOf("mcp-1", "mcp-2"),
            ),
        )
        assertEquals("setDefaultMcp", req.getString("action"))
        assertEquals("github", req.getString("projectKind"))
        assertEquals("LodyAI/lody", req.getString("repoFullName"))
        assertEquals(2, req.getJSONArray("serverIds").length())

        val payload = JSONObject()
            .put("outcome", "defaultMcp")
            .put(
                "state",
                JSONObject()
                    .put("canManage", true)
                    .put("customized", false)
                    .put("inheritingMachineDefault", true)
                    .put("selectedIds", JSONArray().put("mcp-1"))
                    .put(
                        "servers",
                        JSONArray().put(
                            JSONObject()
                                .put("id", "mcp-1")
                                .put("name", "GitHub")
                                .put("transport", "http")
                                .put("connectionSummary", "https://mcp.github.com")
                                .put("enabledByDefault", false)
                                .put("configured", true),
                        ),
                    ),
            )
        val decoded = (ProjectSettingsJson.result(payload) as ProjectSettingsOutcome.DefaultMcp).state
        assertTrue(decoded.canManage)
        assertFalse(decoded.customized)
        assertTrue(decoded.inheritingMachineDefault)
        assertEquals(listOf("mcp-1"), decoded.selectedIds)
        assertEquals(1, decoded.servers.size)
        assertEquals("http", decoded.servers.first().transport)
        assertEquals("https://mcp.github.com", decoded.servers.first().connectionSummary)
    }

    @Test fun historySyncImportConflictAndDeleteOutcomesDecodeCompletely() {
        val providerJson = JSONObject()
            .put("providerKey", "claude-code:claude")
            .put(
                "provider",
                JSONObject()
                    .put("cliType", "claude-code")
                    .put("agentType", "claude"),
            )
            .put("label", "Claude Code")
            .put("canSync", true)
            .put("lastListedAt", 123456L)
            .put(
                "sessions",
                JSONArray().put(
                    JSONObject()
                        .put("acpSessionId", "acp-1")
                        .put("title", "Fix login")
                        .put("updatedAt", "2026-12-10T00:00:00Z")
                        .put("status", "sync_conflict")
                        .put("importedSessionId", "sess-1"),
                ),
            )

        val history = ProjectSettingsJson.result(
            JSONObject()
                .put("outcome", "history")
                .put("providers", JSONArray().put(providerJson)),
        ) as ProjectSettingsOutcome.History
        val p = history.providers.single()
        assertEquals("claude-code:claude", p.providerKey)
        assertTrue(p.canSync)
        assertEquals(123456L, p.lastListedAt)
        assertEquals(ProjectHistoryItemStatus.SyncConflict, p.sessions.single().status)
        assertEquals("sess-1", p.sessions.single().importedSessionId)

        val imported = ProjectSettingsJson.result(
            JSONObject()
                .put("outcome", "historyImported")
                .put("provider", providerJson)
                .put(
                    "summary",
                    JSONObject()
                        .put("listed", 6)
                        .put("imported", 5)
                        .put("refreshed", 0)
                        .put("skipped", 0)
                        .put("conflicted", 0)
                        .put("failed", 1)
                        .put(
                            "failures",
                            JSONArray().put(JSONObject().put("acpSessionId", "acp-6").put("message", "boom")),
                        ),
                ),
        ) as ProjectSettingsOutcome.HistoryImported
        assertEquals(5, imported.summary.imported)
        assertEquals(1, imported.summary.failed)
        assertEquals("acp-6", imported.summary.failures.single().acpSessionId)

        assertEquals(
            ProjectSettingsOutcome.Deleted,
            ProjectSettingsJson.result(JSONObject().put("outcome", "deleted")),
        )
    }

    @Test fun errorPayloadRaisesProjectSettingsFailureWithCode() {
        val failure = runCatching {
            ProjectSettingsJson.result(JSONObject().put("error", "project_settings_forbidden"))
        }.exceptionOrNull()
        assertEquals("project_settings_forbidden", (failure as ProjectSettingsFailure).code)
    }

    @Test fun helpersFormatPathsAndDetectEphemeralEnvInBothShells() {
        assertEquals("worktrees/app", ProjectSettingsHelpers.pathTail("/Users/leon/worktrees/app"))
        assertEquals("src/app", ProjectSettingsHelpers.pathTail("C:\\Users\\leon\\src\\app"))
        assertEquals("/repo", ProjectSettingsHelpers.pathTail("/repo"))

        assertTrue(ProjectSettingsHelpers.scriptSetsEphemeralEnv("bash", "export FOO=1\npnpm install"))
        assertTrue(ProjectSettingsHelpers.scriptSetsEphemeralEnv("bash", "pnpm install && export BAR=2"))
        assertFalse(ProjectSettingsHelpers.scriptSetsEphemeralEnv("bash", "cp .env.example .env\npnpm install"))

        assertTrue(ProjectSettingsHelpers.scriptSetsEphemeralEnv("powershell", "\$env:NODE_ENV = 'test'"))
        assertTrue(ProjectSettingsHelpers.scriptSetsEphemeralEnv("powershell", "[Environment]::SetEnvironmentVariable('A', 'B')"))
        assertFalse(ProjectSettingsHelpers.scriptSetsEphemeralEnv("powershell", "Copy-Item .env.example .env"))
    }

    @Test fun githubWorktreeMutationUpdatesSnapshotAndRejectsUnconfirmedReply() = runTest {
        val calls = mutableListOf<Triple<String, String, JSONObject>>()
        val snapshot = ProjectVisibilityCloud.setGithubWorktree(
            workspace = "ws-1",
            user = "u-1",
            repoFullName = "LodyAI/lody",
            phase = "setup",
            config = WorktreeScriptConfig(bash = "pnpm install"),
        ) { kind, name, args ->
            calls += Triple(kind, name, args)
            when (name) {
                "github:setRepoWorktreeSetup" -> JSONObject().put("updated", true)
                "localProjects:listVisibleLocalProjects" -> JSONArray()
                "machines:listVisibleMachines" -> JSONArray()
                "github:listWorkspaceReposWithStatus" -> JSONArray().put(
                    JSONObject()
                        .put("enabled", true)
                        .put("repoFullName", "LodyAI/lody")
                        .put("name", "lody")
                        .put("private", true)
                        .put(
                            "worktreeSetup",
                            JSONObject().put("scripts", JSONObject().put("bash", "pnpm install")),
                        ),
                )
                else -> error("unexpected $name")
            }
        }
        assertEquals("mutation", calls.first().first)
        assertEquals("github:setRepoWorktreeSetup", calls.first().second)
        assertEquals(
            "pnpm install",
            calls.first().third.getJSONObject("config").getJSONObject("scripts").getString("bash"),
        )
        assertEquals(
            listOf(
                GitHubProjectItem(
                    repoFullName = "LodyAI/lody",
                    name = "lody",
                    private = true,
                    worktreeSetup = WorktreeScriptConfig(bash = "pnpm install"),
                    worktreeCleanup = WorktreeScriptConfig(),
                ),
            ),
            snapshot.githubRepos,
        )

        val rejected = runCatching {
            ProjectVisibilityCloud.setGithubWorktree(
                workspace = "ws-1",
                user = "u-1",
                repoFullName = "LodyAI/lody",
                phase = "cleanup",
                config = WorktreeScriptConfig(),
            ) { _, name, _ ->
                if (name == "github:setRepoWorktreeCleanup") JSONObject().put("updated", false)
                else JSONArray()
            }
        }.exceptionOrNull()
        assertEquals("write_unknown", (rejected as ProjectVisibilityFailure).message)
    }

    @Test fun sharedCloudMachineProjectsAppearAsSharedWithoutPerProjectRowsAndRoundTripCache() = runTest {
        val snapshot = ProjectVisibilityCloud.list(workspace = "ws-1", user = "u-1") { _, name, _ ->
            when (name) {
                "localProjects:listVisibleLocalProjects" -> JSONArray()
                "machines:listVisibleMachines" -> JSONArray()
                    .put(JSONObject().put("machineId", "m-own").put("ownerUserId", "u-1").put("sharedWithTeam", false).put("updatedAt", 10.0))
                    .put(JSONObject().put("machineId", "cloud-1").put("ownerUserId", "svc_ws_ws-1").put("sharedWithTeam", true).put("updatedAt", 20.0))
                    .put(JSONObject().put("machineId", "cloud-wrong-ws").put("ownerUserId", "svc_ws_other").put("sharedWithTeam", true).put("updatedAt", 20.0))
                    .put(JSONObject().put("machineId", "cloud-unshared").put("ownerUserId", "svc_ws_ws-1").put("sharedWithTeam", false).put("updatedAt", 20.0))
                "github:listWorkspaceReposWithStatus" -> JSONArray()
                else -> error("unexpected $name")
            }
        }
        assertEquals(setOf("m-own"), snapshot.ownedMachineIds)
        assertEquals(setOf("cloud-1"), snapshot.sharedCloudMachineIds)

        val decoded = app.lody.android.home.ProjectVisibilityCache.decode(
            app.lody.android.home.ProjectVisibilityCache.encode(snapshot),
        )
        assertEquals(snapshot.sharedCloudMachineIds, decoded.sharedCloudMachineIds)

        val catalog = CatalogSnapshot(
            revision = 1L,
            projects = listOf(
                CatalogProject(id = "cloud-1:local:app", name = "Cloud App", machineId = "cloud-1", rootPath = "/workspace/app"),
                CatalogProject(id = "cloud-1:local:placeholder", name = "Local project", machineId = "cloud-1", rootPath = ""),
                CatalogProject(id = "m-own:local:placeholder", name = "Local project", machineId = "m-own", rootPath = "   "),
                CatalogProject(id = "cloud-wrong-ws:local:hidden", name = "Hidden", machineId = "cloud-wrong-ws", rootPath = "/workspace/hidden"),
            ),
            sessions = emptyList(),
            machineIds = listOf("cloud-1", "m-own", "cloud-wrong-ws"),
        )
        val machines = app.lody.android.home.ProjectVisibilityModel.machines(decoded, catalog)
        assertEquals(listOf("cloud-1"), machines.map { it.machineId })
        val item = machines.single().items.single()
        assertEquals("Cloud App", item.title)
        assertEquals("/workspace/app", item.path)
        assertEquals(app.lody.android.home.ProjectVisibilityModel.State.Shared, item.state)
        assertEquals(null, item.editable)
        // Before visibility loads, unknown local entries also ignore pathless placeholders.
        val beforeLoad = app.lody.android.home.ProjectVisibilityModel.machines(null, catalog)
        assertEquals(listOf("cloud-1", "cloud-wrong-ws"), beforeLoad.map { it.machineId })
        assertEquals(listOf("unknown:cloud-1:local:app"), beforeLoad.first().items.map { it.id })
    }
}
