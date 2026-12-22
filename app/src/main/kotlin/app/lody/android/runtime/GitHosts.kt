package app.lody.android.runtime

import org.json.JSONArray
import org.json.JSONObject

/**
 * Settings › Git integrations › GitLab and PR Overview machine RPCs through the vendored `gitHosts`
 * runtime call (`machine/git-host-control` v3). Tokens go out write-only and never come back.
 */
enum class GitHostAuthMode(val wire: String) {
    Auto("auto"), Pat("pat"), Env("env"), Cli("cli");

    companion object {
        fun of(value: String?): GitHostAuthMode = entries.firstOrNull { it.wire == value } ?: Auto
    }
}

data class GitHostMachine(
    val id: String,
    val name: String,
    val os: String,
    val online: Boolean,
    val outdated: Boolean,
    val prListSupported: Boolean = false,
    val e2eeRemoteControl: Boolean = false,
)

data class GitHostSummary(
    val id: String,
    val baseUrl: String,
    val displayName: String? = null,
    val sshHosts: List<String> = emptyList(),
    val authMode: GitHostAuthMode = GitHostAuthMode.Auto,
    val envVar: String? = null,
    val source: String = "manual",
    val hasToken: Boolean = false,
    /** `connected`, `unauthenticated`, `unreachable` or `unconfigured`. */
    val status: String = "unconfigured",
    val account: String? = null,
    val serverVersion: String? = null,
    val lastError: String? = null,
    val checkedAtMs: Long? = null,
)

data class GitHostCandidate(
    val id: String,
    val baseUrl: String,
    val displayName: String? = null,
    val sshHosts: List<String> = emptyList(),
    val projectNames: List<String> = emptyList(),
    val account: String? = null,
    val alreadyConfigured: Boolean = false,
)

data class GitHostTestResult(
    val ok: Boolean,
    val status: String,
    val account: String? = null,
    val serverVersion: String? = null,
    val error: String? = null,
)

data class GitHostRepositorySummary(
    val provider: String,
    val baseUrl: String,
    val repoPath: String,
    val defaultBranch: String? = null,
)

data class GitHostPullRequestSummary(
    val provider: String,
    val baseUrl: String,
    val repoFullName: String,
    val number: Int,
    val url: String,
    val title: String,
    val status: String,
    val displayStatus: String,
    val authorLogin: String? = null,
    val authorAvatarUrl: String? = null,
    val headRefName: String? = null,
    val baseRefName: String? = null,
    val updatedAtMs: Long = 0L,
    val createdAtMs: Long? = null,
    val ci: String? = null,
    val merge: String? = null,
    val reviewDecision: String? = null,
    val commentCount: Int? = null,
    val additions: Int? = null,
    val deletions: Int? = null,
)

/** What the phone sends to save an instance; [token] is write-only, [clearToken] removes a saved one. */
data class GitHostInput(
    val baseUrl: String,
    val displayName: String? = null,
    val sshHosts: List<String> = emptyList(),
    val authMode: GitHostAuthMode = GitHostAuthMode.Auto,
    val envVar: String? = null,
    val token: String? = null,
    val clearToken: Boolean = false,
) {
    override fun toString(): String = "GitHostInput(baseUrl=$baseUrl, authMode=$authMode, token=${if (token == null) "none" else "set"})"
}

sealed interface GitHostsAction {
    data object Machines : GitHostsAction
    data class MachinesOverview(val includeEncrypted: Boolean = false) : GitHostsAction
    data class List(val machineId: String) : GitHostsAction
    data class Upsert(val machineId: String, val input: GitHostInput) : GitHostsAction
    data class Test(val machineId: String, val instanceId: String) : GitHostsAction
    data class Remove(val machineId: String, val instanceId: String) : GitHostsAction
    data class ListRepos(val machineId: String, val perPage: Int? = null) : GitHostsAction
    data class ListGitHubPrs(
        val machineId: String,
        val repoFullName: String,
        val states: String = "open",
        val limit: Int = 50,
    ) : GitHostsAction
    data class ListGitLabMrs(
        val machineId: String,
        val repoPath: String,
        val baseUrl: String? = null,
        val states: String = "open",
        val limit: Int = 50,
    ) : GitHostsAction
}

