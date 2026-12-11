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
 * credentials in native memory, and separates retryable reads from non-retried writes.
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
    suspend fun queryObject(credential: Credential, path: String, args: JSONObject = JSONObject()): JSONObject? =
        queryValue(credential, path, args) as? JSONObject

    /** A successful null value is [JSONObject.NULL]. A failed query returns Kotlin null. */
    suspend fun queryValue(credential: Credential, path: String, args: JSONObject): Any? {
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
        return response.opt("value")
    }

    /** Runs a non-retried Convex action; throws [ConvexFailure] with structured error code on failure. */
    suspend fun action(credential: Credential, path: String, args: JSONObject = JSONObject()): JSONObject =
        write(credential, "action", path, args)

    suspend fun mutation(credential: Credential, path: String, args: JSONObject): JSONObject =
        write(credential, "mutation", path, args)

    private suspend fun write(credential: Credential, kind: String, path: String, args: JSONObject): JSONObject {
        val token = jwt(credential, writes) ?: throw ConvexFailure("unauthorized")
        val (status, body) = writes.request(
            "POST",
            "${BackendEnvironment.convex}/api/$kind",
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

    companion object {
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
