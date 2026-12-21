package app.lody.android.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.lody.android.create.ComposerRunConfigAction
import app.lody.android.runtime.*
import java.util.UUID

internal enum class RoleValidationError {
    NameRequired,
    NameTaken,
    AliasTaken,
    MachineRequired,
    AgentConfigRequired,
}

internal sealed interface RoleRunConfigIssue {
    data object CapabilitiesUnknown : RoleRunConfigIssue
    data class ModelUnsupported(val value: String) : RoleRunConfigIssue
    data class ModeUnsupported(val value: String) : RoleRunConfigIssue
    data class OptionUnsupported(val configId: String) : RoleRunConfigIssue
    data class OptionValueUnsupported(val configId: String, val value: String) : RoleRunConfigIssue
}

/**
 * Typed editability state for an Agent Role on Android so list, editor, and prompt
 * subpage share one ownership / limit / cache / write-lock invariant.
 */
internal sealed interface RoleEditAccess {
    data object Editable : RoleEditAccess
    data object Busy : RoleEditAccess
    data object Uncertain : RoleEditAccess
    sealed interface ReadOnly : RoleEditAccess {
        data object NotOwner : ReadOnly
        data object Cached : ReadOnly
        data object ExceedsLimits : ReadOnly
    }

    val isEditable: Boolean get() = this is Editable
    val isReadOnly: Boolean get() = this is ReadOnly

    companion object {
        fun of(base: RoleSetting?, userId: String, live: Boolean, busy: Boolean, uncertain: Boolean): RoleEditAccess = when {
            base != null && base.ownerUserId != userId -> ReadOnly.NotOwner
            base != null && (
                base.name.length > RoleEditorDraft.MAX_NAME_LENGTH ||
                    base.description.length > RoleEditorDraft.MAX_DESCRIPTION_LENGTH ||
                    base.promptPrefix.length > RoleEditorDraft.MAX_PROMPT_LENGTH
                ) -> ReadOnly.ExceedsLimits
            base != null && !live -> ReadOnly.Cached
            uncertain -> Uncertain
            busy -> Busy
            else -> Editable
        }
    }
}

internal data class RoleTargetDraft(
    val machineId: String,
    val machineName: String,
    val agentConfigId: String,
    val agentName: String,
    val cliType: String? = null,
    val agentType: String? = null,
    val state: RoleTargetState = RoleTargetState.Configured,
    val alias: String = "",
    val modelId: String? = null,
    val modeId: String? = null,
    val configOptionValues: Map<String, Any> = emptyMap(),
) {
    companion object {
        fun fromAgent(
            agent: RoleAgent,
            alias: String = "",
            modelId: String? = null,
            modeId: String? = null,
            configOptionValues: Map<String, Any> = emptyMap(),
        ): RoleTargetDraft = RoleTargetDraft(
            machineId = agent.machineId,
            machineName = agent.machineName,
            agentConfigId = agent.id,
            agentName = agent.name,
            cliType = agent.cliType,
            agentType = agent.agentType,
            state = RoleTargetState.Configured,
            alias = alias,
            modelId = modelId,
            modeId = modeId,
            configOptionValues = configOptionValues,
        )
    }
}

internal data class RoleMachineOption(
    val id: String,
    val name: String,
    val online: Boolean?,
)

/**
 * Authoring state & pure rules for Settings › Agent Roles (1:1 parity with Web `lib/agent-role-form.ts`
 * and iOS `AgentRoleDraft.swift`).
 *
 * Invariants that types cannot enforce:
 * - ACP-probed (`registry`/`custom`) agents with a `category == "model"` option store their pinned
 *   model in `configOptionValues[cap.effectiveModelOptionId]` (with `modelId == null`).
 * - Reasoning effort is stored in `configOptionValues[cap.effectiveReasoningEffortConfigId]`,
 *   clearing sibling effort aliases on write.
 * - Sensitive keys ([isSensitiveOptionKey]) are stripped on both decode and encode.
 * - Single-target Roles drop `alias` when serialized for save or provisional display.
 */
