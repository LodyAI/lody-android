package app.lody.android.runtime

import org.json.JSONArray
import org.json.JSONObject

data class WorktreeScriptConfig(
    val bash: String? = null,
    val powershell: String? = null,
    val timeoutMs: Int? = null,
) {
    val isEmpty: Boolean
        get() = bash.isNullOrBlank() && powershell.isNullOrBlank()

    fun toJson(): JSONObject = JSONObject().apply {
        bash?.takeIf { it.isNotBlank() }?.let { put("bash", it) }
        powershell?.takeIf { it.isNotBlank() }?.let { put("powershell", it) }
        timeoutMs?.takeIf { it > 0 }?.let { put("timeoutMs", it) }
    }

    fun toWireScriptsJson(): JSONObject = JSONObject().apply {
        val scripts = JSONObject()
        bash?.takeIf { it.isNotBlank() }?.let { scripts.put("bash", it) }
        powershell?.takeIf { it.isNotBlank() }?.let { scripts.put("powershell", it) }
        put("scripts", scripts)
        timeoutMs?.takeIf { it > 0 }?.let { put("timeoutMs", it) }
    }
}

data class ProjectHistoryProviderRef(
    val cliType: String,
    val agentType: String,
    val agentConfigId: String? = null,
)

enum class ProjectHistoryItemStatus { Available, Imported, SyncConflict }

data class ProjectHistoryItem(
    val acpSessionId: String,
    val title: String,
    val updatedAt: String? = null,
    val importedSessionId: String? = null,
    val status: ProjectHistoryItemStatus = ProjectHistoryItemStatus.Available,
)

data class ProjectHistoryProviderState(
    val providerKey: String,
    val provider: ProjectHistoryProviderRef,
    val label: String,
    val canSync: Boolean,
    val lastListedAt: Long? = null,
    val sessions: List<ProjectHistoryItem>,
)

data class ProjectHistoryFailure(
    val acpSessionId: String,
    val message: String,
)

data class ProjectHistorySyncSummary(
    val listed: Int,
    val imported: Int,
    val refreshed: Int,
    val skipped: Int,
    val conflicted: Int,
    val failed: Int,
    val failures: List<ProjectHistoryFailure>,
)

data class ProjectDefaultMcpServer(
    val id: String,
    val name: String,
    val transport: String,
    val description: String? = null,
    val connectionSummary: String? = null,
    val enabledByDefault: Boolean,
    val configured: Boolean,
)

data class ProjectDefaultMcpState(
    val servers: List<ProjectDefaultMcpServer>,
    val selectedIds: List<String>,
    val customized: Boolean,
    val inheritingMachineDefault: Boolean,
    val canManage: Boolean,
    val readOnlyReason: String? = null,
)

sealed interface ProjectSettingsAction {
    data class GetWorktree(val machineId: String, val localProjectId: String) : ProjectSettingsAction
    data class SetWorktree(
        val machineId: String,
        val localProjectId: String,
        val phase: String,
        val config: WorktreeScriptConfig,
    ) : ProjectSettingsAction

    data class GetDefaultMcp(
        val projectKind: String,
        val machineId: String? = null,
        val localProjectId: String? = null,
        val repoFullName: String? = null,
    ) : ProjectSettingsAction

    data class SetDefaultMcp(
        val projectKind: String,
        val machineId: String? = null,
        val localProjectId: String? = null,
        val repoFullName: String? = null,
        val serverIds: List<String>,
    ) : ProjectSettingsAction

    data class GetHistory(val machineId: String, val localProjectId: String) : ProjectSettingsAction
    data class SyncHistory(
        val machineId: String,
        val localProjectId: String,
        val provider: ProjectHistoryProviderRef,
    ) : ProjectSettingsAction

    data class ImportHistory(
        val machineId: String,
        val localProjectId: String,
        val provider: ProjectHistoryProviderRef,
        val acpSessionIds: List<String>,
    ) : ProjectSettingsAction

    data class ResolveHistoryConflict(
        val machineId: String,
        val localProjectId: String,
        val provider: ProjectHistoryProviderRef,
        val sessionId: String,
        val acpSessionId: String,
    ) : ProjectSettingsAction

    data class DeleteLocalProject(
        val machineId: String,
        val localProjectId: String,
        val projectName: String? = null,
        val originalRootPath: String? = null,
    ) : ProjectSettingsAction

    data class RenameLocalProject(
        val machineId: String,
        val localProjectId: String,
        val name: String,
    ) : ProjectSettingsAction
}

sealed interface ProjectSettingsOutcome {
    data class Worktree(
        val shell: String,
        val setup: WorktreeScriptConfig,
        val cleanup: WorktreeScriptConfig,
    ) : ProjectSettingsOutcome

    data class WorktreeSaved(
        val phase: String,
        val config: WorktreeScriptConfig,
    ) : ProjectSettingsOutcome

