package app.lody.android.chat

import app.lody.android.auth.Credential
import app.lody.android.runtime.RetryableReadFailure
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * A failed GitHub request; [code] maps to copy (`not_mergeable`, `head_changed`, `merge_unknown`, …).
 * [readRetryable] applies strictly to read-only GitHub queries (e.g. linked PR details); writes
 * (`merge`, `markReady`, `deleteBranch`) are never retried.
 */
class GitHubWriteFailure(val code: String) : Exception(code), RetryableReadFailure {
    override val readRetryable: Boolean
        get() = code == "unavailable" || code == "server_error"
}

/** A PR as GitHub reports it, in the catalog's terms (`status` open / draft / merged / closed, `merge` codes). */
data class PullRequestDetails(
    val status: String, val merge: String?, val branch: String, val added: Int, val removed: Int,
    val title: String = "", val body: String = "", val commentCount: Int = 0,
) {
    companion object {
        fun of(pr: JSONObject): PullRequestDetails {
            val draft = pr.optBoolean("draft")
            val status = when {
                pr.optBoolean("merged") -> "merged"
                pr.optString("state") == "closed" -> "closed"
                draft -> "draft"
                else -> "open"
            }
            val mergeable = if (pr.has("mergeable") && !pr.isNull("mergeable")) pr.optBoolean("mergeable") else null
            val state = if (pr.isNull("mergeable_state")) null else pr.optString("mergeable_state")
            return PullRequestDetails(
                status,
                if (status == "open") PullRequestMergeSettle.code(state, mergeable, draft) else null,
                pr.optJSONObject("head")?.optString("ref").orEmpty(),
                pr.optInt("additions").coerceAtLeast(0),
                pr.optInt("deletions").coerceAtLeast(0),
                (pr.opt("title") as? String).orEmpty(),
                (pr.opt("body") as? String).orEmpty(),
                pr.optInt("comments").coerceAtLeast(0),
            )
        }
    }
}

data class PullRequestComment(val author: String, val body: String)

/** One HTTP exchange: status and body (bounded). A transport failure throws. */
internal fun interface GitHubHttp {
    suspend fun request(method: String, url: String, token: String, body: JSONObject?): Pair<Int, String>
}

/**
 * Web `useGitHubPrDetails` merge / ready for review, natively: Lody Cloud brokers a short-lived
 * write grant for the workspace's GitHub integration (the same broker as iOS `GitHubPullRequests`),
 * and the request goes straight to GitHub. Credentials and the grant never reach Compose or the
 * WebView. Merge pins the head it just read, so commits pushed meanwhile make GitHub refuse
 * instead of landing unseen work. Neither write is retried: a lost response may follow a
 * completed change, so it is reported as unknown.
 */
internal class GitHubPullRequestWrites(private val http: GitHubHttp = GitHubHttpClient()) {
    suspend fun merge(credential: Credential, workspace: String, repo: String, number: Int, method: String) {
        require(method in setOf("merge", "squash", "rebase")) { "invalid_request" }
        val token = grant(credential, workspace, repo, number)
        val base = "https://api.github.com/repos/$repo"
        val pr = open(read("$base/pulls/$number", token))
        if (pr.optBoolean("draft")) throw GitHubWriteFailure("not_mergeable")
        val sha = pr.optJSONObject("head")?.optString("sha").orEmpty()
        if (!sha.matches(Regex("[0-9a-fA-F]{7,64}"))) throw GitHubWriteFailure("invalid_response")
        val result = write("PUT", "$base/pulls/$number/merge", token, JSONObject().put("merge_method", method).put("sha", sha), "merge_unknown")
        if (!result.optBoolean("merged")) throw GitHubWriteFailure("not_mergeable")
    }

    suspend fun markReady(credential: Credential, workspace: String, repo: String, number: Int) {
        val token = grant(credential, workspace, repo, number)
        val pr = open(read("https://api.github.com/repos/$repo/pulls/$number", token))
        if (!pr.optBoolean("draft")) return
        val node = pr.optString("node_id").ifEmpty { throw GitHubWriteFailure("invalid_response") }
        val query = "mutation MarkReady(\$id: ID!) { markPullRequestReadyForReview(input: { pullRequestId: \$id }) { pullRequest { isDraft } } }"
        val result = write("POST", "https://api.github.com/graphql", token, JSONObject().put("query", query).put("variables", JSONObject().put("id", node)), "ready_unknown")
        // GraphQL reports application errors with a 200.
        if ((result.optJSONArray("errors")?.length() ?: 0) > 0) throw GitHubWriteFailure("request_failed")
    }

