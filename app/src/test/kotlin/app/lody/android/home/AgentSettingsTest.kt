package app.lody.android.home

import app.lody.android.runtime.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AgentSettingsTest {
    private val scope = RuntimeScope("account", "workspace")
    private val machine = ProviderMachine("machine", "Computer", "darwin", false, true, true)
    private val provider = AgentProvider("provider", machine.id, "Codex", "Original prompt", "builtin", "codex", "", emptyList(), false)
    private fun snapshot(machine: ProviderMachine = this.machine, providers: List<AgentProvider> = listOf(provider)) = AgentProviders(listOf(machine), providers, emptyList(), listOf(ProviderCatalogEntry("codex", "Codex", "builtin", "codex")))

    @Test fun unknownMutationDisablesFurtherWritesUntilExplicitReadAndNeverReplays() = runTest {
        var stored = snapshot()
        val service = object : AgentProviderService {
            override suspend fun perform(scope: RuntimeScope, action: ProviderAction): AgentProviders = when (action) {
                ProviderAction.List -> stored
                is ProviderAction.Delete -> {
                    check(stored.providers.any { it.id == action.base.id }) { "unexpected replay" }
                    stored = snapshot(providers = emptyList())
                    throw app.lody.android.runtime.RuntimeException(RuntimeFault("provider_write_unknown", RuntimeErrorCategory.BUSINESS))
                }
                else -> error("unexpected action")
            }
        }
        val state = AgentSettingsState(service, scope)
        state.refresh()
        assertTrue(state.canManage(machine))
        assertFalse(state.perform(ProviderAction.Delete(provider)))
        assertEquals("provider_write_unknown", state.error)
        assertFalse(state.canManage(machine))
        assertFalse(state.perform(ProviderAction.Delete(provider)))
        assertEquals(listOf(provider), state.snapshot?.providers)
        state.refresh()
        assertEquals(emptyList<AgentProvider>(), state.snapshot?.providers)
        assertTrue(state.canManage(machine))
    }

    @Test fun foreignOrOfflineMachineDoesNotPermitMutation() = runTest {
        for (restricted in listOf(machine.copy(readOnly = true), machine.copy(online = false))) {
            val state = AgentSettingsState(object : AgentProviderService {
                override suspend fun perform(scope: RuntimeScope, action: ProviderAction): AgentProviders {
                    check(action == ProviderAction.List) { "unauthorized mutation" }
                    return snapshot(restricted)
                }
            }, scope)
            state.refresh()
            assertFalse(state.canManage(restricted))
            assertFalse(state.perform(ProviderAction.Delete(provider)))
            assertEquals(listOf(provider), state.snapshot?.providers)
        }
    }

    @Test fun pendingMutationRejectsDuplicateAndQueuesTargetInvalidation() = runTest {
        val submitted = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var stored = snapshot()
        val state = AgentSettingsState(object : AgentProviderService {
            override suspend fun perform(scope: RuntimeScope, action: ProviderAction): AgentProviders {
                if (action == ProviderAction.List || action is ProviderAction.ListMachine) return stored
                check(action is ProviderAction.Delete)
                submitted.complete(Unit)
                finish.await()
                stored = snapshot(providers = emptyList())
                return stored
            }
        }, scope)
        state.refresh()
        val writing = async { state.perform(ProviderAction.Delete(provider)) }
        submitted.await()
        assertTrue(state.busy)
        val refreshing = async { state.refresh(machine.id) }
        assertFalse(state.perform(ProviderAction.Delete(provider)))
        // The pending delete already shows: the provider leaves the list before the write lands.
        assertEquals(emptyList<AgentProvider>(), state.snapshot?.providers)
        finish.complete(Unit)
        assertTrue(writing.await())
        refreshing.await()
        assertFalse(state.busy)
        assertEquals(emptyList<AgentProvider>(), state.snapshot?.providers)
    }

    @Test fun machineThatRefusesAgentChangesStillAllowsRefreshButNeverReceivesWrites() = runTest {
        for (block in listOf("outdated", "encrypted", "not-owner")) {
            val blocked = machine.copy(agentBlock = block)
            val state = AgentSettingsState(object : AgentProviderService {
                override suspend fun perform(scope: RuntimeScope, action: ProviderAction): AgentProviders {
                    check(action == ProviderAction.List || action is ProviderAction.Refresh) { "write sent to a machine that refuses Agent changes" }
                    return snapshot(blocked)
                }
            }, scope)
            state.refresh()
            assertFalse(state.canChange(blocked))
            assertTrue(state.canManage(blocked))
            assertFalse(state.perform(ProviderAction.Delete(provider)))
            assertFalse(state.perform(ProviderAction.Save(machine.id, provider.id, provider, ProviderFields("New", "", "builtin", "codex", "", emptyList()))))
            assertEquals(listOf(provider), state.snapshot?.providers)
        }
    }
    @Test fun publishedMachineKeepsOnlyKnownAgentBlocks() {
        fun parsed(block: String?) = AgentProviderJson.result(org.json.JSONObject(
            """{"machines":[{"id":"m","name":"M","os":"darwin","readOnly":false,"online":true,"supportsSetup":true${block?.let { ""","agentBlock":"$it"""" } ?: ""}}],"providers":[],"setups":[],"catalog":[]}"""
        )).machines.single().agentBlock
        assertEquals("outdated", parsed("outdated"))
        assertNull(parsed(null))
        assertNull(parsed("anything-else"))
    }
    @Test fun existingCustomAgentMayKeepItsStoredLaunchCommand() {
        val custom = provider.copy(cliType = "custom", agentType = "custom-provider")
        val existing = ProviderDraftState(machine = machine, base = custom, selectedOption = null, presets = emptyList())
        existing.name = "Renamed"
        assertTrue(existing.isValid)
        existing.commandLine = "\"unterminated"
        assertFalse(existing.isValid)
        val created = ProviderDraftState(machine = machine, base = null, selectedOption = ProviderCatalogEntry("custom", "Custom", "custom", "custom-provider"), presets = emptyList())
        created.name = "New"
        assertFalse(created.isValid)
    }
    @Test fun providerSnapshotAndCommandsPreserveOpaqueArgumentsAndConflictBase() {
        val custom = provider.copy(cliType = "custom", agentType = "custom-provider", command = "agent", args = listOf("--path", "/a folder", ""))
        val fields = ProviderFields("New name", custom.prompt, custom.cliType, custom.agentType, custom.command, custom.args)
        val command = AgentProviderJson.request(ProviderAction.Save(machine.id, custom.id, custom, fields))
        assertEquals("Original prompt", command.getJSONObject("base").getString("prompt"))
        assertEquals("Codex", command.getJSONObject("base").getString("name"))
        assertEquals("/a folder", command.getJSONObject("fields").getJSONArray("args").getString(1))
        assertEquals("", command.getJSONObject("fields").getJSONArray("args").getString(2))
        assertFalse(command.has("workspaceId"))
        assertFalse(command.has("userId"))
        assertTrue(fields.valid)
        assertFalse(fields.copy(command = "").valid)
        assertFalse(fields.copy(args = List(129) { "argument" }).valid)
        val removal = AgentProviderJson.request(ProviderAction.Delete(custom))
        assertEquals(setOf("action", "base"), removal.keys().asSequence().toSet())
    }
    @Test fun quotaDisplayRequiresExactEligibleConfigAndPreservesZeroWindows() {
        val json = org.json.JSONObject("""{"agentUsage":{"machine":{"configs":[{"id":"provider","provider":"codex","eligible":true}],"quotas":[{"provider":"codex","agentConfigId":"provider","windows":[{"usedPercent":0,"duration":18000}]},{"provider":"codex","agentConfigId":"other","windows":[{"usedPercent":90}]}]}}}""")
        val usage = ProviderUsageJson.parse(json).getValue("machine")
        assertEquals(1, usage.forProvider(provider).size)
        assertEquals(0.0, usage.forProvider(provider).single().windows.single().usedPercent, 0.0)
        assertTrue(usage.forProvider(provider.copy(id = "other")).isEmpty())
        assertTrue(usage.forProvider(provider.copy(agentType = "claude")).isEmpty())
        assertTrue(usage.copy(configs = usage.configs.map { it.copy(eligible = false) }).forProvider(provider).isEmpty())
        assertTrue(ProviderUsageJson.parse(org.json.JSONObject()).isEmpty())
    }

    @Test fun targetMutationPreservesOtherMachineProvidersWithoutReadingThem() = runTest {
        val other = machine.copy(id = "other")
        val otherProvider = provider.copy(id = "other-provider", machineId = other.id)
        var wrote = false
        val state = AgentSettingsState(object : AgentProviderService {
            override suspend fun perform(scope: RuntimeScope, action: ProviderAction): AgentProviders {
                if (action == ProviderAction.List) {
                    check(!wrote) { "unrelated machine read after write" }
                    return snapshot().copy(machines = listOf(machine, other), providers = listOf(provider, otherProvider))
                }
                wrote = true
                return snapshot(providers = emptyList()).copy(machines = listOf(machine, other))
            }
        }, scope)
        state.refresh()
        assertTrue(state.perform(ProviderAction.Delete(provider)))
        assertEquals(emptyList<AgentProvider>(), state.snapshot!!.providers.filter { it.machineId == machine.id })
        assertEquals(listOf(otherProvider), state.snapshot!!.providers.filter { it.machineId == other.id })
        assertTrue(state.canManage(other))
    }

    @Test fun advancedSavePreservesKeepReplaceAndRemoveSemanticsWithConflictRevision() {
        val fields = ProviderFields("Provider", "", "builtin", "codex", "", emptyList(), ProviderAdvanced(
            detailRevision = "opaque-revision", envPatch = mapOf("REPLACE" to "synthetic", "EMPTY" to "", "REMOVE" to null),
            runtimePaths = mapOf("codexPath" to null), titleValues = mapOf("model" to "selected-model", "thinking" to true)))
        val encoded = AgentProviderJson.request(ProviderAction.Save(machine.id, provider.id, provider, fields)).getJSONObject("fields")
        val env = encoded.getJSONObject("envPatch")
        assertFalse(env.has("KEEP"))
        assertEquals("synthetic", env.getString("REPLACE"))
        assertEquals("", env.getString("EMPTY"))
        assertTrue(env.has("REMOVE") && env.isNull("REMOVE"))
        assertEquals("opaque-revision", encoded.getString("detailRevision"))
        assertEquals("codexPath", encoded.getJSONObject("runtimeOverrides").getJSONArray("remove").getString(0))
        assertEquals(true, encoded.getJSONObject("titleGeneration").getJSONObject("value").getJSONObject("configOptionValues").getBoolean("thinking"))
        assertFalse(AgentProviderJson.request(ProviderAction.Save(machine.id, provider.id, provider, fields.copy(advanced = null))).getJSONObject("fields").has("envPatch"))
    }

    @Test fun providerDetailContainsOnlyCredentialKeysAndAdvertisedChoices() {
        val decoded = ProviderDetailsJson.detail(org.json.JSONObject("""{"id":"provider","machineId":"machine","revision":"revision","description":"","env":[{"key":"EXAMPLE_TOKEN","hasValue":true}],"endpoints":[],"runtimeOverrides":{},"titleGeneration":null,"capabilities":{"models":[{"id":"m","name":"Model"}],"modes":[],"sessionTitle":false,"options":[],"authMethods":[{"id":"login","name":"Sign in"}]},"supportsAuthentication":true,"supportsMethodSelection":true,"supportsCodexProfiles":false}"""))
        assertEquals(listOf("EXAMPLE_TOKEN"), decoded.envKeys)
        assertEquals("m", decoded.capabilities.models.single().id)
        assertTrue(decoded.supportsAuthentication)
        val request = ProviderDetailsJson.authRequest(ProviderAuthRequest("machine", "provider", "submit", "flow", interactionId = "input", values = mapOf("api-key" to "synthetic")))
        assertEquals("input", request.getString("interactionId"))
        assertEquals("synthetic", request.getJSONObject("values").getString("api-key"))
        assertFalse(request.has("userId"))
        assertFalse(request.has("workspaceId"))
    }

    @Test fun targetInvalidationReplacesPendingSetupWithoutDroppingOtherMachines() = runTest {
        val other = machine.copy(id = "other")
        val otherProvider = provider.copy(id = "other-provider", machineId = other.id)
        val pending = ProviderSetup("setup", machine.id, "Pending", "codex", "queued", 1, false, true, null)
        val state = AgentSettingsState(object : AgentProviderService {
            override suspend fun perform(scope: RuntimeScope, action: ProviderAction) = when (action) {
                ProviderAction.List -> snapshot().copy(machines = listOf(machine, other), providers = listOf(provider, otherProvider), setups = listOf(pending))
                ProviderAction.ListMachine(machine.id) -> snapshot().copy(machines = listOf(machine, other), setups = listOf(pending.copy(status = "awaiting-auth")))
                else -> error("unexpected write or unrelated machine read")
            }
        }, scope)
        state.refresh()
        state.refresh(machine.id)
        assertEquals("awaiting-auth", state.snapshot!!.setups.single().status)
        assertEquals(listOf(provider, otherProvider).toSet(), state.snapshot!!.providers.toSet())
    }


    @Test fun modelRefreshNamesTheModelBeingReadAndRereadsTheList() = runTest {
        val reading = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var lists = 0
        val state = AgentSettingsState(object : AgentProviderService {
            override suspend fun perform(scope: RuntimeScope, action: ProviderAction): AgentProviders {
                check(action == ProviderAction.List || action is ProviderAction.ListMachine) { "refresh must not write the list" }
                lists += 1
                return snapshot()
            }
            override suspend fun refreshModels(scope: RuntimeScope, machineId: String, id: String): ProviderProbe {
                reading.complete(Unit)
                finish.await()
                return ProviderProbe(true, false, ProviderCapabilities())
            }
        }, scope)
        state.refresh()
        val pending = async { state.refreshModels(provider) }
        reading.await()
        assertEquals(provider.id, state.refreshing)
        // Another provider's frame is ignored; this one names the model.
        state.onRefreshProgress(RuntimeEvent.ProviderRefreshProgress(machine.id, "other", "Other", 1, 2))
        assertNull(state.refreshProgress)
        val frame = RuntimeEvent.ProviderRefreshProgress(machine.id, provider.id, "GPT-6 Astra", 2, 7)
        state.onRefreshProgress(frame)
        assertEquals(frame, state.refreshProgress)
        // The row keeps its refresh button in place, disabled with progress, and "…" waits too.
        assertEquals(ProviderRowActions(refreshVisible = true, refreshEnabled = false, refreshing = true, menuVisible = true, menuEnabled = false), state.rowActions(machine, provider))
        val sibling = provider.copy(id = "sibling")
        assertEquals(ProviderRowActions(refreshVisible = true, refreshEnabled = false, refreshing = false, menuVisible = true, menuEnabled = false), state.rowActions(machine, sibling))
        assertFalse("a second refresh waits for the first", state.refreshModels(provider))
        finish.complete(Unit)
        assertTrue(pending.await())
        assertNull(state.refreshing)
        assertNull(state.refreshProgress)
        assertEquals(2, lists)
        assertTrue(state.canManage(machine))
        assertEquals(ProviderRowActions(refreshVisible = true, refreshEnabled = true, refreshing = false, menuVisible = true, menuEnabled = true), state.rowActions(machine, provider))
    }
    @Test fun rowRefreshShowsOnlyWhereTheOwnerMayRefreshAndDeleteStaysInTheMenu() = runTest {
        val state = AgentSettingsState(object : AgentProviderService {
            override suspend fun perform(scope: RuntimeScope, action: ProviderAction) = snapshot()
        }, scope)
        // Nothing before the list is live.
        assertFalse(state.rowActions(machine, provider).refreshVisible)
        state.refresh()
        val blocked = machine.copy(agentBlock = "outdated")
        // A machine that refuses Agent changes still refreshes; Delete (the menu) goes away.
        assertEquals(ProviderRowActions(true, true, false, false, false), state.rowActions(blocked, provider))
        assertFalse(state.rowActions(machine.copy(online = false), provider).refreshVisible)
        assertFalse(state.rowActions(machine.copy(readOnly = true), provider).refreshVisible)
        assertEquals(ProviderRowActions(false, false, false, false, false), state.rowActions(machine, provider.copy(readOnly = true)))
        // An Agent awaiting review cannot be refreshed, but may still be deleted.
        assertEquals(ProviderRowActions(false, false, false, true, true), state.rowActions(machine, provider.copy(needsReview = true)))
        val parsed = AgentProviderJson.result(org.json.JSONObject(
            """{"machines":[],"providers":[{"id":"a","machineId":"m","name":"A","cliType":"builtin","agentType":"codex","readOnly":false,"needsReview":true},{"id":"b","machineId":"m","name":"B","cliType":"builtin","agentType":"codex","readOnly":false}],"setups":[],"catalog":[]}"""
        )).providers
        assertEquals(listOf(true, false), parsed.map { it.needsReview })
    }

    @Test fun draftOmitsUntouchedServerFieldsParsesCustomCommandAndClearsSecrets() {
        val detail = ProviderDetailsJson.detail(
            org.json.JSONObject(
                """{"id":"provider","machineId":"machine","revision":"rev-1","description":"Saved desc","env":[{"key":"API_KEY","hasValue":true}],"endpoints":[],"runtimeOverrides":{"claudeCodeExecutable":"/bin/claude"},"titleGeneration":null,"capabilities":{"models":[{"id":"m1","name":"Model 1"}],"modes":[],"sessionTitle":false,"options":[],"authMethods":[]},"supportsAuthentication":true,"supportsMethodSelection":false,"supportsCodexProfiles":false}"""
            )
        )
        val draft = ProviderDraftState(
            machine = machine,
            base = provider.copy(cliType = "builtin", agentType = "claude"),
            selectedOption = ProviderCatalogEntry("claude", "Claude Code", "builtin", "claude"),
            presets = emptyList(),
        )
        draft.load(detail)
        assertFalse(draft.hasChanges)
        assertNull(draft.titleSummary("Model", "Mode", "On", "Off"))
        draft.name = "Renamed Claude"
        assertTrue(draft.hasChanges)
        val renameEncoded = AgentProviderJson.request(ProviderAction.Save(machine.id, draft.providerId, draft.base, draft.buildFields())).getJSONObject("fields")
        assertFalse(renameEncoded.has("description"))
        assertFalse(renameEncoded.has("runtimeOverrides"))
        assertFalse(renameEncoded.has("envPatch"))

        val parsed = parseCustomCommandLine("""npx -y my-agent --dir "/tmp/my space"""")
        assertEquals("npx", parsed?.first)
        assertEquals(listOf("-y", "my-agent", "--dir", "/tmp/my space"), parsed?.second)
        assertEquals("""npx -y my-agent --dir "/tmp/my space"""", formatCustomCommandLine("npx", listOf("-y", "my-agent", "--dir", "/tmp/my space")))
        assertNull(parseCustomCommandLine("""npx "unterminated"""))

        val dsDraft = ProviderDraftState(
            machine = machine,
            base = null,
            selectedOption = ProviderCatalogEntry("deepseek", "DeepSeek Harness", "builtin", "deepseek"),
            presets = emptyList(),
        )
        assertFalse(dsDraft.isValid)
        dsDraft.credentialDraft = "sk-synthetic"
        assertTrue(dsDraft.isValid)
        val dsEnv = dsDraft.buildFields().advanced!!.envPatch!!
        assertEquals("sk-synthetic", dsEnv["DEEPSEEK_API_KEY"])
        assertEquals(DEEPSEEK_OFFICIAL_URL, dsEnv["DEEPSEEK_BASE_URL"])
        dsDraft.clearSecrets()
        assertEquals("", dsDraft.credentialDraft)
    }
}
