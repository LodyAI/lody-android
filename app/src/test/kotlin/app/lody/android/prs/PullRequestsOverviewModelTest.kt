package app.lody.android.prs

import app.lody.android.R
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.home.HomeTab
import app.lody.android.home.RegularDetailDestination
import app.lody.android.runtime.CatalogProject
import app.lody.android.runtime.CatalogPullRequest
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.GitHostsAction
import app.lody.android.runtime.GitHostsJson
import app.lody.android.runtime.GitHostsOutcome
import app.lody.android.runtime.ReadBackoffPolicy
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PullRequestsOverviewModelTest {

    @Test
    fun `Layer 1 normalizes child tabs and computes settled-but-unmerged`() {
        val pr = CatalogPullRequest(
            repository = "LodyAI/Lody",
            number = 42,
            status = "open",
            ci = "s",
            url = "https://github.com/LodyAI/Lody/pull/42",
            merge = "c",
        )
        val parent = CatalogSession(
            id = "parent-1",
            machineId = "m-1",
            projectId = "proj-1",
            title = "Fix PR Overview",
            status = "idle",
            archived = false,
            pinned = false,
            createdAt = "2026-12-20T00:00:00Z",
            branchName = "feat/pr-overview",
            lastMessageAt = 1_000L,
            settledAt = 2_000L,
        )
        val childTab = CatalogSession(
            id = "tab-1",
            machineId = "m-1",
            projectId = "proj-1",
            title = "Review tab",
            status = "idle",
            archived = false,
            pinned = false,
            createdAt = "2026-12-20T00:00:00Z",
            parentSessionId = "parent-1",
            lastMessageAt = 1_500L,
            pullRequests = listOf(pr),
        )
        val snapshot = CatalogSnapshot(1L, emptyList(), listOf(parent, childTab), listOf("m-1"))

        val items = PullRequestsOverviewModel.buildSessionPullRequestIndex(snapshot, nowMs = 5_000L)
        assertEquals(1, items.size)
        val item = items.single()
        assertEquals("https://github.com/lodyai/lody/pull/42", item.key)
        assertEquals(listOf("parent-1"), item.linkedSessions.map { it.sessionId })
        assertEquals(PrOverviewSessionState.Settled, item.primarySession?.state)
        assertTrue(item.settledButUnmerged)
        assertTrue(item.needsAttention)
        assertEquals(1, item.attentionRank)
        assertEquals("Fix PR Overview", item.title)
    }

    @Test
    fun `only wholly archived links change the unmerged badge without changing attention`() {
        val pr = CatalogPullRequest(repository = "acme/widget", number = 19, status = "open")
        val archived = CatalogSession(
            id = "old", machineId = "m", projectId = "p", title = "Archived",
            status = "idle", archived = true, pinned = false, createdAt = "2026-12-20T00:00:00Z",
            lastMessageAt = 1_000L, pullRequests = listOf(pr),
        )
        val settled = archived.copy(id = "new", archived = false, settledAt = 2_000L)
        fun item(vararg sessions: CatalogSession) = PullRequestsOverviewModel.buildSessionPullRequestIndex(
            CatalogSnapshot(1L, emptyList(), sessions.toList(), listOf("m")), nowMs = 5_000L,
        ).single()

        val archivedOnly = item(archived)
        val mixed = item(archived, settled)
        assertEquals(R.string.prs_badge_archived_unmerged, archivedOnly.unmergedBadgeRes)
        assertEquals(R.string.prs_badge_settled_unmerged, mixed.unmergedBadgeRes)
        assertTrue(archivedOnly.needsAttention)
        assertEquals(archivedOnly.attentionRank, mixed.attentionRank)
        assertNull(item(archived, settled.copy(settledAt = null)).unmergedBadgeRes)
        assertNull(item(archived.copy(pullRequests = listOf(pr.copy(status = "merged")))).unmergedBadgeRes)
    }

    @Test
    fun `merged PR clears stale merge queue and flags active linked chats`() {
        val pr = CatalogPullRequest(
            repository = "LodyAI/Lody",
            number = 99,
            status = "merged",
            url = "https://github.com/LodyAI/Lody/pull/99",
            merge = "q",
        )
        val active = CatalogSession(
            id = "s-active", machineId = "m-1", projectId = "p-1", title = "Active chat",
            status = "idle", archived = false, pinned = false, createdAt = "2026-12-20T00:00:00Z",
            lastMessageAt = 2_000L, pullRequests = listOf(pr),
        )
        val archived = CatalogSession(
            id = "s-archived", machineId = "m-1", projectId = "p-1", title = "Archived chat",
            status = "idle", archived = true, pinned = false, createdAt = "2026-12-20T00:00:00Z",
            lastMessageAt = 1_000L, pullRequests = listOf(pr),
        )
        val snapshot = CatalogSnapshot(1L, emptyList(), listOf(active, archived), listOf("m-1"))

        val item = PullRequestsOverviewModel.buildSessionPullRequestIndex(snapshot, nowMs = 5_000L).single()
        assertEquals(PrOverviewDisplayStatus.Merged, item.displayStatus)
        assertNull(item.merge)
        assertTrue(item.mergedWithActiveSessions)
        assertFalse(item.settledButUnmerged)
        assertEquals(6, item.attentionRank)
        assertEquals("s-active", item.primarySession?.sessionId)
    }

    @Test
    fun `GitLab MR subgroup and self-hosted base URL are preserved`() {
        val mr = CatalogPullRequest(
            repository = "group/sub/service",
            number = 17,
            status = "open",
            url = "https://git.corp.internal/group/sub/service/-/merge_requests/17",
            provider = "gitlab",
            baseUrl = "https://git.corp.internal",
        )
        val session = CatalogSession(
            id = "s-gl", machineId = "m-1", projectId = "p-1", title = "GitLab MR work",
            status = "idle", archived = false, pinned = false, createdAt = "2026-12-20T00:00:00Z",
            lastMessageAt = 3_000L, pullRequests = listOf(mr),
        )
        val item = PullRequestsOverviewModel.buildSessionPullRequestIndex(
            CatalogSnapshot(1L, emptyList(), listOf(session), emptyList()),
            nowMs = 5_000L,
        ).single()
        assertEquals(PrOverviewProvider.GitLab, item.provider)
        assertEquals("!17", item.formattedNumber)
        assertEquals("https://git.corp.internal/group/sub/service/-/merge_requests/17", item.url)
        assertEquals("gitlab|https://git.corp.internal|group/sub/service", item.repoKey)
    }

    @Test
    fun `Layer 2 Full Outer Join enriches session PRs and adds remote-only PRs`() {
        val local = PullRequestsOverviewModel.buildSessionPullRequestIndex(
            CatalogSnapshot(
                1L,
                emptyList(),
                listOf(
                    CatalogSession(
                        id = "s1", machineId = "m1", projectId = "p1", title = "Session Title",
                        status = "idle", archived = false, pinned = false, createdAt = "2026-12-20T00:00:00Z",
                        lastMessageAt = 1_000L,
                        pullRequests = listOf(CatalogPullRequest("LodyAI/Lody", 10, "open")),
                    ),
                ),
                emptyList(),
            ),
            nowMs = 5_000L,
        )
        val remoteEnriched = RemotePrSummary(
            key = "https://github.com/lodyai/lody/pull/10",
            provider = PrOverviewProvider.GitHub,
            baseUrl = "https://github.com",
            repoFullName = "LodyAI/Lody",
            repoKey = "github|https://github.com|lodyai/lody",
            number = 10,
            url = "https://github.com/LodyAI/Lody/pull/10",
            title = "Official PR Title",
            status = PrOverviewStatus.Open,
            displayStatus = PrOverviewDisplayStatus.Open,
            authorLogin = "octocat",
            headRefName = "feat/x",
            baseRefName = "main",
            updatedAtMs = 4_000L,
            ci = "f",
            merge = "c",
            reviewDecision = PrOverviewReviewDecision.ChangesRequested,
        )
        val remoteOnly = RemotePrSummary(
            key = "https://github.com/lodyai/lody/pull/11",
            provider = PrOverviewProvider.GitHub,
            baseUrl = "https://github.com",
            repoFullName = "LodyAI/Lody",
            repoKey = "github|https://github.com|lodyai/lody",
            number = 11,
            url = "https://github.com/LodyAI/Lody/pull/11",
            title = "Unlinked Remote PR",
            status = PrOverviewStatus.Open,
            displayStatus = PrOverviewDisplayStatus.Open,
            updatedAtMs = 3_000L,
        )
        val merged = PullRequestsOverviewModel.mergeRemotePullRequests(local, listOf(remoteEnriched, remoteOnly))
        assertEquals(2, merged.size)
        val first = merged.first { it.number == 10 }
        assertEquals(PrOverviewSource.Both, first.source)
        assertEquals("Official PR Title", first.title)
        assertEquals(0, first.attentionRank)
        assertEquals(1, first.linkedSessions.size)
        val second = merged.first { it.number == 11 }
        assertEquals(PrOverviewSource.RemoteOnly, second.source)
        assertTrue(second.linkedSessions.isEmpty())
    }

    @Test
    fun `fetch planner enforces E2EE and plaintext privacy boundaries`() {
        val ghRepo = PrOverviewKnownRepo(PrOverviewProvider.GitHub, "https://github.com", "LodyAI/Private")
        val glRepo = PrOverviewKnownRepo(PrOverviewProvider.GitLab, "https://gitlab.com", "org/app")
        val e2eeMachine = PrMachineCandidate("m-e2ee", canListGitHubPrs = true, canListGitLabMrs = true, localRepoKeys = setOf(ghRepo.repoKey, glRepo.repoKey))
        val plainMachine = PrMachineCandidate("m-plain", canListGitHubPrs = false, canListGitLabMrs = true, localRepoKeys = setOf(glRepo.repoKey))

        assertTrue(
            PullRequestsOverviewModel.planRemoteFetches(
                WorkspaceContentMode.UNKNOWN, false, true, listOf("LodyAI/Private"), listOf(ghRepo), listOf(e2eeMachine),
            ).isEmpty(),
        )
        assertTrue(
            PullRequestsOverviewModel.planRemoteFetches(
                WorkspaceContentMode.E2EE, false, true, emptyList(), listOf(ghRepo), listOf(e2eeMachine),
            ).isEmpty(),
        )

        val e2eePlans = PullRequestsOverviewModel.planRemoteFetches(
            WorkspaceContentMode.E2EE, true, true, listOf("LodyAI/Private"), listOf(ghRepo, glRepo), listOf(e2eeMachine),
        )
        assertEquals(
            listOf(
                PrRemoteFetchPlan.MachineGitHub(ghRepo.repoKey, "LodyAI/Private", "m-e2ee", allowPublicFallback = false),
                PrRemoteFetchPlan.MachineGitLab(glRepo.repoKey, "org/app", "https://gitlab.com", "m-e2ee"),
            ),
            e2eePlans,
        )

        assertTrue(
            PullRequestsOverviewModel.planRemoteFetches(
                WorkspaceContentMode.E2EE, true, true, emptyList(), listOf(ghRepo), emptyList(),
            ).isEmpty(),
        )

        val unsettledPlain = PullRequestsOverviewModel.planRemoteFetches(
            WorkspaceContentMode.PLAINTEXT, false, false, emptyList(), listOf(ghRepo, glRepo), listOf(plainMachine),
        )
        assertEquals(
            listOf(PrRemoteFetchPlan.MachineGitLab(glRepo.repoKey, "org/app", "https://gitlab.com", "m-plain")),
            unsettledPlain,
        )

        val hostedRepo = PrOverviewKnownRepo(PrOverviewProvider.GitHub, "https://github.com", "LodyAI/Hosted")
        val settledPlain = PullRequestsOverviewModel.planRemoteFetches(
            WorkspaceContentMode.PLAINTEXT, false, true, listOf("LodyAI/Hosted"), listOf(hostedRepo, ghRepo), emptyList(),
        )
        assertEquals(
            listOf(
                PrRemoteFetchPlan.Hosted(hostedRepo.repoKey, "LodyAI/Hosted"),
                PrRemoteFetchPlan.PublicGitHub(ghRepo.repoKey, "LodyAI/Private"),
            ),
            settledPlain,
        )
    }

    @Test
    fun `safeHttpUrl and GitHostsJson reject unsafe URL schemes and userinfo`() {
        assertNull(PullRequestsOverviewModel.safeHttpUrl("javascript:alert(1)"))
        assertNull(PullRequestsOverviewModel.safeHttpUrl("//evil.com/path"))
        assertNull(PullRequestsOverviewModel.safeHttpUrl("https://user:pass@github.com/a/b/pull/1"))
        assertEquals("https://github.com/LodyAI/Lody/pull/1", PullRequestsOverviewModel.safeHttpUrl("https://github.com/LodyAI/Lody/pull/1"))

        val outcome = GitHostsJson.outcome(
            JSONObject().put(
                "pullRequests",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("provider", "github")
                            .put("baseUrl", "javascript:alert(1)")
                            .put("repoFullName", "org/repo")
                            .put("number", 1)
                            .put("url", "javascript:alert(1)")
                            .put("title", "bad")
                            .put("status", "open")
                            .put("displayStatus", "open"),
                    )
                    .put(
                        JSONObject()
                            .put("provider", "gitlab")
                            .put("baseUrl", "https://gitlab.example.com")
                            .put("repoFullName", "group/sub/app")
                            .put("number", 9)
                            .put("url", "https://gitlab.example.com/group/sub/app/-/merge_requests/9")
                            .put("title", "Good MR")
                            .put("status", "merged")
                            .put("displayStatus", "queued")
                            .put("merge", "q"),
                    ),
            ),
        )
        assertEquals(1, outcome.pullRequests?.size)
        val good = outcome.pullRequests!!.single()
        assertEquals("merged", good.displayStatus)
        assertNull(good.merge)
    }

    @Test
    fun `GitHostsJson decodes GitLab list-repos without provider field and defaults ListGitLabMrs baseUrl`() {
        val outcome = GitHostsJson.outcome(
            JSONObject().put(
                "repos",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("instanceId", "gitlab.corp")
                            .put("baseUrl", "https://gitlab.corp/")
                            .put("repoPath", "team/sub/app")
                            .put("name", "app")
                            .put("defaultBranch", "main"),
                    )
                    .put(
                        JSONObject()
                            .put("instanceId", "bad")
                            .put("baseUrl", "javascript:alert(1)")
                            .put("repoPath", "evil/repo"),
                    ),
            ),
        )
        assertEquals(1, outcome.repos?.size)
        val repo = outcome.repos!!.single()
        assertEquals("gitlab", repo.provider)
        assertEquals("https://gitlab.corp", repo.baseUrl)
        assertEquals("team/sub/app", repo.repoPath)
        assertEquals("main", repo.defaultBranch)

        val defaultBaseReq = GitHostsJson.request(GitHostsAction.ListGitLabMrs("m1", "org/app", baseUrl = " "))
        assertEquals("https://gitlab.com", defaultBaseReq.getString("baseUrl"))
        val reposReq = GitHostsJson.request(GitHostsAction.ListRepos("m1", perPage = 30))
        assertEquals("list-repos", reposReq.getString("action"))
        assertEquals(30, reposReq.getInt("perPage"))
        assertFalse(reposReq.has("search"))
    }

    @Test
    fun `PullRequests is a first-class HomeTab and RegularDetailDestination`() {
        assertEquals(
            listOf(HomeTab.Bots, HomeTab.Chats, HomeTab.Today, HomeTab.PullRequests, HomeTab.Schedules, HomeTab.Settings),
            HomeTab.entries,
        )
        assertEquals(HomeTab.PullRequests, RegularDetailDestination.PullRequests.toHomeTab())
    }

    @Test
    fun `PullRequestsOverviewState retains previous remote PRs on transient refresh failure`() = runTest {
        var shouldFail = false
        val samplePr = RemotePrSummary(
            key = "https://github.com/lodyai/lody/pull/7",
            provider = PrOverviewProvider.GitHub,
            baseUrl = "https://github.com",
            repoFullName = "LodyAI/Lody",
            repoKey = "github|https://github.com|lodyai/lody",
            number = 7,
            url = "https://github.com/LodyAI/Lody/pull/7",
            title = "Keep on error",
            status = PrOverviewStatus.Open,
            displayStatus = PrOverviewDisplayStatus.Open,
            updatedAtMs = 1_000L,
        )
        val backend = object : PullRequestsOverviewBackend {
            override suspend fun listHostedRepos(scope: RuntimeScope): List<String> = listOf("LodyAI/Lody")
            override suspend fun fetchHostedPrs(scope: RuntimeScope, repo: String, states: PrOverviewStateFilter): List<RemotePrSummary> {
                if (shouldFail) throw RuntimeException("network_down")
                return listOf(samplePr)
            }
            override suspend fun fetchPublicPrs(scope: RuntimeScope, repo: String, states: PrOverviewStateFilter): List<RemotePrSummary> = emptyList()
            override suspend fun gitHosts(scope: RuntimeScope, action: GitHostsAction): GitHostsOutcome = GitHostsOutcome(machines = emptyList())
            override suspend fun archiveSession(scope: RuntimeScope, sessionId: String) = Unit
        }
        val state = PullRequestsOverviewState(RuntimeScope("u1", "ws1"), backend, backoffPolicy = ReadBackoffPolicy.None)
        state.refreshRemote(WorkspaceContentMode.PLAINTEXT, false, null, emptySet(), emptyList(), force = true)
        assertEquals(1, state.remotePrs.size)
        assertNull(state.remoteError)

        shouldFail = true
        state.refreshRemote(WorkspaceContentMode.PLAINTEXT, false, null, emptySet(), emptyList(), force = true)
        assertEquals(1, state.remotePrs.size)
        assertEquals("network_down", state.remoteError)
    }

    @Test
    fun `resolveCreateTarget prefers online local checkout then GitHub fallback`() {
        val item = PullRequestsOverviewModel.buildSessionPullRequestIndex(
            CatalogSnapshot(
                1L,
                emptyList(),
                listOf(
                    CatalogSession(
                        id = "s1", machineId = "m1", projectId = "p1", title = "PR",
                        status = "idle", archived = false, pinned = false, createdAt = "2026-12-20T00:00:00Z",
                        pullRequests = listOf(CatalogPullRequest("LodyAI/Lody", 5, "open")),
                    ),
                ),
                emptyList(),
            ),
            nowMs = 1_000L,
        ).single()

        val snapshot = CatalogSnapshot(
            1L,
            listOf(
                CatalogProject("p-off", "m-off", "Offline", "/a", repoFullName = "LodyAI/Lody"),
                CatalogProject("p-on", "m-on", "Online", "/b", repoFullName = "LodyAI/Lody"),
            ),
            emptyList(),
            listOf("m-off", "m-on"),
        )
        assertEquals(
            PrCreateTarget("p-on", "local"),
            PullRequestsOverviewModel.resolveCreateTarget(item, snapshot, setOf("m-on"), allowHostedGitHub = false),
        )
        assertEquals(
            PrCreateTarget("github:LodyAI/Lody", "github"),
            PullRequestsOverviewModel.resolveCreateTarget(item, null, emptySet(), allowHostedGitHub = true),
        )
        // E2EE / unknown workspaces must NEVER fall back to hosted `github:` targets.
        assertEquals(
            PrCreateTarget(null, null),
            PullRequestsOverviewModel.resolveCreateTarget(item, null, emptySet(), allowHostedGitHub = false),
        )
    }

    @Test
    fun `PullRequestsOverviewState cancels in-flight fetch and wipes plaintext caches on mode degradation`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var hostedCalls = 0
        var cancelledDuringFetch = false
        val samplePr = RemotePrSummary(
            key = "https://github.com/lodyai/lody/pull/42",
            provider = PrOverviewProvider.GitHub,
            baseUrl = "https://github.com",
            repoFullName = "LodyAI/Lody",
            repoKey = "github|https://github.com|lodyai/lody",
            number = 42,
            url = "https://github.com/LodyAI/Lody/pull/42",
            title = "Plaintext PR",
            status = PrOverviewStatus.Open,
            displayStatus = PrOverviewDisplayStatus.Open,
            updatedAtMs = 5_000L,
        )
        val backend = object : PullRequestsOverviewBackend {
            override suspend fun listHostedRepos(scope: RuntimeScope): List<String> = listOf("LodyAI/Lody")
            override suspend fun fetchHostedPrs(scope: RuntimeScope, repo: String, states: PrOverviewStateFilter): List<RemotePrSummary> {
                hostedCalls++
                if (hostedCalls == 2) {
                    try {
                        gate.await()
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        cancelledDuringFetch = true
                        throw cancelled
                    }
                }
                return listOf(samplePr)
            }
            override suspend fun fetchPublicPrs(scope: RuntimeScope, repo: String, states: PrOverviewStateFilter): List<RemotePrSummary> = emptyList()
            override suspend fun gitHosts(scope: RuntimeScope, action: GitHostsAction): GitHostsOutcome = GitHostsOutcome(machines = emptyList())
            override suspend fun archiveSession(scope: RuntimeScope, sessionId: String) = Unit
        }
        val state = PullRequestsOverviewState(RuntimeScope("u1", "ws1"), backend, backoffPolicy = ReadBackoffPolicy.None)
        state.refreshRemote(WorkspaceContentMode.PLAINTEXT, false, null, emptySet(), emptyList(), force = true)
        assertEquals(setOf("github|https://github.com|lodyai/lody"), state.hostedRepoKeys)
        assertEquals(1, state.remotePrs.size)

        val inflight = launch {
            state.refreshRemote(WorkspaceContentMode.PLAINTEXT, false, null, emptySet(), emptyList(), force = true)
        }
        testScheduler.runCurrent()
        assertEquals(2, hostedCalls)

        // Degrading the same workspace to locked E2EE cancels the in-flight refresh and wipes caches.
        state.clearRemoteForRestrictedMode()
        gate.complete(Unit)
        inflight.join()

        assertTrue(cancelledDuringFetch)
        assertTrue(state.hostedRepos.isEmpty())
        assertTrue(state.hostedRepoKeys.isEmpty())
        assertTrue(state.remotePrs.isEmpty())
        assertFalse(state.loadingRemote)
    }

    @Test
    fun `PullRequestsOverviewState aborts public REST loop immediately when workspace plaintext pin blocks`() = runTest {
        val publicProbed = mutableListOf<String>()
        val backend = object : PullRequestsOverviewBackend {
            override suspend fun listHostedRepos(scope: RuntimeScope): List<String> = emptyList()
            override suspend fun fetchHostedPrs(scope: RuntimeScope, repo: String, states: PrOverviewStateFilter): List<RemotePrSummary> = emptyList()
            override suspend fun fetchPublicPrs(scope: RuntimeScope, repo: String, states: PrOverviewStateFilter): List<RemotePrSummary> {
                publicProbed += repo
                throw app.lody.android.auth.AuthFailure("workspace_e2ee_unsupported")
            }
            override suspend fun gitHosts(scope: RuntimeScope, action: GitHostsAction): GitHostsOutcome = GitHostsOutcome(machines = emptyList())
            override suspend fun archiveSession(scope: RuntimeScope, sessionId: String) = Unit
        }
        val snapshot = CatalogSnapshot(
            1L,
            listOf(
                CatalogProject("p1", "m1", "A", "/a", repoFullName = "LodyAI/SecretA"),
                CatalogProject("p2", "m1", "B", "/b", repoFullName = "LodyAI/SecretB"),
            ),
            emptyList(),
            listOf("m1"),
        )
        val state = PullRequestsOverviewState(RuntimeScope("u1", "ws1"), backend, backoffPolicy = ReadBackoffPolicy.None)
        state.refreshRemote(WorkspaceContentMode.PLAINTEXT, false, snapshot, emptySet(), emptyList(), force = true)

        // Must stop on the first AuthFailure and never probe the second repo.
        assertEquals(listOf("LodyAI/SecretA"), publicProbed)
        assertTrue(state.remotePrs.isEmpty())
        assertNull(state.remoteError)
    }
}