    /** GitHub's merge state for an open PR (`c`, `b`, `d`, `h`, `u`), or null while it is computed. A read grant. */
    suspend fun mergeState(credential: Credential, workspace: String, repo: String, number: Int): String? {
        val token = grant(credential, workspace, repo, number, operation = "read")
        val pr = read("https://api.github.com/repos/$repo/pulls/$number", token)
        if (pr.optString("state") != "open" || pr.optBoolean("merged")) return null
        val mergeable = if (pr.has("mergeable") && !pr.isNull("mergeable")) pr.optBoolean("mergeable") else null
        val state = if (pr.isNull("mergeable_state")) null else pr.optString("mergeable_state")
        return PullRequestMergeSettle.code(state, mergeable, pr.optBoolean("draft"))
    }

    /** Description for every panel, plus state and branch for links outside the action bar. */
    suspend fun details(credential: Credential, workspace: String, repo: String, number: Int): PullRequestDetails {
        val token = grant(credential, workspace, repo, number, operation = "read")
        return PullRequestDetails.of(read("https://api.github.com/repos/$repo/pulls/$number", token))
    }

    /** General discussion only, matching iOS. A failed page must not hide the description. */
    suspend fun comments(credential: Credential, workspace: String, repo: String, number: Int): List<PullRequestComment> {
        val token = grant(credential, workspace, repo, number, operation = "read")
        val url = "https://api.github.com/repos/$repo/issues/$number/comments?per_page=100"
        val response = try { http.request("GET", url, token, null) }
            catch (_: java.io.IOException) { throw GitHubWriteFailure("unavailable") }
        val body = expect(response, null)
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val rows = JSONArray(body)
            List(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                PullRequestComment(
                    (row.optJSONObject("user")?.opt("login") as? String).orEmpty(),
                    (row.opt("body") as? String).orEmpty(),
                )
            }
        }
    }

    /**
     * Fetches pull requests for a workspace-connected GitHub repository via GraphQL using a
     * short-lived read grant from the workspace's GitHub integration. Plaintext workspaces only.
     */
    suspend fun fetchRepoPullRequests(
        credential: Credential,
        workspace: String,
        repo: String,
        states: app.lody.android.prs.PrOverviewStateFilter,
        limit: Int = 50,
    ): List<app.lody.android.prs.RemotePrSummary> {
        val parts = repo.split('/')
        if (parts.size != 2 || !isValidRepoFullName(repo)) throw GitHubWriteFailure("invalid_request")
        val token = grant(credential, workspace, repo, number = 1, operation = "read")
        val clamped = limit.coerceIn(1, 50)
        val gqlStates = when (states) {
            app.lody.android.prs.PrOverviewStateFilter.Open -> JSONArray().put("OPEN")
            app.lody.android.prs.PrOverviewStateFilter.Merged -> JSONArray().put("MERGED")
            app.lody.android.prs.PrOverviewStateFilter.Closed -> JSONArray().put("CLOSED")
            app.lody.android.prs.PrOverviewStateFilter.All -> JSONArray().put("OPEN").put("MERGED").put("CLOSED")
        }
        val variables = JSONObject()
            .put("owner", parts[0])
            .put("name", parts[1])
            .put("states", gqlStates)
            .put("first", clamped)
        val payload = JSONObject()
            .put("query", REPO_PRS_OVERVIEW_QUERY)
            .put("variables", variables)
        val response = try {
            http.request("POST", "https://api.github.com/graphql", token, payload)
        } catch (_: java.io.IOException) {
            throw GitHubWriteFailure("unavailable")
        }
        val body = expect(response, null)
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            parseGraphQlPullRequests(body, repo)
        }
    }

    /**
     * Anonymous public GitHub REST fallback for plaintext workspaces (strictly after hosted repo
     * discovery has settled). Never sends credentials or cookies and refuses redirects.
     */
    suspend fun fetchPublicRepoPullRequests(
        repo: String,
        states: app.lody.android.prs.PrOverviewStateFilter,
        limit: Int = 30,
    ): List<app.lody.android.prs.RemotePrSummary> {
        if (!isValidRepoFullName(repo)) throw GitHubWriteFailure("invalid_request")
        val clamped = limit.coerceIn(1, 50)
        val restState = when (states) {
            app.lody.android.prs.PrOverviewStateFilter.Open -> "open"
            app.lody.android.prs.PrOverviewStateFilter.Merged,
            app.lody.android.prs.PrOverviewStateFilter.Closed,
            -> "closed"
            app.lody.android.prs.PrOverviewStateFilter.All -> "all"
        }
        val url = "https://api.github.com/repos/$repo/pulls?state=$restState&sort=updated&direction=desc&per_page=$clamped"
        val (status, body) = try {
            anonymousGet(url)
        } catch (_: java.io.IOException) {
            throw GitHubWriteFailure("unavailable")
        }
        val okBody = expect(status to body, null)
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            parsePublicRestPullRequests(okBody, repo, states)
        }
    }

    private suspend fun anonymousGet(url: String): Pair<Int, String> = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .get()
            .build()
        val call = anonymousPublicClient.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: java.io.IOException) { continuation.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use {
                        val source = it.body.source()
                        source.request(1024 * 1024 + 1L)
                        if (source.buffer.size > 1024 * 1024) throw GitHubWriteFailure("response_limit")
                        it.code to source.buffer.readUtf8()
                    }
                    continuation.resume(result)
                } catch (error: Exception) {
                    continuation.resumeWithException(error)
                }
            }
        })
    }

    private fun isValidRepoFullName(repo: String): Boolean =
        repo.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_.-]{1,100}")) &&
            repo.substringAfter('/') !in listOf(".", "..")

    private fun parseIsoMs(raw: String?): Long =
        raw?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L

    private fun parseGraphQlPullRequests(body: String, repo: String): List<app.lody.android.prs.RemotePrSummary> {
        val root = JSONObject(body)
        val errors = root.optJSONArray("errors")
        if (errors != null && errors.length() > 0 && root.optJSONObject("data") == null) {
            throw GitHubWriteFailure("request_failed")
        }
        val repoObj = root.optJSONObject("data")?.optJSONObject("repository")
        val nodes = repoObj?.optJSONObject("pullRequests")?.optJSONArray("nodes") ?: return emptyList()
        val canonicalRepo = (repoObj.opt("nameWithOwner") as? String)?.trim()?.takeIf { isValidRepoFullName(it) } ?: repo
        val out = mutableListOf<app.lody.android.prs.RemotePrSummary>()
        for (i in 0 until nodes.length()) {
            val node = nodes.optJSONObject(i) ?: continue
            val number = node.optInt("number", 0)
            if (number <= 0) continue
            val rawState = node.optString("state").uppercase()
            val isDraft = node.optBoolean("isDraft", false)
            val status = when (rawState) {
                "MERGED" -> app.lody.android.prs.PrOverviewStatus.Merged
                "CLOSED" -> app.lody.android.prs.PrOverviewStatus.Closed
                else -> if (isDraft) app.lody.android.prs.PrOverviewStatus.Draft else app.lody.android.prs.PrOverviewStatus.Open
            }
            val inQueue = !status.isTerminal && (node.optBoolean("isInMergeQueue", false) || node.optJSONObject("mergeQueueEntry") != null)
            val mergeable = node.optString("mergeable").uppercase()
            val mergeState = if (status.isTerminal) null else when {
                inQueue -> "q"
                mergeable == "CONFLICTING" -> "d"
                else -> when (node.optString("mergeStateStatus").uppercase()) {
                    "CLEAN" -> "c"
                    "BLOCKED" -> "b"
                    "DIRTY" -> "d"
                    "BEHIND" -> "h"
                    "UNSTABLE" -> "u"
                    else -> null
                }
            }
            val rollupState = node.optJSONObject("commits")
                ?.optJSONArray("nodes")
                ?.optJSONObject(0)
                ?.optJSONObject("commit")
                ?.optJSONObject("statusCheckRollup")
                ?.optString("state")
                ?.uppercase()
            val ci = when (rollupState) {
                "SUCCESS" -> "s"
                "FAILURE" -> "f"
                "ERROR" -> "e"
                "PENDING" -> "p"
                "EXPECTED" -> "x"
                else -> null
            }
            val reviewDecision = app.lody.android.prs.PrOverviewReviewDecision.of(
                (node.opt("reviewDecision") as? String)?.uppercase(),
            )
            val canonicalUrl = app.lody.android.prs.PullRequestsOverviewModel.canonicalPullRequestUrl(
                app.lody.android.prs.PrOverviewProvider.GitHub,
                app.lody.android.prs.PullRequestsOverviewModel.DEFAULT_GITHUB_BASE_URL,
                canonicalRepo,
                number,
            )
            val safeUrl = app.lody.android.prs.PullRequestsOverviewModel.safeHttpUrl(canonicalUrl) ?: continue
            val author = node.optJSONObject("author")
            val avatarUrl = app.lody.android.prs.PullRequestsOverviewModel.safeHttpUrl(author?.opt("avatarUrl") as? String)
            val display = app.lody.android.prs.PullRequestsOverviewModel.displayStatus(status, mergeState)
            out += app.lody.android.prs.RemotePrSummary(
                key = safeUrl.lowercase(),
                provider = app.lody.android.prs.PrOverviewProvider.GitHub,
                baseUrl = app.lody.android.prs.PullRequestsOverviewModel.DEFAULT_GITHUB_BASE_URL,
                repoFullName = canonicalRepo,
                repoKey = app.lody.android.prs.PullRequestsOverviewModel.remoteRepoKey(
                    app.lody.android.prs.PrOverviewProvider.GitHub,
                    app.lody.android.prs.PullRequestsOverviewModel.DEFAULT_GITHUB_BASE_URL,
                    canonicalRepo,
                ),
                number = number,
                url = safeUrl,
                title = (node.opt("title") as? String).orEmpty().trim(),
                status = status,
                displayStatus = display,
                authorLogin = (author?.opt("login") as? String)?.takeIf { it.isNotBlank() },
                authorAvatarUrl = avatarUrl,
                headRefName = (node.opt("headRefName") as? String)?.takeIf { it.isNotBlank() },
                baseRefName = (node.opt("baseRefName") as? String)?.takeIf { it.isNotBlank() },
                updatedAtMs = parseIsoMs(node.opt("updatedAt") as? String),
                createdAtMs = parseIsoMs(node.opt("createdAt") as? String).takeIf { it > 0L },
                ci = ci,
                merge = mergeState,
                reviewDecision = reviewDecision,
                commentCount = node.optJSONObject("comments")?.optInt("totalCount", 0)?.coerceAtLeast(0),
                additions = if (node.has("additions") && !node.isNull("additions")) node.optInt("additions").coerceAtLeast(0) else null,
                deletions = if (node.has("deletions") && !node.isNull("deletions")) node.optInt("deletions").coerceAtLeast(0) else null,
            )
        }
        return out
    }

    private fun parsePublicRestPullRequests(
        body: String,
        repo: String,
        requestedState: app.lody.android.prs.PrOverviewStateFilter,
    ): List<app.lody.android.prs.RemotePrSummary> {
        val rows = JSONArray(body)
        val out = mutableListOf<app.lody.android.prs.RemotePrSummary>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val number = row.optInt("number", 0)
            if (number <= 0) continue
            val mergedAt = (row.opt("merged_at") as? String)?.takeIf { it.isNotBlank() }
            val stateStr = row.optString("state").lowercase()
            val isDraft = row.optBoolean("draft", false)
            val status = when {
                mergedAt != null -> app.lody.android.prs.PrOverviewStatus.Merged
                stateStr == "closed" -> app.lody.android.prs.PrOverviewStatus.Closed
                isDraft -> app.lody.android.prs.PrOverviewStatus.Draft
                else -> app.lody.android.prs.PrOverviewStatus.Open
            }
            if (requestedState == app.lody.android.prs.PrOverviewStateFilter.Merged && status != app.lody.android.prs.PrOverviewStatus.Merged) continue
            if (requestedState == app.lody.android.prs.PrOverviewStateFilter.Closed && status != app.lody.android.prs.PrOverviewStatus.Closed) continue
            val canonicalUrl = app.lody.android.prs.PullRequestsOverviewModel.canonicalPullRequestUrl(
                app.lody.android.prs.PrOverviewProvider.GitHub,
                app.lody.android.prs.PullRequestsOverviewModel.DEFAULT_GITHUB_BASE_URL,
                repo,
                number,
            )
            val safeUrl = app.lody.android.prs.PullRequestsOverviewModel.safeHttpUrl(canonicalUrl) ?: continue
            val user = row.optJSONObject("user")
            val avatarUrl = app.lody.android.prs.PullRequestsOverviewModel.safeHttpUrl(user?.opt("avatar_url") as? String)
            val display = app.lody.android.prs.PullRequestsOverviewModel.displayStatus(status, null)
            out += app.lody.android.prs.RemotePrSummary(
                key = safeUrl.lowercase(),
                provider = app.lody.android.prs.PrOverviewProvider.GitHub,
                baseUrl = app.lody.android.prs.PullRequestsOverviewModel.DEFAULT_GITHUB_BASE_URL,
                repoFullName = repo,
                repoKey = app.lody.android.prs.PullRequestsOverviewModel.remoteRepoKey(
                    app.lody.android.prs.PrOverviewProvider.GitHub,
                    app.lody.android.prs.PullRequestsOverviewModel.DEFAULT_GITHUB_BASE_URL,
                    repo,
                ),
                number = number,
                url = safeUrl,
                title = (row.opt("title") as? String).orEmpty().trim(),
                status = status,
                displayStatus = display,
                authorLogin = (user?.opt("login") as? String)?.takeIf { it.isNotBlank() },
                authorAvatarUrl = avatarUrl,
                headRefName = row.optJSONObject("head")?.optString("ref")?.takeIf { it.isNotBlank() },
                baseRefName = row.optJSONObject("base")?.optString("ref")?.takeIf { it.isNotBlank() },
                updatedAtMs = parseIsoMs(row.opt("updated_at") as? String),
                createdAtMs = parseIsoMs(row.opt("created_at") as? String).takeIf { it > 0L },
            )
        }
        return out
    }

    companion object {
        private val anonymousPublicClient: OkHttpClient = OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()

        private val REPO_PRS_OVERVIEW_QUERY = """
            query RepoPullRequestsOverview(${'$'}owner: String!, ${'$'}name: String!, ${'$'}states: [PullRequestState!], ${'$'}first: Int!) {
              repository(owner: ${'$'}owner, name: ${'$'}name) {
                nameWithOwner
                pullRequests(first: ${'$'}first, states: ${'$'}states, orderBy: { field: UPDATED_AT, direction: DESC }) {
                  nodes {
                    number
                    title
                    url
                    state
                    isDraft
                    isInMergeQueue
                    mergeable
                    updatedAt
                    createdAt
                    headRefName
                    baseRefName
                    mergeStateStatus
                    reviewDecision
                    additions
                    deletions
                    comments { totalCount }
                    mergeQueueEntry { id }
                    author { login avatarUrl }
                    commits(last: 1) {
                      nodes {
                        commit {
                          statusCheckRollup { state }
                        }
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()
    }

    /**
     * Web `githubBranchExists`: whether a merged PR's own head branch still exists, so Delete
     * branch shows only while it lives. Null when it does not apply (open, a fork's head, the base
     * branch itself). A read grant.
     */
    suspend fun headBranchExists(credential: Credential, workspace: String, repo: String, number: Int): Boolean? {
        val token = grant(credential, workspace, repo, number, operation = "read")
        val base = "https://api.github.com/repos/$repo"
        val pr = read("$base/pulls/$number", token)
        if (!pr.optBoolean("merged")) return null
        val ref = deletableRef(pr, repo) ?: return null
        val (status, _) = try { http.request("GET", "$base/branches/${branchPath(ref)}", token, null) }
            catch (_: java.io.IOException) { throw GitHubWriteFailure("unavailable") }
        return when (status) {
            in 200..299 -> true
            404 -> false
            else -> null
        }
    }

    /**
     * Web `githubDeleteBranch` after a merge, with the write grant. Re-reads the PR so only a
     * merged PR's own head branch can go; a branch already gone counts as deleted. Never retried.
     */
    suspend fun deleteBranch(credential: Credential, workspace: String, repo: String, number: Int) {
        val token = grant(credential, workspace, repo, number)
        val base = "https://api.github.com/repos/$repo"
        val pr = read("$base/pulls/$number", token)
        if (!pr.optBoolean("merged")) throw GitHubWriteFailure("not_merged")
        val ref = deletableRef(pr, repo) ?: throw GitHubWriteFailure("branch_not_deletable")
        val (status, body) = try { http.request("DELETE", "$base/git/refs/heads/${branchPath(ref)}", token, null) }
            catch (_: java.io.IOException) { throw GitHubWriteFailure("delete_unknown") }
        // 422: a protected or default branch, or one already gone (a success).
        if (status == 422) {
            if (body.contains("reference does not exist", ignoreCase = true)) return
            throw GitHubWriteFailure("branch_protected")
        }
        expect(status to body, "delete_unknown")
    }

    /** The head branch when it lives in this same repository (never a fork's, whose name may collide) and is not the base. */
    private fun deletableRef(pr: JSONObject, repo: String): String? {
        val head = pr.optJSONObject("head") ?: return null
        val ref = head.optString("ref").takeIf { it.isNotEmpty() } ?: return null
        if (ref == pr.optJSONObject("base")?.optString("ref")) return null
        val owner = head.optJSONObject("repo")?.optString("full_name").orEmpty()
        return ref.takeIf { owner.equals(repo, ignoreCase = true) }
    }

    private fun branchPath(ref: String): String =
        ref.split('/').filter { it.isNotEmpty() }.joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    private suspend fun grant(credential: Credential, workspace: String, repo: String, number: Int, operation: String = "write"): String {
        if (!repo.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_.-]{1,100}")) || repo.substringAfter('/') in listOf(".", "..") || number <= 0) {
            throw GitHubWriteFailure("invalid_request")
        }
        val auth = JSONObject(expect(http.request("GET", "${app.lody.android.BackendEnvironment.site}/api/auth/convex/token", credential.token, null), null))
        val broker = JSONObject(expect(http.request("POST", "${app.lody.android.BackendEnvironment.convex}/api/action", auth.getString("token"),
            JSONObject().put("path", "github:getOperationAccessTokenByRepoNameForClient").put("format", "convex_encoded_json")
                .put("args", JSONArray().put(JSONObject().put("workspaceId", workspace).put("repoFullName", repo).put("operation", operation)))), null))
        val value = broker.optJSONObject("value")
        if (broker.optString("status") != "success" || value?.optBoolean("success") != true) throw GitHubWriteFailure("authorization_required")
        return value.optString("token").ifEmpty { throw GitHubWriteFailure("authorization_required") }
    }

    private fun open(pr: JSONObject): JSONObject {
        if (pr.optString("state") != "open" || pr.optBoolean("merged")) throw GitHubWriteFailure("not_open")
        return pr
    }

    private suspend fun read(url: String, token: String): JSONObject =
        JSONObject(expect(try { http.request("GET", url, token, null) } catch (_: java.io.IOException) { throw GitHubWriteFailure("unavailable") }, null))

    private suspend fun write(method: String, url: String, token: String, body: JSONObject, unknown: String): JSONObject {
        val response = try { http.request(method, url, token, body) } catch (_: java.io.IOException) { throw GitHubWriteFailure(unknown) }
        return JSONObject(expect(response, unknown))
    }

    /** GitHub merge: 405 not mergeable, 409 the head moved since it was read. */
    private fun expect(response: Pair<Int, String>, unknown: String?): String {
        val (status, body) = response
        throw GitHubWriteFailure(
            when {
                status in 200..299 -> return body
                status == 401 -> "unauthorized"
                status == 403 -> "forbidden"
                status == 404 -> "not_found"
                status == 405 -> "not_mergeable"
                status == 409 -> "head_changed"
                status == 429 -> "rate_limited"
                status >= 500 && unknown != null -> unknown
                status >= 500 -> "server_error"
                else -> "request_failed"
            },
        )
    }
}

internal class GitHubHttpClient(private val retryOnConnectionFailure: Boolean = true) : GitHubHttp {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(retryOnConnectionFailure)
        .connectTimeout(15, TimeUnit.SECONDS).callTimeout(25, TimeUnit.SECONDS).build()

    override suspend fun request(method: String, url: String, token: String, body: JSONObject?): Pair<Int, String> = suspendCancellableCoroutine { continuation ->
        val payload = body?.toString()?.toRequestBody("application/json".toMediaType())
        val requestBody = if (!retryOnConnectionFailure && payload != null) object : RequestBody() {
            override fun contentType() = payload.contentType()
            override fun contentLength() = payload.contentLength()
            override fun isOneShot() = true // Also forbid status-based automatic mutation replay.
            override fun writeTo(sink: okio.BufferedSink) = payload.writeTo(sink)
        } else payload
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token").header("Accept", "application/vnd.github+json").apply {
            if (url.startsWith("https://api.github.com/")) header("X-GitHub-Api-Version", "2022-11-28")
            method(method, requestBody)
        }.build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: java.io.IOException) { continuation.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use {
                        val source = it.body.source()
                        source.request(1024 * 1024 + 1L)
                        if (source.buffer.size > 1024 * 1024) throw GitHubWriteFailure("response_limit")
                        it.code to source.buffer.readUtf8()
                    }
                    continuation.resume(result)
                } catch (error: Exception) { continuation.resumeWithException(error) }
            }
        })
    }
}
