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
 * Short-lived machine proofs and the read-only machine directory are scoped to the verified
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
            // The generic Convex projection maps every failed read to null. Preserve explicit
            // access denials from either the JWT or query step so the UI can discard old pages.
            var refusal: Int? = null
            val directoryHttp = GitHubHttp { method, url, token, body ->
                http.request(method, url, token, body).also { (status, _) ->
                    if (status == 401 || status == 403) refusal = status
                }
            }
            val rows = ConvexCloud(reads = directoryHttp).queryValue(
                credential, "machines:listSessionAccess", JSONObject().put("workspaceId", scope.workspaceId),
            )
            refusal?.let { return MachineTokenResult.Refused(it) }
            if (rows !is JSONArray) throw Failure("rpc_context_unavailable")
            val seen = mutableSetOf<String>()
            val machines = JSONArray()
            for (index in 0 until rows.length()) {
                val row = rows.opt(index) as? JSONObject ?: throw Failure("invalid_context")
                val machine = row.opt("machineId") as? String ?: throw Failure("invalid_context")
                val owner = row.opt("canManage") as? Boolean ?: throw Failure("invalid_context")
                if (machine.isBlank() || !seen.add(machine)) throw Failure("invalid_context")
                val item = JSONObject().put("machineId", machine)
                // Match web `streams-code-collab-v3-adapter` and iOS `SessionSharing.projectSessionAccessRows`:
                // only `canManage` rows receive a v3 Streams context; teammate (`canManage == false`) and
                // null-context rows remain in the directory without `context` so they can fall back to legacy reads.
                if (owner && !row.isNull("codeCollabV3StreamsContext")) {
                    val context = row.opt("codeCollabV3StreamsContext") as? JSONObject
                        ?: throw Failure("invalid_context")
                    item.put("context", context)
                }
                machines.put(item)
            }
            val value = JSONObject().put("machines", machines).toString()
            if (value.length > 262_144) throw Failure("invalid_context")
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
