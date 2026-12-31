package app.lody.android.chat

import app.lody.android.create.CreateSessionModel
import app.lody.android.runtime.CreationAgent
import app.lody.android.runtime.CreationCapability
import app.lody.android.runtime.CreationChoice
import app.lody.android.runtime.FieldUpdate
import app.lody.android.runtime.RunChoice
import app.lody.android.runtime.RunConfigLabels
import app.lody.android.runtime.SessionMessage
import app.lody.android.runtime.SessionSnapshot
import app.lody.android.runtime.TurnRunConfig
import app.lody.android.runtime.reasoningEffortOptionKeys
import app.lody.android.runtime.withoutDefaultSentinel

/**
 * One resolved composer run-config field:
 * - [Unresolved]: syncing before initial snapshot, or synced history omitted the field (renders `—`).
 * - [LabelOnly]: human-readable clue when an ID is unavailable (e.g. catalog model name before sync).
 * - [Selected]: concrete wire [value] and its human [label].
 */
internal sealed interface ResolvedField {
    data object Unresolved : ResolvedField
    data class LabelOnly(val label: String) : ResolvedField
    data class Selected(val value: String, val label: String) : ResolvedField

    val valueOrNull: String? get() = (this as? Selected)?.value
    val labelOrNull: String? get() = when (this) {
        Unresolved -> null
        is LabelOnly -> label
        is Selected -> label
    }
}

/**
 * Fallback config clues extracted from synced transcript entries (`assistant.modelInfo` and
 * `user.inputConfig.modeId`), used only when `SessionSnapshot.composer` omits a field (e.g.
 * legacy clients or partial turn configs).
 */
internal data class SessionConfigHistoryFallback(
    val hasHistoryTurns: Boolean = false,
    val lastAssistantModelId: String? = null,
    val lastAssistantModelName: String? = null,
    val lastAssistantEffort: String? = null,
    val lastUserModeId: String? = null,
) {
    companion object {
        fun fromMessages(messages: List<SessionMessage>): SessionConfigHistoryFallback {
            var hasHistory = false
            var lastAssistantModelId: String? = null
            var lastAssistantModelName: String? = null
            var lastAssistantEffort: String? = null
            var lastUserModeId: String? = null
            for (index in messages.lastIndex downTo 0) {
                val message = messages[index]
                if (message.role == "user" || message.role == "assistant") {
                    hasHistory = true
                }
                if (message.role == "assistant") {
                    val modelId = message.metadata["modelId"]?.takeIf { it.isNotBlank() }
                    val modelName = message.metadata["name"]?.takeIf { it.isNotBlank() }
                    val thoughtLevel = message.metadata["thoughtLevel"]?.takeIf { it.isNotBlank() }
                    if (lastAssistantModelId == null && modelId != null) {
                        lastAssistantModelId = modelId
                        lastAssistantModelName = modelName
                    } else if (lastAssistantModelName == null && lastAssistantModelId == null && modelName != null) {
                        lastAssistantModelName = modelName
                    }
                    if (lastAssistantEffort == null && thoughtLevel != null) {
                        val sameModel = lastAssistantModelId == null || modelId == null || modelId == lastAssistantModelId
                        if (sameModel) lastAssistantEffort = thoughtLevel
                    }
                } else if (message.role == "user") {
                    if (lastUserModeId == null) {
                        lastUserModeId = message.metadata["modeId"]?.takeIf { it.isNotBlank() }
                    }
                }
            }
            return SessionConfigHistoryFallback(
                hasHistoryTurns = hasHistory,
                lastAssistantModelId = lastAssistantModelId,
                lastAssistantModelName = lastAssistantModelName,
                lastAssistantEffort = lastAssistantEffort,
                lastUserModeId = lastUserModeId,
            )
        }
    }
}

/**
 * Per-field unsent local edits in a conversation composer.
 *
 * Invariant: untouched fields stay [FieldUpdate.Inherit] so editing one knob (e.g. Mode, Plan,
 * Fast, or a dynamic selector) never clears untouched fields to null on send, and late initial
 * sync fills unedited fields without wiping explicit edits.
 */
