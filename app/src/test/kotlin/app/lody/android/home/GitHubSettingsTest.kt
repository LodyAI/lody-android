package app.lody.android.home

import app.lody.android.runtime.GitHostAuthMode
import app.lody.android.runtime.GitHostCandidate
import app.lody.android.runtime.GitHostInput
import app.lody.android.runtime.GitHostSummary
import app.lody.android.runtime.GitHostsAction
import app.lody.android.runtime.GitHostsJson
import app.lody.android.runtime.GitHostsOutcome
import app.lody.android.runtime.RuntimeException
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GitHubSettingsTest {
    private val scope = RuntimeScope("account", "workspace")

    /** A synthetic workspace behind the four `github:*` functions. */
    private class Backend(var authorization: String = "authorized", var personal: Boolean = false) {
        val repos = linkedMapOf("zeta/tools" to false, "LodyAI/Lody" to true)
        var dropRepoWrite = false
        val writes = mutableListOf<String>()
        var installationStates = 0
        suspend fun call(kind: String, path: String, args: JSONObject): Any? {
            assertEquals("workspace", args.getString("workspaceId"))
            return when (path) {
                "github:listWorkspaceReposWithStatus" -> JSONArray(repos.map { (name, enabled) ->
                    JSONObject().put("repoFullName", name).put("name", name.substringAfter('/')).put("repositoryId", 1).put("private", name.startsWith("zeta")).put("enabled", enabled)
                })
                "github:getPersonalOperationSettings" -> JSONObject().put("enabled", personal).put("authorization",
                    JSONObject().put("state", authorization).put("githubAccountId", "42").put("profile", JSONObject().put("login", "octo")))
                "github:setRepoEnabled" -> {
                    writes += "repo:${args.getString("repoFullName")}=${args.getBoolean("enabled")}"
                    if (!dropRepoWrite) repos[args.getString("repoFullName")] = args.getBoolean("enabled")
                    JSONObject().put("updated", true)
                }
                "github:setPersonalOperationPreference" -> { writes += "personal=${args.getBoolean("enabled")}"; personal = args.getBoolean("enabled"); null }
                "github:createGitHubInstallState" -> { installationStates++; assertEquals("action", kind); JSONObject().put("state", "s t") }
                else -> error("unexpected $path")
            }
        }
    }

    private class Service(val backend: Backend, val role: String? = "admin") : GitHubSettingsService {
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun perform(scope: RuntimeScope, action: GitHubSettingsAction): GitHubSettingsData {
            gate?.await()
            return GitHubSettingsCloud.run(action, scope.workspaceId, role, backend::call) as GitHubSettingsData
        }
        override suspend fun installUrl(scope: RuntimeScope) = GitHubSettingsCloud.run(GitHubSettingsAction.Install, scope.workspaceId, role, backend::call) as String
    }

    @Test fun readsRepositoriesAndIdentityWithTheWorkspaceRole() = runTest {
        val member = GitHubSettingsCloud.run(GitHubSettingsAction.List, "workspace", "member", Backend()::call) as GitHubSettingsData
        assertFalse(member.canManage)
        assertTrue(member.roleKnown)
        assertEquals(GitHubIdentity("authorized", "octo"), member.personal?.identity)
        val unknown = GitHubSettingsCloud.run(GitHubSettingsAction.List, "workspace", null, Backend()::call) as GitHubSettingsData
        assertFalse(unknown.roleKnown || unknown.canManage)
        assertTrue(GitHubSettingsCloud.run(GitHubSettingsAction.List, "workspace", "member, owner", Backend()::call).let { (it as GitHubSettingsData).canManage })
    }

    @Test fun membersCannotWriteRepositoriesOrOpenTheInstallPage() = runTest {
        val backend = Backend()
        runCatching { GitHubSettingsCloud.run(GitHubSettingsAction.Repository("zeta/tools", true), "workspace", "member", backend::call) }
            .onSuccess { fail("member write accepted") }
        runCatching { GitHubSettingsCloud.run(GitHubSettingsAction.Install, "workspace", "member", backend::call) }
            .onSuccess { fail("member install accepted") }
        assertTrue(backend.writes.isEmpty())
        assertEquals("https://github.com/apps/lodyai/installations/new?state=s+t", Service(backend).installUrl(scope))
    }

    @Test fun missingOrExpiredPersonalGrantCannotCreateAnInstallationStateInSettingsOrProjectAdding() = runTest {
        val backend = Backend(personal = false)
        for (authorization in listOf("missing", "expired")) {
            backend.authorization = authorization
            // Both native producers use this fresh-check boundary after their own live role check.
            for (begin in listOf<suspend () -> Any>(
                { GitHubSettingsCloud.run(GitHubSettingsAction.Install, "workspace", "owner", backend::call) },
                { GitHubSettingsCloud.installationUrl("workspace", backend::call) },
            )) {
                try { begin(); fail("missing grant began installation") }
                catch (failure: GitHubSettingsFailure) { assertEquals("authorization_required", failure.code) }
            }
        }
        assertEquals(0, backend.installationStates)
        backend.authorization = "authorized"
        assertTrue(GitHubSettingsCloud.installationUrl("workspace", backend::call).startsWith("https://github.com/apps/"))
        assertEquals("Act as you is independent of installation authorization", false, backend.personal)
        assertEquals(1, backend.installationStates)
    }

    @Test fun failedOrMalformedPersonalGrantReadsNeverStartInstallationOrPretendAuthorizationIsMissing() = runTest {
        val backend = Backend()
        val unavailable = IllegalStateException("network unavailable")
        try {
            GitHubSettingsCloud.installationUrl("workspace") { _, _, _ -> throw unavailable }
            fail("failed read began installation")
        } catch (failure: IllegalStateException) { assertSame(unavailable, failure) }
        for (malformed in listOf(JSONObject(), JSONObject().put("enabled", false).put("authorization", JSONObject().put("state", "authorized")))) {
            try {
                GitHubSettingsCloud.installationUrl("workspace") { _, path, _ ->
                    if (path == "github:getPersonalOperationSettings") malformed else backend.call("action", path, JSONObject().put("workspaceId", "workspace"))
                }
                fail("malformed grant began installation")
            } catch (failure: GitHubSettingsFailure) { assertEquals("invalid", failure.code) }
        }
        assertEquals(0, backend.installationStates)
    }

    @Test fun switchShowsAtOnceAndKeepsTheReadValueOnlyAfterReadback() = runTest {
        val backend = Backend()
        val service = Service(backend)
        val state = GitHubSettingsState(service, scope)
        state.refresh()
        assertEquals(listOf("LodyAI/Lody", "zeta/tools"), GitHubSettingsModel.repositories(state.shown, "").map { it.fullName })
        service.gate = CompletableDeferred()
        val write = async { state.setRepository("zeta/tools", true) }
        testScheduler.runCurrent()
        assertTrue("switch moves before the reply", state.shown!!.repositories!!.first { it.fullName == "zeta/tools" }.enabled)
        assertFalse("other switches lock while writing", state.editable)
        service.gate!!.complete(Unit)
        write.await()
        assertTrue(state.data!!.repositories!!.first { it.fullName == "zeta/tools" }.enabled)
        assertTrue(state.editable)
    }

    @Test fun unconfirmedWriteRollsBackLocksAndIsNeverReplayed() = runTest {
        val backend = Backend().apply { dropRepoWrite = true }
        val state = GitHubSettingsState(Service(backend), scope)
        state.refresh()
        state.setRepository("LodyAI/Lody", false)
        assertTrue(state.unconfirmed)
        assertTrue("rolled back to the read value", state.shown!!.repositories!!.first { it.fullName == "LodyAI/Lody" }.enabled)
        state.setRepository("LodyAI/Lody", false)
        assertEquals("locked until a fresh read", 1, backend.writes.size)
        backend.dropRepoWrite = false
        state.refresh()
        assertFalse(state.unconfirmed)
        state.setRepository("LodyAI/Lody", false)
        assertFalse(state.data!!.repositories!!.first { it.fullName == "LodyAI/Lody" }.enabled)
    }

    @Test fun personalIdentityTurnsOnOnlyWhileAuthorized() = runTest {
        val backend = Backend(authorization = "expired")
        val state = GitHubSettingsState(Service(backend, role = "member"), scope)
        state.refresh()
        assertFalse(GitHubSettingsModel.personalEditable(state.data!!.personal))
        state.setPersonal(true)
        assertTrue(backend.writes.isEmpty())
        backend.authorization = "authorized"
        state.refresh()
        state.setPersonal(true)
        assertEquals(listOf("personal=true"), backend.writes)
        assertTrue(state.data!!.personal!!.enabled)
        backend.authorization = "expired"
        state.refresh()
        assertTrue("an expired identity can still be turned off", GitHubSettingsModel.personalEditable(state.data!!.personal))
    }

    @Test fun reopeningShowsTheLastReadAndAWriteSupersedesTheRefresh() = runTest {
        val backend = Backend()
        val service = Service(backend)
        GitHubSettingsState(service, scope).refresh()
        val reopened = GitHubSettingsState(service, scope)
        assertTrue("the last read shows before any request", reopened.data!!.repositories!!.any { it.fullName == "zeta/tools" })
        assertNull("another workspace starts empty", GitHubSettingsState(service, RuntimeScope("account", "other")).data)
        service.gate = CompletableDeferred()
        val refresh = async { reopened.refresh() }
        testScheduler.runCurrent()
        assertTrue(reopened.loading)
        assertTrue("switches work during a background refresh", reopened.editable)
        val write = async { reopened.setRepository("zeta/tools", true) }
        testScheduler.runCurrent()
        assertTrue(reopened.shown!!.repositories!!.first { it.fullName == "zeta/tools" }.enabled)
        service.gate!!.complete(Unit)
        refresh.await(); write.await()
        assertEquals(listOf("repo:zeta/tools=true"), backend.writes)
        assertTrue("the superseded refresh never overwrote the write's read back", reopened.data!!.repositories!!.first { it.fullName == "zeta/tools" }.enabled)
        assertFalse(reopened.loading)
    }

    @Test fun searchMatchesFullNamesAndAvatarsNeedAPlainLogin() {
        val data = GitHubSettingsData(true, true, listOf(
            GitHubSettingsRepo("zeta/tools", "tools", true, false),
            GitHubSettingsRepo("LodyAI/Lody", "Lody", false, true),
        ), null)
        assertEquals(listOf("zeta/tools"), GitHubSettingsModel.repositories(data, "  ZETA ").map { it.fullName })
        assertTrue(GitHubSettingsModel.repositories(data, "absent").isEmpty())
        assertEquals("https://avatars.githubusercontent.com/octo-cat?size=96", GitHubSettingsModel.avatarUrl("octo-cat"))
        assertNull(GitHubSettingsModel.avatarUrl("../x"))
    }

    /** A synthetic computer behind `gitHosts`: it keeps only what each upsert sends, as the CLI does. */
    private class Computer {
        val hosts = linkedMapOf<String, GitHostSummary>()
        val sent = mutableListOf<GitHostInput>()
        var refuse: String? = null
        val found = listOf(GitHostCandidate("gitlab.example.com", "https://gitlab.example.com", sshHosts = listOf("gl"), projectNames = listOf("team/app")))
        fun run(action: GitHostsAction): GitHostsOutcome = when (action) {
            GitHostsAction.Machines -> error("unused")
            is GitHostsAction.List -> GitHostsOutcome(hosts = hosts.values.toList(), discovered = found.map { it.copy(alreadyConfigured = it.id in hosts) })
            is GitHostsAction.Upsert -> refuse?.let { GitHostsOutcome(error = it) } ?: run {
                sent += action.input
                val id = java.net.URI(action.input.baseUrl).host
                val previous = hosts[id]
                val saved = GitHostSummary(
                    id, action.input.baseUrl, action.input.displayName, action.input.sshHosts, action.input.authMode, action.input.envVar,
                    hasToken = when { action.input.token != null -> true; action.input.clearToken -> false; else -> previous?.hasToken == true },
                )
                hosts[id] = saved
                GitHostsOutcome(host = saved, hosts = hosts.values.toList())
            }
            is GitHostsAction.Test -> error("unused")
            is GitHostsAction.Remove -> { hosts.remove(action.instanceId); GitHostsOutcome(hosts = hosts.values.toList()) }
            is GitHostsAction.MachinesOverview,
            is GitHostsAction.ListRepos,
            is GitHostsAction.ListGitHubPrs,
            is GitHostsAction.ListGitLabMrs,
            -> error("unused")
        }
    }

    @Test
    fun `GitLab quick add, edit and remove keep what the phone does not edit`() = runTest {
        val computer = Computer()
        val state = GitLabState({ _, action -> computer.run(action) }, scope)
        state.refresh("mac")
        assertEquals(listOf("gitlab.example.com"), GitLabModel.offered(state.discovered["mac"]).map { it.id })

        val added = state.write("mac", GitHostsAction.Upsert("mac", GitLabModel.quickAdd(state.discovered.getValue("mac").single())))
        assertNull(added.error)
        assertEquals(listOf("gl"), state.host("mac", "gitlab.example.com")!!.sshHosts)
        assertTrue("a saved instance is no longer offered", GitLabModel.offered(state.discovered["mac"]).isEmpty())

        // Edit with a token: the URL is fixed, SSH aliases are resent, the token goes once.
        var existing = state.host("mac", "gitlab.example.com")!!
        state.write("mac", GitHostsAction.Upsert("mac", GitLabModel.editInput(existing, "https://other", "Work", GitHostAuthMode.Pat, " glpat-x ", clearToken = false, envVar = "")))
        existing = state.host("mac", "gitlab.example.com")!!
        assertEquals("https://gitlab.example.com", existing.baseUrl)
        assertEquals(listOf("gl"), existing.sshHosts)
        assertEquals("Work", existing.displayName)
        assertTrue(existing.hasToken)
        assertEquals("glpat-x", GitHostsJson.input(computer.sent.last()).getString("token"))
        assertFalse("the token never reaches logs", computer.sent.last().toString().contains("glpat"))

        // An empty field keeps the saved token; switching to env drops it from the request.
        val keep = GitLabModel.editInput(existing, "", "Work", GitHostAuthMode.Pat, "", clearToken = false, envVar = "")
        assertFalse(GitHostsJson.input(keep).has("token") || GitHostsJson.input(keep).has("clearToken"))
        val env = GitLabModel.editInput(existing, "", "Work", GitHostAuthMode.Env, "glpat-y", clearToken = false, envVar = " WORK_TOKEN ")
        assertFalse(GitHostsJson.input(env).has("token"))
        assertEquals("WORK_TOKEN", GitHostsJson.input(env).getString("envVar"))
        assertFalse(GitLabModel.canSave(existing, "", GitHostAuthMode.Env, " "))

        state.write("mac", GitHostsAction.Upsert("mac", GitLabModel.editInput(existing, "", "Work", GitHostAuthMode.Pat, "", clearToken = true, envVar = "")))
        assertFalse(state.host("mac", "gitlab.example.com")!!.hasToken)

        // The computer's refusal comes back as its own words and leaves the list alone.
        computer.refuse = "baseUrl must use https"
        val refused = state.write("mac", GitHostsAction.Upsert("mac", GitHostInput("http://x")))
        assertEquals("baseUrl must use https", refused.error)
        assertEquals(1, state.hosts.getValue("mac").size)

        state.write("mac", GitHostsAction.Remove("mac", "gitlab.example.com"))
        assertNull(state.host("mac", "gitlab.example.com"))
    }

    @Test
    fun `GitLab replies decode and runtime codes stay apart from the computer's message`() {
        val outcome = GitHostsJson.outcome(JSONObject()
            .put("machines", JSONArray().put(JSONObject().put("id", "m").put("name", "Mac").put("os", "darwin").put("online", true).put("outdated", true)))
            .put("hosts", JSONArray().put(JSONObject().put("id", "h").put("baseUrl", "https://git.corp/").put("authMode", "pat").put("hasToken", true)
                .put("status", "unauthenticated").put("source", "cli").put("checkedAtMs", 5L))))
        val machine = outcome.machines!!.single()
        assertFalse("outdated computers cannot be opened", GitLabModel.openable(machine))
        val host = outcome.hosts!!.single()
        assertEquals(GitHostAuthMode.Pat, host.authMode)
        assertEquals("unauthenticated", host.status)
        assertEquals(5L, host.checkedAtMs)
        assertEquals("git.corp", GitLabModel.title(host))
        assertEquals("upsert", GitHostsJson.request(GitHostsAction.Upsert("m", GitHostInput("https://git.corp", authMode = GitHostAuthMode.Pat))).getString("action"))

        val fault = assertThrows(RuntimeException::class.java) { GitHostsJson.outcome(JSONObject().put("failure", "machine_outdated")) }
        assertEquals(GitLabFailure.Code("machine_outdated"), GitLabFailure.of(fault))
        assertEquals("not found", GitHostsJson.outcome(JSONObject().put("error", "not found")).error)
    }
}
