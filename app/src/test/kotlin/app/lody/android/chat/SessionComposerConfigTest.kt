package app.lody.android.chat

import app.lody.android.runtime.CreationCapability
import app.lody.android.runtime.CreationChoice
import app.lody.android.runtime.CreationConfigOption
import app.lody.android.runtime.CreationSelectOption
import app.lody.android.runtime.FieldUpdate
import app.lody.android.runtime.RoleSend
import app.lody.android.runtime.RunChoice
import app.lody.android.runtime.SendTextRequest
import app.lody.android.runtime.SessionMessage
import app.lody.android.runtime.SessionSnapshot
import app.lody.android.runtime.TurnRunConfig
import app.lody.android.runtime.encodeSendTextPayload
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionComposerConfigTest {
    private val codexCapability = CreationCapability(
        machineId = "m1",
        cliType = "builtin",
        agentType = "codex",
        models = listOf(
            CreationChoice("gpt-5-mini", "GPT-5 Mini"),
            CreationChoice("gpt-5.4", "GPT-5.4"),
            CreationChoice("o1-basic", "o1 Basic"),
        ),
        modes = listOf(
            CreationChoice("read-only", "Read only"),
            CreationChoice("agent-auto-review", "Auto"),
        ),
        efforts = mapOf(
            "gpt-5-mini" to listOf("low", "medium"),
            "gpt-5.4" to listOf("low", "medium", "high", "xhigh"),
            "o1-basic" to emptyList(),
        ),
        agentConfigId = "a-codex",
        defaultModelId = "gpt-5-mini",
        defaultEfforts = listOf("low", "medium", "high"),
        defaultEffort = "low",
        switches = listOf(
            CreationConfigOption("collaboration_mode", "collaboration_mode", "select", "default", listOf("default", "plan"), name = "Collaboration"),
            CreationConfigOption("fast-mode", null, "boolean", false, name = "Fast"),
            CreationConfigOption("web_search", null, "boolean", false, name = "Web search"),
        ),
        fastModes = mapOf("gpt-5-mini" to false, "gpt-5.4" to true),
        effortOption = CreationSelectOption(
            id = "reasoning_effort",
            name = "Reasoning effort",
            category = "thought_level",
            currentValue = "low",
            options = listOf(
                CreationChoice("low", "Low"),
                CreationChoice("medium", "Medium"),
                CreationChoice("high", "High"),
                CreationChoice("xhigh", "Extra High"),
            ),
        ),
        extraSelectOptions = listOf(
            CreationSelectOption(
                id = "verbosity",
                name = "Verbosity",
                category = null,
                currentValue = "balanced",
                options = listOf(
                    CreationChoice("concise", "Concise"),
                    CreationChoice("balanced", "Balanced"),
                    CreationChoice("detailed", "Detailed"),
                ),
            ),
        ),
    )

    private fun resolve(
        state: SessionComposerConfigState = SessionComposerConfigState(),
        isDraftTab: Boolean = false,
        catalogModelName: String? = "GPT-5.4",
        pendingOverride: TurnRunConfig? = null,
        capability: CreationCapability? = codexCapability,
    ): ResolvedSessionComposerConfig = state.resolve(
        isDraftTab = isDraftTab,
        catalogModelName = catalogModelName,
        pendingOverride = pendingOverride,
        capability = capability,
    )

    private fun snapshot(
        composer: RunChoice? = null,
        turnKey: String? = null,
        messages: List<SessionMessage> = emptyList(),
        status: String = "live",
    ) = SessionSnapshot(
        id = "s1",
        status = status,
        messages = messages,
        composer = composer,
        composerTurnKey = turnKey,
    )

    @Test
    fun existingSessionNeverGuessesLowOrDefaultsBeforeInitialSyncArrives() {
        val resolved = resolve(SessionComposerConfigState())

        assertEquals(ResolvedField.LabelOnly("GPT-5.4"), resolved.model)
        assertEquals("GPT-5.4", resolved.chipModelName)
        assertEquals(ResolvedField.Unresolved, resolved.effort)
        assertNull(resolved.chipEffortLabel)
        assertEquals(ResolvedField.Unresolved, resolved.mode)
        assertEquals(ResolvedField.Unresolved, resolved.extraSelects["verbosity"])
        assertNull(resolved.planOn)
        assertNull(resolved.fastOn)
        assertNull(resolved.extraBooleans["web_search"])
    }

    @Test
    fun desktopCreatedAndLegacySessionsResolveActualValuesAndKeepMissingFieldsUnresolved() {
        // 1. Desktop session with explicit composer snapshot resolves immediately without sending.
        val synced = SessionComposerConfigState().onSnapshot(
            snapshot(
                composer = RunChoice(
                    modelId = "gpt-5.4",
                    modeId = "agent-auto-review",
                    effort = "medium",
                    configOptionValues = mapOf("verbosity" to "concise", "web_search" to true),
                ),
                turnKey = "turn:u1",
                messages = listOf(SessionMessage("u1", "user", "hi", streaming = false)),
            ),
            queueEditing = false,
        )
        val desktop = resolve(synced)
        assertEquals(ResolvedField.Selected("gpt-5.4", "GPT-5.4"), desktop.model)
        assertEquals(ResolvedField.Selected("medium", "Medium"), desktop.effort)
        assertEquals("Medium", desktop.chipEffortLabel)
        assertEquals(ResolvedField.Selected("agent-auto-review", "Auto"), desktop.mode)
        assertEquals(ResolvedField.Selected("concise", "Concise"), desktop.extraSelects["verbosity"])
        assertEquals(true, desktop.extraBooleans["web_search"])
        assertEquals(false, desktop.planOn)
        assertEquals(false, desktop.fastOn)

        // 2. Partial composer recovers medium effort & mode from transcript history instead of probe default "low".
        val legacyHistory = SessionComposerConfigState().onSnapshot(
            snapshot(
                composer = RunChoice(modelId = "gpt-5.4"),
                turnKey = "turn:u1",
                messages = listOf(
                    SessionMessage("u1", "user", "hi", streaming = false, metadata = mapOf("modeId" to "agent-auto-review")),
                    SessionMessage("a1", "assistant", "hello", streaming = false, metadata = mapOf("modelId" to "gpt-5.4", "name" to "GPT-5.4", "thoughtLevel" to "medium")),
                ),
            ),
            queueEditing = false,
        )
        val recovered = resolve(legacyHistory)
        assertEquals(ResolvedField.Selected("medium", "Medium"), recovered.effort)
        assertEquals(ResolvedField.Selected("agent-auto-review", "Auto"), recovered.mode)

        // 3. History that genuinely omits effort & verbosity stays Unresolved rather than fabricating probe defaults.
        val missingFields = SessionComposerConfigState().onSnapshot(
            snapshot(
                composer = RunChoice(modelId = "gpt-5-mini"),
                turnKey = "turn:u1",
                messages = listOf(SessionMessage("u1", "user", "hi", streaming = false)),
            ),
            queueEditing = false,
        )
        val missing = resolve(missingFields, catalogModelName = "GPT-5 Mini")
        assertEquals(ResolvedField.Selected("gpt-5-mini", "GPT-5 Mini"), missing.model)
        assertEquals(ResolvedField.Unresolved, missing.effort)
        assertEquals(ResolvedField.Unresolved, missing.extraSelects["verbosity"])

        // 4. Stored legacy values not present in current capability still display accurately.
        val retiredValues = SessionComposerConfigState().onSnapshot(
            snapshot(
                composer = RunChoice(
                    modelId = "gpt-4.5-legacy",
                    modeId = "legacy-mode",
                    effort = "ultra",
                    configOptionValues = mapOf("verbosity" to "terse-v1"),
                ),
                turnKey = "turn:u1",
                messages = listOf(SessionMessage("u1", "user", "hi", streaming = false)),
            ),
            queueEditing = false,
        )
        val retired = resolve(retiredValues, catalogModelName = null)
        assertEquals(ResolvedField.Selected("gpt-4.5-legacy", "gpt-4.5-legacy"), retired.model)
        assertEquals(ResolvedField.Selected("ultra", "ultra"), retired.effort)
        assertEquals(ResolvedField.Selected("legacy-mode", "legacy-mode"), retired.mode)
        assertEquals(ResolvedField.Selected("terse-v1", "terse-v1"), retired.extraSelects["verbosity"])
    }

    @Test
    fun stateReducerPreservesEditsAndUnpinnedRoleAcrossLateInitialSyncAndResetsOnNewerTurn() {
        // User edits Mode, picks an explicit None (or unpinned Role), and toggles MCP before initial sync arrives.
        var state = SessionComposerConfigState()
            .edit { it.withMode("read-only", permissionConfigId = null) }
            .pickRole(SessionRoles.Pick.None)
            .pickMcp(listOf("mcp-local"))

        // Initial sync arrives (null -> turn:u1) carrying durableRole + durableMcpIds + GPT-5.4 / Medium:
        // MUST preserve all explicit pre-sync user picks while filling untouched model/effort.
        state = state.onSnapshot(
            snapshot(
                composer = RunChoice(
                    modelId = "gpt-5.4",
                    modeId = "agent-auto-review",
                    effort = "medium",
                    agentRoleId = "reviewer",
                    roleKnown = true,
                    mcpServerIds = listOf("mcp-remote"),
                ),
                turnKey = "turn:u1",
                messages = listOf(SessionMessage("u1", "user", "hi", streaming = false)),
            ),
            queueEditing = false,
        )
        val afterInitialSync = resolve(state)
        assertEquals(ResolvedField.Selected("gpt-5.4", "GPT-5.4"), afterInitialSync.model)
        assertEquals(ResolvedField.Selected("medium", "Medium"), afterInitialSync.effort)
        assertEquals(ResolvedField.Selected("read-only", "Read only"), afterInitialSync.mode)
        assertEquals(SessionRoles.Pick.None, state.pickedRole)
        assertEquals(listOf("mcp-local"), state.pickedMcpIds)

        // Transient disconnect frame (composerTurnKey == null) keeps latestTurnKey and overrides intact.
        state = state.onSnapshot(snapshot(composer = null, turnKey = null, status = "syncing"), queueEditing = false)
        assertEquals("turn:u1", state.latestTurnKey)
        assertEquals("read-only", state.edits.modeId)
        assertEquals(SessionRoles.Pick.None, state.pickedRole)

        val provider = app.lody.android.runtime.CreationAgent("other", "Other", "m", "builtin", "claude")
        state = state.pickMcp(listOf("mcp-local")).onAgentSwitched(provider)
        assertFalse(state.edits.hasEdits)
        assertNull(state.durableRole)
        assertEquals(listOf("mcp-local"), state.pickedMcpIds)
        val staged = state.stashForQueueEdit()
        state = state.enterQueueEdit(SessionComposerEdits(), roleId = "writer")
        assertNull(state.stagedAgent)
        state = state.restoreFromQueueEdit(staged)
        assertEquals(provider, state.stagedAgent)
        assertNull(state.pickedRole)

        // Queue edit stash & restore while a newer turn arrives concurrently drops stale stashed edits.
        val stash = state.stashForQueueEdit()
        state = state.enterQueueEdit(SessionComposerEdits.fromExplicit("gpt-5-mini", "low", null, emptyMap()), roleId = "writer")
        state = state.onSnapshot(
            snapshot(
                composer = RunChoice(modelId = "gpt-5.4", modeId = "agent-auto-review", effort = "high"),
                turnKey = "turn:u2",
                messages = listOf(SessionMessage("u2", "user", "next", streaming = false)),
            ),
            queueEditing = true,
        )
        // While queue-editing, the queued item's edits stay undisturbed.
        assertEquals(FieldUpdate.Set("gpt-5-mini"), state.edits.model)
        assertEquals(SessionRoles.Pick.Role("writer"), state.pickedRole)
        // Exiting queue edit notices turn:u2 superseded turn:u1 and resets cleanly.
        state = state.restoreFromQueueEdit(stash)
        assertNull(state.stagedAgent)
        assertFalse(state.edits.hasEdits)
        assertNull(state.pickedRole)
        assertNull(state.pickedMcpIds)
        assertEquals("turn:u2", state.latestTurnKey)

        // Outside queue editing, a genuinely newer turn (turn:u2 -> turn:u3) resets synchronously.
        state = state.edit { it.withEffort("low", codexCapability) }.pickRole(SessionRoles.Pick.Role("r1"))
        state = state.onSnapshot(
            snapshot(
                composer = RunChoice(modelId = "gpt-5.4", effort = "medium"),
                turnKey = "turn:u3",
                messages = listOf(SessionMessage("u3", "user", "third", streaming = false)),
            ),
            queueEditing = false,
        )
        assertFalse(state.edits.hasEdits)
        assertNull(state.pickedRole)
        assertEquals(ResolvedField.Selected("medium", "Medium"), resolve(state).effort)
    }

    @Test
    fun perFieldSendPayloadOmitsUntouchedFieldsAndDropsIncompatibleEffortAndFastModeOnModelSwitch() {
        // 1. Untouched session: nothing sent so upstream inherits composerBaseline.
        val untouched = SessionComposerConfig.buildSendConfig(SessionComposerEdits(), null, codexCapability)
        assertFalse(untouched.hasOverrides)
        val untouchedWire = encodeSendTextPayload(sendRequest(untouched))
        assertFalse(untouchedWire.has("switchAgentConfigId"))
        val switchWire = encodeSendTextPayload(sendRequest(untouched).copy(
            switchAgent = true, agentConfigId = "codex-work", resume = "old-runtime",
        ))
        assertEquals("codex-work", switchWire.getString("switchAgentConfigId"))
        assertFalse(switchWire.has("resume"))
        assertFalse(untouchedWire.has("modelId"))
        assertFalse(untouchedWire.has("effort"))
        assertFalse(untouchedWire.has("modeId"))
        assertFalse(untouchedWire.has("configOptionValues"))

        // 2. Editing only dynamic options MUST NOT send modelId: null or effort: null.
        val dynamicSend = SessionComposerConfig.buildSendConfig(
            SessionComposerEdits().withOption("verbosity", "detailed").withOption("web_search", true),
            null,
            codexCapability,
        )
        assertEquals(FieldUpdate.Inherit, dynamicSend.model)
        assertEquals(FieldUpdate.Inherit, dynamicSend.effort)
        val dynamicWire = encodeSendTextPayload(sendRequest(dynamicSend))
        assertFalse(dynamicWire.has("modelId"))
        assertFalse(dynamicWire.has("effort"))
        assertEquals("detailed", dynamicWire.getJSONObject("configOptionValues").getString("verbosity"))
        assertEquals(true, dynamicWire.getJSONObject("configOptionValues").getBoolean("web_search"))

        // 3. Switching model to one that still supports current effort ("medium") keeps effort Inherit.
        val compatibleSend = SessionComposerConfig.buildSendConfig(
            SessionComposerEdits().withModel("gpt-5-mini", currentEffort = "medium", capability = codexCapability),
            null,
            codexCapability,
        )
        assertEquals(FieldUpdate.Set("gpt-5-mini"), compatibleSend.model)
        assertEquals(FieldUpdate.Inherit, compatibleSend.effort)
        val compatibleWire = encodeSendTextPayload(sendRequest(compatibleSend))
        assertEquals("gpt-5-mini", compatibleWire.getString("modelId"))
        assertFalse(compatibleWire.has("effort"))

        // 4. Switching from gpt-5.4 (xhigh + fast-mode=true) to gpt-5-mini (max medium, fast=false):
        //    explicitly clears effort on wire AND drops inherited fast-mode=true from optionValues.
        val syncedWithFast = SessionComposerConfigState().onSnapshot(
            snapshot(
                composer = RunChoice(
                    modelId = "gpt-5.4",
                    effort = "xhigh",
                    configOptionValues = mapOf("fast-mode" to true),
                ),
                turnKey = "turn:u1",
            ),
            queueEditing = false,
        ).edit { it.withModel("gpt-5-mini", currentEffort = "xhigh", capability = codexCapability) }

        val resolvedAfterSwitch = resolve(syncedWithFast)
        assertEquals(ResolvedField.Unresolved, resolvedAfterSwitch.effort)
        assertFalse("fast-mode" in resolvedAfterSwitch.optionValues)
        assertNull(resolvedAfterSwitch.fastOn)

        val incompatibleSend = syncedWithFast.buildSendConfig(null, codexCapability)
        assertEquals(FieldUpdate.Set("gpt-5-mini"), incompatibleSend.model)
        assertEquals(FieldUpdate.Clear, incompatibleSend.effort)
        val incompatibleWire = encodeSendTextPayload(sendRequest(incompatibleSend))
        assertEquals("gpt-5-mini", incompatibleWire.getString("modelId"))
        assertTrue(incompatibleWire.has("effort"))
        assertEquals(JSONObject.NULL, incompatibleWire.get("effort"))
    }

    @Test
    fun draftTabUsesProviderDefaultsWithoutCarryingProbeEffortAcrossModels() {
        val draft = resolve(SessionComposerConfigState(), isDraftTab = true, catalogModelName = null)
        assertEquals(ResolvedField.Selected("gpt-5-mini", "GPT-5 Mini"), draft.model)
        assertEquals(ResolvedField.Selected("low", "Low"), draft.effort)
        assertEquals(ResolvedField.Selected("agent-auto-review", "Auto"), draft.mode)
        assertEquals(ResolvedField.Selected("balanced", "Balanced"), draft.extraSelects["verbosity"])

        // Switching draft Tab model from probe default (gpt-5-mini) to gpt-5.4 must NOT apply gpt-5-mini's defaultEffort ("low").
        val switchedDraft = resolve(
            SessionComposerConfigState(edits = SessionComposerEdits(model = FieldUpdate.Set("gpt-5.4"))),
            isDraftTab = true,
            catalogModelName = null,
        )
        assertEquals(ResolvedField.Selected("gpt-5.4", "GPT-5.4"), switchedDraft.model)
        assertEquals(ResolvedField.Unresolved, switchedDraft.effort)
    }

    @Test
    fun providerRealDefaultOptionIsPreservedWithoutFallingThroughToProbeDefault() {
        val claudeCapability = CreationCapability(
            machineId = "m1",
            cliType = "builtin",
            agentType = "claude",
            models = listOf(CreationChoice("opus", "Claude Opus")),
            modes = listOf(CreationChoice("default", "Manual"), CreationChoice("auto", "Auto")),
            efforts = mapOf("opus" to listOf("default", "low", "medium", "high")),
            defaultModelId = "opus",
            defaultEffort = "low",
            reasoningEffortConfigId = "effort",
            effortOption = CreationSelectOption(
                id = "effort",
                name = "Effort",
                category = "thought_level",
                currentValue = "low",
                options = listOf(
                    CreationChoice("default", "Default"),
                    CreationChoice("low", "Low"),
                    CreationChoice("medium", "Medium"),
                    CreationChoice("high", "High"),
                ),
            ),
        )
        val state = SessionComposerConfigState().onSnapshot(
            snapshot(
                composer = RunChoice(modelId = "opus", modeId = "default", effort = "default"),
                turnKey = "turn:u1",
                messages = listOf(SessionMessage("u1", "user", "hi", streaming = false)),
            ),
            queueEditing = false,
        )
        val resolved = resolve(state, catalogModelName = "Claude Opus", capability = claudeCapability)
        assertEquals(ResolvedField.Selected("default", "Manual"), resolved.mode)
        assertEquals(ResolvedField.Selected("default", "Default"), resolved.effort)
        // Chip suppresses raw "default" effort without falling through to capability.defaultEffort ("low").
        assertNull(resolved.chipEffortLabel)
        assertNull(claudeCapability.resolvedEffort("opus", "default"))
    }

    private fun sendRequest(runConfig: TurnRunConfig) = SendTextRequest(
        sessionId = "s1",
        turnId = "00000000-0000-4000-8000-000000000001",
        text = "hello",
        machineId = "m1",
        cliType = "builtin",
        agentType = "codex",
        runConfig = runConfig,
        role = RoleSend.Inherit,
    )
}
