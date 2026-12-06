package app.lody.android.runtime

data class CreationChoice(val id: String, val name: String)
data class CreationAgent(val id: String, val name: String, val machineId: String, val cliType: String, val agentType: String)
/** An agent switch the composer may offer (ACP config option); [options] are a select's value ids. */
data class CreationConfigOption(val id: String, val category: String?, val type: String, val currentValue: Any?, val options: List<String> = emptyList())
/** A select ACP config option with full display labels (e.g. `_permission` or `category = mode`). */
data class CreationSelectOption(val id: String, val name: String, val category: String?, val currentValue: String?, val options: List<CreationChoice>)
data class ResolvedPermissionMode(val options: List<CreationChoice>, val value: String?, val configId: String?)

private val BuiltinDefaultModeIds = mapOf(
    "antigravity" to "default",
    "kimi" to "auto",
    "grok" to "default",
    "claude" to "auto",
    "codex" to "agent-auto-review",
    "deepseek" to "workspace-write",
)

data class CreationCapability(
    val machineId: String,
    val cliType: String,
    val agentType: String,
    val models: List<CreationChoice>,
    val modes: List<CreationChoice>,
    val efforts: Map<String, List<String>>,
    val agentConfigId: String? = null,
    val defaultModelId: String? = null,
    val defaultEfforts: List<String> = emptyList(),
    val switches: List<CreationConfigOption> = emptyList(),
    val fastModes: Map<String, Boolean> = emptyMap(),
    val steer: Boolean = false,
    val legacyModes: List<CreationChoice>? = null,
    val reasoningEffortConfigId: String? = null,
    val defaultEffort: String? = null,
    val modelOptionId: String? = null,
    val permissionOption: CreationSelectOption? = null,
    val modeOption: CreationSelectOption? = null,
) {
    val effectiveReasoningEffortConfigId: String get() = reasoningEffortConfigId ?: "reasoning_effort"
    val effectiveModelOptionId: String get() = modelOptionId ?: "model"

    fun builtinDefaultModeId(): String? = if (cliType == "builtin") BuiltinDefaultModeIds[agentType] else null

    fun chosenModelId(modelId: String?, values: Map<String, Any> = emptyMap()): String? =
        modelId?.takeIf { it.isNotBlank() }
            ?: (values[effectiveModelOptionId] as? String)?.takeIf { id ->
                id.isNotBlank() && (models.isEmpty() || models.any { it.id == id })
            }

    fun selectedModelOptionId(modelId: String?, values: Map<String, Any> = emptyMap()): String? =
        chosenModelId(modelId, values) ?: defaultModelId?.takeIf { id -> models.any { it.id == id } }

    fun resolvedModelId(modelId: String?, values: Map<String, Any> = emptyMap()): String? =
        chosenModelId(modelId, values)?.takeIf { !it.equals("default", ignoreCase = true) }
            ?: defaultModelId?.takeIf { !it.equals("default", ignoreCase = true) }

    fun effortsFor(modelId: String?, values: Map<String, Any> = emptyMap()): List<String> =
        efforts[chosenModelId(modelId, values) ?: defaultModelId] ?: defaultEfforts

    fun chosenEffort(effort: String?, values: Map<String, Any> = emptyMap()): String? =
        effort?.takeIf { it.isNotBlank() }
            ?: (values[effectiveReasoningEffortConfigId] as? String)?.takeIf { it.isNotBlank() }

    fun resolvedEffort(modelId: String?, effort: String?, values: Map<String, Any> = emptyMap()): String? =
        chosenEffort(effort, values)?.takeIf { !it.equals("default", ignoreCase = true) }
            ?: defaultEffort?.takeIf {
                !it.equals("default", ignoreCase = true) && it in effortsFor(resolvedModelId(modelId, values))
            }

    /** Same precedence as Web `resolvePermissionModeFace` and iOS `CreateLogic.permissionMode`. */
    fun permissionMode(modeId: String?, values: Map<String, Any> = emptyMap()): ResolvedPermissionMode? {
        if (permissionOption != null && permissionOption.options.isNotEmpty()) {
            fun valid(candidate: Any?) = (candidate as? String)?.takeIf { id -> permissionOption.options.any { it.id == id } }
            val resolved = valid(values[permissionOption.id]) ?: valid(builtinDefaultModeId()) ?: valid(permissionOption.currentValue)
            return ResolvedPermissionMode(permissionOption.options, resolved, permissionOption.id)
        }
        val legacy = legacyModes ?: modes
        if (legacy.isNotEmpty()) {
            fun valid(candidate: Any?) = (candidate as? String)?.takeIf { id -> legacy.any { it.id == id } }
            val resolved = valid(modeId)
                ?: modeOption?.let { valid(values[it.id]) }
                ?: valid(builtinDefaultModeId())
                ?: valid(modeOption?.currentValue)
            return ResolvedPermissionMode(legacy, resolved, null)
        }
        if (modeOption != null && modeOption.options.isNotEmpty()) {
            fun valid(candidate: Any?) = (candidate as? String)?.takeIf { id -> modeOption.options.any { it.id == id } }
            val resolved = valid(values[modeOption.id]) ?: valid(modeId) ?: valid(builtinDefaultModeId()) ?: valid(modeOption.currentValue)
            return ResolvedPermissionMode(modeOption.options, resolved, modeOption.id)
        }
        return null
    }

    /** Web's Plan switch: Lody's boolean `plan_mode`, or a collaboration mode with a `plan` value. */
    val planSwitch: CreationConfigOption? get() = switches.firstOrNull {
        (it.id == "plan_mode" && it.type == "boolean") ||
            ((it.id == "collaboration_mode" || it.category == "collaboration_mode") && it.type == "select" && "plan" in it.options)
    }

    /** Web's Fast switch: a boolean `fast-mode` / `fast` option. */
    val fastSwitch: CreationConfigOption? get() = switches.firstOrNull { it.id in setOf("fast-mode", "fast") && it.type == "boolean" }

    /** Whether [option] is on given the chosen values (else the agent's current value). */
    fun switchOn(option: CreationConfigOption, values: Map<String, Any>): Boolean {
        val value = values[option.id] ?: option.currentValue
        return value == true || value == "plan"
    }

    /** The value that turns [option] on or off (`plan` / `default` for a collaboration mode). */
    fun switchValue(option: CreationConfigOption, on: Boolean): Any = if (option.type == "boolean") on else if (on) "plan" else "default"

    /** Plan / Fast state for the chip and sheet; null when the agent offers no such switch. */
    fun planOn(values: Map<String, Any>): Boolean? = planSwitch?.let { switchOn(it, values) }
    fun fastOn(values: Map<String, Any>, modelId: String? = null): Boolean? = fastSwitch?.takeUnless { fastModes[modelId ?: defaultModelId] == false }?.let { switchOn(it, values) }

    /** The option id and value that set Plan / Fast; null when not offered. */
    fun planValue(on: Boolean): Pair<String, Any>? = planSwitch?.let { it.id to switchValue(it, on) }
    fun fastValue(on: Boolean, modelId: String? = null): Pair<String, Any>? = fastSwitch?.takeUnless { fastModes[modelId ?: defaultModelId] == false }?.let { it.id to switchValue(it, on) }
}
data class CreationOptions(val agents: List<CreationAgent>, val capabilities: List<CreationCapability>, val availability: String = "online", val onlineMachineIds: Set<String>? = null) {
    fun capability(agent: CreationAgent?): CreationCapability? {
        if (agent == null) return null
        return capabilities.firstOrNull { it.machineId == agent.machineId && it.agentConfigId == agent.id }
            ?: capabilities.firstOrNull { it.machineId == agent.machineId && it.agentConfigId == null && it.cliType == agent.cliType && it.agentType == agent.agentType }
    }

