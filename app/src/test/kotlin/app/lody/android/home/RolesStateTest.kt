package app.lody.android.home

import app.lody.android.create.ComposerRunConfigAction
import app.lody.android.runtime.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RolesStateTest {
    private val scope = RuntimeScope("account-roles", "workspace-roles")
    private val agent = RoleAgent("a1", "Coder", "m1", "Studio", "builtin", "codex")
    private val role = RoleSetting(
        id = "r1",
        ownerUserId = "account-roles",
        shared = false,
        name = "Reviewer",
        description = "Find regressions",
        promptPrefix = "Review carefully.",
        emoji = "🧪",
        revision = 1,
        targets = listOf(RoleSettingTarget("m1", "a1", "Studio", "Coder", RoleTargetState.Configured)),
        raw = """{"id":"r1","ownerUserId":"account-roles","visibility":"private","name":"Reviewer","description":"Find regressions","promptPrefix":"Review carefully.","emoji":"🧪","revision":1,"updatedAt":1,"targets":[{"machineId":"m1","agentConfigId":"a1","machineName":"Studio","agentName":"Coder","state":"configured"}]}""",
    )
    private val snapshot = RoleSettingsSnapshot(listOf(role), listOf(agent))

    private class MemoryStore : SettingsSnapshotStore {
        val values = mutableMapOf<Pair<RuntimeScope, String>, JSONObject>()
        override suspend fun readSettings(scope: RuntimeScope, kind: String): JSONObject? = values[scope to kind]
        override suspend fun writeSettings(scope: RuntimeScope, kind: String, value: JSONObject) {
            values[scope to kind] = value
        }
    }

    @Test fun diskCacheRestoresReadOnlyUntilLiveReadAndPersistsAcceptedSnapshot() = runTest {
        val diskScope = RuntimeScope("account-roles-disk", "workspace-roles-disk")
        val store = MemoryStore()
        store.writeSettings(diskScope, "agent-roles", RoleSettingsJson.encode(snapshot))
        var listed = false
        val liveRole = role.copy(
            name = "Live Reviewer",
            raw = role.raw.replace("\"Reviewer\"", "\"Live Reviewer\""),
        )
        val service = object : RoleSettingsService {
            override suspend fun perform(scope: RuntimeScope, action: RoleSettingsAction): RoleSettingsSnapshot {
                check(action == RoleSettingsAction.List) { "cached snapshot must not authorize write" }
                listed = true
                return snapshot.copy(roles = listOf(liveRole))
            }
        }
        val state = RolesState(service, diskScope, store)
        state.restore()
        assertEquals(listOf("Reviewer"), state.snapshot?.roles?.map { it.name })
        assertFalse(state.live)
        assertFalse(state.perform(RoleSettingsAction.Delete(role), role.id, null))
        assertFalse(listed)
        state.refresh()
        assertTrue(state.live)
        assertEquals(listOf("Live Reviewer"), state.snapshot?.roles?.map { it.name })
        val persisted = RoleSettingsJson.result(store.values.getValue(diskScope to "agent-roles"))
        assertEquals(listOf("Live Reviewer"), persisted.roles.map { it.name })
    }

    @Test fun unknownWriteFailureRollsBackLocksEditorAndReconcilesList() = runTest {
        var stored = snapshot
        val submitted = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var listCalls = 0
        val service = object : RoleSettingsService {
            override suspend fun perform(scope: RuntimeScope, action: RoleSettingsAction): RoleSettingsSnapshot = when (action) {
                RoleSettingsAction.List -> {
                    listCalls++
                    stored
                }

                is RoleSettingsAction.Delete -> {
                    submitted.complete(Unit)
                    finish.await()
                    stored = snapshot.copy(roles = emptyList())
                    throw app.lody.android.runtime.RuntimeException(RuntimeFault("role_write_unknown", RuntimeErrorCategory.BUSINESS))
                }

                else -> error("unexpected action")
            }
        }
        val state = RolesState(service, scope)
        state.refresh()
        assertEquals(1, listCalls)
        val deleting = async { state.perform(RoleSettingsAction.Delete(role), role.id, null) }
        submitted.await()
        assertTrue(state.snapshot!!.roles.isEmpty())
        assertTrue(state.mutating)
        finish.complete(Unit)
        assertFalse(deleting.await())
        assertEquals("role_write_unknown", state.writeError)
        assertTrue(state.uncertain)
        assertEquals(2, listCalls)
        assertTrue(state.snapshot!!.roles.isEmpty())
        assertFalse(state.perform(RoleSettingsAction.Delete(role), role.id, null))
    }

    @Test fun knownWriteRefusalKeepsDraftEditableAndRollsBack() = runTest {
        val service = object : RoleSettingsService {
            override suspend fun perform(scope: RuntimeScope, action: RoleSettingsAction): RoleSettingsSnapshot = when (action) {
                RoleSettingsAction.List -> snapshot
                is RoleSettingsAction.Save -> throw app.lody.android.runtime.RuntimeException(RuntimeFault("role_duplicate", RuntimeErrorCategory.BUSINESS))
                else -> error("unexpected action")
            }
        }
        val state = RolesState(service, scope)
        state.refresh()
        val fields = RoleFields("Duplicate", "", "", false, "🧪")
        val preview = role.copy(name = "Duplicate")
        val save = RoleSettingsAction.Save(role.id, role, fields, listOf(RoleTargetDraftInput("m1", "a1")))
        assertFalse(state.perform(save, role.id, preview))
        assertEquals("role_duplicate", state.writeError)
        assertFalse(state.uncertain)
        assertEquals(listOf("Reviewer"), state.snapshot?.roles?.map { it.name })
    }

    @Test fun roleEditAccessEnforcesOwnershipLimitsAndCacheReadOnlyInvariants() {
        assertEquals(RoleEditAccess.Editable, RoleEditAccess.of(role, "account-roles", live = true, busy = false, uncertain = false))
        assertEquals(RoleEditAccess.ReadOnly.NotOwner, RoleEditAccess.of(role, "other", live = true, busy = false, uncertain = false))
        assertEquals(RoleEditAccess.ReadOnly.Cached, RoleEditAccess.of(role, "account-roles", live = false, busy = false, uncertain = false))
        val oversized = role.copy(name = "a".repeat(RoleEditorDraft.MAX_NAME_LENGTH + 1))
        assertEquals(RoleEditAccess.ReadOnly.ExceedsLimits, RoleEditAccess.of(oversized, "account-roles", live = true, busy = false, uncertain = false))
        assertEquals(RoleEditAccess.Uncertain, RoleEditAccess.of(role, "account-roles", live = true, busy = false, uncertain = true))
    }

    @Test fun roleDraftSeedsConcreteDefaultsAndCarriesCompatibleOptionsAcrossModelSwitch() {
        val cap = codexCapability(machineId = "m1", agentConfigId = "a1")
        val snap = RoleSettingsSnapshot(
            roles = emptyList(),
            agents = listOf(agent),
            capabilities = listOf(cap),
            onlineMachineIds = setOf("m1"),
        )
        val draft = RoleEditorDraft(base = null, snapshot = snap)
        assertEquals(1, draft.targets.size)
        val seeded = draft.targets.first()
        assertEquals("gpt-5.4", seeded.modelId)
        assertEquals("agent-auto-review", seeded.modeId)
        assertEquals("high", seeded.configOptionValues["reasoning_effort"])
        assertEquals(false, seeded.configOptionValues["fast-mode"])

        draft.apply(ComposerRunConfigAction.PickEffort("xhigh"), "m1")
        draft.apply(ComposerRunConfigAction.ToggleFast(true), "m1")
        assertEquals("xhigh", draft.targets.first().configOptionValues["reasoning_effort"])
        assertEquals(true, draft.targets.first().configOptionValues["fast-mode"])

        // Switching to a model that does not support xhigh or fast-mode drops incompatible pins and re-seeds defaults.
        draft.apply(ComposerRunConfigAction.PickModel("gpt-5.3-codex-spark"), "m1")
        val after = draft.targets.first()
        assertEquals("gpt-5.3-codex-spark", after.modelId)
        assertEquals("low", after.configOptionValues["reasoning_effort"])
        assertNull(after.configOptionValues["fast-mode"])
    }

    @Test fun acpAgentStoresModelAndPermissionInConfigOptionsAndStripsSensitiveKeys() {
        val acpAgent = RoleAgent("acp1", "Custom ACP", "m1", "Studio", "registry", "custom-acp")
        val acpCap = CreationCapability(
            machineId = "m1",
            cliType = "registry",
            agentType = "custom-acp",
            models = listOf(CreationChoice("acp-pro", "ACP Pro"), CreationChoice("acp-fast", "ACP Fast")),
            modes = emptyList(),
            efforts = emptyMap(),
            agentConfigId = "acp1",
            defaultModelId = "acp-pro",
            modelOptionId = "model_selector",
            permissionOption = CreationSelectOption(
                id = "permission_mode",
                name = "Permission",
                category = "_permission",
                currentValue = "ask",
                options = listOf(CreationChoice("ask", "Ask"), CreationChoice("auto", "Auto")),
            ),
        )
        val draft = RoleEditorDraft(
            base = null,
            snapshot = RoleSettingsSnapshot(emptyList(), listOf(acpAgent), listOf(acpCap), setOf("m1")),
        )
        assertNull(draft.targets.first().modelId)
        assertEquals("acp-pro", draft.targets.first().configOptionValues["model_selector"])
        assertEquals("ask", draft.targets.first().configOptionValues["permission_mode"])

        draft.apply(ComposerRunConfigAction.PickModel("acp-fast"), "m1")
        draft.apply(ComposerRunConfigAction.PickMode("auto"), "m1")
        draft.apply(ComposerRunConfigAction.PickOption("private_cookie", "secret"), "m1")

        val savedRun = draft.buildSaveTargets().first().runConfig
        assertNull(savedRun.modelId)
        assertNull(savedRun.modeId)
        assertEquals("acp-fast", savedRun.options["model_selector"])
        assertEquals("auto", savedRun.options["permission_mode"])
        assertNull(savedRun.options["private_cookie"])
    }

    @Test fun roleDraftAddMachineSuggestsMatchingAgentAndIsolatesCollidingAliases() {
        val m2Codex = RoleAgent("a2", "Coder", "m2", "Mini", "builtin", "codex")
        val m2Claude = RoleAgent("a3", "Claude", "m2", "Mini", "builtin", "claude")
        val cap1 = codexCapability(machineId = "m1", agentConfigId = "a1")
        val cap2 = codexCapability(machineId = "m2", agentConfigId = "a2")
        val existing = role.copy(id = "r-existing", name = "Planner")
        val snap = RoleSettingsSnapshot(
            roles = listOf(existing),
            agents = listOf(agent, m2Claude, m2Codex),
            capabilities = listOf(cap1, cap2),
            onlineMachineIds = setOf("m1", "m2"),
        )
        val draft = RoleEditorDraft(base = null, snapshot = snap, defaultMachineId = "m1")
        draft.name = "Reviewer"
        draft.apply(ComposerRunConfigAction.PickEffort("medium"), "m1")
        draft.addMachine("m2")

        assertEquals(2, draft.targets.size)
        val second = draft.targets[1]
        assertEquals("m2", second.machineId)
        assertEquals("a2", second.agentConfigId)
        assertEquals("gpt-5.4", second.modelId)
        assertEquals("medium", second.configOptionValues["reasoning_effort"])

        // Only the colliding target's machineId is flagged (m1 must stay clean).
        draft.setAlias("Reviewer Studio", "m1")
        draft.setAlias("Planner", "m2")
        assertEquals(setOf("m2"), draft.collidingAliasMachineIds())
        assertTrue(RoleValidationError.AliasTaken in draft.validationErrors())
        assertFalse(draft.isValid)

        draft.setAlias("Reviewer Mini", "m2")
        assertTrue(draft.collidingAliasMachineIds().isEmpty())
        assertTrue(draft.isValid)
        val savedTargets = draft.buildSaveTargets()
        assertEquals("Reviewer Studio", savedTargets[0].alias)
        assertEquals("Reviewer Mini", savedTargets[1].alias)

        // Dropping back to single-target omits alias on save.
        draft.removeMachine("m2")
        assertNull(draft.buildSaveTargets().first().alias)
    }

    @Test fun roleDraftDetectsUnsupportedPinsAndRoleSettingsJsonRoundTripsCapabilitiesAndTargets() {
        val cap = codexCapability(machineId = "m1", agentConfigId = "a1")
        val savedRole = role.copy(
            targets = listOf(
                RoleSettingTarget(
                    machineId = "m1",
                    agentConfigId = "a1",
                    machineName = "Studio",
                    agentName = "Coder",
                    state = RoleTargetState.Configured,
                    alias = "studio-rev",
                    runConfig = RoleRunConfig(
                        modelId = "deprecated-model",
                        modeId = "agent-full-access",
                        options = mapOf("reasoning_effort" to "ultra", "api_key" to "must-strip"),
                    ),
                ),
            ),
            raw = "",
        )
        val snap = RoleSettingsSnapshot(
            roles = listOf(savedRole),
            agents = listOf(agent),
            capabilities = listOf(cap),
            onlineMachineIds = setOf("m1"),
        )
        val draft = RoleEditorDraft(base = savedRole, snapshot = snap)
        assertNull(draft.targets.first().configOptionValues["api_key"])
        val issues = draft.issuesFor(draft.targets.first())
        assertTrue(issues.any { it == RoleRunConfigIssue.ModelUnsupported("deprecated-model") })
        assertTrue(issues.any { it == RoleRunConfigIssue.OptionValueUnsupported("reasoning_effort", "ultra") })

        val encoded = RoleSettingsJson.encode(snap)
        val decoded = RoleSettingsJson.result(encoded)
        assertEquals(setOf("m1"), decoded.onlineMachineIds)
        assertEquals(1, decoded.capabilities.size)
        assertEquals("deprecated-model", decoded.roles.first().targets.first().runConfig.modelId)
        assertEquals("studio-rev", decoded.roles.first().targets.first().alias)

        val saveReq = RoleSettingsJson.request(draft.buildSaveAction("account-roles").first.copy(base = decoded.roles.first()))
        val targetsJson = saveReq.getJSONArray("targets")
        assertEquals(1, targetsJson.length())
        assertEquals("deprecated-model", targetsJson.getJSONObject(0).getJSONObject("runConfig").getString("modelId"))
    }

    private fun codexCapability(machineId: String, agentConfigId: String): CreationCapability = CreationCapability(
        machineId = machineId,
        cliType = "builtin",
        agentType = "codex",
        models = listOf(
            CreationChoice("gpt-5.4", "GPT-5.4"),
            CreationChoice("gpt-5.3-codex-spark", "GPT-5.3 Codex Spark"),
        ),
        modes = listOf(
            CreationChoice("read-only", "Read Only"),
            CreationChoice("agent-auto-review", "Auto Review"),
            CreationChoice("agent-full-access", "Full Access"),
        ),
        efforts = mapOf(
            "gpt-5.4" to listOf("low", "medium", "high", "xhigh"),
            "gpt-5.3-codex-spark" to listOf("low", "medium"),
        ),
        agentConfigId = agentConfigId,
        defaultModelId = "gpt-5.4",
        defaultEfforts = listOf("low", "medium", "high", "xhigh"),
        switches = listOf(
            CreationConfigOption(
                id = "fast-mode",
                category = null,
                type = "boolean",
                currentValue = false,
                name = "Fast",
            ),
        ),
        fastModes = mapOf(
            "gpt-5.4" to true,
            "gpt-5.3-codex-spark" to false,
        ),
        defaultEffort = "high",
    )
}
