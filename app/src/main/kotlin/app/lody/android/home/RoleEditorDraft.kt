package app.lody.android.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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

internal data class RoleTargetDraft(
    val machineId: String,
    val machineName: String,
    val agentConfigId: String,
    val agentName: String,
    val cliType: String? = null,
    val agentType: String? = null,
    val state: String = "configured",
    val alias: String = "",
    val modelId: String? = null,
    val modeId: String? = null,
    val configOptionValues: Map<String, Any> = emptyMap(),
    val moreOptionsExpanded: Boolean = false,
)

internal data class RoleTargetSelectors(
    val capability: CreationCapability?,
    val capabilitiesUnavailable: Boolean,
    val models: List<CreationChoice>,
    val selectedModelId: String?,
    val modelConfigOptionId: String?,
    val efforts: List<CreationChoice>,
    val selectedEffort: String?,
    val effortConfigId: String?,
    val permission: PermissionControl?,
    val fast: FastControl?,
    val plan: PlanControl?,
    val extraSelects: List<ExtraSelect>,
    val extraBooleans: List<ExtraBoolean>,
) {
    data class PermissionControl(
        val label: String?,
        val options: List<CreationChoice>,
        val selectedId: String?,
        val configId: String?,
    )

    data class FastControl(
        val configId: String,
        val label: String?,
        val isToggle: Boolean,
        val options: List<CreationChoice>,
        val enabled: Boolean,
        val selectedTier: String?,
    )

    data class PlanControl(
        val configId: String,
        val isBoolean: Boolean,
        val enabled: Boolean,
    )

    data class ExtraSelect(
        val option: CreationSelectOption,
        val selectedId: String?,
    )

    data class ExtraBoolean(
        val option: CreationConfigOption,
        val enabled: Boolean,
    )

    val extraCount: Int get() = extraSelects.size + extraBooleans.size
}

internal data class RoleMachineOption(
    val id: String,
    val name: String,
    val online: Boolean?,
)