internal data class SessionComposerEdits(
    val model: FieldUpdate<String> = FieldUpdate.Inherit,
    val effort: FieldUpdate<String> = FieldUpdate.Inherit,
    val modeId: String? = null,
    val editedOptions: Map<String, Any> = emptyMap(),
    val droppedOptionKeys: Set<String> = emptySet(),
) {
    val hasEdits: Boolean
        get() = model.isEdited || effort.isEdited || modeId != null || editedOptions.isNotEmpty() || droppedOptionKeys.isNotEmpty()

    fun withModel(
        newModelId: String,
        currentEffort: String?,
        capability: CreationCapability?,
    ): SessionComposerEdits {
        val modelOptionId = capability?.effectiveModelOptionId
        val nextDropped = droppedOptionKeys.toMutableSet()
        val nextOptions = editedOptions.toMutableMap()
        if (modelOptionId != null) {
            nextOptions.remove(modelOptionId)
            nextDropped += modelOptionId
        }
        val fastId = capability?.fastSwitch?.id
        if (fastId != null && capability.fastModes[newModelId] == false) {
            nextOptions.remove(fastId)
            nextDropped += fastId
        }
        var nextEffort = effort
        if (capability != null) {
            val supportedEfforts = capability.effortsFor(newModelId, emptyMap())
            val effectiveCurrent = if (effort.isEdited) effort.valueOrNull else currentEffort
            if (effectiveCurrent != null && effectiveCurrent !in supportedEfforts) {
                nextEffort = FieldUpdate.Clear
                for (key in reasoningEffortOptionKeys(capability.effectiveReasoningEffortConfigId)) {
                    nextOptions.remove(key)
                    nextDropped += key
                }
            }
        }
        return copy(
            model = FieldUpdate.Set(newModelId),
            effort = nextEffort,
            editedOptions = nextOptions,
            droppedOptionKeys = nextDropped,
        )
    }

    fun withEffort(newEffort: String, capability: CreationCapability?): SessionComposerEdits {
        val keys = reasoningEffortOptionKeys(capability?.effectiveReasoningEffortConfigId).toSet()
        return copy(
            effort = FieldUpdate.Set(newEffort),
            editedOptions = editedOptions - keys,
            droppedOptionKeys = droppedOptionKeys + keys,
        )
    }

    fun withMode(newModeId: String, permissionConfigId: String?): SessionComposerEdits =
        if (permissionConfigId != null) {
            copy(
                editedOptions = editedOptions + (permissionConfigId to newModeId),
                droppedOptionKeys = droppedOptionKeys - permissionConfigId,
            )
        } else {
            copy(modeId = newModeId)
        }

    fun withOption(key: String, value: Any): SessionComposerEdits = copy(
        editedOptions = editedOptions + (key to value),
        droppedOptionKeys = droppedOptionKeys - key,
    )

    fun withRoleApplied(
        item: CreateSessionModel.RoleItem,
        currentChoice: SessionRoles.Choice,
        capability: CreationCapability?,
    ): SessionComposerEdits {
        val pinned = CreateSessionModel.roleChoice(item.target, capability?.reasoningEffortConfigId)
        val applied = SessionRoles.apply(item, currentChoice, capability)
        var next = this
        val pinnedModel = pinned.modelId
        if (pinnedModel != null && applied.modelId == pinnedModel) {
            next = next.withModel(pinnedModel, currentChoice.effort, capability)
        }
        val pinnedMode = pinned.modeId
        if (pinnedMode != null && applied.modeId == pinnedMode) {
            next = next.copy(modeId = pinnedMode)
        }
        val pinnedEffort = pinned.effort
        if (pinnedEffort != null && applied.effort == pinnedEffort) {
            next = next.withEffort(pinnedEffort, capability)
        }
        if (pinned.options.isNotEmpty()) {
            next = next.copy(
                editedOptions = next.editedOptions + pinned.options,
                droppedOptionKeys = next.droppedOptionKeys - pinned.options.keys,
            )
        }
        return next
    }

    companion object {
        fun fromExplicit(
            modelId: String?,
            effort: String?,
            modeId: String?,
            options: Map<String, Any>,
        ): SessionComposerEdits = SessionComposerEdits(
            model = modelId?.takeIf { it.isNotBlank() }?.let { FieldUpdate.Set(it) } ?: FieldUpdate.Inherit,
            effort = effort?.takeIf { it.isNotBlank() }?.let { FieldUpdate.Set(it) } ?: FieldUpdate.Inherit,
            modeId = modeId?.takeIf { it.isNotBlank() },
            editedOptions = options,
        )
    }
}

