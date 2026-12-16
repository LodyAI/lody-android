package app.lody.android.runtime

import org.json.JSONArray
import org.json.JSONObject

/**
 * Settings › Git integrations › GitLab through the vendored `gitHosts` runtime call (the
 * computer's sealed `machine/git-host-control`). Tokens go out write-only and never come back.
 */
enum class GitHostAuthMode(val wire: String) {
    Auto("auto"), Pat("pat"), Env("env"), Cli("cli");

    companion object {
        fun of(value: String?): GitHostAuthMode = entries.firstOrNull { it.wire == value } ?: Auto
    }
}

data class GitHostMachine(val id: String, val name: String, val os: String, val online: Boolean, val outdated: Boolean)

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

data class GitHostTestResult(val ok: Boolean, val status: String, val account: String? = null, val serverVersion: String? = null, val error: String? = null)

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
    data class List(val machineId: String) : GitHostsAction
    data class Upsert(val machineId: String, val input: GitHostInput) : GitHostsAction
    data class Test(val machineId: String, val instanceId: String) : GitHostsAction
    data class Remove(val machineId: String, val instanceId: String) : GitHostsAction
}

data class GitHostsOutcome(
    val machines: kotlin.collections.List<GitHostMachine>? = null,
    val hosts: kotlin.collections.List<GitHostSummary>? = null,
    val discovered: kotlin.collections.List<GitHostCandidate>? = null,
    val host: GitHostSummary? = null,
    val testResult: GitHostTestResult? = null,
    /** The computer's own refusal, shown as written. */
    val error: String? = null,
)

internal object GitHostsJson {
    private fun JSONObject.text(key: String): String? = (opt(key) as? String)?.takeIf { it.isNotBlank() }
    private fun JSONObject.strings(key: String): kotlin.collections.List<String> =
        optJSONArray(key)?.let { array -> (0 until array.length()).mapNotNull { array.opt(it) as? String } }.orEmpty()
    private fun JSONObject.rows(key: String): kotlin.collections.List<JSONObject>? =
        optJSONArray(key)?.let { rows -> (0 until rows.length()).mapNotNull { rows.optJSONObject(it) } }

    fun request(action: GitHostsAction): JSONObject = JSONObject().apply {
        when (action) {
            GitHostsAction.Machines -> put("action", "machines")
            is GitHostsAction.List -> put("action", "list").put("machineId", action.machineId)
            is GitHostsAction.Upsert -> put("action", "upsert").put("machineId", action.machineId).put("input", input(action.input))
            is GitHostsAction.Test -> put("action", "test").put("machineId", action.machineId).put("instanceId", action.instanceId)
            is GitHostsAction.Remove -> put("action", "remove").put("machineId", action.machineId).put("instanceId", action.instanceId)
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
                GitHostMachine(it.getString("id"), it.optString("name"), it.optString("os"), it.optBoolean("online"), it.optBoolean("outdated"))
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
}
