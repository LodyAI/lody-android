package app.lody.android.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.lody.android.runtime.CreationCapability
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.SessionMessage
import app.lody.android.runtime.TurnItem

data class CodexPlanTarget(
    val entryId: String,
    val itemId: String,
    val turnId: String = "",
) {
    internal fun matches(other: CodexPlanTarget?): Boolean =
        other != null && entryId == other.entryId &&
            if (turnId.isNotEmpty() && other.turnId.isNotEmpty()) turnId == other.turnId else itemId == other.itemId
}

internal object CodexPlanDecisionExtractor {
    /**
     * Finds the tail-most completed Codex `proposed_plan` that has not been followed by a user turn
     * and does not belong to a turn that already has a `switch_mode` permission approval.
     */
    fun latestCompleted(messages: List<SessionMessage>): CodexPlanTarget? {
        for (index in messages.lastIndex downTo 0) {
            val message = messages[index]
            if (message.role == "user") return null
            if (message.role != "assistant") continue
            if (message.items.any { it is TurnItem.Tool && it.kind == "switch_mode" && it.permission != null }) {
                return null
            }
            for (itemIndex in message.items.lastIndex downTo 0) {
                val item = message.items[itemIndex] as? TurnItem.ProposedPlan ?: continue
                if (item.status == "delta") return null
                if (item.status == "completed" && item.isLatest != false && item.markdown.isNotBlank()) {
                    return CodexPlanTarget(
                        entryId = message.id,
                        itemId = item.id,
                        turnId = item.turnId.orEmpty(),
                    )
                }
            }
        }
        return null
    }
}

data class CodexPlanDecisionUiState(
    val entryId: String,
    val itemId: String,
    val turnId: String,
    val pending: Boolean,
    val enabled: Boolean,
    val phase: String,
    /** Continue discussing stays available outside pending, including an unconfirmed (`unknown`) outcome. */
    val discussEnabled: Boolean = enabled,
)

/**
 * Builds the `configOptionValues` overrides to switch Codex out of Plan mode when executing a
 * `proposed_plan`, aligned with web `disableCodexPlanMode` and `CreationCapability.planSwitch`.
 */
internal fun disablePlanModeConfig(
    capability: CreationCapability?,
    currentValues: Map<String, Any>,
): Map<String, Any> {
    val result = currentValues.toMutableMap()
    val planSwitch = capability?.planSwitch
    if (planSwitch != null) {
        result[planSwitch.id] = capability.switchValue(planSwitch, on = false)
    }
    if ("collaboration_mode" in currentValues && planSwitch?.id != "collaboration_mode") {
        result["collaboration_mode"] = "default"
    }
    if ("plan_mode" in currentValues || ("collaboration_mode" !in result && "plan_mode" !in result)) {
        result["plan_mode"] = false
    }
    return result
}

/**
 * User turns that already have an assistant reply after them, walking from the tail: a trailing
 * user turn without an assistant entry stays unanswered and is not in the set.
 */
internal fun answeredTurnIds(messages: List<SessionMessage>): Set<String> = buildSet {
    var assistantSeen = false
    for (idx in messages.lastIndex downTo 0) {
        val m = messages[idx]
        if (assistantSeen && m.role == "user") add(m.id)
        if (m.role == "assistant") assistantSeen = true
    }
}

internal class ChatDecisionHolders(scope: RuntimeScope) {
    var pendingPermissionTarget by mutableStateOf<PendingPermissionTarget?>(null)
    var permissionGate by mutableStateOf(SessionPermissionGate(scopeKey = scope))
    var failedAnswer by mutableStateOf<FailedPermissionAnswer?>(null)
    var codexPlanTarget by mutableStateOf<CodexPlanTarget?>(null)
    var dismissedPlan by mutableStateOf<CodexPlanTarget?>(null)
    var answeredTurnIds by mutableStateOf<Set<String>>(emptySet())

    fun updateFromMessages(messages: List<SessionMessage>) {
        val nextPendingPermission = PendingPermissionExtractor.first(messages)
        if (nextPendingPermission != pendingPermissionTarget) pendingPermissionTarget = nextPendingPermission
        val nextCodexPlan = CodexPlanDecisionExtractor.latestCompleted(messages)
        if (nextCodexPlan != codexPlanTarget) codexPlanTarget = nextCodexPlan
        val nextAnsweredTurns = answeredTurnIds(messages)
        if (nextAnsweredTurns != answeredTurnIds) answeredTurnIds = nextAnsweredTurns
    }
}

internal fun buildCodexPlanDecisionActions(
    holders: ChatDecisionHolders,
    enabled: Boolean,
    records: List<SessionOutbox.Record>,
    submit: (CodexPlanTarget) -> Unit,
    retry: (String) -> Unit,
): CodexPlanDecisionActions {
    val target = holders.codexPlanTarget
    val row = records.lastOrNull { it.plan != null && (target == null || target.matches(it.plan)) }
    // The Outbox owns execution. Only dismissing a decision belongs to the screen.
    val selected = target ?: row?.plan
    val phase = when (row?.delivery(sessionLive = true)) {
        null -> "".takeIf { enabled }
        Delivery.Waiting, Delivery.Sending -> "pending"
        Delivery.Failed -> "failed".takeIf { target != null }
        Delivery.Unknown -> "unknown".takeUnless { row.phase == "uploaded" || row.turnId in holders.answeredTurnIds }
        Delivery.Sent, Delivery.Queued, Delivery.Seen -> null
    }
    val state = if (selected == null || phase == null || selected.matches(holders.dismissedPlan)) null
    else CodexPlanDecisionUiState(
        entryId = selected.entryId,
        itemId = selected.itemId,
        turnId = selected.turnId,
        pending = phase == "pending",
        enabled = enabled && (phase.isEmpty() || phase == "failed"),
        phase = phase,
        discussEnabled = phase != "pending",
    )
    return CodexPlanDecisionActions(
        state = state,
        onExecute = {
            if (target != null && state?.enabled == true && target.matches(holders.codexPlanTarget) &&
                !target.matches(holders.dismissedPlan)
            ) {
                if (row == null) submit(target) else retry(row.turnId)
            }
        },
        onDiscuss = {
            if (state?.discussEnabled == true) holders.dismissedPlan = selected
        },
    )
}
