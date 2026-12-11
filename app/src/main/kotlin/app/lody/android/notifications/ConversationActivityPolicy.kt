package app.lody.android.notifications

import app.lody.android.auth.WorkspaceContentMode
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * Pure lifecycle, semantic diff, push-race, and coalescing policy for Android Live Updates,
 * aligned with iOS `ConversationActivityPolicy` and backend `syncLiveActivitySummary`.
 */
object ConversationActivityPolicy {
    const val SCHEMA_VERSION = 5
    const val DEFAULT_STALE_SECONDS = 7_200L
    const val DEFAULT_STALE_INTERVAL_MS = DEFAULT_STALE_SECONDS * 1_000L
    const val STALE_REFRESH_THRESHOLD_MS = 900_000L
    const val FOREGROUND_COALESCE_INTERVAL_MS = 15_000L
    const val REMOTE_PUSH_FRESHNESS_TOLERANCE_MS = 5_000L
    const val REMOTE_PUSH_MAX_CLOCK_SKEW_WINDOW_MS = 30_000L
    const val MAX_VISIBLE_ITEMS = 4

    fun expectedActivityId(workspaceId: String, userId: String): String =
        "lody-conversations:v$SCHEMA_VERSION:$workspaceId:$userId"

    enum class ActivityStatus(val wire: String) {
        PERMISSION("permission"),
        QUESTION("question"),
        RUNNING("running"),
        UNREAD("unread");

        val isUrgent: Boolean get() = this != UNREAD

        companion object {
            fun fromWire(raw: String?): ActivityStatus? = entries.firstOrNull { it.wire == raw }
        }
    }

    enum class PermissionResponseState(val wire: String) {
        SENDING("sending"),
        ALLOWED("allowed"),
        REJECTED("rejected"),
        FAILED("failed"),
        TIMED_OUT("timedOut");

        companion object {
            fun fromWire(raw: String?): PermissionResponseState? = entries.firstOrNull { it.wire == raw }
        }
    }

    enum class ActivityLifecycle(val wire: String) {
        ACTIVE("active"),
        STALE("stale"),
        ENDED("ended"),
        DISMISSED("dismissed");

        companion object {
            fun fromWire(raw: String?): ActivityLifecycle? = entries.firstOrNull { it.wire == raw }
        }
    }

    data class StatusCounts(
        val permission: Int = 0,
        val question: Int = 0,
        val running: Int = 0,
        val unread: Int = 0,
    ) {
        val activeCount: Int get() = permission + question + running
    }

    data class ActivityItem(
        val id: String,
        val status: ActivityStatus,
        val title: String,
        val agentLogoKind: String = "agent",
        val agentLogoText: String = "",
        val updatedAt: Long = 0L,
        val permissionRequestId: String? = null,
        val permissionCommand: String? = null,
        val permissionResponseState: PermissionResponseState? = null,
    )

    data class LiveActivityState(
        val activityId: String,
        val workspaceId: String,
        val workspaceName: String,
        val workspaceSlug: String,
        val lifecycle: ActivityLifecycle,
        val totalCount: Int,
        val statusCounts: StatusCounts,
        val items: List<ActivityItem>,
        val updatedAt: Long,
        val staleAtMs: Long,
    ) {
        fun belongsTo(userId: String): Boolean =
            userId.isNotEmpty() && activityId == expectedActivityId(workspaceId, userId)

        fun effectiveLifecycle(nowMs: Long): ActivityLifecycle = when (lifecycle) {
            ActivityLifecycle.ACTIVE -> if (staleAtMs > 0L && nowMs >= staleAtMs) ActivityLifecycle.STALE else ActivityLifecycle.ACTIVE
            else -> lifecycle
        }
    }

    data class ReconcileContext(
        val preferenceEnabled: Boolean,
        val systemAuthorized: Boolean,
        val userId: String,
        val workspaceId: String,
        val workspaceMode: WorkspaceContentMode,
        val loading: Boolean,
    ) {
        val expectedId: String get() = expectedActivityId(workspaceId, userId)
    }

    sealed interface ExistingPlan {
        data class Disabled(val dismissExisting: Boolean) : ExistingPlan
        data class DeferReconcile(val dismissExisting: Boolean) : ExistingPlan
        data class Ready(
            val keepActive: Boolean,
            val hasEndedSummary: Boolean,
            val dismissExisting: Boolean,
        ) : ExistingPlan
    }