data class GitHostsOutcome(
    val machines: kotlin.collections.List<GitHostMachine>? = null,
    val hosts: kotlin.collections.List<GitHostSummary>? = null,
    val discovered: kotlin.collections.List<GitHostCandidate>? = null,
    val host: GitHostSummary? = null,
    val testResult: GitHostTestResult? = null,
    val repos: kotlin.collections.List<GitHostRepositorySummary>? = null,
    val pullRequests: kotlin.collections.List<GitHostPullRequestSummary>? = null,
    val pullRequestsUnavailableReason: String? = null,
    /** The computer's own refusal, shown as written. */
    val error: String? = null,
)

internal object GitHostsJson {
    private fun JSONObject.text(key: String): String? = (opt(key) as? String)?.takeIf { it.isNotBlank() }
    private fun JSONObject.strings(key: String): kotlin.collections.List<String> =
        optJSONArray(key)?.let { array -> (0 until array.length()).mapNotNull { array.opt(it) as? String } }.orEmpty()
    private fun JSONObject.rows(key: String): kotlin.collections.List<JSONObject>? =
        optJSONArray(key)?.let { rows -> (0 until rows.length()).mapNotNull { rows.optJSONObject(it) } }
    private fun JSONObject.optCount(key: String): Int? =
        (opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 && it <= Int.MAX_VALUE }?.toInt()
    private fun JSONObject.optMillis(key: String): Long? =
        (opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 }?.toLong()

