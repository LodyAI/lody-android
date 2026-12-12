package app.lody.android.runtime

import org.json.JSONArray
import org.json.JSONObject

/** The Agent Roles settings page's projection of runtime `agentRoles` (iOS `AgentRoleSnapshot`). */
data class RoleSettingsSnapshot(
    val roles: List<RoleSetting>,
    val agents: List<RoleAgent>,
    val capabilities: List<CreationCapability> = emptyList(),
    val onlineMachineIds: Set<String>? = null,
)

data class RoleSetting(
    val id: String,
    val ownerUserId: String,
    val shared: Boolean,
    val name: String,
    val description: String,
    val promptPrefix: String,
    val emoji: String,
    val revision: Int,
    val targets: List<RoleSettingTarget>,
    /** The listed row exactly as read; a save or delete sends it back as its base. */
    internal val raw: String = "",
)

data class RoleSettingTarget(
    val machineId: String,
    val agentConfigId: String,
    val machineName: String,
    val agentName: String,
    val state: String,
    val alias: String? = null,
    val runConfig: RoleRunConfig = RoleRunConfig(),
)

data class RoleAgent(
    val id: String,
    val name: String,
    val machineId: String,
    val machineName: String,
    val cliType: String?,
    val agentType: String?,
)

data class RoleFields(
    val name: String,
    val description: String,
    val promptPrefix: String,
    val shared: Boolean,
    val emoji: String,
)

data class RoleTargetDraftInput(
    val machineId: String,
    val agentConfigId: String,
    val alias: String? = null,
    val runConfig: RoleRunConfig = RoleRunConfig(),
)

sealed interface RoleSettingsAction {
    data object List : RoleSettingsAction
    data class Save(
        val id: String,
        val base: RoleSetting?,
        val fields: RoleFields,
        val target: RoleAgent? = null,
        val targets: kotlin.collections.List<RoleTargetDraftInput>? = null,
    ) : RoleSettingsAction

    data class Delete(val base: RoleSetting) : RoleSettingsAction
}

internal object RoleSettingsJson {
    private fun JSONObject.rows(key: String): kotlin.collections.List<JSONObject> =
        optJSONArray(key)?.let { rows -> (0 until rows.length()).map { rows.getJSONObject(it) } }.orEmpty()

    private fun JSONObject.text(key: String): String? =
        (opt(key) as? String)?.takeIf { it.isNotBlank() }

