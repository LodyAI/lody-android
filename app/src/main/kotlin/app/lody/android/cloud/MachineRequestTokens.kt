package app.lody.android.cloud

import app.lody.android.BackendEnvironment
import app.lody.android.auth.Credential
import app.lody.android.chat.GitHubHttp
import app.lody.android.chat.GitHubHttpClient
import app.lody.android.runtime.MachineTokenOperation
import app.lody.android.runtime.MachineTokenResult
import app.lody.android.runtime.RuntimeScope
import org.json.JSONObject

/**
 * Short-lived machine control proofs (preview and automation) are minted for the verified
 * account in the current workspace. A lost connection is never replayed.
 */
internal class MachineRequestTokens(private val http: GitHubHttp = GitHubHttpClient(retryOnConnectionFailure = false)) {
    class Failure(code: String) : Exception(code)

    /** Returns a scoped machine proof or an HTTP refusal status. */
    suspend fun mint(
        credential: Credential,
        scope: RuntimeScope,
        operation: MachineTokenOperation,
        intent: JSONObject,
    ): MachineTokenResult {
        if (intent.optString("workspaceId") != scope.workspaceId) throw Failure("workspace_changed")
        val (status, body) = http.request("POST", "${BackendEnvironment.site}${operation.path}", credential.token, intent)
        if (status !in 200..299) return MachineTokenResult.Refused(status)
        val response = JSONObject(body)
        if (response.optString("requesterUserId") != scope.accountId) throw Failure("requester_mismatch")
        val token = response.opt("requestToken") as? String ?: throw Failure("invalid_token")
        if (token.isEmpty() || token.length > 8192) throw Failure("invalid_token")
        return MachineTokenResult.Token(token)
    }
}