    private fun safeHttpUrl(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.length > 1024) return null
        val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank() || !uri.rawUserInfo.isNullOrEmpty()) return null
        return trimmed
    }

    fun request(action: GitHostsAction): JSONObject = JSONObject().apply {
        when (action) {
            GitHostsAction.Machines -> put("action", "machines")
            is GitHostsAction.MachinesOverview -> {
                put("action", "machines")
                if (action.includeEncrypted) put("includeEncrypted", true)
            }
            is GitHostsAction.List -> put("action", "list").put("machineId", action.machineId)
            is GitHostsAction.Upsert -> put("action", "upsert").put("machineId", action.machineId).put("input", input(action.input))
            is GitHostsAction.Test -> put("action", "test").put("machineId", action.machineId).put("instanceId", action.instanceId)
            is GitHostsAction.Remove -> put("action", "remove").put("machineId", action.machineId).put("instanceId", action.instanceId)
            is GitHostsAction.ListRepos -> {
                put("action", "list-repos").put("machineId", action.machineId)
                action.perPage?.let { put("perPage", it) }
            }
            is GitHostsAction.ListGitHubPrs -> {
                put("action", "list-github-prs")
                    .put("machineId", action.machineId)
                    .put("repoFullName", action.repoFullName)
                    .put("states", action.states)
                    .put("limit", action.limit)
            }
            is GitHostsAction.ListGitLabMrs -> {
                put("action", "list-gitlab-mrs")
                    .put("machineId", action.machineId)
                    .put("repoPath", action.repoPath)
                    .put("baseUrl", action.baseUrl?.trim()?.takeIf { it.isNotEmpty() } ?: "https://gitlab.com")
                    .put("states", action.states)
                    .put("limit", action.limit)
            }
        }
    }

    fun input(input: GitHostInput): JSONObject = JSONObject().apply {
        put("baseUrl", input.baseUrl.trim())
        input.displayName?.trim()?.takeIf { it.isNotEmpty() }?.let { put("displayName", it) }
        if (input.sshHosts.isNotEmpty()) put("sshHosts", JSONArray(input.sshHosts))
        put("authMode", input.authMode.wire)
        input.envVar?.trim()?.takeIf { it.isNotEmpty() }?.let { put("envVar", it) }
        val token = input.token?.trim()?.takeIf { it.isNotEmpty() }
        if (token != null) put("token", token) else if (input.clearToken) put("clearToken", true)
    }

    fun outcome(value: JSONObject): GitHostsOutcome {
        value.text("failure")?.let { throw RuntimeException(RuntimeFault(it, RuntimeErrorCategory.BUSINESS)) }
        return GitHostsOutcome(
            machines = value.rows("machines")?.map {
                GitHostMachine(
                    id = it.getString("id"),
                    name = it.optString("name"),
                    os = it.optString("os"),
                    online = it.optBoolean("online"),
                    outdated = it.optBoolean("outdated"),
                    prListSupported = it.optBoolean("prListSupported"),
                    e2eeRemoteControl = it.optBoolean("e2eeRemoteControl"),
                )
            },
            hosts = value.rows("hosts")?.map(::host),
            discovered = value.rows("discovered")?.map {
                GitHostCandidate(
                    id = it.getString("id"),
                    baseUrl = it.getString("baseUrl"),
                    displayName = it.text("displayName"),
                    sshHosts = it.strings("sshHosts"),
                    projectNames = it.strings("projectNames"),
                    account = it.text("account"),
                    alreadyConfigured = it.optBoolean("alreadyConfigured"),
                )
            },
            host = value.optJSONObject("host")?.let(::host),
            testResult = value.optJSONObject("testResult")?.let {
                GitHostTestResult(it.optBoolean("ok"), it.optString("status", "unconfigured"), it.text("account"), it.text("serverVersion"), it.text("error"))
            },
            repos = value.rows("repos")?.mapNotNull(::repoSummary),
            pullRequests = value.rows("pullRequests")?.mapNotNull(::prSummary),
            pullRequestsUnavailableReason = value.text("pullRequestsUnavailableReason"),
            error = value.text("error"),
        )
    }

    private fun host(row: JSONObject) = GitHostSummary(
        id = row.getString("id"),
        baseUrl = row.getString("baseUrl"),
        displayName = row.text("displayName"),
        sshHosts = row.strings("sshHosts"),
        authMode = GitHostAuthMode.of(row.text("authMode")),
        envVar = row.text("envVar"),
        source = row.optString("source", "manual"),
        hasToken = row.optBoolean("hasToken"),
        status = row.optString("status", "unconfigured"),
        account = row.text("account"),
        serverVersion = row.text("serverVersion"),
        lastError = row.text("lastError"),
        checkedAtMs = if (row.has("checkedAtMs") && !row.isNull("checkedAtMs")) row.optLong("checkedAtMs") else null,
    )

    private fun repoSummary(row: JSONObject): GitHostRepositorySummary? {
        val provider = row.text("provider")?.takeIf { it == "github" || it == "gitlab" } ?: "gitlab"
        val baseUrl = safeHttpUrl(row.text("baseUrl"))?.trimEnd('/') ?: return null
        val repoPath = row.text("repoPath")?.trim('/')?.takeIf { it.isNotEmpty() } ?: return null
        return GitHostRepositorySummary(provider, baseUrl, repoPath, row.text("defaultBranch"))
    }

    private fun prSummary(row: JSONObject): GitHostPullRequestSummary? {
        val provider = row.text("provider")?.takeIf { it == "github" || it == "gitlab" } ?: return null
        val baseUrl = safeHttpUrl(row.text("baseUrl"))?.trimEnd('/') ?: return null
        val repoFullName = row.text("repoFullName")?.trim('/')?.takeIf { it.isNotEmpty() } ?: return null
        val number = row.optCount("number")?.takeIf { it > 0 } ?: return null
        val url = safeHttpUrl(row.text("url")) ?: return null
        val title = row.optString("title").trim()
        val status = row.text("status")?.takeIf { it in setOf("open", "draft", "merged", "closed") } ?: "open"
        val terminal = status == "merged" || status == "closed"
        val merge = if (terminal) null else row.text("merge")
        val rawDisplay = row.text("displayStatus")
        val displayStatus = if (rawDisplay == "queued" && !terminal && status == "open") "queued"
        else if (status == "open" && merge == "q") "queued"
        else status
        return GitHostPullRequestSummary(
            provider = provider,
            baseUrl = baseUrl,
            repoFullName = repoFullName,
            number = number,
            url = url,
            title = title,
            status = status,
            displayStatus = displayStatus,
            authorLogin = row.text("authorLogin"),
            authorAvatarUrl = safeHttpUrl(row.text("authorAvatarUrl")),
            headRefName = row.text("headRefName"),
            baseRefName = row.text("baseRefName"),
            updatedAtMs = row.optMillis("updatedAtMs") ?: 0L,
            createdAtMs = row.optMillis("createdAtMs"),
            ci = row.text("ci"),
            merge = merge,
            reviewDecision = row.text("reviewDecision"),
            commentCount = row.optCount("commentCount"),
            additions = row.optCount("additions"),
            deletions = row.optCount("deletions"),
        )
    }
}
