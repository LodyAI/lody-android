package app.lody.android.cloud

import app.lody.android.auth.Credential
import app.lody.android.chat.GitHubHttp
import app.lody.android.chat.GitHubHttpClient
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

/**
 * iOS `WorkspaceBilling`: read-only workspace billing projections over [ConvexCloud].
 * All queries fail open (return null on error) so backend enforcement remains final.
 */
internal class WorkspaceBilling(private val convex: ConvexCloud = ConvexCloud()) {
    constructor(http: GitHubHttp) : this(ConvexCloud(reads = http, writes = GitHubHttpClient(retryOnConnectionFailure = false)))

    suspend fun entitlement(credential: Credential, workspaceId: String): JSONObject? =
        project(convex.queryObject(credential, "billing:getWorkspaceBillingEntitlement", JSONObject().put("workspaceId", workspaceId)))

    suspend fun creationAvailability(credential: Credential): WorkspaceCreationAvailability? =
        parseCreationAvailability(convex.queryObject(credential, "billing:getWorkspaceCreationAvailability"))

    suspend fun deleteBillingGuard(
        credential: Credential,
        workspaceId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): WorkspaceDeleteBillingGuard? =
        parseDeleteBillingGuard(
            convex.queryObject(credential, "billing:getBillingOverview", JSONObject().put("workspaceId", workspaceId)),
            nowMs,
        )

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

        /** Mirrors Web `deriveWorkspaceDeleteBillingGuard` and iOS `WorkspaceDeleteBillingGuard.parse`. */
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
    }
}