    /**
     * A running session's provider choices: the capability probed for its own Agent Config, as
     * web; sessions or runtimes without one fall back to the computer's agent type.
     */
    fun capability(machineId: String, cliType: String?, agentType: String?, agentConfigId: String? = null): CreationCapability? {
        if (agentConfigId != null) capabilities.firstOrNull { it.machineId == machineId && it.agentConfigId == agentConfigId }?.let { return it }
        val matching = capabilities.filter { it.machineId == machineId && it.cliType == cliType && it.agentType == agentType }
        return matching.firstOrNull { it.agentConfigId == null } ?: matching.firstOrNull()
    }
}
data class CreateRequest(
    val sessionId: String, val turnId: String, val projectId: String?, val machineId: String, val agentConfigId: String, val text: String,
    val branch: String?, val worktree: Boolean, val modelId: String?, val modeId: String?, val effort: String?,
    /** The Agent Role the session starts as; the runtime re-reads it and applies it or refuses. */
    val agentRoleId: String? = null,
    /** Option values the Role pins beyond model / mode / effort (strings or booleans). */
    val configOptionValues: Map<String, Any> = emptyMap(),
    val attachments: List<org.json.JSONObject> = emptyList(),
    /** The prompt as the composer showed it (references as their chips' labels); titles the chat and fills the local bubble. */
    val displayText: String? = null,
    /** The chips' ranges in [displayText]. */
    val displayReferences: List<MessageReference> = emptyList(),
    /** Root conversation of a shared-directory Tab; the runtime copies its directory context from meta. */
    val parentSessionId: String? = null,
    /** Explicit per-turn MCP server IDs (including empty list to disable all); null lets the runtime fall back to defaults. */
    val mcpServerIds: List<String>? = null,
    /** Display only: the picked attachments' previews, so the first bubble draws local pictures. */
    val previews: List<MessageAttachment> = emptyList(),
    /** Draft title for an attachment-only first turn, whose text is empty; the runtime refuses an empty title (iOS `session.newTitle`). */
    val title: String? = null,
    /** The selected agent's kind, carried so the outbox can send the first turn after creating. */
    val cliType: String? = null,
    val agentType: String? = null,
    /** The capability's reasoning-config id for the first turn (iOS `send.choice.reasoningEffortConfigId`). */
    val reasoningEffortConfigId: String? = null,
) {
    /** The title to show before the cloud session lands: the shown prompt, else the wire text, else the draft title. */
    val optimisticTitle: String
        get() = draftChatTitle(displayText?.takeIf { it.isNotEmpty() } ?: text, title.orEmpty())
}