    data class DefaultMcp(val state: ProjectDefaultMcpState) : ProjectSettingsOutcome
    data class History(val providers: List<ProjectHistoryProviderState>) : ProjectSettingsOutcome
    data class HistorySynced(val provider: ProjectHistoryProviderState) : ProjectSettingsOutcome
    data class HistoryImported(
        val provider: ProjectHistoryProviderState,
        val summary: ProjectHistorySyncSummary,
    ) : ProjectSettingsOutcome

    data class HistoryConflictResolved(val provider: ProjectHistoryProviderState) : ProjectSettingsOutcome
    data object Deleted : ProjectSettingsOutcome
    data class Renamed(val name: String) : ProjectSettingsOutcome
}

class ProjectSettingsFailure(val code: String) : Exception(code)

internal object ProjectSettingsJson {
    fun request(action: ProjectSettingsAction): JSONObject = JSONObject().apply {
        when (action) {
            is ProjectSettingsAction.GetWorktree -> {
                put("action", "getWorktree")
                put("machineId", action.machineId)
                put("localProjectId", action.localProjectId)
            }
            is ProjectSettingsAction.SetWorktree -> {
                put("action", "setWorktree")
                put("machineId", action.machineId)
                put("localProjectId", action.localProjectId)
                put("phase", action.phase)
                put("config", action.config.toJson())
            }
            is ProjectSettingsAction.GetDefaultMcp -> {
                put("action", "getDefaultMcp")
                put("projectKind", action.projectKind)
                action.machineId?.let { put("machineId", it) }
                action.localProjectId?.let { put("localProjectId", it) }
                action.repoFullName?.let { put("repoFullName", it) }
            }
            is ProjectSettingsAction.SetDefaultMcp -> {
                put("action", "setDefaultMcp")
                put("projectKind", action.projectKind)
                action.machineId?.let { put("machineId", it) }
                action.localProjectId?.let { put("localProjectId", it) }
                action.repoFullName?.let { put("repoFullName", it) }
                put("serverIds", JSONArray(action.serverIds))
            }
            is ProjectSettingsAction.GetHistory -> {
                put("action", "getHistory")
                put("machineId", action.machineId)
                put("localProjectId", action.localProjectId)
            }
            is ProjectSettingsAction.SyncHistory -> {
                put("action", "syncHistory")
                put("machineId", action.machineId)
                put("localProjectId", action.localProjectId)
                put("provider", providerRef(action.provider))
            }
            is ProjectSettingsAction.ImportHistory -> {
                put("action", "importHistory")
                put("machineId", action.machineId)
                put("localProjectId", action.localProjectId)
                put("provider", providerRef(action.provider))
                put("acpSessionIds", JSONArray(action.acpSessionIds))
            }
            is ProjectSettingsAction.ResolveHistoryConflict -> {
                put("action", "resolveHistoryConflict")
                put("machineId", action.machineId)
                put("localProjectId", action.localProjectId)
                put("provider", providerRef(action.provider))
                put("sessionId", action.sessionId)
                put("acpSessionId", action.acpSessionId)
            }
            is ProjectSettingsAction.DeleteLocalProject -> {
                put("action", "deleteLocalProject")
                put("machineId", action.machineId)
                put("localProjectId", action.localProjectId)
                action.projectName?.takeIf { it.isNotEmpty() }?.let { put("projectName", it) }
                action.originalRootPath?.takeIf { it.isNotEmpty() }?.let { put("originalRootPath", it) }
            }
            is ProjectSettingsAction.RenameLocalProject -> {
                put("action", "renameLocalProject")
                put("machineId", action.machineId)
                put("localProjectId", action.localProjectId)
                put("name", action.name)
            }
        }
    }

    fun result(json: JSONObject): ProjectSettingsOutcome {
        val err = json.optString("error")
        if (err.isNotEmpty()) throw ProjectSettingsFailure(err)
        return when (val outcome = json.optString("outcome")) {
            "worktree" -> ProjectSettingsOutcome.Worktree(
                shell = json.optString("shell", "bash"),
                setup = worktreeConfig(json.optJSONObject("setup")),
                cleanup = worktreeConfig(json.optJSONObject("cleanup")),
            )
            "worktreeSaved" -> ProjectSettingsOutcome.WorktreeSaved(
                phase = json.optString("phase", "setup"),
                config = worktreeConfig(json.optJSONObject("config")),
            )
            "defaultMcp" -> ProjectSettingsOutcome.DefaultMcp(defaultMcpState(json.getJSONObject("state")))
            "history" -> {
                val array = json.optJSONArray("providers") ?: JSONArray()
                ProjectSettingsOutcome.History((0 until array.length()).mapNotNull {
                    array.optJSONObject(it)?.let(::historyProvider)
                })
            }
            "historySynced" -> ProjectSettingsOutcome.HistorySynced(historyProvider(json.getJSONObject("provider")))
            "historyImported" -> ProjectSettingsOutcome.HistoryImported(
                provider = historyProvider(json.getJSONObject("provider")),
                summary = syncSummary(json.optJSONObject("summary")),
            )
            "historyConflictResolved" -> ProjectSettingsOutcome.HistoryConflictResolved(historyProvider(json.getJSONObject("provider")))
            "deleted" -> ProjectSettingsOutcome.Deleted
            "renamed" -> ProjectSettingsOutcome.Renamed(json.getString("name"))
            else -> throw ProjectSettingsFailure("invalid_outcome:$outcome")
        }
    }

