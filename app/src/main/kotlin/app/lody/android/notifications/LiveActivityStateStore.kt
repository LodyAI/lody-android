package app.lody.android.notifications

import android.content.Context
import app.lody.android.BackendEnvironment
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lightweight endpoint-scoped persistence for the displayed Live Update state and confirmed
 * push provider, so cold-started FCM/BroadcastReceiver callbacks can enforce account/E2EE
 * fences and preserve interactive permission metadata without booting the WebView runtime.
 */
internal interface LiveActivityStorage {
    fun readState(): ConversationActivityPolicy.LiveActivityState?
    fun writeState(state: ConversationActivityPolicy.LiveActivityState?)
    fun readConfirmedProvider(): String?
    fun writeConfirmedProvider(provider: String?)
    fun clear()
}

internal class SharedPrefsLiveActivityStorage(
    context: Context,
    suffix: String = BackendEnvironment.storageSuffix,
) : LiveActivityStorage {
    private val prefs = context.getSharedPreferences("live-activity-v1$suffix", Context.MODE_PRIVATE)

    override fun readState(): ConversationActivityPolicy.LiveActivityState? {
        val raw = prefs.getString(KEY_STATE, null) ?: return null
        return try {
            decode(JSONObject(raw))
        } catch (_: Exception) {
            prefs.edit().remove(KEY_STATE).apply()
            null
        }
    }

    override fun writeState(state: ConversationActivityPolicy.LiveActivityState?) {
        if (state == null) {
            prefs.edit().remove(KEY_STATE).apply()
        } else {
            prefs.edit().putString(KEY_STATE, encode(state).toString()).apply()
        }
    }

    override fun readConfirmedProvider(): String? = prefs.getString(KEY_PROVIDER, null)

    override fun writeConfirmedProvider(provider: String?) {
        if (provider == null) prefs.edit().remove(KEY_PROVIDER).apply()
        else prefs.edit().putString(KEY_PROVIDER, provider).apply()
    }

    override fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val KEY_STATE = "state"
        private const val KEY_PROVIDER = "provider"
        const val PROVIDER_SELF_HOSTED = "self_hosted"
        const val PROVIDER_ONESIGNAL = "onesignal"

        internal fun encode(state: ConversationActivityPolicy.LiveActivityState): JSONObject =
            JSONObject()
                .put("version", 1)
                .put("activityId", state.activityId)
                .put("workspaceId", state.workspaceId)
                .put("workspaceName", state.workspaceName)
                .put("workspaceSlug", state.workspaceSlug)
                .put("lifecycle", state.lifecycle.wire)
                .put("totalCount", state.totalCount)
                .put("permissionCount", state.statusCounts.permission)
                .put("questionCount", state.statusCounts.question)
                .put("runningCount", state.statusCounts.running)
                .put("unreadCount", state.statusCounts.unread)
                .put("updatedAt", state.updatedAt)
                .put("staleAtMs", state.staleAtMs)
                .put(
                    "items",
                    JSONArray(
                        state.items.map { item ->
                            JSONObject()
                                .put("id", item.id)
                                .put("status", item.status.wire)
                                .put("title", item.title)
                                .put("agentLogoKind", item.agentLogoKind)
                                .put("agentLogoText", item.agentLogoText)
                                .put("updatedAt", item.updatedAt)
                                .apply {
                                    item.permissionRequestId?.let { put("permissionRequestId", it) }
                                    item.permissionCommand?.let { put("permissionCommand", it) }
                                    item.permissionResponseState?.let { put("permissionResponseState", it.wire) }
                                }
                        },
                    ),
                )

        internal fun decode(json: JSONObject): ConversationActivityPolicy.LiveActivityState? {
            if (json.optInt("version", 0) != 1) return null
            val activityId = json.optString("activityId")
            val workspaceId = json.optString("workspaceId")
            val lifecycle = ConversationActivityPolicy.ActivityLifecycle.fromWire(json.optString("lifecycle"))
                ?: return null
            if (activityId.isBlank() || workspaceId.isBlank()) return null
            val rawItems = json.optJSONArray("items") ?: JSONArray()
            val items = ArrayList<ConversationActivityPolicy.ActivityItem>(rawItems.length())
            for (i in 0 until rawItems.length()) {
                val obj = rawItems.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                val status = ConversationActivityPolicy.ActivityStatus.fromWire(obj.optString("status"))
                if (id.isBlank() || status == null) continue
                items.add(
                    ConversationActivityPolicy.ActivityItem(
                        id = id,
                        status = status,
                        title = obj.optString("title"),
                        agentLogoKind = obj.optString("agentLogoKind", "agent"),
                        agentLogoText = obj.optString("agentLogoText"),
                        updatedAt = obj.optLong("updatedAt", 0L),
                        permissionRequestId = obj.optString("permissionRequestId").takeIf { it.isNotBlank() && it != "null" },
                        permissionCommand = obj.optString("permissionCommand").takeIf { it.isNotBlank() && it != "null" },
                        permissionResponseState = ConversationActivityPolicy.PermissionResponseState.fromWire(
                            obj.optString("permissionResponseState").takeIf { it.isNotBlank() && it != "null" },
                        ),
                    ),
                )
            }
            return ConversationActivityPolicy.LiveActivityState(
                activityId = activityId,
                workspaceId = workspaceId,
                workspaceName = json.optString("workspaceName"),
                workspaceSlug = json.optString("workspaceSlug"),
                lifecycle = lifecycle,
                totalCount = json.optInt("totalCount", 0).coerceAtLeast(0),
                statusCounts = ConversationActivityPolicy.StatusCounts(
                    permission = json.optInt("permissionCount", 0).coerceAtLeast(0),
                    question = json.optInt("questionCount", 0).coerceAtLeast(0),
                    running = json.optInt("runningCount", 0).coerceAtLeast(0),
                    unread = json.optInt("unreadCount", 0).coerceAtLeast(0),
                ),
                items = items,
                updatedAt = json.optLong("updatedAt", 0L),
                staleAtMs = json.optLong("staleAtMs", 0L),
            )
        }
    }
}