/**
 * Authoring state & pure rules for Settings › Agent Roles (1:1 parity with Web `lib/agent-role-form.ts`
 * and iOS `AgentRoleDraft.swift`).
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
    var expandedMachineId by mutableStateOf<String?>(null)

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
            expandedMachineId = targets.firstOrNull()?.machineId
        } else {
            val initial = initialAgent(agents, onlineMachineIds, defaultMachineId)
            if (initial != null) {
                val seeded = applyDefaults(
                    RoleTargetDraft(
                        machineId = initial.machineId,
                        machineName = initial.machineName,
                        agentConfigId = initial.id,
                        agentName = initial.name,
                        cliType = initial.cliType,
                        agentType = initial.agentType,
                    ),
                    capabilities,
                )
                targets = listOf(seeded)
                expandedMachineId = seeded.machineId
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

    fun selectorsFor(target: RoleTargetDraft): RoleTargetSelectors = selectorsFor(target, capabilityFor(target))

    fun issuesFor(target: RoleTargetDraft): List<RoleRunConfigIssue> = issuesFor(target, capabilityFor(target))

    fun mentionSlugFor(target: RoleTargetDraft): String =
        mentionSlug(name, target.alias, target.machineName, multiTarget = targets.size > 1)

    fun runConfigSummaryFor(target: RoleTargetDraft): List<String> =
        runConfigSummary(target.modelId, target.modeId, target.configOptionValues, capabilityFor(target))

    fun addMachine(machineId: String) {
        if (targets.any { it.machineId == machineId }) return
        val machineAgents = agentsOn(machineId)
        if (machineAgents.isEmpty()) return
        val source = targets.firstOrNull { it.agentConfigId.isNotBlank() }
        val matched = if (source != null) {
            val same = machineAgents.filter { candidate ->
                if (source.cliType == "custom") {
                    candidate.cliType == "custom" && candidate.name == source.agentName
                } else {
                    candidate.cliType == source.cliType && candidate.agentType == source.agentType
                }
            }
            same.firstOrNull { it.name == source.agentName } ?: same.firstOrNull()
        } else {
            null
        }
        val added = if (matched != null && source != null) {
            applyDefaults(
                RoleTargetDraft(
                    machineId = matched.machineId,
                    machineName = matched.machineName,
                    agentConfigId = matched.id,
                    agentName = matched.name,
                    cliType = matched.cliType,
                    agentType = matched.agentType,
                    modelId = source.modelId,
                    modeId = source.modeId,
                    configOptionValues = source.configOptionValues,
                ),
                capabilities,
            )
        } else {
            val first = machineAgents.first()
            applyDefaults(
                RoleTargetDraft(
                    machineId = first.machineId,
                    machineName = first.machineName,
                    agentConfigId = first.id,
                    agentName = first.name,
                    cliType = first.cliType,
                    agentType = first.agentType,
                ),
                capabilities,
            )
        }
        targets = targets + added
        expandedMachineId = added.machineId
    }

    fun removeMachine(machineId: String) {
        if (targets.size <= 1) return
        targets = targets.filterNot { it.machineId == machineId }
        if (expandedMachineId == machineId) expandedMachineId = targets.firstOrNull()?.machineId
    }

    fun switchMachine(fromMachineId: String, toMachineId: String) {
        if (fromMachineId == toMachineId || targets.any { it.machineId == toMachineId }) return
        val nextAgent = agentsOn(toMachineId).firstOrNull() ?: return
        targets = targets.map { current ->
            if (current.machineId != fromMachineId) {
                current
            } else {
                applyDefaults(
                    RoleTargetDraft(
                        machineId = nextAgent.machineId,
                        machineName = nextAgent.machineName,
                        agentConfigId = nextAgent.id,
                        agentName = nextAgent.name,
                        cliType = nextAgent.cliType,
                        agentType = nextAgent.agentType,
                        alias = current.alias,
                    ),
                    capabilities,
                )
            }
        }
        if (expandedMachineId == fromMachineId) expandedMachineId = toMachineId
    }

    fun selectAgent(agent: RoleAgent, machineId: String) {
        targets = targets.map { current ->
            if (current.machineId != machineId || (current.agentConfigId == agent.id && current.machineId == agent.machineId)) {
                current
            } else {
                applyDefaults(
                    RoleTargetDraft(
                        machineId = agent.machineId,
                        machineName = agent.machineName,
                        agentConfigId = agent.id,
                        agentName = agent.name,
                        cliType = agent.cliType,
                        agentType = agent.agentType,
                        alias = current.alias,
                    ),
                    capabilities,
                )
            }
        }
    }

    fun selectModel(modelId: String, machineId: String) {
        targets = targets.map { current ->
            if (current.machineId != machineId) return@map current
            val outgoing = selectorsFor(current)
            val nextOptions = current.configOptionValues.toMutableMap()
            val nextModelId = if (outgoing.modelConfigOptionId != null) {
                nextOptions[outgoing.modelConfigOptionId] = modelId
                null
            } else {
                modelId
            }
            val cap = capabilityFor(current)
            if (cap != null) {
                val allowedEfforts = cap.effortsFor(modelId, nextOptions)
                val effortKey = outgoing.effortConfigId
                if (effortKey != null) {
                    val curEffort = nextOptions[effortKey] as? String
                    if (curEffort != null && (allowedEfforts.isEmpty() || curEffort !in allowedEfforts)) {
                        nextOptions.remove(effortKey)
                    }
                }
                if (cap.fastModes[modelId] == false) {
                    FAST_OPTION_IDS.forEach { nextOptions.remove(it) }
                }
            }
            applyDefaults(
                current.copy(modelId = nextModelId, configOptionValues = nextOptions),
                capabilities,
            )
        }
    }

    fun selectEffort(effort: String, machineId: String) {
        targets = targets.map { current ->
            if (current.machineId != machineId) return@map current
            val effortKey = selectorsFor(current).effortConfigId ?: return@map current
            val nextOptions = current.configOptionValues.toMutableMap()
            EFFORT_ALIAS_IDS.filter { it != effortKey }.forEach { nextOptions.remove(it) }
            nextOptions[effortKey] = effort
            current.copy(configOptionValues = nextOptions)
        }
    }

    fun selectPermission(value: String, machineId: String) {
        targets = targets.map { current ->
            if (current.machineId != machineId) return@map current
            val sel = selectorsFor(current)
            val perm = sel.permission ?: return@map current
            if (perm.configId != null) {
                val nextOptions = current.configOptionValues.toMutableMap().apply { put(perm.configId, value) }
                val isAcp = sel.capability?.cliType == "registry" || sel.capability?.cliType == "custom"
                current.copy(modeId = if (isAcp) null else current.modeId, configOptionValues = nextOptions)
            } else {
                current.copy(modeId = value)
            }
        }
    }

    fun setFastToggle(enabled: Boolean, machineId: String) {
        targets = targets.map { current ->
            if (current.machineId != machineId) return@map current
            val sel = selectorsFor(current)
            val fast = sel.fast ?: return@map current
            val isSelect = sel.capability?.extraSelectOptions?.any { it.id == fast.configId } == true
            val nextOptions = current.configOptionValues.toMutableMap().apply {
                put(fast.configId, if (isSelect) (if (enabled) "on" else "off") else enabled)
            }
            current.copy(configOptionValues = nextOptions)
        }
    }

    fun selectFastTier(tier: String, machineId: String) {
        targets = targets.map { current ->
            if (current.machineId != machineId) return@map current
            val fast = selectorsFor(current).fast ?: return@map current
            val nextOptions = current.configOptionValues.toMutableMap().apply { put(fast.configId, tier) }
            current.copy(configOptionValues = nextOptions)
        }
    }

    fun setPlan(enabled: Boolean, machineId: String) {
        targets = targets.map { current ->
            if (current.machineId != machineId) return@map current
            val plan = selectorsFor(current).plan ?: return@map current
            val nextOptions = current.configOptionValues.toMutableMap().apply {
                put(plan.configId, if (plan.isBoolean) enabled else if (enabled) "plan" else "default")
            }
            current.copy(configOptionValues = nextOptions)
        }
    }

    fun setConfigOption(optionId: String, value: Any, machineId: String) {
        targets = targets.map { current ->
            if (current.machineId != machineId) return@map current
            val nextOptions = current.configOptionValues.toMutableMap().apply { put(optionId, value) }
            current.copy(configOptionValues = nextOptions)
        }
    }

    fun setAlias(alias: String, machineId: String) {
        targets = targets.map { current ->
            if (current.machineId != machineId) current else current.copy(alias = alias)
        }
    }

    fun toggleMoreOptions(machineId: String) {
        targets = targets.map { current ->
            if (current.machineId != machineId) current else current.copy(moreOptionsExpanded = !current.moreOptionsExpanded)
        }
    }

    fun validationErrors(): Set<RoleValidationError> {
        val errors = mutableSetOf<RoleValidationError>()
        val taken = buildSet {
            accessibleRoles.filter { it.id != id }.forEach { role ->
                add(normalizeMentionSlug(role.name))
                role.targets.forEach { t ->
                    t.alias?.takeIf { it.isNotBlank() }?.let { a ->
                        normalizeMentionSlug(a).takeIf { it.isNotEmpty() }?.let(::add)
                    }
                }
            }
        }
        val slug = normalizeMentionSlug(name)
        when {
            slug.isEmpty() -> errors.add(RoleValidationError.NameRequired)
            slug in taken -> errors.add(RoleValidationError.NameTaken)
        }
        if (targets.size > 1) {
            val own = mutableSetOf<String>()
            if (slug.isNotEmpty()) own.add(slug)
            for (target in targets) {
                val aliasSlug = normalizeMentionSlug(target.alias)
                if (aliasSlug.isEmpty()) continue
                if (aliasSlug in taken || aliasSlug in own) {
                    errors.add(RoleValidationError.AliasTaken)
                    break
                }
                own.add(aliasSlug)
            }
        }
        if (targets.isEmpty()) errors.add(RoleValidationError.MachineRequired)
        if (targets.any { it.agentConfigId.isBlank() }) errors.add(RoleValidationError.AgentConfigRequired)
        return errors
    }

    val isValid: Boolean get() = validationErrors().isEmpty()

    fun buildSaveFields(): RoleFields = RoleFields(
        name = name,
        description = description,
        promptPrefix = promptPrefix,
        shared = shared,
        emoji = emoji,
    )

    fun buildSaveTargets(): List<RoleTargetDraftInput> {
        val multi = targets.size > 1
        return targets.map { target ->
            val safeOptions = target.configOptionValues.filterKeys { !isSensitiveOptionKey(it) }
            RoleTargetDraftInput(
                machineId = target.machineId,
                agentConfigId = target.agentConfigId,
                alias = if (multi) target.alias.trim().takeIf { it.isNotEmpty() } else null,
                runConfig = RoleRunConfig(
                    modelId = target.modelId?.takeIf { it.isNotBlank() },
                    modeId = target.modeId?.takeIf { it.isNotBlank() },
                    options = safeOptions,
                ),
            )
        }
    }

    fun provisionalRole(userId: String): RoleSetting {
        val multi = targets.size > 1
        return RoleSetting(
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
                    alias = if (multi) t.alias.trim().takeIf { it.isNotEmpty() } else null,
                    runConfig = RoleRunConfig(
                        modelId = t.modelId?.takeIf { it.isNotBlank() },
                        modeId = t.modeId?.takeIf { it.isNotBlank() },
                        options = t.configOptionValues.filterKeys { !isSensitiveOptionKey(it) },
                    ),
                )
            },
        )
    }

    companion object {
        const val DEFAULT_ROLE_EMOJI = "🪼"
        private val FAST_OPTION_IDS = setOf("fast-mode", "fast")
        private val EFFORT_ALIAS_IDS = listOf("reasoning_effort", "effort", "thought_level", "thinking")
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

        fun formatEffortLabel(id: String): String =
            if (id == "xhigh") "X-High" else id.replaceFirstChar { it.uppercaseChar() }

        fun capabilityFor(target: RoleTargetDraft, capabilities: List<CreationCapability>): CreationCapability? {
            capabilities.firstOrNull { it.machineId == target.machineId && it.agentConfigId == target.agentConfigId }
                ?.let { return it }
            return capabilities.firstOrNull {
                it.machineId == target.machineId &&
                    it.agentConfigId == null &&
                    it.cliType == target.cliType &&
                    it.agentType == target.agentType
            }
        }

        fun capabilityFor(
            target: RoleSettingTarget,
            agents: List<RoleAgent>,
            capabilities: List<CreationCapability>,
        ): CreationCapability? {
            capabilities.firstOrNull { it.machineId == target.machineId && it.agentConfigId == target.agentConfigId }
                ?.let { return it }
            val agent = agents.firstOrNull { it.machineId == target.machineId && it.id == target.agentConfigId } ?: return null
            return capabilities.firstOrNull {
                it.machineId == target.machineId &&
                    it.agentConfigId == null &&
                    it.cliType == agent.cliType &&
                    it.agentType == agent.agentType
            }
        }

        fun applyDefaults(target: RoleTargetDraft, capabilities: List<CreationCapability>): RoleTargetDraft {
            val cap = capabilityFor(target, capabilities) ?: return target
            val isAcp = cap.cliType == "registry" || cap.cliType == "custom"
            val options = target.configOptionValues.toMutableMap()
            var modelId = target.modelId
            var modeId = target.modeId

            // 1. Model default
            val defaultModel = cap.defaultModelId?.takeIf { id -> cap.models.any { it.id == id } }
                ?: cap.models.firstOrNull()?.id
            val effectiveModel: String?
            if (isAcp && cap.modelOptionId != null) {
                val cur = options[cap.effectiveModelOptionId] as? String
                if (!cur.isNullOrBlank()) {
                    effectiveModel = cur
                } else if (defaultModel != null) {
                    options[cap.effectiveModelOptionId] = defaultModel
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
                val hasPinned = EFFORT_ALIAS_IDS.any { options[it] != null } || options[effortKey] != null
                if (!hasPinned) {
                    val def = cap.defaultEffortFor(effectiveModel, options) ?: efforts.first()
                    options[effortKey] = def
                }
            }

            // 4. Plan / Fast / Extra defaults
            cap.planSwitch?.let { planOpt ->
                if (options[planOpt.id] == null) {
                    val defOn = cap.planOn(options) == true
                    options[planOpt.id] = cap.switchValue(planOpt, defOn)
                }
            }
            cap.fastSwitch?.takeUnless { cap.fastModes[effectiveModel ?: cap.defaultModelId] == false }?.let { fastOpt ->
                if (options[fastOpt.id] == null) {
                    val defOn = cap.fastOn(options, effectiveModel) == true
                    options[fastOpt.id] = cap.switchValue(fastOpt, defOn)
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

        fun selectorsFor(target: RoleTargetDraft, capability: CreationCapability?): RoleTargetSelectors {
            if (capability == null) {
                return RoleTargetSelectors(
                    capability = null,
                    capabilitiesUnavailable = true,
                    models = emptyList(),
                    selectedModelId = target.modelId,
                    modelConfigOptionId = null,
                    efforts = emptyList(),
                    selectedEffort = null,
                    effortConfigId = null,
                    permission = null,
                    fast = null,
                    plan = null,
                    extraSelects = emptyList(),
                    extraBooleans = emptyList(),
                )
            }
            val isAcp = capability.cliType == "registry" || capability.cliType == "custom"
            val modelOptId = if (isAcp && capability.modelOptionId != null) capability.effectiveModelOptionId else null
            val selectedModelId = if (modelOptId != null) {
                (target.configOptionValues[modelOptId] as? String)?.takeIf { it.isNotBlank() }
            } else {
                target.modelId?.takeIf { it.isNotBlank() }
            }

            val effortIds = capability.effortsFor(selectedModelId, target.configOptionValues)
            val efforts = effortIds.map { id -> CreationChoice(id, formatEffortLabel(capability.effortLabel(id))) }
            val effortKey = capability.effectiveReasoningEffortConfigId
            val pinnedEffort = (target.configOptionValues[effortKey] as? String)?.takeIf { it.isNotBlank() }
                ?: EFFORT_ALIAS_IDS.firstNotNullOfOrNull { (target.configOptionValues[it] as? String)?.takeIf { s -> s.isNotBlank() } }

            val perm = capability.permissionMode(target.modeId, target.configOptionValues)
            val permissionControl = perm?.let { p ->
                val label = when {
                    p.configId == capability.permissionOption?.id -> capability.permissionOption?.name
                    p.configId == capability.modeOption?.id -> capability.modeOption?.name
                    else -> null
                }
                val pinned = if (p.configId != null) target.configOptionValues[p.configId] as? String else target.modeId
                RoleTargetSelectors.PermissionControl(label, p.options, pinned ?: p.value, p.configId)
            }

            // Fast toggle or multi-tier speed select
            val speedSelect = capability.extraSelectOptions.firstOrNull { it.id in FAST_OPTION_IDS && it.options.isNotEmpty() }
            val fastControl: RoleTargetSelectors.FastControl? = when {
                capability.fastSwitch != null && capability.fastModes[selectedModelId ?: capability.defaultModelId] != false -> {
                    val sw = capability.fastSwitch!!
                    val on = (target.configOptionValues[sw.id] as? Boolean) ?: (capability.fastOn(target.configOptionValues, selectedModelId) == true)
                    RoleTargetSelectors.FastControl(sw.id, sw.name.takeIf { it != sw.id }, true, emptyList(), on, null)
                }

                speedSelect != null -> {
                    val vals = speedSelect.options.map { it.id }.toSet()
                    val isOnOff = vals == setOf("on", "off")
                    val cur = (target.configOptionValues[speedSelect.id] as? String)
                        ?: speedSelect.currentValue
                        ?: speedSelect.options.firstOrNull()?.id
                    RoleTargetSelectors.FastControl(speedSelect.id, speedSelect.name, isOnOff, speedSelect.options, cur == "on", cur)
                }

                else -> null
            }

            val planControl = capability.planSwitch?.let { sw ->
                val pinned = target.configOptionValues[sw.id]
                val on = when (pinned) {
                    is Boolean -> pinned
                    is String -> pinned == "plan"
                    else -> capability.planOn(target.configOptionValues) == true
                }
                RoleTargetSelectors.PlanControl(sw.id, sw.type == "boolean", on)
            }

            val fastId = fastControl?.configId
            val extraSelects = capability.extraSelectOptions
                .filter { !isSensitiveOptionKey(it.id) && it.id != fastId }
                .map { opt ->
                    val pinned = (target.configOptionValues[opt.id] as? String) ?: opt.currentValue
                    RoleTargetSelectors.ExtraSelect(opt, pinned)
                }
            val extraBooleans = capability.extraBooleanSwitches
                .filter { !isSensitiveOptionKey(it.id) }
                .map { opt ->
                    val on = (target.configOptionValues[opt.id] as? Boolean) ?: ((opt.currentValue as? Boolean) == true)
                    RoleTargetSelectors.ExtraBoolean(opt, on)
                }

            val hasAny = capability.models.isNotEmpty() || efforts.isNotEmpty() || permissionControl != null ||
                fastControl != null || planControl != null || extraSelects.isNotEmpty() || extraBooleans.isNotEmpty()

            return RoleTargetSelectors(
                capability = capability,
                capabilitiesUnavailable = !hasAny,
                models = capability.models,
                selectedModelId = selectedModelId,
                modelConfigOptionId = modelOptId,
                efforts = efforts,
                selectedEffort = pinnedEffort ?: capability.defaultEffortFor(selectedModelId, target.configOptionValues),
                effortConfigId = effortKey,
                permission = permissionControl,
                fast = fastControl,
                plan = planControl,
                extraSelects = extraSelects,
                extraBooleans = extraBooleans,
            )
        }

        fun issuesFor(target: RoleTargetDraft, capability: CreationCapability?): List<RoleRunConfigIssue> {
            val hasSelection = !target.modelId.isNullOrBlank() || !target.modeId.isNullOrBlank() || target.configOptionValues.isNotEmpty()
            if (capability == null) {
                return if (hasSelection) listOf(RoleRunConfigIssue.CapabilitiesUnknown) else emptyList()
            }
            val sel = selectorsFor(target, capability)
            if (sel.capabilitiesUnavailable) {
                return if (hasSelection) listOf(RoleRunConfigIssue.CapabilitiesUnknown) else emptyList()
            }
            val issues = mutableListOf<RoleRunConfigIssue>()
            if (!target.modelId.isNullOrBlank() && sel.models.none { it.id == target.modelId }) {
                issues.add(RoleRunConfigIssue.ModelUnsupported(target.modelId))
            }
            if (!target.modeId.isNullOrBlank() && sel.permission?.options?.none { it.id == target.modeId } != false) {
                issues.add(RoleRunConfigIssue.ModeUnsupported(target.modeId))
            }
            for ((key, value) in target.configOptionValues.toSortedMap()) {
                when {
                    key == sel.modelConfigOptionId -> {
                        if (value is String && sel.models.none { it.id == value }) {
                            issues.add(RoleRunConfigIssue.ModelUnsupported(value))
                        }
                    }

                    key == sel.effortConfigId -> {
                        if (value is String) {
                            when {
                                sel.efforts.isEmpty() -> issues.add(RoleRunConfigIssue.OptionUnsupported(key))
                                sel.efforts.none { it.id == value } -> issues.add(RoleRunConfigIssue.OptionValueUnsupported(key, value))
                            }
                        }
                    }

                    sel.fast?.configId == key -> {
                        val fast = sel.fast
                        if (fast.isToggle) {
                            if (value is String && value !in setOf("on", "off", "fast", "normal")) {
                                issues.add(RoleRunConfigIssue.OptionValueUnsupported(key, value))
                            }
                        } else if (value is String && fast.options.none { it.id == value }) {
                            issues.add(RoleRunConfigIssue.OptionValueUnsupported(key, value))
                        }
                    }

                    sel.plan?.configId == key -> {
                        val plan = sel.plan
                        if (plan.isBoolean) {
                            if (value is String) issues.add(RoleRunConfigIssue.OptionValueUnsupported(key, value))
                        } else if (value is String && value !in setOf("plan", "default")) {
                            issues.add(RoleRunConfigIssue.OptionValueUnsupported(key, value))
                        }
                    }

                    sel.permission?.configId == key -> {
                        if (value is String && sel.permission.options.none { it.id == value }) {
                            issues.add(RoleRunConfigIssue.OptionValueUnsupported(key, value))
                        }
                    }

                    else -> {
                        val selectOpt = sel.extraSelects.firstOrNull { it.option.id == key }?.option
                        val boolOpt = sel.extraBooleans.firstOrNull { it.option.id == key }?.option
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
        ): List<String> {
            val parts = mutableListOf<String>()
            val resolvedModelId = modelId?.takeIf { it.isNotBlank() }
                ?: capability?.modelOptionId?.let { (configOptionValues[it] as? String)?.takeIf { s -> s.isNotBlank() } }
            if (resolvedModelId != null) {
                val label = capability?.models?.firstOrNull { it.id == resolvedModelId }?.name ?: resolvedModelId
                parts.add(label)
            }
            val effortKeys = buildSet {
                addAll(EFFORT_ALIAS_IDS)
                capability?.reasoningEffortConfigId?.let(::add)
            }
            val sorted = configOptionValues.toSortedMap()
            for ((key, value) in sorted) {
                if (key in effortKeys && value is String && value.isNotBlank() && !value.equals("default", ignoreCase = true)) {
                    val label = capability?.effortLabel(value)?.let(::formatEffortLabel) ?: formatEffortLabel(value)
                    parts.add(label)
                }
            }
            if (!modeId.isNullOrBlank()) {
                val modes = capability?.legacyModes ?: capability?.modes.orEmpty()
                parts.add(modes.firstOrNull { it.id == modeId }?.name ?: modeId)
            }
            val modelOptId = capability?.modelOptionId
            for ((key, value) in sorted) {
                if (key in effortKeys || key == modelOptId || key == "model") continue
                when (value) {
                    is Boolean -> if (value) {
                        val sw = capability?.switches?.firstOrNull { it.id == key }
                        parts.add(sw?.name?.takeIf { it.isNotBlank() } ?: key)
                    }

                    is String -> if (value.isNotBlank() && value != "off" && value != "default") {
                        val select = listOfNotNull(capability?.permissionOption, capability?.modeOption)
                            .plus(capability?.extraSelectOptions.orEmpty())
                            .firstOrNull { it.id == key }
                        parts.add(select?.options?.firstOrNull { it.id == value }?.name ?: value)
                    }
                }
            }
            return parts
        }

        fun canonicalRunConfigIdentity(runConfig: RoleRunConfig): String {
            val opts = runConfig.options.toSortedMap().entries.joinToString(",") { "${it.key}=${it.value}" }
            return "${runConfig.modelId.orEmpty()}|${runConfig.modeId.orEmpty()}|$opts"
        }
    }
}