/**
 * Cohesive per-conversation composer run-config state machine.
 *
 * Invariants:
 * 1. [onSnapshot] applies snapshot baseline, transcript history fallback, sync state, and turn-key
 *    reset in a single synchronous transition (no 1-frame stale override flash).
 * 2. Late initial sync (`latestTurnKey == null -> nextTurnKey`) NEVER wipes explicit local [edits],
 *    [pickedRole] (including unpinned Roles or `Pick.None`), or [pickedMcpIds].
 * 3. A genuinely newer turn (`latestTurnKey != null && nextTurnKey != null && nextTurnKey != latestTurnKey`,
 *    outside queue editing) supersedes local [edits], [pickedRole], and [pickedMcpIds].
 * 4. Transient disconnects / reconnect frames with `composerTurnKey == null` preserve [latestTurnKey]
 *    and local overrides.
 */
internal data class SessionComposerConfigState(
    val synced: Boolean = false,
    val snapshotChoice: RunChoice? = null,
    val snapshotTurnKey: String? = null,
    val latestTurnKey: String? = null,
    val history: SessionConfigHistoryFallback = SessionConfigHistoryFallback(),
    val edits: SessionComposerEdits = SessionComposerEdits(),
    val pickedRole: SessionRoles.Pick? = null,
    val pickedMcpIds: List<String>? = null,
    val stagedAgent: CreationAgent? = null,
) {
    val durableRole: SessionRoles.Pick? get() = if (stagedAgent == null) SessionRoles.durable(snapshotChoice) else null
    val durableMcpIds: List<String>? get() = snapshotChoice?.mcpServerIds

    fun onSnapshot(snapshot: SessionSnapshot, queueEditing: Boolean): SessionComposerConfigState {
        val nextHistory = SessionConfigHistoryFallback.fromMessages(snapshot.messages)
        val nextSynced = synced || snapshot.readable || snapshot.composer != null || snapshot.messages.isNotEmpty()
        val nextTurnKey = snapshot.composerTurnKey
        if (queueEditing) {
            return copy(
                synced = nextSynced,
                snapshotChoice = snapshot.composer,
                snapshotTurnKey = nextTurnKey,
                history = nextHistory,
            )
        }
        val newerTurn = latestTurnKey != null && nextTurnKey != null && nextTurnKey != latestTurnKey
        val mcpChangedAfterSync = synced && snapshot.composer?.mcpServerIds != snapshotChoice?.mcpServerIds
        return copy(
            synced = nextSynced,
            snapshotChoice = snapshot.composer,
            snapshotTurnKey = nextTurnKey,
            latestTurnKey = nextTurnKey ?: latestTurnKey,
            history = nextHistory,
            stagedAgent = if (newerTurn) null else stagedAgent,
            edits = if (newerTurn) SessionComposerEdits() else edits,
            pickedRole = if (newerTurn) null else pickedRole,
            pickedMcpIds = if (newerTurn || mcpChangedAfterSync) null else pickedMcpIds,
        )
    }

    fun edit(transform: (SessionComposerEdits) -> SessionComposerEdits): SessionComposerConfigState =
        copy(edits = transform(edits))

    fun pickRole(pick: SessionRoles.Pick, nextEdits: SessionComposerEdits = edits): SessionComposerConfigState =
        copy(edits = nextEdits, pickedRole = pick)

    fun pickMcp(ids: List<String>): SessionComposerConfigState =
        copy(pickedMcpIds = ids)

    fun onSubmitted(): SessionComposerConfigState =
        copy(edits = SessionComposerEdits(), pickedMcpIds = null)

    // The draft provider owns its model and Role. MCP selection belongs to the conversation.
    fun onAgentSwitched(agent: CreationAgent? = null): SessionComposerConfigState =
        copy(stagedAgent = agent, edits = SessionComposerEdits(), pickedRole = null)

    fun stashForQueueEdit(): ComposerRunConfigStash =
        ComposerRunConfigStash(edits = edits, pickedRole = pickedRole, stagedAgent = stagedAgent)

    fun enterQueueEdit(edits: SessionComposerEdits, roleId: String?): SessionComposerConfigState =
        copy(
            edits = edits,
            stagedAgent = null,
            pickedRole = if (roleId != null) SessionRoles.Pick.Role(roleId) else SessionRoles.Pick.None,
        )

    fun restoreFromQueueEdit(stash: ComposerRunConfigStash): SessionComposerConfigState {
        val newerTurnWhileEditing = latestTurnKey != null && snapshotTurnKey != null && snapshotTurnKey != latestTurnKey
        return if (newerTurnWhileEditing) {
            copy(
                latestTurnKey = snapshotTurnKey,
                edits = SessionComposerEdits(),
                pickedRole = null,
                pickedMcpIds = null,
            )
        } else {
            copy(
                latestTurnKey = snapshotTurnKey ?: latestTurnKey,
                stagedAgent = stash.stagedAgent,
                edits = stash.edits,
                pickedRole = stash.pickedRole,
            )
        }
    }

    fun resolve(
        isDraftTab: Boolean,
        catalogModelName: String?,
        pendingOverride: TurnRunConfig?,
        capability: CreationCapability?,
        labels: RunConfigLabels = RunConfigLabels.Verbatim,
    ): ResolvedSessionComposerConfig = SessionComposerConfig.resolve(
        isDraftTab = isDraftTab,
        sessionSynced = synced || stagedAgent != null,
        snapshotChoice = snapshotChoice.takeIf { stagedAgent == null },
        history = if (stagedAgent == null) history else SessionConfigHistoryFallback(),
        catalogModelName = catalogModelName.takeIf { stagedAgent == null },
        pendingOverride = pendingOverride.takeIf { stagedAgent == null },
        edits = edits,
        capability = capability,
        labels = labels,
    )

    fun buildSendConfig(
        pendingOverride: TurnRunConfig?,
        capability: CreationCapability?,
        executePlan: Boolean = false,
    ): TurnRunConfig {
        val config = SessionComposerConfig.buildSendConfig(edits, pendingOverride, capability)
        return if (executePlan) config.copy(
            configOptionValues = disablePlanModeConfig(capability, config.configOptionValues),
        ) else config
    }
}

