package app.lody.android.cloud

import app.lody.android.BackendEnvironment
import app.lody.android.auth.Credential
import app.lody.android.chat.GitHubHttp
import app.lody.android.chat.GitHubHttpClient
import app.lody.android.runtime.RuntimeScope
import org.json.JSONObject

/**
 * Preview proofs are minted for the verified account in the current workspace.
 * A lost connection is never replayed.
 */
internal class MachineRequestTokens(private val http: GitHubHttp = GitHubHttpClient(retryOnConnectionFailure = false)) {
    class Failure(code: String) : Exception(code)

    /** Returns a scoped machine proof or an HTTP status code when the server refuses it. */
    suspend fun mint(credential: Credential, scope: RuntimeScope, operation: String, intent: JSONObject): Any {
        if (intent.optString("workspaceId") != scope.workspaceId) throw Failure("workspace_changed")
        val path = when (operation) {
            "previewToken" -> "/api/session-preview/request-token"
            "automationToken" -> "/api/session-automation/request-token"
            else -> throw Failure("invalid_operation")
        }
        val (status, body) = http.request("POST", "${BackendEnvironment.site}$path", credential.token, intent)
        if (status !in 200..299) return status
        val response = JSONObject(body)
        if (response.optString("requesterUserId") != scope.accountId) throw Failure("requester_mismatch")
        val token = response.opt("requestToken") as? String ?: throw Failure("invalid_token")
        if (token.isEmpty() || token.length > 8192) throw Failure("invalid_token")
        return token
    }
}