    enum class EndStrategy {
        NONE,
        KEEP_COMPLETED_SUMMARY,
        PRESERVE_ENDED_SUMMARY,
        DISMISS_IMMEDIATELY,
    }

    data class CandidateRow(
        val id: String,
        val status: ActivityStatus,
        val priority: Int,
        val activityAt: Long,
    )

    enum class ChangeUrgency { NONE, NON_URGENT, URGENT }

    sealed interface UpdateDecision {
        data object Skip : UpdateDecision
        data object UpdateNow : UpdateDecision
        data class DeferUpdate(val afterMs: Long) : UpdateDecision
    }

    private val knownRenderedLogoKinds = setOf(
        "codex", "claude", "kimi", "deepseek", "antigravity", "devin",
        "grok", "pi", "bub", "dimcode", "sorbet", "glm", "mimo", "minimax",
    )

    fun normalizeAgentLogoKind(kind: String): String = when (kind.trim().lowercase()) {
        "claude-p", "claude-code" -> "claude"
        "antigravity-acp" -> "antigravity"
        "kimi-code" -> "kimi"
        "grok-build" -> "grok"
        "pi-acp" -> "pi"
        "minimax-code" -> "minimax"
        "glm-acp-agent" -> "glm"
        else -> kind.trim().lowercase().ifEmpty { "agent" }
    }

    fun planExisting(
        existing: LiveActivityState?,
        existingWorkspaceMode: WorkspaceContentMode?,
        context: ReconcileContext,
        nowMs: Long,
    ): ExistingPlan {
        val globallyAllowed = context.preferenceEnabled &&
            context.systemAuthorized &&
            context.userId.isNotEmpty() &&
            context.workspaceId.isNotEmpty() &&
            context.workspaceMode != WorkspaceContentMode.E2EE
        if (!globallyAllowed) {
            return ExistingPlan.Disabled(dismissExisting = existing != null)
        }
        // While catalog scoping or workspace mode resolution is in flight, keep same-user
        // non-E2EE activity untouched; fence wrong-user or E2EE activities immediately.
        if (context.loading || context.workspaceMode == WorkspaceContentMode.UNKNOWN) {
            val forbidden = existing != null && (
                !existing.belongsTo(context.userId) ||
                    existingWorkspaceMode == WorkspaceContentMode.E2EE
                )
            return ExistingPlan.DeferReconcile(dismissExisting = forbidden)
        }
        if (existing == null) {
            return ExistingPlan.Ready(keepActive = false, hasEndedSummary = false, dismissExisting = false)
        }
        val matchesExpected = existing.activityId == context.expectedId &&
            existingWorkspaceMode != WorkspaceContentMode.E2EE
        if (!matchesExpected) {
            return ExistingPlan.Ready(keepActive = false, hasEndedSummary = false, dismissExisting = true)
        }
        return when (existing.effectiveLifecycle(nowMs)) {
            ActivityLifecycle.ACTIVE, ActivityLifecycle.STALE ->
                ExistingPlan.Ready(keepActive = true, hasEndedSummary = false, dismissExisting = false)
            ActivityLifecycle.ENDED ->
                ExistingPlan.Ready(keepActive = false, hasEndedSummary = true, dismissExisting = false)
            ActivityLifecycle.DISMISSED ->
                ExistingPlan.Ready(keepActive = false, hasEndedSummary = false, dismissExisting = false)
        }
    }

    fun needsStaleRefresh(
        staleAtMs: Long,
        nowMs: Long,
        thresholdMs: Long = STALE_REFRESH_THRESHOLD_MS,
    ): Boolean = staleAtMs <= 0L || (staleAtMs - nowMs) <= thresholdMs

    fun endStrategy(
        activeCount: Int,
        hasItems: Boolean,
        hasActiveActivity: Boolean,
        hasEndedSummary: Boolean,
    ): EndStrategy {
        if (activeCount > 0 && hasItems) return EndStrategy.NONE
        if (hasItems) {
            return when {
                hasActiveActivity -> EndStrategy.KEEP_COMPLETED_SUMMARY
                hasEndedSummary -> EndStrategy.PRESERVE_ENDED_SUMMARY
                else -> EndStrategy.DISMISS_IMMEDIATELY
            }
        }
        return EndStrategy.DISMISS_IMMEDIATELY
    }

