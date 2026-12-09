package app.lody.android.runtime

import org.json.JSONArray
import org.json.JSONObject

internal object CreationJson {
    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }
    private fun choices(array: JSONArray?) = array.objects().map { CreationChoice(it.getString("id"), it.getString("name")) }
    fun options(value: JSONObject): CreationOptions = CreationOptions(
        value.optJSONArray("agents").objects().map { CreationAgent(it.getString("id"), it.getString("name"), it.getString("machineId"), it.getString("cliType"), it.getString("agentType")) },
        value.optJSONArray("capabilities").objects().map { c ->
            val config = c.optJSONArray("configOptions").objects()
            val modelConfig = config.firstOrNull { it.optString("category") == "model" }
            val defaultModel = modelConfig?.optString("currentValue")?.takeIf { it.isNotBlank() }
            val modelOptionId = modelConfig?.optString("id")?.takeIf { it.isNotBlank() && it != "model" }
            val isThought: (JSONObject) -> Boolean = { it.optString("type") == "select" && (it.optString("category") == "thought_level" || it.optString("id") == "reasoning_effort") }
            val thought = config.firstOrNull(isThought)
            val defaultEfforts = choices(thought?.optJSONArray("options")).map { it.id }
            val defaultEffort = (thought?.opt("currentValue") as? String)?.takeIf { it.isNotBlank() }
            val effortConfigId = (c.optString("reasoningEffortConfigId").ifBlank { thought?.optString("id").orEmpty() }).takeIf { it.isNotBlank() && it != "reasoning_effort" }
            val efforts = c.optJSONObject("reasoningEfforts") ?: JSONObject()
            val modes = choices(c.optJSONArray("modes"))
            val legacyModes = if (c.has("legacyModes")) choices(c.optJSONArray("legacyModes")).takeIf { it != modes } else null
            val permissionConfig = config.firstOrNull { it.optString("type") == "select" && (it.optString("id") == "permission_mode" || it.optString("category") == "_permission") }
            val modeConfig = config.firstOrNull {
                it.optString("type") == "select" &&
                    it.optString("category") == "mode" &&
                    it.optString("id") != "interaction_mode" &&
                    it.optString("id") != "permission_mode" &&
                    !isThought(it)
            }
            val handledSelectIds = buildSet {
                modelConfig?.optString("id")?.takeIf { it.isNotBlank() }?.let(::add)
                thought?.optString("id")?.takeIf { it.isNotBlank() }?.let(::add)
                permissionConfig?.optString("id")?.takeIf { it.isNotBlank() }?.let(::add)
                modeConfig?.optString("id")?.takeIf { it.isNotBlank() }?.let(::add)
                add("interaction_mode")
                add("collaboration_mode")
            }
            val extraSelectOptions = config.mapNotNull { option ->
                if (option.optString("type") != "select") return@mapNotNull null
                val optionId = option.optString("id")
                val category = option.optString("category")
                if (optionId in handledSelectIds || category == "model" || category == "collaboration_mode" || isThought(option)) {
                    return@mapNotNull null
                }
                selectOption(option)
            }
            CreationCapability(
                c.getString("machineId"), c.getString("cliType"), c.getString("agentType"),
                choices(c.optJSONArray("models")), modes,
                efforts.keys().asSequence().associateWith { key ->
                    val a = efforts.getJSONArray(key); (0 until a.length()).map { a.getString(it) }
                },
                c.optString("agentConfigId").takeIf { it.isNotBlank() },
                defaultModel, defaultEfforts, switches(config),
                c.optJSONObject("fastModes")?.let { fast -> fast.keys().asSequence().associateWith { fast.getBoolean(it) } }.orEmpty(),
                c.optBoolean("steer"),
                legacyModes = legacyModes,
                reasoningEffortConfigId = effortConfigId,
                defaultEffort = defaultEffort,
                modelOptionId = modelOptionId,
                permissionOption = permissionConfig?.let(::selectOption),
                modeOption = modeConfig?.let(::selectOption),
                effortOption = thought?.let(::selectOption),
                extraSelectOptions = extraSelectOptions,
            )
        },
        value.optString("availability", "unknown"),
        value.optJSONArray("onlineMachineIds")?.let { ids -> (0 until ids.length()).map { ids.getString(it) }.toSet() },
    )
    private fun selectOption(option: JSONObject): CreationSelectOption? {
        val opts = choices(option.optJSONArray("options"))
        if (opts.isEmpty()) return null
        val current = (option.opt("currentValue") as? String)?.takeIf { it.isNotBlank() }
        return CreationSelectOption(
            option.getString("id"),
            option.optString("name").ifBlank { option.getString("id") },
            option.optString("category").ifBlank { null },
            current,
            opts,
        )
    }
    /** Plan, Fast, and dynamic boolean switches (plus collaboration-mode selects with their value ids). */
    private fun switches(config: List<JSONObject>) = config.mapNotNull { option ->
        val type = option.optString("type")
        val collaboration = option.optString("id") == "collaboration_mode" || option.optString("category") == "collaboration_mode"
        if (type != "boolean" && !(type == "select" && collaboration)) return@mapNotNull null
        val current = option.opt("currentValue").takeIf { it is String || it is Boolean }
        val id = option.getString("id")
        CreationConfigOption(
            id,
            option.optString("category").ifBlank { null },
            type,
            current,
            choicesIds(option.optJSONArray("options")),
            name = option.optString("name").ifBlank { id },
        )
    }
    private fun choicesIds(array: JSONArray?) = array.objects().mapNotNull { it.optString("id").ifBlank { null } }

    fun encodeOptions(value: CreationOptions) = JSONObject().apply {
        put("availability", value.availability)
        fun choices(values: List<CreationChoice>) = JSONArray(values.map { JSONObject().put("id", it.id).put("name", it.name) })
        fun encodeSelect(option: CreationSelectOption) = JSONObject()
            .put("id", option.id).put("name", option.name).put("type", "select")
            .apply {
                option.category?.let { put("category", it) }
                option.currentValue?.let { put("currentValue", it) }
            }.put("options", choices(option.options))
        put("agents", JSONArray(value.agents.map { JSONObject().put("id", it.id).put("name", it.name).put("machineId", it.machineId).put("cliType", it.cliType).put("agentType", it.agentType) }))
        put("capabilities", JSONArray(value.capabilities.map { c -> JSONObject().put("machineId", c.machineId).put("cliType", c.cliType).put("agentType", c.agentType).put("agentConfigId", c.agentConfigId)
            .put("steer", c.steer)
            .apply {
                c.reasoningEffortConfigId?.let { put("reasoningEffortConfigId", it) }
                c.legacyModes?.let { put("legacyModes", choices(it)) }
            }
            .put("configOptions", JSONArray().apply {
                if (c.defaultModelId != null || c.modelOptionId != null) {
                    put(JSONObject().put("id", c.modelOptionId ?: "model").put("category", "model").apply {
                        c.defaultModelId?.let { put("currentValue", it) }
                    })
                }
                if (c.effortOption != null) {
                    put(encodeSelect(c.effortOption))
                } else {
                    put(JSONObject().put("id", c.reasoningEffortConfigId ?: "reasoning_effort").put("type", "select").put("category", "thought_level").apply {
                        c.defaultEffort?.let { put("currentValue", it) }
                    }.put("options", choices(c.defaultEfforts.map { CreationChoice(it, it) })))
                }
                c.permissionOption?.let { put(encodeSelect(it)) }
                c.modeOption?.let { put(encodeSelect(it)) }
                c.extraSelectOptions.forEach { put(encodeSelect(it)) }
                c.switches.forEach { option ->
                    put(JSONObject().put("id", option.id).put("type", option.type).apply {
                        if (option.name != option.id) put("name", option.name)
                        option.category?.let { put("category", it) }
                        option.currentValue?.let { put("currentValue", it) }
                    }.put("options", choices(option.options.map { CreationChoice(it, it) })))
                }
            })
            .put("fastModes", JSONObject(c.fastModes))
            .put("models", choices(c.models)).put("modes", choices(c.modes)).put("reasoningEfforts", JSONObject().apply { c.efforts.forEach { (model, levels) -> put(model, JSONArray(levels)) } }) }))
    }
    fun request(value: CreateRequest) = JSONObject().apply {
        if (value.attachments.isNotEmpty()) put("attachments", JSONArray(value.attachments))
        put("sessionId", value.sessionId); put("turnId", value.turnId); put("projectId", value.projectId)
        put("machineId", value.machineId); put("agentConfigId", value.agentConfigId); put("text", value.text)
        put("branch", value.branch); put("worktree", value.worktree); put("modelId", value.modelId); put("modeId", value.modeId); put("effort", value.effort)
        value.agentRoleId?.let { put("agentRoleId", it) }
        value.parentSessionId?.let { put("parentSessionId", it) }
        value.mcpServerIds?.let { put("mcpServerIds", JSONArray(it)) }
        value.title?.let { put("title", it) }
        value.displayText?.let { put("displayText", it) }
        if (value.configOptionValues.isNotEmpty()) put("configOptionValues", JSONObject(value.configOptionValues))
    }

    /** Runtime `mcpCatalog` payload: servers (secrets stripped) and normalized per-project defaults. */
    fun mcpCatalog(value: JSONObject): McpCatalog {
        val servers = value.optJSONArray("servers").objects().mapNotNull { item ->
            val id = item.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val name = item.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val transport = if (item.optString("transport") == "http") "http" else "stdio"
            McpServerItem(
                id = id,
                name = name,
                transport = transport,
                description = (item.opt("description") as? String)?.takeIf { it.isNotBlank() },
                connectionSummary = (item.opt("connectionSummary") as? String)?.takeIf { it.isNotBlank() },
                enabledByDefault = item.optBoolean("enabledByDefault", false),
            )
        }
        val defaultsJson = value.optJSONObject("projectDefaults")
        val projectDefaults = buildMap {
            if (defaultsJson != null) {
                val keys = defaultsJson.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val arr = defaultsJson.optJSONArray(key) ?: continue
                    put(key, (0 until arr.length()).mapNotNull { (arr.opt(it) as? String)?.takeIf { id -> id.isNotBlank() } })
                }
            }
        }
        return McpCatalog(
            servers = servers,
            projectDefaults = projectDefaults,
            synced = value.optBoolean("synced", false),
        )
    }

    /** Runtime `agentRoles` list: only string / boolean pinned values are kept. */
    fun roles(value: JSONObject): List<AgentRole> = value.optJSONArray("roles").objects().map { role ->
        AgentRole(
            role.getString("id"), role.getString("name"),
            role.optString("emoji").ifBlank { "🪼" }, role.optInt("revision", 1),
            role.optJSONArray("targets").objects().map { target ->
                val run = target.optJSONObject("runConfig")
                val options = run?.optJSONObject("configOptionValues")?.let { values ->
                    values.keys().asSequence().mapNotNull { key -> (values.get(key) as? String ?: values.get(key) as? Boolean)?.let { key to it } }.toMap()
                }.orEmpty()
                AgentRoleTarget(
                    target.getString("machineId"), target.getString("agentConfigId"), target.optString("state", "configured"),
                    RoleRunConfig(run?.optString("modelId")?.ifBlank { null }, run?.optString("modeId")?.ifBlank { null }, options),
                )
            },
        )
    }

    fun encodeRoles(roles: List<AgentRole>): JSONObject = JSONObject().put("roles", JSONArray(roles.map { role ->
        JSONObject().put("id", role.id).put("name", role.name).put("emoji", role.emoji).put("revision", role.revision)
            .put("targets", JSONArray(role.targets.map { target ->
                JSONObject().put("machineId", target.machineId).put("agentConfigId", target.agentConfigId).put("state", target.state)
                    .put("runConfig", JSONObject().apply {
                        target.runConfig.modelId?.let { put("modelId", it) }
                        target.runConfig.modeId?.let { put("modeId", it) }
                        if (target.runConfig.options.isNotEmpty()) put("configOptionValues", JSONObject(target.runConfig.options))
                    })
            }))
    }))

    private fun JSONObject.optNonBlankString(key: String): String? =
        (opt(key) as? String)?.takeIf { it.isNotBlank() }

    private fun selection(value: JSONObject) = RunSelection(
        agentId = value.getString("agentId"),
        modelId = value.optNonBlankString("modelId"),
        modeId = value.optNonBlankString("modeId"),
        effort = value.optNonBlankString("effort"),
        permissionOptionId = value.optNonBlankString("permissionOptionId"),
        permissionOptionValue = value.optNonBlankString("permissionOptionValue"),
        agentRoleId = value.optNonBlankString("agentRoleId"),
    )
    private fun encodeSelection(value: RunSelection) = JSONObject().apply {
        put("agentId", value.agentId)
        value.modelId?.let { put("modelId", it) }
        value.modeId?.let { put("modeId", it) }
        value.effort?.let { put("effort", it) }
        value.permissionOptionId?.let { put("permissionOptionId", it) }
        value.permissionOptionValue?.let { put("permissionOptionValue", it) }
        value.agentRoleId?.let { put("agentRoleId", it) }
    }

    private fun lastTarget(value: JSONObject?): LastTargetPrefs? = value?.let {
        LastTargetPrefs(
            chat = it.optBoolean("chat", false),
            projectId = it.optNonBlankString("projectId"),
            machineId = it.optNonBlankString("machineId"),
        )
    }

    private fun encodeLastTarget(value: LastTargetPrefs) = JSONObject().apply {
        put("chat", value.chat)
        value.projectId?.let { put("projectId", it) }
        value.machineId?.let { put("machineId", it) }
    }

    fun runConfigs(value: JSONObject): RunConfigPrefs {
        val machines = value.optJSONObject("machines")
        return RunConfigPrefs(
            machines = machines?.keys()?.asSequence()?.associateWith { selection(machines.getJSONObject(it)) }.orEmpty(),
            recents = value.optJSONArray("recents").objects().map {
                RecentRunConfig(
                    it.getString("machineId"),
                    selection(it.getJSONObject("selection")).copy(agentRoleId = null),
                    it.optNonBlankString("agentRoleId"),
                    it.optLong("usedAt"),
                )
            },
            lastTarget = lastTarget(value.optJSONObject("lastTarget")),
        )
    }

    fun encodeRunConfigs(value: RunConfigPrefs): JSONObject = JSONObject().apply {
        put("machines", JSONObject().also { machines -> value.machines.forEach { (id, selection) -> machines.put(id, encodeSelection(selection)) } })
        put("recents", JSONArray(value.recents.map {
            JSONObject().apply {
                put("machineId", it.machineId)
                put("selection", encodeSelection(it.selection.copy(agentRoleId = null)))
                it.agentRoleId?.let { roleId -> put("agentRoleId", roleId) }
                put("usedAt", it.usedAt)
            }
        }))
        value.lastTarget?.let { put("lastTarget", encodeLastTarget(it)) }
    }
}