/**
 * The created session's title, matching iOS `CreateDraftRecord.title` and the runtime's
 * `draftTitle`: the first non-empty line, at most 24 Unicode scalars, else [fallback].
 */
internal fun draftChatTitle(source: String, fallback: String): String {
    val line = source.trim().split('\n').firstOrNull { it.isNotEmpty() }?.trim().orEmpty()
    if (line.isEmpty()) return fallback
    if (line.codePointCount(0, line.length) <= 24) return line
    return line.substring(0, line.offsetByCodePoints(0, 24)) + "…"
}

/** What one machine target of an Agent Role pins (runtime listing; secrets never cross). */
data class RoleRunConfig(val modelId: String? = null, val modeId: String? = null, val options: Map<String, Any> = emptyMap())
data class AgentRoleTarget(val machineId: String, val agentConfigId: String, val state: String, val runConfig: RoleRunConfig = RoleRunConfig())
/** A workspace Agent Role readable by this user (web `AgentRole`); [emoji] defaults like web's. */
data class AgentRole(val id: String, val name: String, val emoji: String, val revision: Int, val targets: List<AgentRoleTarget>)
/** A new chat's run configuration on one computer: its agent and model / mode / reasoning / permission / Role. */
data class RunSelection(
    val agentId: String,
    val modelId: String? = null,
    val modeId: String? = null,
    val effort: String? = null,
    val permissionOptionId: String? = null,
    val permissionOptionValue: String? = null,
    val agentRoleId: String? = null,
)
/** Device-local last context selection (computer + project or chat-only) on the new-chat page. */
data class LastTargetPrefs(
    val chat: Boolean = false,
    val projectId: String? = null,
    val machineId: String? = null,
)
/**
 * One whole configuration a chat was started with (web `RecentRunConfigRecord`). A Role is not
 * interchangeable with the values it set, so [agentRoleId] is part of its identity.
 */
data class RecentRunConfig(val machineId: String, val selection: RunSelection, val agentRoleId: String? = null, val usedAt: Long = 0)
/** Device-local, per account + workspace: the last target, last selection on each computer, and recent configurations, newest first. */
data class RunConfigPrefs(
    val machines: Map<String, RunSelection> = emptyMap(),
    val recents: List<RecentRunConfig> = emptyList(),
    val lastTarget: LastTargetPrefs? = null,
)
/** [reason]: the runtime's refusal (`free_session_limit_reached`, …) when [state] is `rejected`. */
data class CreationReceipt(
    val sessionId: String,
    val state: String,
    val reason: String? = null,
    /** The server's session when the runtime returned it (iOS `result.session`). */
    val session: CatalogSession? = null,
)