    private fun parseRunConfig(raw: JSONObject?): RoleRunConfig {
        if (raw == null) return RoleRunConfig()
        val options = buildMap<String, Any> {
            val map = raw.optJSONObject("configOptionValues") ?: return@buildMap
            val keys = map.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val entry = map.opt(key)
                if (entry is String || entry is Boolean) put(key, entry)
            }
        }
        return RoleRunConfig(
            modelId = raw.text("modelId"),
            modeId = raw.text("modeId"),
            options = options,
        )
    }

    private fun encodeRunConfig(runConfig: RoleRunConfig): JSONObject? {
        val modelId = runConfig.modelId?.takeIf { it.isNotBlank() }
        val modeId = runConfig.modeId?.takeIf { it.isNotBlank() }
        val safeOptions = runConfig.options.filterValues { it is String || it is Boolean }
        if (modelId == null && modeId == null && safeOptions.isEmpty()) return null
        return JSONObject().apply {
            modelId?.let { put("modelId", it) }
            modeId?.let { put("modeId", it) }
            if (safeOptions.isNotEmpty()) put("configOptionValues", JSONObject(safeOptions))
        }
    }

    fun result(value: JSONObject): RoleSettingsSnapshot {
        if (value.has("error")) {
            throw RuntimeException(RuntimeFault(value.getString("error"), RuntimeErrorCategory.BUSINESS))
        }
        val capabilities = if (value.has("capabilities")) {
            CreationJson.options(JSONObject().put("capabilities", value.optJSONArray("capabilities") ?: JSONArray())).capabilities
        } else {
            emptyList()
        }
        val onlineMachineIds = value.optJSONArray("onlineMachineIds")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { id -> id.isNotBlank() } }.toSet()
        }
        return RoleSettingsSnapshot(
            roles = value.rows("roles").map { role ->
                RoleSetting(
                    id = role.getString("id"),
                    ownerUserId = role.getString("ownerUserId"),
                    shared = role.optString("visibility") == "workspace",
                    name = role.optString("name"),
                    description = role.optString("description"),
                    promptPrefix = role.optString("promptPrefix"),
                    emoji = role.text("emoji") ?: "🪼",
                    revision = role.optInt("revision", 1),
                    targets = role.rows("targets").map { target ->
                        RoleSettingTarget(
                            machineId = target.getString("machineId"),
                            agentConfigId = target.getString("agentConfigId"),
                            machineName = target.optString("machineName"),
                            agentName = target.optString("agentName"),
                            state = target.optString("state", "configured"),
                            alias = target.text("alias"),
                            runConfig = parseRunConfig(target.optJSONObject("runConfig")),
                        )
                    },
                    raw = role.toString(),
                )
            },
            agents = value.rows("agents").map { agent ->
                RoleAgent(
                    id = agent.getString("id"),
                    name = agent.optString("name"),
                    machineId = agent.getString("machineId"),
                    machineName = agent.optString("machineName"),
                    cliType = agent.text("cliType"),
                    agentType = agent.text("agentType"),
                )
            },
            capabilities = capabilities,
            onlineMachineIds = onlineMachineIds,
        )
    }

    fun request(action: RoleSettingsAction): JSONObject = JSONObject().apply {
        when (action) {
            RoleSettingsAction.List -> put("action", "list")
            is RoleSettingsAction.Save -> {
                put("action", "save")
                put("id", action.id)
                put("base", action.base?.let { JSONObject(it.raw) } ?: JSONObject.NULL)
                put(
                    "fields",
                    JSONObject()
                        .put("name", action.fields.name)
                        .put("description", action.fields.description)
                        .put("promptPrefix", action.fields.promptPrefix)
                        .put("visibility", if (action.fields.shared) "workspace" else "private")
                        .put("emoji", action.fields.emoji),
                )
                if (!action.targets.isNullOrEmpty()) {
                    put(
                        "targets",
                        JSONArray(
                            action.targets.map { item ->
                                JSONObject()
                                    .put("machineId", item.machineId)
                                    .put("agentConfigId", item.agentConfigId)
                                    .apply {
                                        item.alias?.takeIf { it.isNotBlank() }?.let { put("alias", it) }
                                        encodeRunConfig(item.runConfig)?.let { put("runConfig", it) }
                                    }
                            },
                        ),
                    )
                } else {
                    action.target?.let {
                        put("target", JSONObject().put("machineId", it.machineId).put("agentConfigId", it.id))
                    }
                }
            }

            is RoleSettingsAction.Delete -> {
                put("action", "delete")
                put("base", JSONObject(action.base.raw))
            }
        }
    }

    /** Encodes a display snapshot for `SettingsSnapshotStore` (no credentials or memory). */
    fun encode(snapshot: RoleSettingsSnapshot): JSONObject = JSONObject()
        .put(
            "roles",
            JSONArray(
                snapshot.roles.map { role ->
                    if (role.raw.isNotBlank()) {
                        JSONObject(role.raw)
                    } else {
                        JSONObject()
                            .put("id", role.id)
                            .put("ownerUserId", role.ownerUserId)
                            .put("visibility", if (role.shared) "workspace" else "private")
                            .put("name", role.name)
                            .put("description", role.description)
                            .put("promptPrefix", role.promptPrefix)
                            .put("emoji", role.emoji)
                            .put("revision", role.revision)
                            .put(
                                "targets",
                                JSONArray(
                                    role.targets.map { target ->
                                        JSONObject()
                                            .put("machineId", target.machineId)
                                            .put("agentConfigId", target.agentConfigId)
                                            .put("machineName", target.machineName)
                                            .put("agentName", target.agentName)
                                            .put("state", target.state)
                                            .apply {
                                                target.alias?.let { put("alias", it) }
                                                encodeRunConfig(target.runConfig)?.let { put("runConfig", it) }
                                            }
                                    },
                                ),
                            )
                    }
                },
            ),
        )
        .put(
            "agents",
            JSONArray(
                snapshot.agents.map { agent ->
                    JSONObject()
                        .put("id", agent.id)
                        .put("name", agent.name)
                        .put("machineId", agent.machineId)
                        .put("machineName", agent.machineName)
                        .apply {
                            agent.cliType?.let { put("cliType", it) }
                            agent.agentType?.let { put("agentType", it) }
                        }
                },
            ),
        )
        .apply {
            if (snapshot.capabilities.isNotEmpty()) {
                val encodedOptions = CreationJson.encodeOptions(CreationOptions(emptyList(), snapshot.capabilities))
                put("capabilities", encodedOptions.getJSONArray("capabilities"))
            }
            snapshot.onlineMachineIds?.let { put("onlineMachineIds", JSONArray(it.toList())) }
        }
}