internal class RoleEditorDraft(
    val base: RoleSetting?,
    snapshot: RoleSettingsSnapshot,
    defaultMachineId: String? = null,
) {
    val id: String = base?.id ?: UUID.randomUUID().toString().lowercase()
    val agents: List<RoleAgent> = snapshot.agents
    val capabilities: List<CreationCapability> = snapshot.capabilities
    val onlineMachineIds: Set<String>? = snapshot.onlineMachineIds
    val accessibleRoles: List<RoleSetting> = snapshot.roles

    var name by mutableStateOf(base?.name.orEmpty())
    var description by mutableStateOf(base?.description.orEmpty())
    var promptPrefix by mutableStateOf(base?.promptPrefix.orEmpty())
    var emoji by mutableStateOf(base?.emoji ?: DEFAULT_ROLE_EMOJI)
    var shared by mutableStateOf(base?.shared == true)
    var targets by mutableStateOf<List<RoleTargetDraft>>(emptyList())

    init {
        if (base != null) {
            targets = base.targets.map { t ->
                val agent = agents.firstOrNull { it.machineId == t.machineId && it.id == t.agentConfigId }
                RoleTargetDraft(
                    machineId = t.machineId,
                    machineName = t.machineName,
                    agentConfigId = t.agentConfigId,
                    agentName = t.agentName,
                    cliType = agent?.cliType,
                    agentType = agent?.agentType,
                    state = t.state,
                    alias = t.alias.orEmpty(),
                    modelId = t.runConfig.modelId,
                    modeId = t.runConfig.modeId,
                    configOptionValues = t.runConfig.options.filterKeys { !isSensitiveOptionKey(it) },
                )
            }
        } else {
            initialAgent(agents, onlineMachineIds, defaultMachineId)?.let { initial ->
                targets = listOf(applyDefaults(RoleTargetDraft.fromAgent(initial), capabilities))
            }
        }
    }

    val availableMachines: List<RoleMachineOption>
        get() = agents.distinctBy { it.machineId }
            .map { RoleMachineOption(it.machineId, it.machineName, onlineMachineIds?.contains(it.machineId)) }
            .sortedWith(compareByDescending<RoleMachineOption> { it.online == true }.thenBy { it.name.lowercase() })

    val addableMachines: List<RoleMachineOption>
        get() {
            val used = targets.map { it.machineId }.toSet()
            return availableMachines.filter { it.id !in used }
        }

    fun agentsOn(machineId: String): List<RoleAgent> = agents.filter { it.machineId == machineId }

    fun isOnline(machineId: String): Boolean? = onlineMachineIds?.contains(machineId)

    fun capabilityFor(target: RoleTargetDraft): CreationCapability? = capabilityFor(target, capabilities)

    fun issuesFor(target: RoleTargetDraft): List<RoleRunConfigIssue> = issuesFor(target, capabilityFor(target))

    fun mentionSlugFor(target: RoleTargetDraft): String =
        mentionSlug(name, target.alias, target.machineName, multiTarget = targets.size > 1)

    private inline fun updateTarget(machineId: String, transform: (RoleTargetDraft) -> RoleTargetDraft) {
        targets = targets.map { current -> if (current.machineId == machineId) transform(current) else current }
    }

    fun addMachine(machineId: String) {
        if (targets.any { it.machineId == machineId }) return
        val machineAgents = agentsOn(machineId)
        val fallback = machineAgents.firstOrNull() ?: return
        val source = targets.firstOrNull { it.agentConfigId.isNotBlank() }
        val draftTarget = source?.let { src ->
            val same = machineAgents.filter { candidate ->
                if (src.cliType == "custom") {
                    candidate.cliType == "custom" && candidate.name == src.agentName
                } else {
                    candidate.cliType == src.cliType && candidate.agentType == src.agentType
                }
            }
            val matched = same.firstOrNull { it.name == src.agentName } ?: same.firstOrNull()
            matched?.let {
                RoleTargetDraft.fromAgent(
                    agent = it,
                    modelId = src.modelId,
                    modeId = src.modeId,
                    configOptionValues = src.configOptionValues,
                )
            }
        } ?: RoleTargetDraft.fromAgent(fallback)
        targets = targets + applyDefaults(draftTarget, capabilities)
    }

    fun removeMachine(machineId: String) {
        if (targets.size <= 1) return
        targets = targets.filterNot { it.machineId == machineId }
    }

    fun switchMachine(fromMachineId: String, toMachineId: String) {
        if (fromMachineId == toMachineId || targets.any { it.machineId == toMachineId }) return
        val nextAgent = agentsOn(toMachineId).firstOrNull() ?: return
        updateTarget(fromMachineId) { current ->
            applyDefaults(RoleTargetDraft.fromAgent(nextAgent, alias = current.alias), capabilities)
        }
    }

    fun selectAgent(agent: RoleAgent, machineId: String) {
        updateTarget(machineId) { current ->
            if (current.agentConfigId == agent.id && current.machineId == agent.machineId) {
                current
            } else {
                applyDefaults(RoleTargetDraft.fromAgent(agent, alias = current.alias), capabilities)
            }
        }
    }

    /** Unified handler for every [ComposerRunConfigAction] emitted by the shared run-config sheet. */
    fun apply(action: ComposerRunConfigAction, machineId: String) {
        when (action) {
            is ComposerRunConfigAction.PickRole -> Unit
            is ComposerRunConfigAction.PickAgent -> {
                agentsOn(machineId).firstOrNull { it.id == action.agentId }?.let { selectAgent(it, machineId) }
            }

            is ComposerRunConfigAction.PickModel -> selectModel(action.modelId, machineId)
            is ComposerRunConfigAction.PickEffort -> selectEffort(action.effort, machineId)
            is ComposerRunConfigAction.PickMode -> selectPermission(action.modeId, machineId)
            is ComposerRunConfigAction.TogglePlan -> setPlan(action.on, machineId)
            is ComposerRunConfigAction.ToggleFast -> setFastToggle(action.on, machineId)
            is ComposerRunConfigAction.PickOption -> setConfigOption(action.optionId, action.value, machineId)
            is ComposerRunConfigAction.ToggleOption -> setConfigOption(action.optionId, action.on, machineId)
            ComposerRunConfigAction.RefreshAgent -> Unit
        }
    }

    fun selectModel(modelId: String, machineId: String) {
        updateTarget(machineId) { current ->
            val cap = capabilityFor(current)
            val nextOptions = current.configOptionValues.toMutableMap()
            val acpModelOpt = cap?.acpModelOptionId
            val nextModelId = if (acpModelOpt != null) {
                nextOptions[acpModelOpt] = modelId
                null
            } else {
                modelId
            }
            if (cap != null) {
                val allowedEfforts = cap.effortsFor(modelId, nextOptions)
                val effortKey = cap.effectiveReasoningEffortConfigId
                val curEffort = nextOptions[effortKey] as? String
                if (curEffort != null && (allowedEfforts.isEmpty() || curEffort !in allowedEfforts)) {
                    nextOptions.remove(effortKey)
                }
                if (cap.fastModes[modelId] == false) {
                    FAST_OPTION_IDS.forEach { nextOptions.remove(it) }
                }
            }
            applyDefaults(current.copy(modelId = nextModelId, configOptionValues = nextOptions), capabilities)
        }
    }

    fun selectEffort(effort: String, machineId: String) {
        updateTarget(machineId) { current ->
            val cap = capabilityFor(current) ?: return@updateTarget current
            val effortKey = cap.effectiveReasoningEffortConfigId
            val nextOptions = current.configOptionValues.toMutableMap()
            cap.effortOptionKeys.filter { it != effortKey }.forEach { nextOptions.remove(it) }
            nextOptions[effortKey] = effort
            current.copy(configOptionValues = nextOptions)
        }
    }

    fun selectPermission(value: String, machineId: String) {
        updateTarget(machineId) { current ->
            val cap = capabilityFor(current) ?: return@updateTarget current
            val perm = cap.permissionMode(current.modeId, current.configOptionValues) ?: return@updateTarget current
            if (perm.configId != null) {
                val nextOptions = current.configOptionValues.toMutableMap().apply { put(perm.configId, value) }
                current.copy(modeId = if (cap.isAcp) null else current.modeId, configOptionValues = nextOptions)
            } else {
                current.copy(modeId = value)
            }
        }
    }

    fun setFastToggle(enabled: Boolean, machineId: String) {
        updateTarget(machineId) { current ->
            val cap = capabilityFor(current) ?: return@updateTarget current
            val activeModel = pinnedModelId(current, cap)
            val pair = cap.fastValue(enabled, activeModel) ?: return@updateTarget current
            current.copy(configOptionValues = current.configOptionValues + pair)
        }
    }

    fun setPlan(enabled: Boolean, machineId: String) {
        updateTarget(machineId) { current ->
            val cap = capabilityFor(current) ?: return@updateTarget current
            val pair = cap.planValue(enabled) ?: return@updateTarget current
            current.copy(configOptionValues = current.configOptionValues + pair)
        }
    }

    fun setConfigOption(optionId: String, value: Any, machineId: String) {
        updateTarget(machineId) { current ->
            current.copy(configOptionValues = current.configOptionValues + (optionId to value))
        }
    }

    fun setAlias(alias: String, machineId: String) {
        updateTarget(machineId) { it.copy(alias = alias) }
    }

    private fun externalTakenSlugs(): Set<String> = buildSet {
        accessibleRoles.filter { it.id != id }.forEach { role ->
            add(normalizeMentionSlug(role.name))
            role.targets.forEach { t ->
                t.alias?.takeIf { it.isNotBlank() }?.let { a ->
                    normalizeMentionSlug(a).takeIf { it.isNotEmpty() }?.let(::add)
                }
            }
        }
    }

    /** Machine IDs whose custom alias collides with another Role, this Role's name, or a sibling target. */
    fun collidingAliasMachineIds(): Set<String> {
        if (targets.size <= 1) return emptySet()
        val external = externalTakenSlugs()
        val nameSlug = normalizeMentionSlug(name)
        val bySlug = mutableMapOf<String, MutableList<String>>()
        val colliding = mutableSetOf<String>()
        for (target in targets) {
            val aliasSlug = normalizeMentionSlug(target.alias)
            if (aliasSlug.isEmpty()) continue
            if (aliasSlug in external || (nameSlug.isNotEmpty() && aliasSlug == nameSlug)) {
                colliding.add(target.machineId)
            }
            bySlug.getOrPut(aliasSlug) { mutableListOf() }.add(target.machineId)
        }
        bySlug.values.filter { it.size > 1 }.forEach { colliding.addAll(it) }
        return colliding
    }

    fun validationErrors(): Set<RoleValidationError> {
        val errors = mutableSetOf<RoleValidationError>()
        val external = externalTakenSlugs()
        val slug = normalizeMentionSlug(name)
        when {
            slug.isEmpty() -> errors.add(RoleValidationError.NameRequired)
            slug in external -> errors.add(RoleValidationError.NameTaken)
        }
        if (collidingAliasMachineIds().isNotEmpty()) errors.add(RoleValidationError.AliasTaken)
        if (targets.isEmpty()) errors.add(RoleValidationError.MachineRequired)
        if (targets.any { it.agentConfigId.isBlank() }) errors.add(RoleValidationError.AgentConfigRequired)
        return errors
    }

    val isValid: Boolean get() = validationErrors().isEmpty()

    private fun normalizedAlias(target: RoleTargetDraft): String? =
        if (targets.size > 1) target.alias.trim().takeIf { it.isNotEmpty() } else null

    private fun encodedRunConfig(target: RoleTargetDraft): RoleRunConfig = RoleRunConfig(
        modelId = target.modelId?.takeIf { it.isNotBlank() },
        modeId = target.modeId?.takeIf { it.isNotBlank() },
        options = target.configOptionValues.filterKeys { !isSensitiveOptionKey(it) },
    )

    fun buildSaveFields(): RoleFields = RoleFields(
        name = name,
        description = description,
        promptPrefix = promptPrefix,
        shared = shared,
        emoji = emoji,
    )

    fun buildSaveTargets(): List<RoleTargetDraftInput> = targets.map { target ->
        RoleTargetDraftInput(
            machineId = target.machineId,
            agentConfigId = target.agentConfigId,
            alias = normalizedAlias(target),
            runConfig = encodedRunConfig(target),
        )
    }

    fun provisionalRole(userId: String): RoleSetting = RoleSetting(
        id = id,
        ownerUserId = base?.ownerUserId ?: userId,
        shared = shared,
        name = name.trim(),
        description = description,
        promptPrefix = promptPrefix.trim(),
        emoji = emoji,
        revision = base?.revision ?: 0,
        targets = targets.map { t ->
            RoleSettingTarget(
                machineId = t.machineId,
                agentConfigId = t.agentConfigId,
                machineName = t.machineName,
                agentName = t.agentName,
                state = t.state,
                alias = normalizedAlias(t),
                runConfig = encodedRunConfig(t),
            )
        },
    )

    fun buildSaveAction(userId: String): Pair<RoleSettingsAction.Save, RoleSetting> =
        RoleSettingsAction.Save(
            id = id,
            base = base,
            fields = buildSaveFields(),
            targets = buildSaveTargets(),
        ) to provisionalRole(userId)

    companion object {
        const val DEFAULT_ROLE_EMOJI = "🪼"
        const val MAX_NAME_LENGTH = 60
        const val MAX_DESCRIPTION_LENGTH = 140
        const val MAX_PROMPT_LENGTH = 32000
        private val FAST_OPTION_IDS = setOf("fast-mode", "fast")
        val FULL_ACCESS_MODES = setOf("agent-full-access", "danger-full-access", "bypasspermissions", "yolo", "always-approve")

        private fun initialAgent(
            agents: List<RoleAgent>,
            onlineMachineIds: Set<String>?,
            defaultMachineId: String?,
        ): RoleAgent? {
            if (defaultMachineId != null) {
                agents.firstOrNull { it.machineId == defaultMachineId }?.let { return it }
            }
            if (onlineMachineIds != null) {
                agents.firstOrNull { it.machineId in onlineMachineIds }?.let { return it }
            }
            return agents.firstOrNull()
        }

        fun pinnedModelId(target: RoleTargetDraft, capability: CreationCapability?): String? {
            val acpOpt = capability?.acpModelOptionId
            return if (acpOpt != null) {
                (target.configOptionValues[acpOpt] as? String)?.takeIf { it.isNotBlank() }
            } else {
                target.modelId?.takeIf { it.isNotBlank() }
            }
        }

        fun isSensitiveOptionKey(key: String): Boolean {
            val lower = key.lowercase()
            val substrings = listOf(
                "api_key", "api-key", "apikey", "auth", "bearer", "credential",
                "password", "passwd", "secret", "token", "cookie", "session_id", "session-id", "sessionid", "private",
            )
            if (substrings.any { it in lower }) return true
            return lower.split(Regex("[^a-z0-9]+")).any { it == "key" }
        }

        fun normalizeMentionSlug(value: String): String {
            var trimmed = value.trim().trimStart('@')
            trimmed = trimmed.filter { !Character.isISOControl(it) }
            val collapsed = trimmed
                .replace(Regex("\\s+"), "-")
                .replace(Regex("-{2,}"), "-")
                .trim('-')
            return if (collapsed.codePointCount(0, collapsed.length) <= 40) {
                collapsed
            } else {
                collapsed.substring(0, collapsed.offsetByCodePoints(0, 40))
            }
        }

        fun mentionSlug(roleName: String, alias: String, machineName: String, multiTarget: Boolean): String {
            if (!multiTarget) return normalizeMentionSlug(roleName)
            val cleanAlias = alias.trim()
            if (cleanAlias.isNotEmpty()) {
                val slug = normalizeMentionSlug(cleanAlias)
                if (slug.isNotEmpty()) return slug
            }
            val combined = normalizeMentionSlug("${roleName.trim()} $machineName")
            return combined.ifEmpty { normalizeMentionSlug(roleName) }
        }

        /** Capitalizes an effort label; known ids are localized before this through [RunConfigLabels.effort]. */
        fun formatEffortLabel(id: String): String =
            if (id == "xhigh") "X-High" else id.replaceFirstChar { it.uppercaseChar() }

        fun capabilityFor(target: RoleTargetDraft, capabilities: List<CreationCapability>): CreationCapability? =
            capabilityFor(target.machineId, target.agentConfigId, target.cliType, target.agentType, capabilities)

        fun capabilityFor(
            target: RoleSettingTarget,
            agents: List<RoleAgent>,
            capabilities: List<CreationCapability>,
        ): CreationCapability? {
            val agent = agents.firstOrNull { it.machineId == target.machineId && it.id == target.agentConfigId }
            return capabilityFor(target.machineId, target.agentConfigId, agent?.cliType, agent?.agentType, capabilities)
        }

        private fun capabilityFor(
            machineId: String,
            agentConfigId: String,
            cliType: String?,
            agentType: String?,
            capabilities: List<CreationCapability>,
        ): CreationCapability? {
            capabilities.firstOrNull { it.machineId == machineId && it.agentConfigId == agentConfigId }
                ?.let { return it }
            if (cliType == null || agentType == null) return null
            return capabilities.firstOrNull {
                it.machineId == machineId && it.agentConfigId == null && it.cliType == cliType && it.agentType == agentType
            }
        }

        fun applyDefaults(target: RoleTargetDraft, capabilities: List<CreationCapability>): RoleTargetDraft {
            val cap = capabilityFor(target, capabilities) ?: return target
            val options = target.configOptionValues.toMutableMap()
            var modelId = target.modelId
            var modeId = target.modeId

            // 1. Model default
            val defaultModel = cap.defaultModelId?.takeIf { id -> cap.models.any { it.id == id } }
                ?: cap.models.firstOrNull()?.id
            val acpModelOpt = cap.acpModelOptionId
            val effectiveModel: String?
            if (acpModelOpt != null) {
                val cur = options[acpModelOpt] as? String
                if (!cur.isNullOrBlank()) {
                    effectiveModel = cur
                } else if (defaultModel != null) {
                    options[acpModelOpt] = defaultModel
                    effectiveModel = defaultModel
                } else {
                    effectiveModel = null
                }
            } else if (!modelId.isNullOrBlank()) {
                effectiveModel = modelId
            } else if (defaultModel != null) {
                modelId = defaultModel
                effectiveModel = defaultModel
            } else {
                effectiveModel = null
            }

            // 2. Mode / Permission default
            val perm = cap.permissionMode(modeId, options)
            if (perm != null) {
                if (perm.configId != null) {
                    if (options[perm.configId] == null) {
                        val def = perm.value ?: perm.options.firstOrNull()?.id
                        if (def != null) options[perm.configId] = def
                    }
                } else if (modeId.isNullOrBlank()) {
                    modeId = perm.value ?: perm.options.firstOrNull()?.id
                }
            }

            // 3. Effort default
            val efforts = cap.effortsFor(effectiveModel, options)
            if (efforts.isNotEmpty()) {
                val effortKey = cap.effectiveReasoningEffortConfigId
                val hasPinned = cap.effortOptionKeys.any { options[it] != null }
                if (!hasPinned) {
                    options[effortKey] = cap.defaultEffortFor(effectiveModel, options) ?: efforts.first()
                }
            }

            // 4. Plan / Fast / Extra defaults
            cap.planSwitch?.let { planOpt ->
                if (options[planOpt.id] == null) {
                    options[planOpt.id] = cap.switchValue(planOpt, cap.planOn(options) == true)
                }
            }
            cap.fastSwitch?.takeUnless { cap.fastModes[effectiveModel ?: cap.defaultModelId] == false }?.let { fastOpt ->
                if (options[fastOpt.id] == null) {
                    options[fastOpt.id] = cap.switchValue(fastOpt, cap.fastOn(options, effectiveModel) == true)
                }
            }
            cap.extraSelectOptions.forEach { opt ->
                if (!isSensitiveOptionKey(opt.id) && options[opt.id] == null) {
                    val def = opt.currentValue?.takeIf { id -> opt.options.any { it.id == id } } ?: opt.options.firstOrNull()?.id
                    if (def != null) options[opt.id] = def
                }
            }
            cap.extraBooleanSwitches.forEach { opt ->
                if (!isSensitiveOptionKey(opt.id) && options[opt.id] == null) {
                    options[opt.id] = (opt.currentValue as? Boolean) ?: false
                }
            }

            return target.copy(modelId = modelId, modeId = modeId, configOptionValues = options)
        }

        fun issuesFor(target: RoleTargetDraft, capability: CreationCapability?): List<RoleRunConfigIssue> {
            val hasSelection = !target.modelId.isNullOrBlank() || !target.modeId.isNullOrBlank() || target.configOptionValues.isNotEmpty()
            val selectedModel = pinnedModelId(target, capability)
            if (capability == null || !capability.hasAnyRunConfig(selectedModel, target.configOptionValues)) {
                return if (hasSelection) listOf(RoleRunConfigIssue.CapabilitiesUnknown) else emptyList()
            }

            val issues = mutableListOf<RoleRunConfigIssue>()
            if (!target.modelId.isNullOrBlank() && capability.models.none { it.id == target.modelId }) {
                issues.add(RoleRunConfigIssue.ModelUnsupported(target.modelId))
            }
            val perm = capability.permissionMode(target.modeId, target.configOptionValues)
            if (!target.modeId.isNullOrBlank() && perm?.options?.none { it.id == target.modeId } != false) {
                issues.add(RoleRunConfigIssue.ModeUnsupported(target.modeId))
            }

            val modelOptId = capability.acpModelOptionId
            val effortKey = capability.effectiveReasoningEffortConfigId
            val efforts = capability.effortsFor(selectedModel, target.configOptionValues)
            val fastAllowed = capability.fastModes[selectedModel ?: capability.defaultModelId] != false

            for ((key, value) in target.configOptionValues.toSortedMap()) {
                when {
                    key == modelOptId -> {
                        if (value is String && capability.models.none { it.id == value }) {
                            issues.add(RoleRunConfigIssue.ModelUnsupported(value))
                        }
                    }

                    key == effortKey -> {
                        if (value is String) {
                            when {
                                efforts.isEmpty() -> issues.add(RoleRunConfigIssue.OptionUnsupported(key))
                                value !in efforts -> issues.add(RoleRunConfigIssue.OptionValueUnsupported(key, value))
                            }
                        }
                    }

                    key in FAST_OPTION_IDS && !fastAllowed -> issues.add(RoleRunConfigIssue.OptionUnsupported(key))

                    capability.fastSwitch?.id == key -> {
                        if (value !is Boolean) issues.add(RoleRunConfigIssue.OptionValueUnsupported(key, value.toString()))
                    }

                    capability.planSwitch?.id == key -> {
                        val isBool = capability.planSwitch?.type == "boolean"
                        if (isBool && value !is Boolean) {
                            issues.add(RoleRunConfigIssue.OptionValueUnsupported(key, value.toString()))
                        } else if (!isBool && (value !is String || value !in setOf("plan", "default"))) {
                            issues.add(RoleRunConfigIssue.OptionValueUnsupported(key, value.toString()))
                        }
                    }

                    perm?.configId == key -> {
                        if (value is String && perm.options.none { it.id == value }) {
                            issues.add(RoleRunConfigIssue.OptionValueUnsupported(key, value))
                        }
                    }

                    else -> {
                        val selectOpt = capability.extraSelectOptions.firstOrNull { it.id == key }
                        val boolOpt = capability.extraBooleanSwitches.firstOrNull { it.id == key }
                        when {
                            selectOpt != null -> {
                                if (value !is String || selectOpt.options.none { it.id == value }) {
                                    issues.add(RoleRunConfigIssue.OptionValueUnsupported(key, value.toString()))
                                }
                            }

                            boolOpt != null -> {
                                if (value !is Boolean) {
                                    issues.add(RoleRunConfigIssue.OptionValueUnsupported(key, value.toString()))
                                }
                            }

                            else -> issues.add(RoleRunConfigIssue.OptionUnsupported(key))
                        }
                    }
                }
            }
            return issues
        }

        fun runConfigSummary(
            modelId: String?,
            modeId: String?,
            configOptionValues: Map<String, Any>,
            capability: CreationCapability?,
            labels: RunConfigLabels = RunConfigLabels.Verbatim,
        ): List<String> {
            val parts = mutableListOf<String>()
            val resolvedModelId = modelId?.takeIf { it.isNotBlank() }
                ?: capability?.modelOptionId?.let { (configOptionValues[it] as? String)?.takeIf { s -> s.isNotBlank() } }
            if (resolvedModelId != null) {
                parts.add(capability?.models?.firstOrNull { it.id == resolvedModelId }?.name ?: resolvedModelId)
            }
            val effortKeys = (capability?.effortOptionKeys ?: reasoningEffortOptionKeys()).toSet()
            val sorted = configOptionValues.toSortedMap()
            for ((key, value) in sorted) {
                if (key in effortKeys && value is String && value.isNotBlank() && !value.equals("default", ignoreCase = true)) {
                    parts.add(formatEffortLabel(capability?.effortLabel(value, labels) ?: labels.effort(value)))
                }
            }
            if (!modeId.isNullOrBlank()) {
                val modes = capability?.legacyModes ?: capability?.modes.orEmpty()
                parts.add(labels.mode(capability, modeId, modes.firstOrNull { it.id == modeId }?.name ?: modeId))
            }
            val modelOptId = capability?.modelOptionId
            for ((key, value) in sorted) {
                if (key in effortKeys || key == modelOptId || key == "model") continue
                when (value) {
                    is Boolean -> if (value) {
                        val sw = capability?.switches?.firstOrNull { it.id == key }
                        parts.add(sw?.let { labels.title(capability, it) }?.takeIf { it.isNotBlank() } ?: key)
                    }

                    is String -> if (value.isNotBlank() && value != "off" && value != "default") {
                        val select = listOfNotNull(capability?.permissionOption, capability?.modeOption)
                            .plus(capability?.extraSelectOptions.orEmpty())
                            .firstOrNull { it.id == key }
                        val name = select?.options?.firstOrNull { it.id == value }?.name ?: value
                        parts.add(
                            when {
                                select == null -> labels.value(key, value, value, capability?.cliType, capability?.agentType)
                                select === capability?.permissionOption || select === capability?.modeOption -> labels.mode(capability, value, name)
                                else -> labels.value(capability, select, value, name)
                            },
                        )
                    }
                }
            }
            return parts
        }
    }
}
