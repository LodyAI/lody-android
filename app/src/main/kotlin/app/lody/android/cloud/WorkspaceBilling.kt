package app.lody.android.cloud

import app.lody.android.BackendEnvironment
import app.lody.android.auth.Credential
import app.lody.android.chat.GitHubHttp
import app.lody.android.chat.GitHubHttpClient
import org.json.JSONArray
import org.json.JSONObject

data class WorkspaceCreationAvailability(
    val canCreateFree: Boolean,
    val current: Int,
    val limit: Int,
    val hasPendingWorkspace: Boolean,
)

sealed interface WorkspaceDeleteBillingGuard {
    data object ActiveSubscription : WorkspaceDeleteBillingGuard
    data class CancelScheduled(val endDateMillis: Long?) : WorkspaceDeleteBillingGuard
}

class WorkspaceBillingFailure(val code: String) : Exception(code)

/**
 * iOS `WorkspaceBilling`: reads workspace billing projections over Convex with the verified
 * account's short-lived Convex JWT. Read queries fail open (return null), matching Web and iOS.
 */
internal class WorkspaceBilling(
    private val http: GitHubHttp = GitHubHttpClient(),
    private val writes: GitHubHttp = GitHubHttpClient(retryOnConnectionFailure = false),
) {
    private suspend fun convexJwt(credential: Credential, client: GitHubHttp = http): String? {
        val (authStatus, authBody) = client.request("GET", "${BackendEnvironment.site}/api/auth/convex/token", credential.token, null)
        if (authStatus !in 200..299) return null
        return try { JSONObject(authBody).optString("token").ifEmpty { null } } catch (_: Exception) { null }
    }

    suspend fun entitlement(credential: Credential, workspaceId: String): JSONObject? {
        val jwt = convexJwt(credential) ?: return null
        val (status, body) = http.request("POST", "${BackendEnvironment.convex}/api/query", jwt,
            JSONObject().put("path", "billing:getWorkspaceBillingEntitlement").put("format", "convex_encoded_json")
                .put("args", JSONArray().put(JSONObject().put("workspaceId", workspaceId))))
        if (status !in 200..299) return null
        val response = try { JSONObject(body) } catch (_: Exception) { return null }
        if (response.optString("status") != "success") return null
        return project(response.optJSONObject("value"))
    }

    suspend fun creationAvailability(credential: Credential): WorkspaceCreationAvailability? {
        val jwt = convexJwt(credential) ?: return null
        val (status, body) = http.request("POST", "${BackendEnvironment.convex}/api/query", jwt,
            JSONObject().put("path", "billing:getWorkspaceCreationAvailability").put("format", "convex_encoded_json")
                .put("args", JSONArray().put(JSONObject())))
        if (status !in 200..299) return null
        val response = try { JSONObject(body) } catch (_: Exception) { return null }
        if (response.optString("status") != "success") return null
        return parseCreationAvailability(response.optJSONObject("value"))
    }

    suspend fun deleteBillingGuard(credential: Credential, workspaceId: String, nowMs: Long = System.currentTimeMillis()): WorkspaceDeleteBillingGuard? {
        val jwt = convexJwt(credential) ?: return null
        val (status, body) = http.request("POST", "${BackendEnvironment.convex}/api/query", jwt,
            JSONObject().put("path", "billing:getBillingOverview").put("format", "convex_encoded_json")
                .put("args", JSONArray().put(JSONObject().put("workspaceId", workspaceId))))
        if (status !in 200..299) return null
        val response = try { JSONObject(body) } catch (_: Exception) { return null }
        if (response.optString("status") != "success") return null
        return parseDeleteBillingGuard(response.optJSONObject("value"), nowMs)
    }

    /** Deletes an E2EE workspace through Convex action `e2eeWorkspaces:deleteWorkspace` (never retried). */
    suspend fun deleteEncryptedWorkspace(credential: Credential, workspaceId: String) {
        val jwt = convexJwt(credential, writes) ?: throw WorkspaceBillingFailure("unauthorized")
        val (status, body) = writes.request("POST", "${BackendEnvironment.convex}/api/action", jwt,
            JSONObject().put("path", "e2eeWorkspaces:deleteWorkspace").put("format", "convex_encoded_json")
                .put("args", JSONArray().put(JSONObject().put("workspaceId", workspaceId))))
        if (status == 401) throw WorkspaceBillingFailure("unauthorized")
        val response = try { JSONObject(body) } catch (_: Exception) { null }
        if (status !in 200..299 || response?.optString("status") != "success") {
            val code = extractConvexErrorCode(response) ?: "request_failed"
            throw WorkspaceBillingFailure(code)
        }
    }

    companion object {
        /** The validated projection, or null for anything else. */
        fun project(value: JSONObject?): JSONObject? {
            val tier = value?.opt("effectivePlanTier") as? String ?: return null
            val pending = value.opt("checkoutPending") as? Boolean ?: return null
            if (tier !in setOf("free", "plus", "enterprise")) return null
            return JSONObject().put("effectivePlanTier", tier).put("checkoutPending", pending)
        }

        fun parseCreationAvailability(value: JSONObject?): WorkspaceCreationAvailability? {
            if (value == null) return null
            val canCreateFree = value.opt("canCreateFree") as? Boolean ?: return null
            val current = (value.opt("current") as? Number)?.toInt() ?: return null
            val limit = (value.opt("limit") as? Number)?.toInt() ?: return null
            val hasPending = value.optJSONObject("pendingWorkspace") != null
            return WorkspaceCreationAvailability(canCreateFree, current, limit, hasPending)
        }

        /** Mirrors Web `deriveWorkspaceDeleteBillingGuard` and iOS `WorkspaceBilling.parseDeleteBillingGuard`. */
        fun parseDeleteBillingGuard(value: JSONObject?, nowMs: Long = System.currentTimeMillis()): WorkspaceDeleteBillingGuard? {
            if (value == null) return null
            val tier = value.opt("effectivePlanTier") as? String ?: return null
            val source = value.optString("entitlementSource", "")
            val autoRenewAfterGift = value.optBoolean("autoRenewAfterGift", false)
            if (tier == "free" || (source == "stripe_gift" && !autoRenewAfterGift)) return null
            val cancelAtPeriodEnd = value.optBoolean("cancelAtPeriodEnd", false)
            if (!cancelAtPeriodEnd) return WorkspaceDeleteBillingGuard.ActiveSubscription
            val giftEndsAt = (value.opt("giftEndsAt") as? Number)?.toLong()
            val currentPeriodEnd = (value.opt("currentPeriodEnd") as? Number)?.toLong()
            val endMs = if (giftEndsAt != null && giftEndsAt > nowMs) giftEndsAt else currentPeriodEnd
            return WorkspaceDeleteBillingGuard.CancelScheduled(endMs)
        }

        private fun extractConvexErrorCode(response: JSONObject?): String? {
            if (response == null) return null
            val dataCode = response.optJSONObject("errorData")?.optString("code")?.takeIf { it.isNotBlank() }
            if (dataCode != null) return dataCode.lowercase()
            val rawData = (response.opt("errorData") as? String)?.takeIf { it.isNotBlank() }
            if (rawData != null) return rawData.lowercase()
            val message = response.optString("errorMessage", "").lowercase()
            if ("workspace_deletion_in_progress" in message) return "workspace_deletion_in_progress"
            if ("active_subscription" in message) return "active_subscription"
            return null
        }
    }
}