    /**
     * Stabilize same-status ordering against existing displayed items so parallel streaming
     * sessions do not swap rows every time `lastMessageAt` advances.
     * Higher-priority transitions (`question` / `permission`) jump immediately.
     */
    fun stabilizeOrder(
        candidates: List<CandidateRow>,
        existingItems: List<ActivityItem>,
        limit: Int = MAX_VISIBLE_ITEMS,
    ): List<CandidateRow> {
        if (limit <= 0 || candidates.isEmpty()) return emptyList()
        val existingRank = HashMap<String, Pair<ActivityStatus, Int>>()
        existingItems.forEachIndexed { index, item ->
            if (!existingRank.containsKey(item.id)) {
                existingRank[item.id] = item.status to index
            }
        }
        return candidates.sortedWith { lhs, rhs ->
            if (lhs.priority != rhs.priority) return@sortedWith lhs.priority.compareTo(rhs.priority)
            val lhsPinned = existingRank[lhs.id]?.takeIf { it.first == lhs.status }?.second
            val rhsPinned = existingRank[rhs.id]?.takeIf { it.first == rhs.status }?.second
            when {
                lhsPinned != null && rhsPinned != null -> {
                    if (lhsPinned != rhsPinned) return@sortedWith lhsPinned.compareTo(rhsPinned)
                }
                lhsPinned != null -> return@sortedWith -1
                rhsPinned != null -> return@sortedWith 1
            }
            if (lhs.activityAt != rhs.activityAt) return@sortedWith rhs.activityAt.compareTo(lhs.activityAt)
            lhs.id.compareTo(rhs.id)
        }.take(limit)
    }

    /**
     * Preserve remote-push / notification-action permission metadata (`permissionRequestId`,
     * `permissionCommand`, `permissionResponseState`) while the session remains in `PERMISSION`,
     * so local catalog reconciliation never strips an interactive approval card.
     */
    fun preservingPermissionMetadata(
        items: List<ActivityItem>,
        existingItems: List<ActivityItem>,
    ): List<ActivityItem> {
        if (existingItems.isEmpty()) return items
        val existingById = existingItems
            .filter { it.status == ActivityStatus.PERMISSION }
            .associateBy { it.id }
        if (existingById.isEmpty()) return items
        return items.map { item ->
            if (item.status != ActivityStatus.PERMISSION) return@map item
            val existing = existingById[item.id] ?: return@map item
            item.copy(
                permissionRequestId = item.permissionRequestId ?: existing.permissionRequestId,
                permissionCommand = item.permissionCommand ?: existing.permissionCommand,
                permissionResponseState = item.permissionResponseState ?: existing.permissionResponseState,
            )
        }
    }

    /**
     * Avoid reverting a Live Update freshly updated by an FCM data push or one-tap permission
     * action while the local catalog is offline or catching up after resume.
     */
    fun isCatalogStaleRelativeToExisting(
        existingUpdatedAtMs: Long,
        catalogSyncedAtMs: Long?,
        connected: Boolean,
        nowMs: Long,
        waitingForPostResumeCatalogSync: Boolean,
    ): Boolean {
        if (!connected) return true
        if (catalogSyncedAtMs == null || catalogSyncedAtMs <= 0L) return true
        if (waitingForPostResumeCatalogSync) return true
        if (existingUpdatedAtMs <= 0L) return false
        val withinClockWindow = abs(existingUpdatedAtMs - nowMs) <= REMOTE_PUSH_MAX_CLOCK_SKEW_WINDOW_MS
        if (!withinClockWindow) return false
        return existingUpdatedAtMs > catalogSyncedAtMs + REMOTE_PUSH_FRESHNESS_TOLERANCE_MS
    }

