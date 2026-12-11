package app.lody.android.e2ee

import app.lody.android.auth.Credential
import app.lody.android.runtime.RuntimeScope
import org.json.JSONObject

/** Answers the E2EE runtime's native host calls for one scope. Nothing here sees plaintext content. */
internal fun interface E2eeHostService {
    /** The `hostCalls` result for [method]; throws only when native cannot answer at all. */
    suspend fun call(scope: RuntimeScope, method: String, params: JSONObject): JSONObject
}

internal class AndroidE2eeHost(
    private val custody: E2eeCustody,
    private val cloud: E2eeCloudExecutor,
    /** Runs [block] with the credential only while [scope] is still the verified account. */
    private val withAccount: suspend (RuntimeScope, suspend (Credential) -> JSONObject) -> JSONObject,
) : E2eeHostService {
    override suspend fun call(scope: RuntimeScope, method: String, params: JSONObject): JSONObject = when (method) {
        "e2eeCustody" -> custody(scope, params)
        "e2eeCloud" -> withAccount(scope) { credential -> cloud.execute(credential, params) }
        // Credential Manager passkeys, the system save sheet and attachment blobs arrive in later changes;
        // until then the runtime is told the capability is absent and uses another recovery method.
        "e2eePasskey" -> if (params.optString("operation") == "available") JSONObject().put("ok", true).put("available", false)
            else JSONObject().put("ok", false).put("errorCode", "e2ee_passkey_unavailable")
        "e2eeSaveFile" -> JSONObject().put("ok", false).put("errorCode", "e2ee_save_unavailable")
        else -> throw E2eeCustodyException("e2ee_host_unsupported")
    }

    private fun custody(scope: RuntimeScope, params: JSONObject): JSONObject {
        // A runtime may only touch its own verified account; a request naming another is a bug or an attack.
        val account = params.optString("accountId")
        if (account != scope.accountId) return JSONObject().put("ok", false)
        // Other workspaces of the account stay reachable: recovery restores several at once.
        val workspace = params.optString("workspaceId").takeIf { params.has("workspaceId") }
        return run {
            when (params.optString("operation")) {
                "getOrCreateKek" -> JSONObject().put("ok", true).put("keyBase64", b64(custody.getOrCreateKek(account)))
                "readSlot" -> custody.readSlot(account, workspace, params.getString("slot"))
                    ?.let { JSONObject().put("ok", true).put("dataBase64", b64(it)) } ?: JSONObject().put("ok", true)
                "writeSlot" -> {
                    val data = try { java.util.Base64.getDecoder().decode(params.getString("dataBase64")) } catch (_: IllegalArgumentException) { throw E2eeCustodyException("e2ee_custody_invalid_data") }
                    custody.writeSlot(account, workspace, params.getString("slot"), data)
                    JSONObject().put("ok", true)
                }
                "deleteSlot" -> { custody.deleteSlot(account, workspace, params.getString("slot")); JSONObject().put("ok", true) }
                "clearScope" -> { custody.clearScope(account, workspace); JSONObject().put("ok", true) }
                else -> JSONObject().put("ok", false)
            }
        }
    }

    private fun b64(bytes: ByteArray) = java.util.Base64.getEncoder().encodeToString(bytes)
}
