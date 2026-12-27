package app.lody.android.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.lody.android.runtime.CreationCapability
import app.lody.android.runtime.RoleSend
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.SendTextRequest
import app.lody.android.runtime.SessionMessage
import app.lody.android.runtime.TurnItem
import app.lody.android.runtime.TurnRunConfig
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal data class CodexPlanTarget(
    val entryId: String,
    val itemId: String,
    val turnId: String = "",
)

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

internal data class CodexPlanDecisionAttempt(
    val target: CodexPlanTarget,
    val sendId: String = "",
    val phase: String,
)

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
 * Pure decision state machine for Codex idle `proposed_plan` execution / discussion,
 * aligned with iOS `SessionDecision` (`Kind.plan`).
 */
internal data class CodexPlanDecisionState(
    val attempt: CodexPlanDecisionAttempt? = null,
) {
    val pending: Boolean get() = attempt?.phase == "pending"

    fun isSame(target: CodexPlanTarget): Boolean {
        val current = attempt ?: return false
        if (current.target.entryId != target.entryId) return false
        return if (current.target.turnId.isNotEmpty() && target.turnId.isNotEmpty()) {
            current.target.turnId == target.turnId
        } else {
            current.target.itemId == target.itemId
        }
    }

    fun beginExecute(target: CodexPlanTarget?, enabled: Boolean, sendId: String): CodexPlanDecisionState? {
        if (target == null || !enabled || pending || sendId.isEmpty()) return null
        if (isSame(target) && attempt?.phase != "failed") return null
        return copy(attempt = CodexPlanDecisionAttempt(target = target, sendId = sendId, phase = "pending"))
    }

    fun finishExecute(sendId: String, resultState: String?): CodexPlanDecisionState {
        val current = attempt ?: return this
        if (current.sendId != sendId) return this
        val phase = when (resultState) {
            "not_sent" -> "failed"
            "accepted", "uploaded", "queued" -> "accepted"
            else -> "unknown"
        }
        return copy(attempt = current.copy(phase = phase))
    }

    fun dismiss(target: CodexPlanTarget?, enabled: Boolean): CodexPlanDecisionState {
        if (pending) return this
        val current = attempt
        // An unconfirmed send has no live decision to execute but still needs a way out: dismiss
        // the retained attempt even when the plan target is gone or sending is disabled.
        if (current?.phase == "unknown") {
            return copy(attempt = current.copy(phase = "dismissed"))
        }
        if (target == null || !enabled) return this
        if (isSame(target) && current?.phase != "failed") return this
        return copy(attempt = CodexPlanDecisionAttempt(target = target, phase = "dismissed"))
    }

    fun uiState(
        target: CodexPlanTarget?,
        enabled: Boolean,
        answeredTurnIds: Set<String> = emptySet(),
    ): CodexPlanDecisionUiState? {
        val replied = attempt?.sendId?.takeIf { it.isNotEmpty() }?.let { it in answeredTurnIds } ?: false
        val selected = if (pending || (target == null && attempt?.phase == "unknown" && !replied)) {
            attempt?.target
        } else {
            target
        } ?: return null
        val same = isSame(selected)
        val phase = if (same) attempt?.phase.orEmpty() else ""
        if (phase == "accepted" || phase == "dismissed") return null
        if (!enabled && !same) return null
        return CodexPlanDecisionUiState(
            entryId = selected.entryId,
            itemId = selected.itemId,
            turnId = selected.turnId,
            pending = pending,
            enabled = enabled && !(same && phase != "failed") && !pending,
            phase = phase,
            discussEnabled = !pending,
        )
    }
}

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
    var codexPlanState by mutableStateOf(CodexPlanDecisionState())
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
    coroutines: kotlinx.coroutines.CoroutineScope,
    executePrompt: String,
    scope: RuntimeScope,
    sessionId: String,
    holders: ChatDecisionHolders,
    enabled: Boolean,
    machineId: String?,
    cliType: String?,
    agentType: String?,
    resume: String?,
    agentConfigId: String?,
    switchAgent: Boolean,
    capability: CreationCapability?,
    composerConfig: SessionComposerConfigState,
    pendingOverride: TurnRunConfig?,
    roleSend: RoleSend,
    mcpServerIds: List<String>?,
    onBeforeSend: () -> Unit,
    sendTurn: suspend (RuntimeScope, SendTextRequest) -> RuntimeResult.Sent,
    onSubmitted: () -> Unit,
): CodexPlanDecisionActions {
    val target = holders.codexPlanTarget
    val state = holders.codexPlanState
    val answeredTurnIds = holders.answeredTurnIds
    val uiState = state.uiState(target, enabled, answeredTurnIds)
    return CodexPlanDecisionActions(
        state = uiState,
        onExecute = {
            if (target != null && machineId != null && cliType != null && agentType != null) {
                val sendId = UUID.randomUUID().toString()
                val next = state.beginExecute(target, enabled, sendId)
                if (next != null) {
                    holders.codexPlanState = next
                    val baseConfig = composerConfig.buildSendConfig(pendingOverride, capability)
                    val sendConfig = baseConfig.copy(
                        configOptionValues = disablePlanModeConfig(capability, baseConfig.configOptionValues),
                    )
                    onBeforeSend()
                    coroutines.launch {
                        val resultState = try {
                            sendTurn(
                                scope,
                                SendTextRequest(
                                    sessionId = sessionId,
                                    turnId = sendId,
                                    text = executePrompt,
                                    machineId = machineId,
                                    cliType = cliType,
                                    agentType = agentType,
                                    resume = resume,
                                    queue = false,
                                    runConfig = sendConfig,
                                    role = roleSend,
                                    agentConfigId = agentConfigId,
                                    switchAgent = switchAgent,
                                    guide = false,
                                    mcpServerIds = mcpServerIds,
                                ),
                            ).state
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                        holders.codexPlanState = next.finishExecute(sendId, resultState)
                        if (resultState in setOf("accepted", "uploaded", "queued")) {
                            onSubmitted()
                        }
                    }
                }
            }
        },
        onDiscuss = {
            holders.codexPlanState = state.dismiss(target, enabled)
        },
    )
}