/** Fully resolved conversation composer run-config state for both the chip and RunConfigSheet. */
internal data class ResolvedSessionComposerConfig(
    val model: ResolvedField,
    val effort: ResolvedField,
    val mode: ResolvedField,
    val modeOptions: List<CreationChoice>,
    val modeConfigId: String?,
    val extraSelects: Map<String, ResolvedField>,
    val planOn: Boolean?,
    val fastOn: Boolean?,
    val extraBooleans: Map<String, Boolean?>,
    val optionValues: Map<String, Any>,
    val chipModelName: String?,
    val chipEffortLabel: String?,
) {
    val roleChoice: SessionRoles.Choice
        get() = SessionRoles.Choice(
            modelId = model.valueOrNull,
            effort = effort.valueOrNull,
            modeId = mode.valueOrNull,
            options = optionValues,
        )
}

internal object SessionComposerConfig {
    /**
     * Resolves every composer run-config field across:
     * 1. Explicit local edits (`edits`)
     * 2. Pending explicit unsent outbox override (`pendingOverride`)
     * 3. Synced session's actual state (`snapshotChoice` + transcript `history` fallback)
     * 4. Provider capability defaults — ONLY for draft Tabs or synced 0-turn empty sessions
     *    (`allowCapabilityDefault`), never while initial sync is pending or when an existing
     *    conversation with history omitted a field.
     */
    fun resolve(
        isDraftTab: Boolean,
        sessionSynced: Boolean,
        snapshotChoice: RunChoice?,
        history: SessionConfigHistoryFallback,
        catalogModelName: String?,
        pendingOverride: TurnRunConfig?,
        edits: SessionComposerEdits,
        capability: CreationCapability?,
        /** Localizes effort, mode and select labels by id; [RunConfigLabels.Verbatim] keeps provider text. */
        labels: RunConfigLabels = RunConfigLabels.Verbatim,
    ): ResolvedSessionComposerConfig {
        val allowCapabilityDefault = isDraftTab || (sessionSynced && !history.hasHistoryTurns && snapshotChoice == null)
        val allowSwitchDefault = isDraftTab || sessionSynced

        val baseOptions = buildMap<String, Any> {
            snapshotChoice?.configOptionValues?.let(::putAll)
            pendingOverride?.configOptionValues?.let(::putAll)
        }
        val optionValues = (baseOptions - edits.droppedOptionKeys) + edits.editedOptions

        // 1. Model
        val snapshotModel = extractModelId(snapshotChoice, capability)
        val catalogMatchedModel = if (sessionSynced && snapshotModel == null && history.lastAssistantModelId == null && !catalogModelName.isNullOrBlank()) {
            matchCatalogModelId(catalogModelName, capability)
        } else null
        val model: ResolvedField = when {
            edits.model is FieldUpdate.Set -> ResolvedField.Selected(
                edits.model.value,
                modelLabel(edits.model.value, capability, null),
            )
            edits.model is FieldUpdate.Clear -> ResolvedField.Unresolved
            pendingOverride?.model is FieldUpdate.Set -> ResolvedField.Selected(
                pendingOverride.model.value,
                modelLabel(pendingOverride.model.value, capability, null),
            )
            pendingOverride?.model is FieldUpdate.Clear -> ResolvedField.Unresolved
            snapshotModel != null -> ResolvedField.Selected(
                snapshotModel,
                modelLabel(snapshotModel, capability, history.lastAssistantModelName.takeIf { snapshotModel == history.lastAssistantModelId }),
            )
            history.lastAssistantModelId != null -> ResolvedField.Selected(
                history.lastAssistantModelId,
                modelLabel(history.lastAssistantModelId, capability, history.lastAssistantModelName),
            )
            catalogMatchedModel != null -> ResolvedField.Selected(
                catalogMatchedModel,
                modelLabel(catalogMatchedModel, capability, catalogModelName),
            )
            allowCapabilityDefault -> capability?.defaultModelId
                ?.takeIf { d -> capability.models.isEmpty() || capability.models.any { it.id == d } }
                ?.let { ResolvedField.Selected(it, modelLabel(it, capability, null)) }
                ?: ResolvedField.Unresolved
            else -> catalogModelName?.takeIf { !isDraftTab && it.isNotBlank() }
                ?.let { ResolvedField.LabelOnly(it) }
                ?: ResolvedField.Unresolved
        }

        // 2. Reasoning effort
        val snapshotEffort = extractEffort(snapshotChoice, capability)
        val historyEffort = if (!edits.model.isEdited) {
            history.lastAssistantEffort?.takeIf {
                history.lastAssistantModelId == null || model.valueOrNull == null || history.lastAssistantModelId == model.valueOrNull
            }
        } else null
        val effort: ResolvedField = when {
            edits.effort is FieldUpdate.Set -> ResolvedField.Selected(
                edits.effort.value,
                capability?.effortLabel(edits.effort.value, labels) ?: labels.effort(edits.effort.value),
            )
            edits.effort is FieldUpdate.Clear -> ResolvedField.Unresolved
            pendingOverride?.effort is FieldUpdate.Set -> ResolvedField.Selected(
                pendingOverride.effort.value,
                capability?.effortLabel(pendingOverride.effort.value, labels) ?: labels.effort(pendingOverride.effort.value),
            )
            pendingOverride?.effort is FieldUpdate.Clear -> ResolvedField.Unresolved
            snapshotEffort != null -> ResolvedField.Selected(
                snapshotEffort,
                capability?.effortLabel(snapshotEffort, labels) ?: labels.effort(snapshotEffort),
            )
            historyEffort != null -> ResolvedField.Selected(
                historyEffort,
                capability?.effortLabel(historyEffort, labels) ?: labels.effort(historyEffort),
            )
            allowCapabilityDefault -> capability?.defaultEffortFor(model.valueOrNull, optionValues)
                ?.let { ResolvedField.Selected(it, capability.effortLabel(it, labels)) }
                ?: ResolvedField.Unresolved
            else -> ResolvedField.Unresolved
        }

        // 3. Mode / Permission
        val rawModeForPermission = edits.modeId ?: pendingOverride?.modeId ?: snapshotChoice?.modeId ?: history.lastUserModeId
        val permission = capability?.permissionMode(rawModeForPermission, optionValues, allowCapabilityDefault = allowCapabilityDefault)
        val modeOptions = labels.modes(capability, permission?.options ?: capability?.modes.orEmpty())
        val modeConfigId = permission?.configId

        val explicitModeFromOption = modeConfigId?.let { (edits.editedOptions[it] as? String)?.takeIf { v -> v.isNotBlank() } }
        val pendingModeFromOption = modeConfigId?.let { (pendingOverride?.configOptionValues?.get(it) as? String)?.takeIf { v -> v.isNotBlank() } }
        val snapshotModeFromOption = modeConfigId?.let { (snapshotChoice?.configOptionValues?.get(it) as? String)?.takeIf { v -> v.isNotBlank() } }
            ?: (snapshotChoice?.configOptionValues?.get("permission_mode") as? String)?.takeIf { it.isNotBlank() }
            ?: (snapshotChoice?.configOptionValues?.get("mode") as? String)?.takeIf { it.isNotBlank() }

        val resolvedModeId = explicitModeFromOption
            ?: edits.modeId
            ?: pendingModeFromOption
            ?: pendingOverride?.modeId
            ?: (if (modeConfigId != null) snapshotModeFromOption else null)
            ?: snapshotChoice?.modeId
            ?: snapshotModeFromOption
            ?: history.lastUserModeId
            ?: if (allowCapabilityDefault) permission?.value else null
        val mode: ResolvedField = resolvedModeId?.let { ResolvedField.Selected(it, labels.mode(capability, it, choiceLabel(it, modeOptions))) }
            ?: ResolvedField.Unresolved

        // 4. Extra dynamic select options
        val extraSelects = buildMap {
            capability?.extraSelectOptions.orEmpty().forEach { option ->
                val resolvedId = (edits.editedOptions[option.id] as? String)?.takeIf { it.isNotBlank() }
                    ?: (pendingOverride?.configOptionValues?.get(option.id) as? String)?.takeIf { it.isNotBlank() }
                    ?: (snapshotChoice?.configOptionValues?.get(option.id) as? String)?.takeIf { it.isNotBlank() }
                    ?: if (allowCapabilityDefault) option.currentValue?.takeIf { id -> option.options.any { it.id == id } } else null
                put(option.id, resolvedId?.let { ResolvedField.Selected(it, choiceLabel(it, labels.choices(capability, option))) } ?: ResolvedField.Unresolved)
            }
        }

        // 5. Switches (Plan, Fast, and additional dynamic boolean switches)
        val planOn = capability?.planOn(optionValues, allowCapabilityDefault = allowSwitchDefault)
        val fastOn = capability?.fastOn(optionValues, model.valueOrNull, allowCapabilityDefault = allowSwitchDefault)
        val extraBooleans = buildMap {
            capability?.extraBooleanSwitches?.forEach { option ->
                put(option.id, capability.switchOn(option, optionValues, allowCapabilityDefault = allowSwitchDefault))
            }
        }

        // 6. Chip face (suppresses raw "default" sentinel on chip without falling back to another default)
        val chipModelName = when {
            model is ResolvedField.Selected && model.value.withoutDefaultSentinel() != null -> model.label
            !isDraftTab && !catalogModelName.isNullOrBlank() -> catalogModelName
            else -> null
        }
        val chipEffortLabel = (effort as? ResolvedField.Selected)
            ?.takeIf { it.value.withoutDefaultSentinel() != null }
            ?.label

        return ResolvedSessionComposerConfig(
            model = model,
            effort = effort,
            mode = mode,
            modeOptions = modeOptions,
            modeConfigId = modeConfigId,
            extraSelects = extraSelects,
            planOn = planOn,
            fastOn = fastOn,
            extraBooleans = extraBooleans,
            optionValues = optionValues,
            chipModelName = chipModelName,
            chipEffortLabel = chipEffortLabel,
        )
    }

