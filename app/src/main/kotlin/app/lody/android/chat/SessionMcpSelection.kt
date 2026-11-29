package app.lody.android.chat

import app.lody.android.runtime.McpCatalog
import app.lody.android.runtime.McpServerItem

/** Per-turn MCP selection state rendered inside the composer's `+` menu. */
data class ComposerMcpState(
    val servers: List<McpServerItem>,
    val selectedIds: List<String>,
    val existingSession: Boolean,
    val disabled: Boolean = false,
) {
    val hasServers: Boolean get() = servers.isNotEmpty()
    val selectedCount: Int get() = SessionMcpSelection.selectedCount(servers, selectedIds)
}

/** Detail line for an MCP row in the `+` submenu. */
data class McpServerDetail(val text: String, val monospaced: Boolean)

/** Pure per-turn MCP selection rules matching Web `useSessionMcpSelection` and iOS `SessionMcpLogic`. */
object SessionMcpSelection {
    /** Normalize mobile's `projectId` into the key space returned by `McpCatalog.projectDefaults`. */
    fun projectKey(projectId: String?): String? {
        val raw = projectId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (raw.startsWith("github:")) {
            val repo = raw.removePrefix("github:").trim().lowercase()
            return if (repo.isEmpty()) null else "github:$repo"
        }
        if (raw.startsWith("group:") || raw.endsWith(":unassigned")) return null
        return raw
    }

    /** Resolve workspace or project default MCP server IDs for a new conversation or draft Tab. */
    fun effectiveDefaults(catalog: McpCatalog, projectId: String?): List<String> {
        val available = catalog.servers.map { it.id }.toSet()
        val key = projectKey(projectId)
        val raw = if (key != null && catalog.projectDefaults.containsKey(key)) {
            catalog.projectDefaults[key].orEmpty()
        } else {
            catalog.servers.filter { it.enabledByDefault }.map { it.id }
        }
        return deduplicated(raw).filter { it in available }
    }

    /**
     * Resolve the active MCP selection for a composer.
     *
     * - Existing sessions keep their persisted selection (including `emptyList()`) and never adopt new defaults.
     * - New conversations and draft Tabs inherit project or workspace defaults unless overridden.
     */
    fun resolveSelected(
        catalog: McpCatalog?,
        override: List<String>?,
        persisted: List<String>?,
        existingSession: Boolean,
        projectId: String?,
    ): List<String> {
        val base = when {
            override != null -> override
            persisted != null -> persisted
            !existingSession && catalog != null -> effectiveDefaults(catalog, projectId)
            else -> emptyList()
        }
        val unique = deduplicated(base)
        if (catalog == null) return unique
        if (catalog.servers.isEmpty() && !catalog.synced) return unique
        val available = catalog.servers.map { it.id }.toSet()
        return unique.filter { it in available }
    }

    fun toggled(selectedIds: List<String>, serverId: String): List<String> =
        if (serverId in selectedIds) selectedIds.filterNot { it == serverId } else selectedIds + serverId

    fun selectedCount(servers: List<McpServerItem>, selectedIds: List<String>): Int {
        val available = servers.map { it.id }.toSet()
        return selectedIds.toSet().count { it in available }
    }

    fun detail(server: McpServerItem): McpServerDetail {
        val description = server.description?.trim()?.takeIf { it.isNotEmpty() }
        if (description != null) return McpServerDetail(description, monospaced = false)
        val summary = server.connectionSummary?.trim()?.takeIf { it.isNotEmpty() }
        if (summary != null) return McpServerDetail(summary, monospaced = true)
        return McpServerDetail(if (server.transport == "http") "Streamable HTTP" else "stdio", monospaced = true)
    }

    private fun deduplicated(ids: List<String>): List<String> {
        val seen = LinkedHashSet<String>()
        for (raw in ids) {
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty()) seen.add(trimmed)
        }
        return seen.toList()
    }
}