    fun classifyChange(existing: LiveActivityState, next: LiveActivityState): ChangeUrgency {
        val oldCounts = existing.statusCounts
        val newCounts = next.statusCounts
        if (oldCounts.permission != newCounts.permission ||
            oldCounts.question != newCounts.question ||
            oldCounts.running != newCounts.running
        ) {
            return ChangeUrgency.URGENT
        }

        val oldUrgent = existing.items.filter { it.status.isUrgent }
        val newUrgent = next.items.filter { it.status.isUrgent }
        if (oldUrgent.size != newUrgent.size) return ChangeUrgency.URGENT
        for (i in oldUrgent.indices) {
            val old = oldUrgent[i]
            val cur = newUrgent[i]
            if (old.id != cur.id ||
                old.status != cur.status ||
                old.permissionRequestId != cur.permissionRequestId ||
                old.permissionCommand != cur.permissionCommand ||
                old.permissionResponseState != cur.permissionResponseState
            ) {
                return ChangeUrgency.URGENT
            }
        }

        if (existing.totalCount != next.totalCount || oldCounts.unread != newCounts.unread) {
            return ChangeUrgency.NON_URGENT
        }
        if (existing.items.size != next.items.size) return ChangeUrgency.NON_URGENT
        for (i in existing.items.indices) {
            val old = existing.items[i]
            val cur = next.items[i]
            if (old.id != cur.id || old.status != cur.status || old.title != cur.title) {
                return ChangeUrgency.NON_URGENT
            }
            if (!iconsSemanticallyEqual(old, cur)) return ChangeUrgency.NON_URGENT
        }
        return ChangeUrgency.NONE
    }

    fun decideUpdate(
        existing: LiveActivityState,
        next: LiveActivityState,
        nowMs: Long,
        lastUpdateAtMs: Long?,
        inBackground: Boolean,
        flushingForBackground: Boolean,
        coalesceIntervalMs: Long = FOREGROUND_COALESCE_INTERVAL_MS,
    ): UpdateDecision {
        val urgency = classifyChange(existing, next)
        val lifecycle = existing.effectiveLifecycle(nowMs)
        val isStale = lifecycle == ActivityLifecycle.STALE
        val needsStale = needsStaleRefresh(existing.staleAtMs, nowMs)

        if (urgency == ChangeUrgency.NONE && !isStale && !needsStale) return UpdateDecision.Skip
        if (urgency == ChangeUrgency.URGENT || isStale) return UpdateDecision.UpdateNow
        if (flushingForBackground) return UpdateDecision.UpdateNow
        if (inBackground) return UpdateDecision.Skip
        if (lastUpdateAtMs != null) {
            val elapsed = nowMs - lastUpdateAtMs
            if (elapsed in 0 until coalesceIntervalMs) {
                return UpdateDecision.DeferUpdate(afterMs = maxOf(500L, coalesceIntervalMs - elapsed))
            }
        }
        return UpdateDecision.UpdateNow
    }

    private fun iconsSemanticallyEqual(existing: ActivityItem, next: ActivityItem): Boolean {
        val oldKind = normalizeAgentLogoKind(existing.agentLogoKind)
        val newKind = normalizeAgentLogoKind(next.agentLogoKind)
        if (oldKind == newKind) {
            if (oldKind in knownRenderedLogoKinds) return true
            return existing.agentLogoText == next.agentLogoText
        }
        if (oldKind == "agent" && newKind in knownRenderedLogoKinds) return true
        return false
    }
}

/** Parsed backend FCM data-only Live Activity message (`type == "live_activity"`, `version == "1"`). */
data class RemoteLiveActivityMessage(
    val event: Event,
    val retainSummary: Boolean,
    val recipientUserId: String,
    val activityId: String,
    val workspaceId: String,
    val workspaceName: String,
    val workspaceSlug: String,
    val totalCount: Int,
    val statusCounts: ConversationActivityPolicy.StatusCounts,
    val items: List<ConversationActivityPolicy.ActivityItem>,
    val updatedAt: Long,
    val staleSeconds: Long,
) {
    enum class Event { UPDATE, END }

    fun toState(nowMs: Long, fallbackWorkspaceName: String = "", fallbackWorkspaceSlug: String = ""): ConversationActivityPolicy.LiveActivityState {
        val resolvedName = workspaceName.ifBlank { fallbackWorkspaceName }
        val resolvedSlug = workspaceSlug.ifBlank { fallbackWorkspaceSlug }
        val lifecycle = when {
            event == Event.UPDATE -> ConversationActivityPolicy.ActivityLifecycle.ACTIVE
            retainSummary && items.isNotEmpty() -> ConversationActivityPolicy.ActivityLifecycle.ENDED
            else -> ConversationActivityPolicy.ActivityLifecycle.DISMISSED
        }
        val staleHorizonMs = if (lifecycle == ConversationActivityPolicy.ActivityLifecycle.ACTIVE) {
            val seconds = staleSeconds.coerceIn(60L, 28_800L)
            maxOf(updatedAt, nowMs) + seconds * 1_000L
        } else {
            0L
        }
        return ConversationActivityPolicy.LiveActivityState(
            activityId = activityId,
            workspaceId = workspaceId,
            workspaceName = resolvedName,
            workspaceSlug = resolvedSlug,
            lifecycle = lifecycle,
            totalCount = totalCount,
            statusCounts = statusCounts,
            items = items,
            updatedAt = updatedAt,
            staleAtMs = staleHorizonMs,
        )
    }
}