    /**
     * Builds the per-field [TurnRunConfig] for `SessionOutbox.Record` / `SendTextRequest`.
     * Untouched fields stay [FieldUpdate.Inherit] so upstream inherits `composerBaseline`.
     */
    fun buildSendConfig(
        edits: SessionComposerEdits,
        pendingOverride: TurnRunConfig?,
        capability: CreationCapability?,
    ): TurnRunConfig {
        val model = if (edits.model.isEdited) edits.model else pendingOverride?.model ?: FieldUpdate.Inherit
        val effort = if (edits.effort.isEdited) edits.effort else pendingOverride?.effort ?: FieldUpdate.Inherit
        val modeId = edits.modeId ?: pendingOverride?.modeId
        val options = (pendingOverride?.configOptionValues.orEmpty() - edits.droppedOptionKeys) + edits.editedOptions
        val effortConfigId = if (effort.isEdited) capability?.reasoningEffortConfigId ?: pendingOverride?.reasoningEffortConfigId else null
        return TurnRunConfig(
            model = model,
            effort = effort,
            modeId = modeId,
            reasoningEffortConfigId = effortConfigId,
            configOptionValues = options,
        )
    }

    private fun extractModelId(choice: RunChoice?, capability: CreationCapability?): String? {
        if (choice == null) return null
        choice.modelId?.takeIf { it.isNotBlank() }?.let { return it }
        val keys = listOfNotNull(capability?.effectiveModelOptionId, "model").distinct()
        return keys.firstNotNullOfOrNull { key -> (choice.configOptionValues[key] as? String)?.takeIf { it.isNotBlank() } }
    }

    private fun extractEffort(choice: RunChoice?, capability: CreationCapability?): String? {
        if (choice == null) return null
        choice.effort?.takeIf { it.isNotBlank() }?.let { return it }
        val keys = reasoningEffortOptionKeys(capability?.effectiveReasoningEffortConfigId)
        return keys.firstNotNullOfOrNull { key -> (choice.configOptionValues[key] as? String)?.takeIf { it.isNotBlank() } }
    }

    private fun matchCatalogModelId(catalogModelName: String, capability: CreationCapability?): String? {
        val models = capability?.models ?: return null
        models.firstOrNull { it.id == catalogModelName }?.let { return it.id }
        val byName = models.filter { it.name.equals(catalogModelName, ignoreCase = true) }
        return if (byName.size == 1) byName.single().id else null
    }

    private fun modelLabel(modelId: String, capability: CreationCapability?, fallbackName: String?): String =
        capability?.models?.firstOrNull { it.id == modelId }?.name ?: fallbackName?.takeIf { it.isNotBlank() } ?: modelId

    private fun choiceLabel(id: String, options: List<CreationChoice>): String =
        options.firstOrNull { it.id == id }?.name ?: id
}
