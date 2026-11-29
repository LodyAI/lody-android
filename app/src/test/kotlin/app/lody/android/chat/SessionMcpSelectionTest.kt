package app.lody.android.chat

import app.lody.android.runtime.McpCatalog
import app.lody.android.runtime.McpServerItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionMcpSelectionTest {
    private val docs = McpServerItem("s1", "Docs", "http", description = "Documentation search", connectionSummary = "https://mcp.example/docs", enabledByDefault = true)
    private val linear = McpServerItem("s2", "Linear", "stdio", description = null, connectionSummary = "npx @linear/mcp", enabledByDefault = false)
    private val fallback = McpServerItem("s3", "Fallback", "http", description = null, connectionSummary = null, enabledByDefault = false)

    private val catalog = McpCatalog(
        servers = listOf(docs, linear, fallback),
        projectDefaults = mapOf(
            "github:org/repo" to listOf("s2"),
            "github:org/none" to emptyList(),
            "m1:local:p1" to listOf("s1", "s2", "deleted"),
        ),
        synced = true,
    )

    @Test fun normalizesProjectKeysAndIgnoresChatAndGroups() {
        assertEquals("github:org/repo", SessionMcpSelection.projectKey("github:Org/Repo"))
        assertEquals("m1:local:p1", SessionMcpSelection.projectKey("m1:local:p1"))
        assertNull(SessionMcpSelection.projectKey(null))
        assertNull(SessionMcpSelection.projectKey("m1:unassigned"))
        assertNull(SessionMcpSelection.projectKey("group:abc"))
    }

    @Test fun resolvesProjectDefaultsWorkspaceDefaultsAndExplicitEmptyOverrides() {
        assertEquals(listOf("s1"), SessionMcpSelection.effectiveDefaults(catalog, null))
        assertEquals(listOf("s1"), SessionMcpSelection.effectiveDefaults(catalog, "m1:unassigned"))
        assertEquals(listOf("s2"), SessionMcpSelection.effectiveDefaults(catalog, "github:Org/Repo"))
        assertEquals(emptyList<String>(), SessionMcpSelection.effectiveDefaults(catalog, "github:org/none"))
        assertEquals(listOf("s1", "s2"), SessionMcpSelection.effectiveDefaults(catalog, "m1:local:p1"))
    }

    @Test fun existingSessionsPreservePersistedSelectionAndNeverAdoptDefaults() {
        assertEquals(
            emptyList<String>(),
            SessionMcpSelection.resolveSelected(catalog, override = null, persisted = emptyList(), existingSession = true, projectId = "github:org/repo"),
        )
        assertEquals(
            emptyList<String>(),
            SessionMcpSelection.resolveSelected(catalog, override = null, persisted = null, existingSession = true, projectId = "github:org/repo"),
        )
        assertEquals(
            listOf("s2"),
            SessionMcpSelection.resolveSelected(catalog, override = null, persisted = listOf("s2", "deleted"), existingSession = true, projectId = null),
        )
        assertEquals(
            listOf("s1"),
            SessionMcpSelection.resolveSelected(catalog, override = listOf("s1"), persisted = listOf("s2"), existingSession = true, projectId = null),
        )
    }

    @Test fun togglesAndFormatsServerDetails() {
        assertEquals(listOf("s1", "s2"), SessionMcpSelection.toggled(listOf("s1"), "s2"))
        assertEquals(emptyList<String>(), SessionMcpSelection.toggled(listOf("s1"), "s1"))
        assertEquals(1, SessionMcpSelection.selectedCount(catalog.servers, listOf("s1", "deleted", "s1")))

        val descDetail = SessionMcpSelection.detail(docs)
        assertEquals("Documentation search", descDetail.text)
        assertFalse(descDetail.monospaced)

        val summaryDetail = SessionMcpSelection.detail(linear)
        assertEquals("npx @linear/mcp", summaryDetail.text)
        assertTrue(summaryDetail.monospaced)

        val transportDetail = SessionMcpSelection.detail(fallback)
        assertEquals("Streamable HTTP", transportDetail.text)
        assertTrue(transportDetail.monospaced)
    }
}
