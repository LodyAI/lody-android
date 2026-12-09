package app.lody.android.runtime

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CreationJsonTest {
    @Test fun modelControlsFollowTheSelectedModelAfterCacheRestore() {
        val json = JSONObject("""{"capabilities":[{"machineId":"m","agentConfigId":"a","cliType":"builtin","agentType":"codex","reasoningEfforts":{"small":[],"large":["high","max"]},"fastModes":{"small":false,"large":true},"configOptions":[{"id":"model","category":"model","currentValue":"small"},{"id":"fast-mode","type":"boolean","currentValue":false}]}]}""")
        val options = CreationJson.options(CreationJson.encodeOptions(CreationJson.options(json)))
        val capability = options.capabilities.single()
        assertEquals(listOf("high", "max"), capability.effortsFor("large"))
        assertEquals(emptyList<String>(), capability.effortsFor("small"))
        assertNull(capability.fastOn(emptyMap()))
        assertNull(capability.fastValue(true, "small"))
        assertEquals(false, capability.fastOn(emptyMap(), "large"))
    }

    @Test fun machinePresenceIsReadButNeverRestoredFromCache() {
        val options = CreationJson.options(JSONObject("""{"availability":"online","agents":[],"capabilities":[],"onlineMachineIds":["without-agent"]}"""))
        assertEquals(setOf("without-agent"), options.onlineMachineIds)
        assertNull(CreationJson.options(CreationJson.encodeOptions(options)).onlineMachineIds)
        assertEquals(emptySet<String>(), CreationJson.options(JSONObject("""{"onlineMachineIds":[]}""")).onlineMachineIds)
        assertNull(CreationJson.options(JSONObject()).onlineMachineIds)
    }

    @Test fun completeOptionsSurvivePersistenceRoundTrip() {
        val a = CreationAgent("provider", "Provider", "machine", "acp", "codex")
        val c = CreationCapability("machine", "acp", "codex", listOf(CreationChoice("m", "Model")), listOf(CreationChoice("auto", "Auto")), mapOf("m" to listOf("low", "high")), "provider")
        val options = CreationOptions(listOf(a), listOf(c, c.copy(agentConfigId = "other")))
        assertEquals(options, CreationJson.options(JSONObject(CreationJson.encodeOptions(options).toString())))
    }

    @Test fun planAndFastSwitchesAreReadAndSurvivePersistence() {
        val options = CreationJson.options(JSONObject("""{"agents":[],"capabilities":[{"machineId":"m","cliType":"builtin","agentType":"codex","models":[],"modes":[],"reasoningEfforts":{},
            "configOptions":[{"id":"reasoning_effort","type":"select","category":"thought_level","options":[{"id":"low","name":"Low"}]},
            {"id":"collaboration_mode","type":"select","currentValue":"default","options":[{"id":"default","name":"Default"},{"id":"plan","name":"Plan"}]},
            {"id":"fast","type":"boolean","currentValue":false}]}]}"""))
        val capability = options.capabilities.single()
        assertEquals(listOf("collaboration_mode", "fast"), capability.switches.map { it.id })
        assertEquals(false, capability.planOn(emptyMap()))
        assertEquals("collaboration_mode" to "plan", capability.planValue(true))
        assertEquals("fast" to true, capability.fastValue(true))
        assertEquals(options, CreationJson.options(JSONObject(CreationJson.encodeOptions(options).toString())))
    }

    @Test fun providerCapabilityNeverFallsBackToAnotherProviderOfTheSameType() {
        val agent = CreationAgent("a", "A", "m", "builtin", "codex")
        val other = CreationCapability("m", "builtin", "codex", emptyList(), emptyList(), emptyMap(), "b")
        assertNull(CreationOptions(listOf(agent), listOf(other)).capability(agent))
        val own = other.copy(agentConfigId = "a")
        assertEquals(own, CreationOptions(listOf(agent), listOf(other, own)).capability(agent))
    }
    @Test fun readsAdvertisedAgentModelAndReasoningChoices() {
        val options = CreationJson.options(JSONObject("""{"agents":[{"id":"a","name":"Assistant","machineId":"m","cliType":"builtin","agentType":"codex"}],"capabilities":[{"machineId":"m","cliType":"builtin","agentType":"codex","models":[{"id":"model","name":"Model"}],"modes":[{"id":"auto","name":"Auto"}],"reasoningEfforts":{"model":["low","high"]}}]}"""))
        assertEquals("a", options.agents.single().id)
        assertEquals(listOf("low", "high"), options.capabilities.single().efforts["model"])
        assertEquals("auto", options.capabilities.single().modes.single().id)
    }
    @Test fun thoughtLevelFallbackSurvivesCacheAndHonorsPerModelOverrides() {
        val options = CreationJson.options(JSONObject("""{"capabilities":[{"machineId":"m","cliType":"builtin","agentType":"grok","reasoningEfforts":{"model":["high"],"off":[]},"configOptions":[{"id":"model","category":"model","currentValue":"model"},{"id":"thinking","type":"select","category":"thought_level","options":[{"id":"low","name":"Low"},{"id":"high","name":"High"}]}]}]}"""))
        val capability = options.capabilities.single()
        assertEquals(listOf("high"), capability.effortsFor(null))
        assertEquals(listOf("low", "high"), capability.effortsFor("other"))
        assertEquals(emptyList<String>(), capability.effortsFor("off"))
        assertEquals(options, CreationJson.options(CreationJson.encodeOptions(options)))
    }
    @Test fun creationPayloadKeepsStableIdsAndExplicitSelectionsWithoutIdentity() {
        val request = CreateRequest("session", "turn", null, "m", "a", "中文", null, true, "model", "auto", "high")
        val json = CreationJson.request(request)
        assertEquals("session", json.getString("sessionId")); assertEquals("turn", json.getString("turnId"))
        assertEquals("中文", json.getString("text")); assertTrue(json.getBoolean("worktree"))
        assertFalse(json.has("userId")); assertFalse(json.has("workspaceId")); assertFalse(json.has("projectId"))
    }

    @Test fun anAttachmentOnlyCreationCarriesItsLocalizedDraftTitle() {
        val request = CreateRequest("s", "t", null, "m", "a", "", null, false, null, null, null, title = "New chat")
        assertEquals("New chat", CreationJson.request(request).getString("title"))
        assertFalse(CreationJson.request(request.copy(title = null)).has("title"))
    }

    @Test fun aCreationCarriesTheShownPromptForItsTitle() {
        val request = CreateRequest("s", "t", null, "m", "a", "@role:r fix", null, false, null, null, null, displayText = "🧪 Reviewer fix")
        assertEquals("🧪 Reviewer fix", CreationJson.request(request).getString("displayText"))
        assertFalse(CreationJson.request(request.copy(displayText = null)).has("displayText"))
    }

    @Test fun agentRolesKeepPinsAsStringsOrBooleansAndDefaultTheEmoji() {
        val json = JSONObject("""{"roles":[{"id":"r","name":"Reviewer","revision":3,"targets":[{"machineId":"m","agentConfigId":"a","state":"configured",
          "runConfig":{"modelId":"opus","configOptionValues":{"reasoning_effort":"high","plan_mode":true,"nested":{"x":1}}}}]}]}""")
        val role = CreationJson.roles(json).single()
        assertEquals("🪼", role.emoji)
        assertEquals(3, role.revision)
        assertEquals(RoleRunConfig("opus", null, mapOf("reasoning_effort" to "high", "plan_mode" to true)), role.targets.single().runConfig)
        assertEquals(listOf(role), CreationJson.roles(CreationJson.encodeRoles(listOf(role))))
    }

    @Test fun aRoleCreationCarriesItsIdAndPinnedOptions() {
        val request = CreateRequest("s", "t", null, "m", "a", "hi", null, false, "opus", null, "high", agentRoleId = "r", configOptionValues = mapOf("plan_mode" to true), mcpServerIds = listOf("m1"))
        val json = CreationJson.request(request)
        assertEquals("r", json.getString("agentRoleId"))
        assertEquals(true, json.getJSONObject("configOptionValues").getBoolean("plan_mode"))
        assertEquals("m1", json.getJSONArray("mcpServerIds").getString(0))
        assertEquals(0, CreationJson.request(request.copy(mcpServerIds = emptyList())).getJSONArray("mcpServerIds").length())
        assertFalse(CreationJson.request(request.copy(agentRoleId = null, configOptionValues = emptyMap(), mcpServerIds = null)).has("mcpServerIds"))
    }

    @Test fun mcpCatalogDecodesServersAndProjectDefaults() {
        val json = JSONObject("""{"servers":[{"id":"s1","name":"Docs","transport":"http","description":"Search docs","connectionSummary":"https://mcp.example","enabledByDefault":true},{"id":"s2","name":"Local","transport":"stdio","enabledByDefault":false}],"projectDefaults":{"github:org/repo":[],"m1:local:p1":["s1"]},"synced":true}""")
        val catalog = CreationJson.mcpCatalog(json)
        assertTrue(catalog.synced)
        assertEquals(2, catalog.servers.size)
        assertEquals(McpServerItem("s1", "Docs", "http", "Search docs", "https://mcp.example", true), catalog.servers[0])
        assertEquals(emptyList<String>(), catalog.projectDefaults["github:org/repo"])
        assertEquals(listOf("s1"), catalog.projectDefaults["m1:local:p1"])
    }

    @Test fun permissionOptionsDefaultEffortsAndCustomIdsSurvivePersistenceAndResolveLikeWeb() {
        val json = JSONObject("""{"capabilities":[
          {"machineId":"m","agentConfigId":"kimi","cliType":"builtin","agentType":"kimi",
           "modes":[{"id":"default","name":"Default"},{"id":"plan","name":"Plan"},{"id":"auto","name":"Auto"}],
           "legacyModes":[{"id":"default","name":"Default"},{"id":"plan","name":"Plan"},{"id":"auto","name":"Auto"}],
           "reasoningEfforts":{"k2":["low","medium","high"]},"reasoningEffortConfigId":"thinking",
           "configOptions":[
             {"id":"model","category":"model","currentValue":"k2"},
             {"id":"thinking","type":"select","category":"thought_level","currentValue":"medium","options":[{"id":"low","name":"Low"},{"id":"medium","name":"Medium"},{"id":"high","name":"High"}]},
             {"id":"permission_mode","name":"Permission","type":"select","category":"_permission","currentValue":"default","options":[{"id":"default","name":"Default"},{"id":"auto","name":"Auto"},{"id":"yolo","name":"YOLO"}]}
           ]},
          {"machineId":"m","agentConfigId":"dsh","cliType":"builtin","agentType":"deepseek",
           "modes":[{"id":"read-only","name":"Read"},{"id":"workspace-write","name":"Write"}],
           "legacyModes":[],
           "configOptions":[
             {"id":"mode","name":"Permission","type":"select","category":"mode","currentValue":"read-only","options":[{"id":"read-only","name":"Read"},{"id":"workspace-write","name":"Write"}]}
           ]}
        ]}""")
        val restored = CreationJson.options(JSONObject(CreationJson.encodeOptions(CreationJson.options(json)).toString()))
        val kimi = restored.capabilities[0]
        assertEquals("thinking", kimi.reasoningEffortConfigId)
        assertEquals("medium", kimi.resolvedEffort(null, null))
        assertEquals("high", kimi.chosenEffort(null, mapOf("thinking" to "high")))
        assertEquals("auto", kimi.permissionMode(null, emptyMap())?.value)
        assertEquals("yolo", kimi.permissionMode("plan", mapOf("permission_mode" to "yolo"))?.value)
        assertEquals("permission_mode", kimi.permissionMode(null, emptyMap())?.configId)

        val dsh = restored.capabilities[1]
        assertEquals("workspace-write", dsh.permissionMode(null, emptyMap())?.value)
        assertEquals("read-only", dsh.permissionMode("read-only", emptyMap())?.value)
        assertEquals("mode", dsh.permissionMode("read-only", emptyMap())?.configId)
    }

    @Test fun runConfigsRoundTripLastTargetPermissionsAndRolesAndDecodeLegacyPayloads() {
        val prefs = RunConfigPrefs(
            machines = mapOf(
                "m2" to RunSelection(
                    agentId = "claude",
                    modelId = "opus",
                    modeId = null,
                    effort = "high",
                    permissionOptionId = "permission_mode",
                    permissionOptionValue = "auto",
                    agentRoleId = "reviewer",
                ),
            ),
            recents = listOf(
                RecentRunConfig(
                    machineId = "m2",
                    selection = RunSelection("claude", "opus", null, "high", "permission_mode", "auto"),
                    agentRoleId = "reviewer",
                    usedAt = 42L,
                ),
            ),
            lastTarget = LastTargetPrefs(chat = false, projectId = "github:lody/web", machineId = "m2"),
        )
        val roundTripped = CreationJson.runConfigs(JSONObject(CreationJson.encodeRunConfigs(prefs).toString()))
        assertEquals(prefs, roundTripped)

        val chatPrefs = prefs.copy(lastTarget = LastTargetPrefs(chat = true, projectId = null, machineId = "m2"))
        assertEquals(chatPrefs, CreationJson.runConfigs(JSONObject(CreationJson.encodeRunConfigs(chatPrefs).toString())))

        val legacy = JSONObject("""{"machines":{"m1":{"agentId":"codex","modelId":null,"modeId":"auto","effort":""}},"recents":[{"machineId":"m1","selection":{"agentId":"codex","modelId":"gpt-5"},"agentRoleId":null,"usedAt":10}]}""")
        val decoded = CreationJson.runConfigs(legacy)
        assertNull(decoded.lastTarget)
        assertEquals(RunSelection("codex", null, "auto", null), decoded.machines["m1"])
        assertEquals(RecentRunConfig("m1", RunSelection("codex", "gpt-5"), null, 10L), decoded.recents.single())
    }

    @Test fun dynamicSelectAndBooleanOptionsAndEffortLabelsSurvivePersistence() {
        val json = JSONObject("""{"capabilities":[
          {"machineId":"m","agentConfigId":"codex","cliType":"builtin","agentType":"codex",
           "models":[{"id":"m1","name":"Model 1"},{"id":"m2","name":"Model 2"}],
           "modes":[{"id":"auto","name":"Auto"}],
           "reasoningEfforts":{"m1":["low","medium"],"m2":["low","medium","high"]},
           "configOptions":[
             {"id":"model","category":"model","currentValue":"m1"},
             {"id":"reasoning_effort","name":"Reasoning","type":"select","category":"thought_level","currentValue":"low","options":[{"id":"low","name":"Low"},{"id":"medium","name":"Medium"},{"id":"high","name":"High"}]},
             {"id":"verbosity","name":"Verbosity","type":"select","currentValue":"balanced","options":[{"id":"concise","name":"Concise"},{"id":"balanced","name":"Balanced"}]},
             {"id":"web_search","name":"Web search","type":"boolean","currentValue":true},
             {"id":"fast-mode","name":"Fast","type":"boolean","currentValue":false}
           ]}
        ]}""")
        val parsed = CreationJson.options(json)
        val restored = CreationJson.options(JSONObject(CreationJson.encodeOptions(parsed).toString()))
        assertEquals(parsed, restored)
        val cap = restored.capabilities.single()
        assertEquals("Medium", cap.effortLabel("medium"))
        assertEquals("low", cap.defaultEffortFor("m1"))
        assertNull(cap.defaultEffortFor("m2"))
        assertEquals(listOf("verbosity"), cap.extraSelectOptions.map { it.id })
        assertEquals("balanced", cap.selectOptionValue(cap.extraSelectOptions.single()))
        assertNull(cap.selectOptionValue(cap.extraSelectOptions.single(), allowCapabilityDefault = false))
        assertEquals(listOf("web_search"), cap.extraBooleanSwitches.map { it.id })
        assertEquals("Web search", cap.extraBooleanSwitches.single().name)
        assertEquals(true, cap.switchOn(cap.extraBooleanSwitches.single(), emptyMap()))
        assertNull(cap.switchOn(cap.extraBooleanSwitches.single(), emptyMap(), allowCapabilityDefault = false))
    }
}
