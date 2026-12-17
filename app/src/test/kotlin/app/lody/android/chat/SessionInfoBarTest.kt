package app.lody.android.chat

import app.lody.android.chat.SessionInfoBar.Action
import app.lody.android.runtime.CatalogJson
import app.lody.android.runtime.CatalogProjectMember
import app.lody.android.runtime.CatalogProjectRun
import app.lody.android.runtime.CatalogPullRequest
import app.lody.android.runtime.CatalogSession
import app.lody.android.auth.Credential
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionInfoBarTest {
    @Test fun zeroLineWorkspaceCountsSurviveCatalogAndCacheAndKeepTheContext() {
        val raw = JSONObject().put("diff", JSONObject().put("add", 0).put("del", 0).put("files", 2))
        val parsed = CatalogJson.session(session(), raw)
        val bar = SessionInfoBar.of(parsed, "", false)
        assertTrue(bar.hasDiff && bar.hasContext)
        assertEquals(2, bar.files)
        assertEquals(0, bar.added + bar.removed)
        val stored = CatalogJson.putSession(parsed)
        val restored = CatalogJson.session(session(), stored)
        assertEquals(2, restored.diffFiles)
        val mixed = SessionInfoBar.of(restored.copy(diffAdded = 3, diffRemoved = 1), "", false)
        assertTrue(mixed.hasDiff && (mixed.added + mixed.removed) > 0)
        assertTrue(!SessionInfoBar.of(restored.copy(diffFiles = 0), "", false).hasDiff)
        assertTrue(SessionInfoBar.of(restored.copy(diffFiles = null, diffAdded = 1), "", false).hasDiff)
    }

    @Test fun pendingWritesKeepTheCatalogStatusUntilGitHubAcknowledges() {
        val updates = SessionPullRequestUpdates()
        val draft = pr("draft")
        val stale = session(pr = draft)
        updates.begin(draft, merged = false)
        assertTrue(updates.writes(draft))
        assertEquals("draft", updates.apply(stale).pullRequests.last().status)
        updates.finish(success = false)
        assertEquals("draft", updates.apply(stale).pullRequests.last().status)
        updates.begin(draft, merged = true)
        assertEquals("draft", updates.apply(stale).pullRequests.last().status)
        updates.finish(success = true)
        assertEquals("merged", updates.apply(stale).pullRequests.last().status)
    }

    @Test fun confirmedWritesUpdateImmediatelyAndYieldToTheCatalogAfterConvergence() {
        val updates = SessionPullRequestUpdates()
        val draft = pr("draft", merge = "c")
        val stale = session(pr = draft)
        assertEquals(listOf(Action.ReadyForReview), actions(updates.apply(stale)))
        updates.confirm(draft, merged = false)
        assertEquals("open", updates.apply(stale).pullRequests.last().status)
        assertEquals(listOf(Action.Merge), actions(updates.apply(stale)))
        updates.confirm(draft, merged = true)
        assertEquals("merged", updates.apply(stale).pullRequests.last().status)
        assertTrue(actions(updates.apply(stale)).isEmpty())
        val other = session(pr = draft.copy(repository = "another/repo"))
        assertEquals("draft", updates.apply(other).pullRequests.last().status)

        val ready = SessionPullRequestUpdates()
        ready.confirm(draft, merged = false)
        assertEquals(listOf(Action.FixCi), actions(ready.apply(session(pr = pr(ci = "f")))))
        assertEquals(listOf(Action.ReadyForReview), actions(ready.apply(stale)))
    }

    @Test fun mergeAppearsFromGitHubsReadStateUntilTheCatalogHasItsOwn() {
        val updates = SessionPullRequestUpdates()
        val draft = pr("draft")
        updates.confirm(draft, merged = false)
        assertTrue(actions(updates.apply(session(pr = draft))).isEmpty())
        updates.observeMerge(draft, "c")
        assertEquals(listOf(Action.Merge), actions(updates.apply(session(pr = draft))))
        assertEquals(listOf(Action.Merge), actions(updates.apply(session(pr = pr("open")))))
        assertTrue(actions(updates.apply(session(pr = pr("open", merge = "b")))).isEmpty())
        assertTrue(actions(updates.apply(session(pr = pr("open")))).isEmpty())

        val redrafted = SessionPullRequestUpdates()
        redrafted.observeMerge(draft, "c")
        assertEquals(listOf(Action.ReadyForReview), actions(redrafted.apply(session(pr = draft))))
        assertTrue(actions(redrafted.apply(session(pr = pr("open")))).isEmpty())
    }

    @Test fun mergeStateSettlesOnTheFirstComputedReadAndIsBounded() = runTest {
        val reads = ArrayDeque(listOf(null, null, "c"))
        var sleeps = 0
        assertEquals("c", PullRequestMergeSettle.run(read = { reads.removeFirst() }, sleep = { sleeps++ }))
        assertEquals(2, sleeps)
        sleeps = 0
        assertNull(PullRequestMergeSettle.run(attempts = 3, read = { null }, sleep = { sleeps++ }))
        assertEquals(2, sleeps)
        assertNull(PullRequestMergeSettle.run(read = { throw GitHubWriteFailure("rate_limited") }, sleep = {}))
    }

    @Test fun mergeStateReadsThePullRequestWithAReadGrant() = runTest {
        var grantOperation: String? = null
        var pull = JSONObject().put("state", "open").put("draft", false).put("mergeable", JSONObject.NULL).put("mergeable_state", "unknown")
        val writes = GitHubPullRequestWrites { method, url, _, body ->
            when {
                url.endsWith("/api/auth/convex/token") -> 200 to JSONObject().put("token", "jwt").toString()
                url.endsWith("/api/action") -> {
                    grantOperation = body!!.getJSONArray("args").getJSONObject(0).getString("operation")
                    200 to JSONObject().put("status", "success").put("value", JSONObject().put("success", true).put("token", "grant")).toString()
                }
                method == "GET" && url == "https://api.github.com/repos/lody/zed/pulls/7" -> 200 to pull.toString()
                else -> error("unexpected $method $url")
            }
        }
        val credential = Credential("synthetic-session")
        assertNull(writes.mergeState(credential, "w", "lody/zed", 7))
        assertEquals("read", grantOperation)
        pull = pull.put("mergeable", true).put("mergeable_state", "clean")
        assertEquals("c", writes.mergeState(credential, "w", "lody/zed", 7))
        pull = pull.put("mergeable", false).put("mergeable_state", "unknown")
        assertEquals("d", writes.mergeState(credential, "w", "lody/zed", 7))
        pull = pull.put("draft", true).put("mergeable_state", "draft")
        assertNull(writes.mergeState(credential, "w", "lody/zed", 7))
        pull = pull.put("draft", false).put("state", "closed").put("mergeable_state", "clean")
        assertNull(writes.mergeState(credential, "w", "lody/zed", 7))
    }

    @Test fun anyValidGitHubPullRequestLinkOpensThePanelAndNonPrLinksStayInTheBrowser() {
        val members = listOf("Lody/Zed", "lody/docs")
        // Same-project links normalize repository casing; tabs, queries and fragments allowed.
        assertEquals(PullRequestLink("Lody/Zed", 7), PullRequestLink.resolve("https://github.com/lody/zed/pull/7/files?w=1#diff", members))
        assertEquals(PullRequestLink("lody/docs", 12), PullRequestLink.resolve("http://www.github.com/lody/docs/pull/12", members))
        // Cross-repository PR links and sessions with no repository binding still open the PR panel.
        assertEquals(PullRequestLink("other/zed", 7), PullRequestLink.resolve("https://github.com/other/zed/pull/7", members))
        assertEquals(PullRequestLink("lody/zed", 7), PullRequestLink.resolve("https://github.com/lody/zed/pull/7", emptyList()))
        // Non-PR pages, malformed numbers, traversal segments, and other hosts stay in the browser.
        assertNull(PullRequestLink.resolve("https://github.com/lody/zed/issues/7", members))
        assertNull(PullRequestLink.resolve("https://github.com/lody/zed/pull/+7", members))
        assertNull(PullRequestLink.resolve("https://github.com/lody/zed/pull/0", members))
        assertNull(PullRequestLink.resolve("https://github.com/../zed/pull/7", members))
        assertNull(PullRequestLink.resolve("https://github.com/lody/../pull/7", members))
        assertNull(PullRequestLink.resolve("https://gist.github.com/lody/zed/pull/7", members))
        // The session's reported PR keeps its catalog state; an unknown or cross-repo one starts without a status.
        val link = PullRequestLink("lody/zed", 7)
        assertEquals(pr("draft", ci = "p"), link.reference(listOf(pr("draft", ci = "p"))))
        assertEquals(CatalogPullRequest("lody/zed", 8, "", url = "https://github.com/lody/zed/pull/8"), PullRequestLink("lody/zed", 8).reference(listOf(pr())))
        assertEquals(CatalogPullRequest("other/repo", 99, "", url = "https://github.com/other/repo/pull/99"), PullRequestLink("other/repo", 99).reference(listOf(pr())))
    }

    @Test fun discussionPreservesMarkdownAndAuthorOrderAndFailsIndependently() = runTest {
        var page = 200 to """[{"user":{"login":"alice"},"body":"**first**"},{"user":null,"body":"second"}]"""
        val reader = GitHubPullRequestWrites { method, url, token, body ->
            when {
                url.endsWith("/api/auth/convex/token") -> 200 to """{"token":"jwt"}"""
                url.endsWith("/api/action") -> {
                    val args = body!!.getJSONArray("args").getJSONObject(0)
                    assertEquals("read", args.getString("operation"))
                    assertEquals("other/repo", args.getString("repoFullName"))
                    200 to """{"status":"success","value":{"success":true,"token":"grant"}}"""
                }
                else -> {
                    assertEquals("GET", method)
                    assertEquals("grant", token)
                    when (url) {
                        "https://api.github.com/repos/other/repo/pulls/42" ->
                            200 to """{"title":"Fix","body":"## Summary","comments":101,"state":"open"}"""
                        "https://api.github.com/repos/other/repo/issues/42/comments?per_page=100" -> page
                        else -> error("unexpected $url")
                    }
                }
            }
        }
        val credential = Credential("synthetic")
        suspend fun comments() = reader.comments(credential, "w", "other/repo", 42)
        assertEquals(listOf(PullRequestComment("alice", "**first**"), PullRequestComment("", "second")), comments())
        page = 200 to "[]"
        assertTrue(comments().isEmpty())
        page = 403 to "{}"
        val failure = runCatching { comments() }.exceptionOrNull() as GitHubWriteFailure
        assertEquals("forbidden", failure.code)
        assertFalse(failure.readRetryable)
        val details = reader.details(credential, "w", "other/repo", 42)
        assertEquals("Fix", details.title)
        assertEquals("## Summary", details.body)
        assertEquals(101, details.commentCount)
        assertEquals("", PullRequestDetails.of(JSONObject().put("body", JSONObject.NULL)).body)
    }

    @Test fun linkedPullRequestDetailsUseCatalogStatesFromGitHub() {
        val open = JSONObject().put("state", "open").put("merged", false).put("draft", false).put("mergeable", true)
            .put("mergeable_state", "clean").put("head", JSONObject().put("ref", "feat/x")).put("additions", 12).put("deletions", 3)
        assertEquals(PullRequestDetails("open", "c", "feat/x", 12, 3), PullRequestDetails.of(open))
        assertEquals("draft", PullRequestDetails.of(JSONObject(open.toString()).put("draft", true)).status)
        assertNull(PullRequestDetails.of(JSONObject(open.toString()).put("draft", true)).merge)
        assertEquals(PullRequestDetails("merged", null, "feat/x", 12, 3), PullRequestDetails.of(JSONObject(open.toString()).put("state", "closed").put("merged", true)))
        assertEquals("closed", PullRequestDetails.of(JSONObject(open.toString()).put("state", "closed")).status)
    }

    @Test fun linkedPullRequestsListEveryRepositoryWithThePrimaryFirstAndSurviveTheCache() {
        val older = CatalogPullRequest("lody/zed", 1, "merged", url = "https://github.com/lody/zed/pull/1")
        val current = CatalogPullRequest("lody/zed", 4, "open", url = "https://github.com/lody/zed/pull/4")
        val other = CatalogPullRequest("acme/api", 9, "open", url = "https://github.com/acme/api/pull/9")
        val raw = JSONObject().put("pullRequestLinks", org.json.JSONArray()
            .put(JSONObject().put("url", "https://github.com/acme/web/pull/2").put("repository", "acme/web").put("number", 2).put("reason", "checking"))
            .put(JSONObject().put("url", "https://gitlab.com/a/b/-/merge_requests/3").put("reason", "unsupported"))
            .put(JSONObject().put("url", "https://github.com/a/b/pull/5").put("reason", "invented")))
        val parsed = CatalogJson.session(session(), raw)
        val restored = CatalogJson.session(session(), CatalogJson.putSession(parsed))
        assertEquals(parsed.pullRequestLinks, restored.pullRequestLinks)
        assertEquals(listOf("checking", "unsupported"), restored.pullRequestLinks.map { it.reason })

        val bar = SessionInfoBar.of(restored.copy(pullRequests = listOf(older, current, other)), "lody/zed", false)
        assertEquals(current, bar.pullRequest)
        assertEquals(
            listOf(current.url, other.url, older.url, "https://github.com/acme/web/pull/2", "https://gitlab.com/a/b/-/merge_requests/3"),
            bar.links.map { it.url },
        )
        assertEquals(listOf(true, false, false, false, false), bar.links.map { it.primary })
        assertEquals(listOf("#4", "acme/api#9", "#1", "acme/web#2", "https://gitlab.com/a/b/-/merge_requests/3"),
            bar.links.map { pullRequestLinkLabel(it, "lody/zed") })

        // Without a PR in the repository, the latest PR anywhere is primary (web `resolveSessionPrimaryPullRequest`).
        assertEquals(other, SessionInfoBar.of(session().copy(pullRequests = listOf(other)), "lody/zed", false).pullRequest)
        // A pending link alone lists without inventing a PR or PR actions.
        val pending = SessionInfoBar.of(restored.copy(pullRequests = emptyList(), diffAdded = 0), "lody/zed", false)
        assertNull(pending.pullRequest)
        assertTrue(pending.hasContext && pending.links.size == 2 && pending.actions.isEmpty())
    }

    private fun session(
        dirty: Boolean = false, unpushed: Boolean = false, added: Int = 0, pr: CatalogPullRequest? = null,
    ) = CatalogSession(
        "s", "m", "github:lody/zed", "Chat", "idle", false, false, "2026-11-01T00:00:00Z",
        branchName = "feat/bar", pullRequests = listOfNotNull(pr),
        diffAdded = added, workspaceDirty = dirty, workspaceUnpushed = unpushed,
    )

    private fun pr(status: String = "open", ci: String? = null, merge: String? = null) =
        CatalogPullRequest("lody/zed", 7, status, ci, "https://github.com/lody/zed/pull/7", merge)

    private fun actions(session: CatalogSession, busy: Boolean = false, repository: String = "lody/zed") =
        SessionInfoBar.of(session, repository, busy).actions

    @Test fun withoutPrCreatePrNeedsAnyChangeAndCommitNeedsUncommittedWork() {
        assertEquals(emptyList<Action>(), actions(session()))
        assertEquals(listOf(Action.CreatePr, Action.CreateDraftPr), actions(session(added = 3)))
        assertEquals(listOf(Action.CreatePr, Action.CreateDraftPr, Action.CommitAndPush), actions(session(dirty = true)))
    }

    @Test fun unpublishedWorkOutranksRepairOnAnOpenPr() {
        val session = session(unpushed = true, pr = pr(ci = "f", merge = "d"))
        assertEquals(listOf(Action.CommitAndPush, Action.ResolveConflicts, Action.FixCi), actions(session))
        assertEquals(listOf(Action.FixCi), actions(session(pr = pr(ci = "e"))))
    }

    @Test fun mergeIsOfferedWheneverGitHubWouldAcceptItEvenBehindPublishing() {
        assertEquals(listOf(Action.Merge), actions(session(pr = pr(merge = "c"))))
        assertEquals(listOf(Action.CommitAndPush, Action.Merge), actions(session(unpushed = true, pr = pr(ci = "s", merge = "c"))))
        // Checks still running or failing but not required: GitHub reports unstable and merges.
        assertEquals(listOf(Action.Merge), actions(session(pr = pr(ci = "p", merge = "u"))))
        assertEquals(listOf(Action.FixCi, Action.Merge), actions(session(pr = pr(ci = "f", merge = "u"))))
        for (blocked in listOf("b", "h")) assertEquals(emptyList<Action>(), actions(session(pr = pr(ci = "p", merge = blocked))))
        assertEquals(emptyList<Action>(), actions(session(pr = pr(ci = "p"))))
    }

    @Test fun aPrInTheMergeQueueOffersNoMerge() {
        assertEquals(emptyList<Action>(), actions(session(pr = pr(ci = "s", merge = "q"))))
        assertEquals(listOf(Action.CommitAndPush, Action.FixCi), actions(session(dirty = true, pr = pr(ci = "f", merge = "q"))))
    }

    @Test fun aQueuedPrStaysQueuedWhenItsGitHubDetailLoads() {
        val queued = pr(ci = "s", merge = "q")
        // GitHub REST cannot see the merge queue: every open read keeps the synced mark, no Merge.
        for (rest in listOf("b", "c", null)) {
            val details = PullRequestDetails.of(
                JSONObject().put("state", "open").put("merged", false).put("draft", false).put("mergeable", true)
                    .put("mergeable_state", when (rest) { "b" -> "blocked"; "c" -> "clean"; else -> "unknown" })
                    .put("head", JSONObject().put("ref", "feat/x")).put("additions", 1).put("deletions", 0),
            )
            val shown = PullRequestQueue.withDetail(queued, details.status, details.merge)
            assertEquals("queued", shown.displayStatus)
            assertEquals(emptyList<SessionInfoBar.Action>(), actions(session(pr = shown)))
        }
        // A merged or closed read still wins; a PR the catalog never queued takes GitHub's state.
        assertEquals("merged", PullRequestQueue.withDetail(queued, "merged", null).displayStatus)
        assertEquals("closed", PullRequestQueue.withDetail(queued, "closed", null).displayStatus)
        assertEquals("c", PullRequestQueue.withDetail(pr(merge = "b"), "open", "c").merge)
    }

    @Test fun aQueuedPrThatLandsOrClosesWhileItsDetailIsOpenNeverShowsOpenAgain() {
        // GitHub's read from when the panel opened: open and clean.
        val read = PullRequestDetails.of(
            JSONObject().put("state", "open").put("merged", false).put("draft", false).put("mergeable", true)
                .put("mergeable_state", "clean").put("head", JSONObject().put("ref", "feat/x")).put("additions", 1).put("deletions", 0),
        )
        assertEquals("queued", PullRequestQueue.withDetail(pr(merge = "q"), read.status, read.merge).displayStatus)
        for (ending in listOf("merged", "closed", "draft")) {
            val shown = PullRequestQueue.withDetail(pr(status = ending), read.status, read.merge)
            assertEquals(ending, shown.displayStatus)
            assertEquals(emptyList<SessionInfoBar.Action>(), actions(session(pr = shown)).filter { it == Action.Merge })
        }
        // A plain dequeue (still open) takes GitHub's merge state again.
        assertEquals("open", PullRequestQueue.withDetail(pr(merge = "b"), read.status, read.merge).displayStatus)
        assertEquals("c", PullRequestQueue.withDetail(pr(merge = "b"), read.status, read.merge).merge)
    }

    @Test fun anUnlinkedPrFromAMessageTakesGitHubsOpenState() {
        val read = PullRequestDetails.of(
            JSONObject().put("state", "open").put("merged", false).put("draft", false).put("mergeable", true)
                .put("mergeable_state", "clean").put("head", JSONObject().put("ref", "feat/x")).put("additions", 1).put("deletions", 0),
        )
        // Same repository and another repository: neither is in the session's catalog.
        for (link in listOf(PullRequestLink("lody/zed", 9), PullRequestLink("other/repo", 7))) {
            val shown = PullRequestQueue.withDetail(link.reference(emptyList()), read.status, read.merge)
            assertEquals("open", shown.displayStatus)
            assertEquals(listOf(Action.Merge), actions(session(pr = shown.copy(repository = "lody/zed"))).filter { it == Action.Merge })
        }
    }

    @Test fun mergeConfirmationRechecksTheLatestSyncedPr() {
        val confirmed = pr(merge = "c")
        assertEquals(confirmed, PullRequestQueue.mergeTarget(confirmed, listOf(confirmed)))
        // Entered the merge queue, or merged/closed elsewhere, while the method sheet was open.
        assertNull(PullRequestQueue.mergeTarget(confirmed, listOf(pr(merge = "q"))))
        assertNull(PullRequestQueue.mergeTarget(confirmed, listOf(pr(status = "merged"))))
        assertNull(PullRequestQueue.mergeTarget(confirmed, listOf(pr(status = "closed"))))
        // Matching ignores repository case; an unlisted PR keeps the confirmed snapshot.
        assertNull(PullRequestQueue.mergeTarget(confirmed, listOf(pr(merge = "q").copy(repository = "Lody/Zed"))))
        assertEquals(confirmed, PullRequestQueue.mergeTarget(confirmed, emptyList()))
    }

    @Test fun draftAndFinishedPrsOfferPublishingAndReadiness() {
        assertEquals(listOf(Action.CommitAndPush, Action.ReadyForReview), actions(session(dirty = true, pr = pr("draft", ci = "f"))))
        assertEquals(emptyList<Action>(), actions(session(dirty = true, pr = pr("merged"))))
    }

    @Test fun busyOrRepositoryLessSessionsOfferNothing() {
        assertEquals(emptyList<Action>(), actions(session(dirty = true), busy = true))
        assertEquals(emptyList<Action>(), actions(session(dirty = true), repository = ""))
    }

    @Test fun promptsCarryThePullRequest() {
        val bar = SessionInfoBar.of(session(pr = pr(ci = "f", merge = "d")), "lody/zed", busy = false)
        val prompts = SessionInfoBar.Prompts("o", "do", "c", "dc", "u", "cp", "%1\$s %2\$s %3\$s", "%1\$s %2\$s %3\$s fix")
        assertEquals("lody/zed #7 https://github.com/lody/zed/pull/7", bar.prompt(Action.ResolveConflicts, prompts))
        assertEquals("lody/zed #7 https://github.com/lody/zed/pull/7 fix", bar.prompt(Action.FixCi, prompts))
        assertEquals("o\n\nc\n\nu", bar.prompt(Action.CreatePr, prompts))
        assertTrue(bar.hasContext)
    }

    @Test fun aSingleRepositoryShowsOnlyItsOwnLatestPr() {
        val other = pr().copy(repository = "lody/other", number = 9)
        val bar = SessionInfoBar.of(session(pr = pr()).let { it.copy(pullRequests = it.pullRequests + other) }, "lody/zed", busy = false)
        assertEquals(7, bar.pullRequest?.number)
    }

    private fun member(
        id: String, repo: String?, diff: Int? = null, dirty: Boolean = false, pr: CatalogPullRequest? = null, access: String? = null,
    ) = CatalogProjectMember(
        id, id, if (repo == null) "local" else "github", repoFullName = repo, branch = "lody/$id", access = access,
        diffAdded = diff, diffRemoved = diff?.let { 0 }, dirty = dirty, pullRequest = pr,
    )

    private fun group(vararg members: CatalogProjectMember, dirty: Boolean = false, added: Int = 0) =
        session(dirty = dirty, added = added).copy(projectId = "group:g", projectRun = CatalogProjectRun("g", "Platform", members.toList()))

    @Test fun aProjectGroupListsMembersAndKeepsOnlyConversationWideActions() {
        val apiPr = pr(ci = "f", merge = "c").copy(repository = "acme/api")
        // Every changed member has an open PR: no Create PR, and PR-bound repairs stay on the member's panel.
        val covered = group(member("api", "acme/api", diff = 3, pr = apiPr), member("docs", null, access = "additional"))
        val bar = SessionInfoBar.of(covered, "", busy = false)
        assertEquals("Platform", bar.group?.name)
        assertNull(bar.pullRequest)
        assertTrue(bar.hasContext)
        assertEquals(emptyList<Action>(), bar.actions)
        // Another changed repository without a PR still needs one; unpublished work leads once PRs exist.
        val uncovered = group(member("api", "acme/api", dirty = true, pr = apiPr), member("web", "acme/web", diff = 2))
        assertEquals(listOf(Action.CommitAndPush, Action.CreatePr, Action.CreateDraftPr), actions(uncovered, repository = ""))
        // Without per-member reports, the conversation totals decide, as for one repository.
        assertEquals(listOf(Action.CreatePr, Action.CreateDraftPr, Action.CommitAndPush),
            actions(group(member("api", "acme/api"), dirty = true), repository = ""))
        assertEquals(emptyList<Action>(), actions(uncovered, busy = true, repository = ""))
    }

    @Test fun projectGroupPromptsPublishEveryChangedMember() {
        val bar = SessionInfoBar.of(group(member("api", "acme/api", diff = 1)), "", busy = false)
        val prompts = SessionInfoBar.Prompts("o", "do", "c", "dc", "u", "cp", "", "")
        assertEquals("o\n\nc\n\nu\n\n${SessionInfoBar.PROJECT_GROUP_SCOPE}", bar.prompt(Action.CreatePr, prompts))
        assertEquals("cp\n\n${SessionInfoBar.PROJECT_GROUP_SCOPE}", bar.prompt(Action.CommitAndPush, prompts))
    }

    @Test fun projectGroupSnapshotsSurviveTheCatalogCache() {
        val run = CatalogProjectRun("g", "Platform", listOf(
            member("api", "acme/api", diff = 2, dirty = true, pr = pr().copy(repository = "acme/api")),
            member("proto", "acme/proto").copy(depth = 1, submodule = true),
            member("docs", null, access = "link"),
        ))
        val saved = CatalogJson.putSession(group().copy(projectRun = run))
        val restored = CatalogJson.session(session(), JSONObject(saved.toString()))
        assertEquals(run, restored.projectRun)
        // A malformed member is skipped, never the session.
        saved.getJSONObject("projectRun").getJSONArray("members").put(JSONObject().put("id", "broken"))
        assertEquals(3, CatalogJson.session(session(), saved).projectRun?.members?.size)
    }

    @Test fun githubPullRequestFailureRetryabilitySeparatesTransientReadsFromPermanentAndWriteFailures() = runTest {
        val credential = Credential("synthetic-session")
        fun brokerOk(githubReply: () -> Pair<Int, String>): GitHubPullRequestWrites = GitHubPullRequestWrites { _, url, _, _ ->
            when {
                url.endsWith("/api/auth/convex/token") -> 200 to JSONObject().put("token", "jwt").toString()
                url.endsWith("/api/action") -> 200 to JSONObject().put("status", "success")
                    .put("value", JSONObject().put("success", true).put("token", "grant")).toString()
                else -> githubReply()
            }
        }

        // Broker refusal -> authorization_required (non-retryable).
        val unlinked = GitHubPullRequestWrites { _, url, _, _ ->
            if (url.endsWith("/api/auth/convex/token")) 200 to JSONObject().put("token", "jwt").toString()
            else 200 to JSONObject().put("status", "success").put("value", JSONObject().put("success", false)).toString()
        }
        val authErr = runCatching { unlinked.details(credential, "w", "lody/zed", 7) }.exceptionOrNull() as GitHubWriteFailure
        assertEquals("authorization_required", authErr.code)
        assertFalse(authErr.readRetryable)

        // Malformed request -> invalid_request (non-retryable).
        val invalidErr = runCatching { unlinked.details(credential, "w", "../bad", 0) }.exceptionOrNull() as GitHubWriteFailure
        assertEquals("invalid_request", invalidErr.code)
        assertFalse(invalidErr.readRetryable)

        // Permanent GitHub HTTP failures (404, 403, 429) -> non-retryable.
        for ((status, code) in listOf(404 to "not_found", 403 to "forbidden", 429 to "rate_limited")) {
            val err = runCatching { brokerOk { status to "{}" }.details(credential, "w", "lody/zed", 7) }.exceptionOrNull() as GitHubWriteFailure
            assertEquals(code, err.code)
            assertFalse("status=$status must not retry", err.readRetryable)
        }

        // Transient read failures: IOException -> unavailable, 503 -> server_error (both retryable).
        val ioErr = runCatching {
            brokerOk { throw java.io.IOException("offline") }.details(credential, "w", "lody/zed", 7)
        }.exceptionOrNull() as GitHubWriteFailure
        assertEquals("unavailable", ioErr.code)
        assertTrue(ioErr.readRetryable)

        val err503 = runCatching { brokerOk { 503 to "{}" }.details(credential, "w", "lody/zed", 7) }.exceptionOrNull() as GitHubWriteFailure
        assertEquals("server_error", err503.code)
        assertTrue(err503.readRetryable)

        // Uncertain write outcomes are NEVER retryable.
        assertFalse(GitHubWriteFailure("merge_unknown").readRetryable)
        assertFalse(GitHubWriteFailure("ready_unknown").readRetryable)
        assertFalse(GitHubWriteFailure("delete_unknown").readRetryable)
        assertFalse(GitHubWriteFailure("response_limit").readRetryable)
    }
}