/** Strict parser for backend `syncAndroidLiveActivitySummary` FCM data-only payloads. */
object LiveActivityWireParser {
    private val safeIdPattern = Regex("[A-Za-z0-9_.:-]{1,200}")

    fun parse(data: Map<String, String>): RemoteLiveActivityMessage? {
        if (data["type"] != "live_activity") return null
        if (data["version"] != "1") return null
        val event = when (data["event"]) {
            "update" -> RemoteLiveActivityMessage.Event.UPDATE
            "end" -> RemoteLiveActivityMessage.Event.END
            else -> return null
        }
        val recipientUserId = data["recipientUserId"]?.trim().orEmpty()
        val workspaceId = data["workspaceId"]?.trim().orEmpty()
        val activityId = data["activityId"]?.trim().orEmpty()
        if (recipientUserId.isEmpty() || workspaceId.isEmpty() || activityId.isEmpty()) return null
        if (activityId != ConversationActivityPolicy.expectedActivityId(workspaceId, recipientUserId)) return null

        val retainSummary = data["retainSummary"] == "1"
        val totalCount = data["totalCount"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val counts = ConversationActivityPolicy.StatusCounts(
            permission = data["permissionCount"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            question = data["questionCount"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            running = data["runningCount"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            unread = data["unreadCount"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
        )
        val updatedAt = data["updatedAt"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val staleSeconds = data["staleSeconds"]?.toLongOrNull()?.takeIf { it > 0L }
            ?: ConversationActivityPolicy.DEFAULT_STALE_SECONDS
        val items = parseItems(data["items"]) ?: return null

        val workspaceName = data["workspaceName"]?.trim().orEmpty().take(120)
        val workspaceSlug = data["workspaceSlug"]?.trim()?.takeIf { safeIdPattern.matches(it) }.orEmpty()

        return RemoteLiveActivityMessage(
            event = event,
            retainSummary = retainSummary,
            recipientUserId = recipientUserId,
            activityId = activityId,
            workspaceId = workspaceId,
            workspaceName = workspaceName,
            workspaceSlug = workspaceSlug,
            totalCount = totalCount,
            statusCounts = counts,
            items = items,
            updatedAt = updatedAt,
            staleSeconds = staleSeconds,
        )
    }

    private fun parseItems(raw: String?): List<ConversationActivityPolicy.ActivityItem>? {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            val result = ArrayList<ConversationActivityPolicy.ActivityItem>(minOf(array.length(), ConversationActivityPolicy.MAX_VISIBLE_ITEMS))
            for (i in 0 until minOf(array.length(), 8)) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val status = ConversationActivityPolicy.ActivityStatus.fromWire(obj.optString("status"))
                if (id.isEmpty() || status == null) continue
                val title = obj.optString("title").trim().take(120)
                val logoKind = obj.optString("agentLogoKind").trim().ifEmpty { "agent" }
                val logoText = obj.optString("agentLogoText").trim().take(4)
                val itemUpdatedAt = obj.optLong("updatedAt", 0L).coerceAtLeast(0L)
                val requestId = obj.optString("permissionRequestId").takeIf { it.isNotBlank() && it != "null" }
                val command = obj.optString("permissionCommand").takeIf { it.isNotBlank() && it != "null" }?.take(240)
                result.add(
                    ConversationActivityPolicy.ActivityItem(
                        id = id,
                        status = status,
                        title = title,
                        agentLogoKind = logoKind,
                        agentLogoText = logoText,
                        updatedAt = itemUpdatedAt,
                        permissionRequestId = requestId,
                        permissionCommand = command,
                    ),
                )
            }
            result
        } catch (_: Exception) {
            null
        }
    }
}
