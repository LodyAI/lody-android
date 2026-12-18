package app.lody.android.cloud

import app.lody.android.BackendEnvironment
import app.lody.android.auth.Credential
import app.lody.android.chat.GitHubHttp
import app.lody.android.chat.GitHubHttpClient
import app.lody.android.runtime.MachineTokenOperation
import app.lody.android.runtime.MachineTokenResult
import app.lody.android.runtime.RuntimeScope
import java.util.Base64
import org.json.JSONArray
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
        if (operation == MachineTokenOperation.RpcContext) {
            val machine = intent.getString("machineId")
            val rows = ConvexCloud(reads = http).queryValue(
                credential, "machines:listSessionAccess", JSONObject().put("workspaceId", scope.workspaceId),
            ) as? JSONArray ?: throw Failure("rpc_context_unavailable")
            val row = (0 until rows.length()).map { rows.getJSONObject(it) }
                .singleOrNull { it.opt("machineId") == machine } ?: throw Failure("rpc_context_unavailable")
            if (row.opt("canManage") != true) throw Failure("rpc_context_unavailable")
            val value = if (row.has("codeCollabV3StreamsContext")) {
                row.getJSONObject("codeCollabV3StreamsContext").toString()
            } else "null"
            if (value.length > 8192) throw Failure("invalid_context")
            return MachineTokenResult.Token(value)
        }
        val (status, body) = http.request("POST", "${BackendEnvironment.site}${operation.path}", credential.token, intent)
        if (status !in 200..299) return MachineTokenResult.Refused(status)
        val response = JSONObject(body)
        if (operation == MachineTokenOperation.RpcIdentity) {
            val token = response.getString("grantToken").split('.')
            if (token.size != 3 || token.first() != "rpc-identity-v1") throw Failure("invalid_token")
            val claims = JSONObject(String(Base64.getUrlDecoder().decode(token[1]), Charsets.UTF_8))
            if (claims.optString("subjectUserId") != scope.accountId || claims.optString("workspaceId") != scope.workspaceId) {
                throw Failure("requester_mismatch")
            }
            val fields = arrayOf("grantToken", "replyRootKey", "callerDeviceId", "authGeneration", "expiresAt")
            val value = JSONObject(response, fields).toString()
            if (value.length > 8192) throw Failure("invalid_token")
            return MachineTokenResult.Token(value)
        }
        if (response.optString("requesterUserId") != scope.accountId) throw Failure("requester_mismatch")
        val token = response.opt("requestToken") as? String ?: throw Failure("invalid_token")
        if (token.isEmpty() || token.length > 8192) throw Failure("invalid_token")
        return MachineTokenResult.Token(token)
    }
}
