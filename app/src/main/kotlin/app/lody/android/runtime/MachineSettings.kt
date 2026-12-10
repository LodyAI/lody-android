package app.lody.android.runtime

import org.json.JSONArray
import org.json.JSONObject

data class MachineRuntimeProject(
    val id: String,
    val localProjectId: String,
    val name: String,
    val rootPath: String,
)

data class MachineRuntimeAgent(
    val id: String,
    val name: String,
    val cliType: String? = null,
    val agentType: String? = null,
)

data class MachineRuntimeItem(
    val id: String,
    val name: String,
    val os: String,
    val cliVersion: String,
    val ownerUserId: String,
    val hostType: String,
    val online: Boolean,
    val projects: List<MachineRuntimeProject> = emptyList(),
    val agents: List<MachineRuntimeAgent> = emptyList(),
)

data class MachineRuntimeResult(
    val machines: List<MachineRuntimeItem>,
    val presenceState: String,
    val latencyMs: Int? = null,
)

sealed interface MachineSettingsAction {
    data object List : MachineSettingsAction
    data class Rename(val machineId: String, val expectedName: String, val name: String) : MachineSettingsAction
    data class Remove(val machineId: String, val allowAdmin: Boolean) : MachineSettingsAction
    data class Ping(val machineId: String) : MachineSettingsAction
}

internal object MachineSettingsJson {
    private fun JSONObject.rows(key: String): kotlin.collections.List<JSONObject> =
        optJSONArray(key)?.let { rows -> (0 until rows.length()).map { rows.getJSONObject(it) } }.orEmpty()

    private fun JSONObject.text(key: String): String? =
        (opt(key) as? String)?.takeIf { it.isNotBlank() }

    fun request(action: MachineSettingsAction): JSONObject = JSONObject().apply {
        when (action) {
            MachineSettingsAction.List -> put("action", "list")
            is MachineSettingsAction.Rename -> {
                put("action", "rename")
                put("machineId", action.machineId)
                put("expectedName", action.expectedName)
                put("name", action.name)
            }
            is MachineSettingsAction.Remove -> {
                put("action", "remove")
                put("machineId", action.machineId)
                put("allowAdmin", action.allowAdmin)
            }
            is MachineSettingsAction.Ping -> {
                put("action", "ping")
                put("machineId", action.machineId)
            }
        }
    }

    fun result(value: JSONObject): MachineRuntimeResult {
        if (value.has("error")) {
            throw RuntimeException(RuntimeFault(value.getString("error"), RuntimeErrorCategory.BUSINESS))
        }
        val latency = if (value.has("latencyMs") && !value.isNull("latencyMs")) value.optInt("latencyMs") else null
        return MachineRuntimeResult(
            machines = value.rows("machines").map { row ->
                MachineRuntimeItem(
                    id = row.getString("id"),
                    name = row.optString("name"),
                    os = row.optString("os"),
                    cliVersion = row.optString("cliVersion"),
                    ownerUserId = row.optString("ownerUserId"),
                    hostType = row.optString("hostType", "personal"),
                    online = row.optBoolean("online", false),
                    projects = row.rows("projects").map {
                        MachineRuntimeProject(
                            id = it.getString("id"),
                            localProjectId = it.optString("localProjectId"),
                            name = it.optString("name"),
                            rootPath = it.optString("rootPath"),
                        )
                    },
                    agents = row.rows("agents").map {
                        MachineRuntimeAgent(
                            id = it.getString("id"),
                            name = it.optString("name"),
                            cliType = it.text("cliType"),
                            agentType = it.text("agentType"),
                        )
                    },
                )
            },
            presenceState = value.optString("presenceState", "unknown"),
            latencyMs = latency,
        )
    }
}
