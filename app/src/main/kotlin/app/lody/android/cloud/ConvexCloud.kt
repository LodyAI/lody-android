package app.lody.android.cloud

import app.lody.android.BackendEnvironment
import app.lody.android.auth.Credential
import app.lody.android.chat.GitHubHttp
import app.lody.android.chat.GitHubHttpClient
import org.json.JSONArray
import org.json.JSONObject

class ConvexFailure(val code: String) : Exception(code)

/**
 * Shared native Convex HTTP caller: acquires a short-lived Convex JWT via Better Auth, keeps
 * credentials in native memory, and separates retryable fail-open queries from non-retried actions.
 */
internal class ConvexCloud(
    private val reads: GitHubHttp = GitHubHttpClient(),
    private val writes: GitHubHttp = GitHubHttpClient(retryOnConnectionFailure = false),
) {
    private suspend fun jwt(credential: Credential, client: GitHubHttp): String? {
        val (status, body) = client.request("GET", "${BackendEnvironment.site}/api/auth/convex/token", credential.token, null)
        if (status !in 200..299) return null
        return try { JSONObject(body).optString("token").ifEmpty { null } } catch (_: Exception) { null }
    }

    /** Runs a Convex query; returns null on transport/HTTP/decode failure (fail-open projections). */
    suspend fun queryObject(credential: Credential, path: String, args: JSONObject = JSONObject()): JSONObject? {
        val token = jwt(credential, reads) ?: return null
        val (status, body) = reads.request(
            "POST",
            "${BackendEnvironment.convex}/api/query",
            token,
            JSONObject().put("path", path).put("format", "convex_encoded_json").put("args", JSONArray().put(args)),
        )
        if (status !in 200..299) return null
        val response = try { JSONObject(body) } catch (_: Exception) { return null }
        if (response.optString("status") != "success") return null
        return response.optJSONObject("value")
    }

    /** Runs a non-retried Convex action; throws [ConvexFailure] with structured error code on failure. */
    suspend fun action(credential: Credential, path: String, args: JSONObject = JSONObject()): JSONObject {
        val token = jwt(credential, writes) ?: throw ConvexFailure("unauthorized")
        val (status, body) = writes.request(
            "POST",
            "${BackendEnvironment.convex}/api/action",
            token,
            JSONObject().put("path", path).put("format", "convex_encoded_json").put("args", JSONArray().put(args)),
        )
        if (status == 401) throw ConvexFailure("unauthorized")
        val response = try { JSONObject(body) } catch (_: Exception) { null }
        if (status !in 200..299 || response?.optString("status") != "success") {
            throw ConvexFailure(extractErrorCode(response) ?: "request_failed")
        }
        return response.optJSONObject("value") ?: JSONObject()
    }

    /** One Convex reply for the E2EE bridge: the decoded JSON value (`JSONObject.NULL` for null), or the sanitized failure. */
    class RawReply(val ok: Boolean, val status: Int, val value: Any?, val errorCode: String?)

    /**
     * A query, mutation or action with arbitrary arguments (the runtime's E2EE adapter encodes them).
     * Queries may retry on a dropped connection; mutations and actions never replay.
     */
    suspend fun raw(credential: Credential, kind: String, path: String, args: JSONObject): RawReply {
        require(kind == "query" || kind == "mutation" || kind == "action")
        val client = if (kind == "query") reads else writes
        val token = jwt(credential, client) ?: return RawReply(false, 401, null, "unauthorized")
        val (status, body) = client.request(
            "POST",
            "${BackendEnvironment.convex}/api/$kind",
            token,
            JSONObject().put("path", path).put("format", "convex_encoded_json").put("args", JSONArray().put(args)),
        )
        if (status == 401) return RawReply(false, 401, null, "unauthorized")
        val response = try { JSONObject(body) } catch (_: Exception) { null }
        if (status !in 200..299 || response == null) return RawReply(false, status, null, sanitizeCode(response?.optString("code")) ?: "http_$status")
        if (response.optString("status") != "success") return RawReply(false, status, null, rawErrorCode(response) ?: "convex_error")
        return RawReply(true, 200, response.opt("value") ?: JSONObject.NULL, null)
    }

    companion object {
        /** Lower-case ASCII letters, digits, `_` and `-`, at most 64: nothing else may reach the runtime. */
        fun sanitizeCode(raw: String?): String? =
            raw?.takeIf { it.isNotEmpty() && it.length <= 64 && it.all { c -> c in 'a'..'z' || c in '0'..'9' || c == '_' || c == '-' } }

        internal fun rawErrorCode(response: JSONObject): String? {
            sanitizeCode(response.optJSONObject("errorData")?.optString("code")?.lowercase())?.let { return it }
            sanitizeCode((response.opt("errorData") as? String)?.lowercase())?.let { return it }
            val message = response.optString("errorMessage", "")
            if ("ArgumentValidationError" in message) return "convex_argument_validation"
            for (token in message.split(Regex("[^A-Za-z0-9_-]+"))) {
                val candidate = token.lowercase()
                val known = candidate == "workspace_deletion_in_progress" || candidate == "active_subscription" || candidate == "workspace_active_subscription"
                if (candidate.startsWith("e2ee_") || known) sanitizeCode(candidate)?.let { return it }
            }
            return null
        }

        fun extractErrorCode(response: JSONObject?): String? {
            if (response == null) return null
            val dataCode = response.optJSONObject("errorData")?.optString("code")?.takeIf { it.isNotBlank() }
            if (dataCode != null) return dataCode.lowercase()
            val rawData = (response.opt("errorData") as? String)?.takeIf { it.isNotBlank() }
            if (rawData != null) return rawData.lowercase()
            val message = response.optString("errorMessage", "").lowercase()
            return when {
                "workspace_deletion_in_progress" in message -> "workspace_deletion_in_progress"
                "workspace_active_subscription" in message -> "workspace_active_subscription"
                "active_subscription" in message -> "active_subscription"
                else -> null
            }
        }
    }
}
