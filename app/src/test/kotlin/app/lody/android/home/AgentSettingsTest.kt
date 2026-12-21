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
        val models = ProviderCapabilities(models = listOf(ProviderChoice("gpt", "GPT")))
        val state = AgentSettingsState(object : AgentProviderService {
            override suspend fun perform(scope: RuntimeScope, action: ProviderAction): AgentProviders {
                check(action == ProviderAction.List || action is ProviderAction.ListMachine) { "refresh must not write the list" }
                lists += 1
                return snapshot()
            }
            override suspend fun refreshModels(scope: RuntimeScope, machineId: String, id: String): ProviderProbe {
                if (id == provider.id) { reading.complete(Unit); finish.await() }
                return ProviderProbe(true, false, models)
            }
        }, scope)
        state.refresh()
        val pending = async { state.refreshModels(provider) }
        reading.await()
        assertTrue(state.isRefreshing(provider))
        // Another provider's frame is ignored; this one names the model.
        state.onRefreshProgress(RuntimeEvent.ProviderRefreshProgress(machine.id, "other", "Other", 1, 2))
        assertTrue(state.refreshProgress.isEmpty())
        val frame = RuntimeEvent.ProviderRefreshProgress(machine.id, provider.id, "GPT-6 Astra", 2, 7)
        state.onRefreshProgress(frame)
        assertEquals(frame, state.progressFor(provider))
        // The row keeps its refresh button in place, disabled with progress; other rows refresh in parallel.
        assertEquals(ProviderRowActions(refreshVisible = true, refreshEnabled = false, refreshing = true, menuVisible = true, menuEnabled = false), state.rowActions(machine, provider))
        val sibling = provider.copy(id = "sibling")
        assertEquals(ProviderRowActions(refreshVisible = true, refreshEnabled = true, refreshing = false, menuVisible = true, menuEnabled = true), state.rowActions(machine, sibling))
        assertEquals(ProviderRefreshOutcome.Refreshed, state.refreshModels(sibling)?.first)
        assertNull("a second refresh of the same provider waits for the first", state.refreshModels(provider))
        finish.complete(Unit)
        assertEquals(ProviderRefreshOutcome.Refreshed, pending.await()?.first)
        assertTrue(state.refreshingKeys.isEmpty())
        assertTrue(state.refreshProgress.isEmpty())
        assertEquals(3, lists)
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
        // A blocked machine shows its providers read-only: no refresh and no menu.
        assertEquals(ProviderRowActions(false, false, false, false, false), state.rowActions(machine.copy(agentBlock = "outdated"), provider))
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

    private val profileMachine = machine.copy(supportsCodexProfiles = true, supportsAgentProfiles = true)
    private fun builtinDraft(agentType: String, count: Int, machine: ProviderMachine = profileMachine) = ProviderDraftState(
        machine = machine,
        base = null,
        selectedOption = ProviderCatalogEntry(agentType, agentType, "builtin", agentType),
        presets = emptyList(),
        existingSameAgentCount = count,
    )
    private fun savedFields(draft: ProviderDraftState) =
        AgentProviderJson.request(ProviderAction.Save(machine.id, draft.providerId, draft.base, draft.buildFields())).getJSONObject("fields")

    @Test fun sameTypeCountIgnoresBrandsGatewaysOtherMachinesAndTheEditedProvider() {
        val providers = listOf(
            provider,
            provider.copy(id = "branded", brandId = "brand"),
            provider.copy(id = "gateway", account = "gateway"),
            provider.copy(id = "custom", cliType = "custom"),
            provider.copy(id = "elsewhere", machineId = "other"),
            provider.copy(id = "claude", agentType = "claude"),
        )
        val setups = listOf(ProviderSetup("setup", machine.id, "Codex", "codex", "queued", 1, false, true, null))
        assertEquals(2, countSameBuiltinProviders(providers, setups, machine.id, "codex"))
        assertEquals(1, countSameBuiltinProviders(providers, setups, machine.id, "codex", excludeId = provider.id))
        assertEquals(0, countSameBuiltinProviders(providers, emptyList(), machine.id, "grok"))
    }

    @Test fun firstCodexUsesMachineDefaultAndSendsNoAccountWhileAnotherDefaultsToChatGpt() {
        val first = builtinDraft("codex", count = 0)
        assertEquals(AccountPolicy.Codex, first.accountPolicy)
        assertEquals(AccountMode.DEFAULT, first.accountMode)
        assertFalse(first.showsSharedDefaultWarning)
        first.name = "Codex"
        val firstFields = savedFields(first)
        assertFalse(firstFields.has("codexAuth"))
        assertFalse(firstFields.has("accountProfile"))
        assertFalse(firstFields.has("profileSharedAssets"))

        val second = builtinDraft("codex", count = 1)
        assertEquals(AccountMode.CHATGPT, second.accountMode)
        second.name = "Codex 2"
        val chatGpt = savedFields(second).getJSONObject("codexAuth")
        assertEquals("chatgpt", chatGpt.getString("mode"))
        assertFalse(chatGpt.has("baseUrl"))
        val profileId = chatGpt.getString("profileId")
        assertEquals(profileId.lowercase(), profileId)

        second.selectAccountMode(AccountMode.API_KEY)
        val custom = savedFields(second).getJSONObject("codexAuth")
        assertEquals("api-key", custom.getString("mode"))
        assertEquals(CODEX_DEFAULT_URL, custom.getString("baseUrl"))
        assertEquals(profileId, custom.getString("profileId"))

        second.selectAccountMode(AccountMode.DEFAULT)
        assertTrue(second.showsSharedDefaultWarning)
        assertFalse(savedFields(second).has("codexAuth"))
    }

    @Test fun managedAgentsCreateIsolatedOAuthAccountsWithSharedAssets() {
        for (agentType in listOf("claude", "grok", "minimax")) {
            val first = builtinDraft(agentType, count = 0)
            assertEquals(AccountPolicy.ManagedOauth, first.accountPolicy)
            assertEquals(AccountMode.DEFAULT, first.accountMode)
            first.name = agentType
            assertFalse(savedFields(first).has("accountProfile"))

            val second = builtinDraft(agentType, count = 2)
            assertEquals(AccountMode.OAUTH, second.accountMode)
            assertTrue(second.hasIsolatedAccount)
            second.name = agentType
            second.profileSharedAssets = true
            val fields = savedFields(second)
            assertEquals("oauth", fields.getJSONObject("accountProfile").getString("mode"))
            assertTrue(fields.getBoolean("profileSharedAssets"))
            assertFalse(fields.has("codexAuth"))
        }
        // Without the machine capability there is no selector and nothing is sent.
        val unsupported = builtinDraft("claude", count = 3, machine = machine)
        assertEquals(AccountPolicy.None, unsupported.accountPolicy)
        unsupported.name = "Claude"
        assertFalse(savedFields(unsupported).has("accountProfile"))
        assertFalse(savedFields(builtinDraft("codex", count = 3, machine = machine).also { it.name = "Codex" }).has("codexAuth"))
    }

    @Test fun restrictedAgentsNeverOfferIsolationAndWarnOnlyWhenAddingAnother() {
        val kimi = builtinDraft("kimi", count = 1)
        assertEquals(AccountPolicy.Restricted, kimi.accountPolicy)
        assertTrue(kimi.restrictedMultipleProviders)
        assertFalse(kimi.hasIsolatedAccount)
        assertFalse(builtinDraft("antigravity", count = 0).restrictedMultipleProviders)
    }

    @Test fun editKeepsTheAccountFixedAndSendsOnlyAChangedSharedAssetsSwitch() {
        val detail = ProviderDetailsJson.detail(org.json.JSONObject(
            """{"id":"provider","machineId":"machine","revision":"rev","description":"","env":[],"endpoints":[],"runtimeOverrides":{},"titleGeneration":null,"accountProfile":{"mode":"oauth","profileId":"00000000-0000-4000-8000-000000000001"},"capabilities":{"models":[],"modes":[],"sessionTitle":false,"options":[],"authMethods":[]},"supportsAuthentication":true,"supportsMethodSelection":false,"supportsCodexProfiles":true,"supportsAgentProfiles":true}"""
        ))
        assertEquals("00000000-0000-4000-8000-000000000001", detail.accountProfile?.profileId)
        assertFalse(detail.profileSharedAssets)
        val draft = ProviderDraftState(
            machine = profileMachine,
            base = provider.copy(agentType = "claude", account = "isolated"),
            selectedOption = ProviderCatalogEntry("claude", "Claude Code", "builtin", "claude"),
            presets = emptyList(),
        )
        draft.load(detail)
        assertEquals(AccountMode.OAUTH, draft.accountMode)
        assertTrue(draft.hasIsolatedAccount)
        draft.selectAccountMode(AccountMode.DEFAULT)
        assertEquals(AccountMode.OAUTH, draft.accountMode)
        draft.name = "Renamed"
        val renamed = savedFields(draft)
        assertFalse(renamed.has("accountProfile"))
        assertFalse(renamed.has("codexAuth"))
        assertFalse(renamed.has("profileSharedAssets"))
        draft.profileSharedAssets = true
        draft.profileSharedAssetsChanged = true
        assertTrue(savedFields(draft).getBoolean("profileSharedAssets"))
    }

    @Test fun providerRowStatesTheAccountOfPlainAccountAwareBuiltinsOnly() {
        val parsed = AgentProviderJson.result(org.json.JSONObject(
            """{"machines":[{"id":"m","name":"M","readOnly":false,"online":true,"supportsAgentProfiles":true}],"providers":[{"id":"a","machineId":"m","name":"A","cliType":"builtin","agentType":"codex","readOnly":false,"account":"custom-api"},{"id":"b","machineId":"m","name":"B","cliType":"builtin","agentType":"claude","readOnly":false,"account":"isolated-shared","brandId":"brand"},{"id":"c","machineId":"m","name":"C","cliType":"builtin","agentType":"grok","readOnly":false,"account":"unknown"}],"setups":[],"catalog":[]}"""
        ))
        assertTrue(parsed.machines.single().supportsAgentProfiles)
        val (codex, branded, grok) = parsed.providers
        assertEquals(ProviderAccountFact.CustomApi, providerAccountFact(codex))
        assertEquals("brand", branded.brandId)
        assertNull(providerAccountFact(branded))
        assertNull(grok.account)
        assertEquals(ProviderAccountFact.MachineDefault, providerAccountFact(grok))
        assertEquals(ProviderAccountFact.IsolatedShared, providerAccountFact(provider.copy(agentType = "minimax", account = "isolated-shared")))
        assertEquals(ProviderAccountFact.Isolated, providerAccountFact(provider.copy(agentType = "claude", account = "isolated")))
        assertNull(providerAccountFact(provider.copy(account = "gateway")))
        assertNull(providerAccountFact(provider.copy(agentType = "kimi")))
        assertNull(providerAccountFact(provider.copy(cliType = "custom")))
    }

    @Test fun defaultMachineIsTheFirstTheUserManages() {
        val shared = machine.copy(id = "shared", readOnly = true)
        val mine = machine.copy(id = "mine")
        assertEquals(mine, defaultProviderMachine(listOf(shared, mine)))
        assertEquals(shared, defaultProviderMachine(listOf(shared)))
        assertNull(defaultProviderMachine(emptyList()))
    }

    @Test fun blockedMachinesFollowDesktopOrderAndAReadyCloudMachineCountsOnline() {
        val offline = machine.copy(online = false)
        assertEquals(AgentMachineBlock.NotOwner, agentMachineBlock(offline.copy(readOnly = true, agentBlock = "not-owner"), emptySet()))
        assertEquals(AgentMachineBlock.NotOwner, agentMachineBlock(offline.copy(readOnly = true), emptySet()))
        assertEquals(AgentMachineBlock.Outdated, agentMachineBlock(offline.copy(agentBlock = "outdated"), emptySet()))
        assertEquals(AgentMachineBlock.Offline, agentMachineBlock(offline, emptySet()))
        assertNull(agentMachineBlock(offline, setOf(machine.id)))
        assertEquals(AgentMachineBlock.Offline, agentMachineBlock(offline.copy(agentBlock = "encrypted"), emptySet()))
        assertEquals(AgentMachineBlock.Encrypted, agentMachineBlock(machine.copy(agentBlock = "encrypted"), emptySet()))
        assertNull(agentMachineBlock(machine, emptySet()))
    }

    @Test fun refreshOutcomePicksDesktopsToast() {
        val models = ProviderCapabilities(models = listOf(ProviderChoice("m", "M")))
        assertEquals(ProviderRefreshOutcome.Refreshed, providerRefreshOutcome(ProviderProbe(true, false, models), null, true))
        assertEquals(ProviderRefreshOutcome.SignIn, providerRefreshOutcome(ProviderProbe(false, true, models), null, true))
        // Desktop: only a model selector without choices is empty; an agent with no selector is not.
        // The option's category decides, as desktop's `category === 'model'` does, not its id.
        val emptyModelOption = ProviderCapabilities(options = listOf(ProviderOption("engine", "Engine", "select", null, null, emptyList(), category = "model")))
        assertEquals(ProviderRefreshOutcome.EmptyCatalog, providerRefreshOutcome(ProviderProbe(true, false, emptyModelOption), null, true))
        val emptyOtherOption = ProviderCapabilities(options = listOf(ProviderOption("model_style", "Style", "select", null, null, emptyList(), category = "mode")))
        assertEquals(ProviderRefreshOutcome.Refreshed, providerRefreshOutcome(ProviderProbe(true, false, emptyOtherOption), null, true))
        assertEquals(ProviderRefreshOutcome.Refreshed, providerRefreshOutcome(ProviderProbe(true, false, ProviderCapabilities()), null, true))
        // The quiet probe after signing in reads no model options, so an empty list is no failure.
        assertEquals(ProviderRefreshOutcome.Refreshed, providerRefreshOutcome(ProviderProbe(true, false, ProviderCapabilities()), null, false))
        assertEquals(ProviderRefreshOutcome.Failed("provider_refresh_failed"), providerRefreshOutcome(ProviderProbe(false, false, models), null, true))
        assertEquals(ProviderRefreshOutcome.Failed("machine_unavailable"), providerRefreshOutcome(null, "machine_unavailable", true))

        assertEquals(ProviderRefreshMessage(true, null, null), providerRefreshMessage(ProviderRefreshOutcome.Refreshed, 42L))
        assertEquals(ProviderRefreshMessage(false, app.lody.android.R.string.settings_agent_refresh_sign_in, null), providerRefreshMessage(ProviderRefreshOutcome.SignIn, null))
        assertEquals(ProviderRefreshMessage(false, app.lody.android.R.string.settings_agent_refresh_empty_catalog, 42L), providerRefreshMessage(ProviderRefreshOutcome.EmptyCatalog, 42L))
        assertEquals(ProviderRefreshMessage(false, app.lody.android.R.string.settings_agent_offline_write, 42L), providerRefreshMessage(ProviderRefreshOutcome.Failed("machine_unavailable"), 42L))
        assertEquals(app.lody.android.R.string.settings_agent_refresh_failed, providerRefreshMessage(ProviderRefreshOutcome.Failed("provider_refresh_failed"), null).reason)
    }

    @Test fun refreshFailureIsReportedNotShownInline() = runTest {
        val state = AgentSettingsState(object : AgentProviderService {
            override suspend fun perform(scope: RuntimeScope, action: ProviderAction) = snapshot()
            override suspend fun refreshModels(scope: RuntimeScope, machineId: String, id: String): ProviderProbe =
                throw app.lody.android.runtime.RuntimeException(RuntimeFault("machine_unavailable", RuntimeErrorCategory.BUSINESS))
        }, scope)
        assertNull("nothing refreshes before the list is live", state.refreshModels(provider))
        state.refresh()
        assertEquals(ProviderRefreshOutcome.Failed("machine_unavailable"), state.refreshModels(provider)?.first)
        assertNull(state.error)
        assertFalse(state.authRequired)
    }

    @Test fun quotaRefreshesOnlyEligibleProvidersOnceAtATime() = runTest {
        val eligible = provider.copy(quotaRefreshable = true)
        val providers = listOf(eligible, provider.copy(id = "plain"), eligible.copy(id = "review", needsReview = true), eligible.copy(id = "other", machineId = "elsewhere"))
        assertEquals(listOf(eligible), quotaAutoRefreshTargets(true, machine, providers, emptySet()))
        assertTrue(quotaAutoRefreshTargets(false, machine, providers, emptySet()).isEmpty())
        assertTrue(quotaAutoRefreshTargets(true, machine.copy(online = false), providers, emptySet()).isEmpty())
        assertEquals(listOf(eligible), quotaAutoRefreshTargets(true, machine.copy(online = false), providers, setOf(machine.id)))
        assertTrue(quotaAutoRefreshTargets(true, machine.copy(agentBlock = "outdated"), providers, emptySet()).isEmpty())
        assertTrue(quotaAutoRefreshTargets(true, machine.copy(readOnly = true), providers, emptySet()).isEmpty())

        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var calls = 0
        val state = AgentSettingsState(object : AgentProviderService {
            override suspend fun perform(scope: RuntimeScope, action: ProviderAction) = snapshot()
            override suspend fun operation(scope: RuntimeScope, machineId: String, id: String?, action: String, cliType: String?, agentType: String?): ProviderOperation {
                assertEquals("rate-limits-refresh", action)
                calls += 1
                started.complete(Unit)
                finish.await()
                throw IllegalStateException("offline")
            }
        }, scope)
        val first = async { state.refreshQuota(eligible) }
        started.await()
        assertFalse("one request per provider at a time", state.refreshQuota(eligible))
        finish.complete(Unit)
        assertFalse("failures stay silent", first.await())
        assertEquals(1, calls)
    }

    @Test fun pingReportsLatencyFailureAndTimeout() = runTest {
        assertEquals(MachinePingOutcome.Reached(12), machinePingOutcome { 12 })
        assertEquals(MachinePingOutcome.Failed, machinePingOutcome { throw MachineSettingsFailure("machine_ping_failed") })
        assertEquals(MachinePingOutcome.TimedOut, machinePingOutcome { throw app.lody.android.runtime.RuntimeException(RuntimeFault("runtime_timeout", RuntimeErrorCategory.NETWORK)) })
        assertEquals(MachinePingOutcome.TimedOut, machinePingOutcome { kotlinx.coroutines.delay(MACHINE_PING_TIMEOUT_MS + 1); 1 })
    }

    @Test fun providerRowReadsLastReadTimeAndQuotaAndTheCacheRoundTrips() = runTest {
        val parsed = AgentProviderJson.result(org.json.JSONObject(
            """{"machines":[{"id":"m","name":"M","readOnly":false,"online":true,"agentBlock":"outdated"}],"providers":[{"id":"a","machineId":"m","name":"A","cliType":"builtin","agentType":"codex","readOnly":false,"capabilitiesReadAt":1700000000000,"quotaRefreshable":true},{"id":"b","machineId":"m","name":"B","cliType":"builtin","agentType":"codex","readOnly":false,"capabilitiesReadAt":0}],"setups":[],"catalog":[{"id":"codex","name":"Codex","cliType":"builtin","agentType":"codex"}]}"""
        ))
        assertEquals(listOf(1700000000000L, null), parsed.providers.map { it.capabilitiesReadAt })
        assertEquals(listOf(true, false), parsed.providers.map { it.quotaRefreshable })
        assertEquals(parsed, AgentProviderJson.result(AgentProviderJson.encode(parsed)))

        // The persisted list shows before the first read, but never grants editing.
        val store = object : SettingsSnapshotStore {
            var saved: org.json.JSONObject? = AgentProviderJson.encode(snapshot())
            override suspend fun readSettings(scope: RuntimeScope, kind: String) = saved.takeIf { kind == "agent-providers" }
            override suspend fun writeSettings(scope: RuntimeScope, kind: String, value: org.json.JSONObject) { saved = value }
        }
        val restored = AgentSettingsState(object : AgentProviderService {
            override suspend fun perform(scope: RuntimeScope, action: ProviderAction) = parsed
        }, RuntimeScope("cache-account", "cache-workspace"), store)
        restored.restore()
        assertEquals(listOf(provider), restored.snapshot?.providers)
        assertFalse(restored.live)
        assertFalse(restored.canManage(machine))
        restored.refresh()
        assertEquals(parsed, AgentProviderJson.result(store.saved!!))
    }

    @Test fun theDiskCacheNeverKeepsLaunchCommandsButTheLiveListDoes() = runTest {
        val custom = provider.copy(id = "custom", cliType = "custom", agentType = "custom", command = "agent", args = listOf("--token", "synthetic-private-token"), modelListReadAt = 5L)
        val live = snapshot().copy(providers = listOf(provider, custom))
        val store = object : SettingsSnapshotStore {
            var saved: org.json.JSONObject? = null
            override suspend fun readSettings(scope: RuntimeScope, kind: String) = saved
            override suspend fun writeSettings(scope: RuntimeScope, kind: String, value: org.json.JSONObject) { saved = value }
        }
        val state = AgentSettingsState(object : AgentProviderService {
            override suspend fun perform(scope: RuntimeScope, action: ProviderAction) = live
        }, RuntimeScope("strip-account", "strip-workspace"), store)
        state.refresh()
        // The open page keeps the command for editing; only the copy on disk drops it.
        assertEquals(listOf("--token", "synthetic-private-token"), state.snapshot!!.providers.single { it.id == "custom" }.args)
        assertFalse(store.saved.toString().contains("synthetic-private-token"))
        val cached = AgentProviderJson.result(store.saved!!).providers.single { it.id == "custom" }
        assertEquals("" to emptyList<String>(), cached.command to cached.args)
        assertEquals(5L, cached.modelListReadAt)
    }

    @Test fun aMachineComingBackOnlineIsReadAgainEvenWhenSyncDoesNotChange() {
        assertFalse(machinePresenceChanged(setOf("m"), setOf("m")))
        assertTrue(machinePresenceChanged(emptySet(), setOf("m")))
        assertTrue(machinePresenceChanged(setOf("m"), emptySet()))
        // Presence going unknown and coming back (a reconnect), or first becoming known, is read again too.
        assertTrue(machinePresenceChanged(setOf("m"), null))
        assertTrue(machinePresenceChanged(null, setOf("m")))
    }

    @Test fun theChosenMachineStaysWhenAnotherComesOnlineAndSortsFirst() {
        val mine = machine.copy(id = "m", name = "Mac")
        val other = machine.copy(id = "a", name = "Air")
        // First open: the default is the only online machine, and the page pins it.
        val first = selectedProviderMachine(listOf(mine), null)
        assertEquals("m", first?.id)
        // "Air" comes online and sorts first; the pinned machine (and its editor) stays.
        assertEquals("m", selectedProviderMachine(listOf(other, mine), first?.id)?.id)
        // A pinned machine that left the list falls back to the default.
        assertEquals("a", selectedProviderMachine(listOf(other), "m")?.id)
    }
}