    private fun providerRef(ref: ProjectHistoryProviderRef) = JSONObject().apply {
        put("cliType", ref.cliType)
        put("agentType", ref.agentType)
        ref.agentConfigId?.takeIf { it.isNotEmpty() }?.let { put("agentConfigId", it) }
    }

    fun worktreeConfig(obj: JSONObject?): WorktreeScriptConfig {
        if (obj == null) return WorktreeScriptConfig()
        val scripts = obj.optJSONObject("scripts")
        val bash = (obj.optString("bash").ifEmpty { scripts?.optString("bash").orEmpty() }).ifEmpty { null }
        val ps = (obj.optString("powershell").ifEmpty { scripts?.optString("powershell").orEmpty() }).ifEmpty { null }
        val timeout = obj.optInt("timeoutMs", 0).takeIf { it > 0 }
        return WorktreeScriptConfig(bash = bash, powershell = ps, timeoutMs = timeout)
    }

    private fun defaultMcpState(obj: JSONObject): ProjectDefaultMcpState {
        val serversArr = obj.optJSONArray("servers") ?: JSONArray()
        val servers = (0 until serversArr.length()).mapNotNull { i ->
            val s = serversArr.optJSONObject(i) ?: return@mapNotNull null
            ProjectDefaultMcpServer(
                id = s.optString("id"),
                name = s.optString("name"),
                transport = s.optString("transport", "stdio"),
                description = s.optString("description").ifEmpty { null },
                connectionSummary = s.optString("connectionSummary").ifEmpty { null },
                enabledByDefault = s.optBoolean("enabledByDefault", false),
                configured = s.optBoolean("configured", true),
            )
        }
        val selectedArr = obj.optJSONArray("selectedIds") ?: JSONArray()
        val selected = (0 until selectedArr.length()).mapNotNull { selectedArr.optString(it).ifEmpty { null } }
        return ProjectDefaultMcpState(
            servers = servers,
            selectedIds = selected,
            customized = obj.optBoolean("customized", false),
            inheritingMachineDefault = obj.optBoolean("inheritingMachineDefault", false),
            canManage = obj.optBoolean("canManage", false),
            readOnlyReason = obj.optString("readOnlyReason").ifEmpty { null },
        )
    }

    private fun historyProvider(obj: JSONObject): ProjectHistoryProviderState {
        val refObj = obj.getJSONObject("provider")
        val ref = ProjectHistoryProviderRef(
            cliType = refObj.optString("cliType"),
            agentType = refObj.optString("agentType"),
            agentConfigId = refObj.optString("agentConfigId").ifEmpty { null },
        )
        val sessionsArr = obj.optJSONArray("sessions") ?: JSONArray()
        val sessions = (0 until sessionsArr.length()).mapNotNull { i ->
            val item = sessionsArr.optJSONObject(i) ?: return@mapNotNull null
            val status = when (item.optString("status")) {
                "imported" -> ProjectHistoryItemStatus.Imported
                "sync_conflict" -> ProjectHistoryItemStatus.SyncConflict
                else -> ProjectHistoryItemStatus.Available
            }
            ProjectHistoryItem(
                acpSessionId = item.optString("acpSessionId"),
                title = item.optString("title"),
                updatedAt = item.optString("updatedAt").ifEmpty { null },
                importedSessionId = item.optString("importedSessionId").ifEmpty { null },
                status = status,
            )
        }
        val lastListed = if (obj.has("lastListedAt") && !obj.isNull("lastListedAt")) obj.optLong("lastListedAt") else null
        return ProjectHistoryProviderState(
            providerKey = obj.optString("providerKey"),
            provider = ref,
            label = obj.optString("label"),
            canSync = obj.optBoolean("canSync", false),
            lastListedAt = lastListed,
            sessions = sessions,
        )
    }

    private fun syncSummary(obj: JSONObject?): ProjectHistorySyncSummary {
        if (obj == null) return ProjectHistorySyncSummary(0, 0, 0, 0, 0, 0, emptyList())
        val failArr = obj.optJSONArray("failures") ?: JSONArray()
        val failures = (0 until failArr.length()).mapNotNull { i ->
            val f = failArr.optJSONObject(i) ?: return@mapNotNull null
            ProjectHistoryFailure(f.optString("acpSessionId"), f.optString("message"))
        }
        return ProjectHistorySyncSummary(
            listed = obj.optInt("listed", 0),
            imported = obj.optInt("imported", 0),
            refreshed = obj.optInt("refreshed", 0),
            skipped = obj.optInt("skipped", 0),
            conflicted = obj.optInt("conflicted", 0),
            failed = obj.optInt("failed", 0),
            failures = failures,
        )
    }
}
