package app.lody.android.runtime

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CatalogJsonTest {
    private fun session(baseBranch: String? = null) = CatalogSession(
        id = "s", machineId = "m", projectId = "p", title = "t", status = "idle",
        archived = false, pinned = false, createdAt = "2026-01-01T00:00:00Z",
        branchName = "feat/x", baseBranch = baseBranch,
    )

    @Test fun `the Copy menu retains the branch and base branch after a cache round trip`() {
        val row = session(baseBranch = "main")
        val saved = CatalogJson.putSession(row)
        assertEquals("main", saved.getString("baseBranch"))
        assertEquals(row, CatalogJson.session(JSONObject(saved.toString())))
    }

    @Test fun `a row without a base branch reads null and writes nothing`() {
        assertNull(CatalogJson.session(session(), JSONObject()).baseBranch)
        assertEquals(false, CatalogJson.putSession(session()).has("baseBranch"))
    }

    @Test fun `a PR in the merge queue reads as queued and survives the cache round trip`() {
        val queued = CatalogPullRequest("lody/zed", 7, "open", "p", "https://github.com/lody/zed/pull/7", "q")
        val row = session().copy(pullRequests = listOf(queued))
        val restored = CatalogJson.session(JSONObject(CatalogJson.putSession(row).toString()))
        assertEquals("queued", restored.pullRequests.single().displayStatus)
    }

    @Test fun `queued is shown only for an open PR and an unknown merge state stays open`() {
        fun display(status: String, merge: String?) = CatalogPullRequest("lody/zed", 7, status, merge = merge).displayStatus
        assertEquals("queued", display("open", "q"))
        assertEquals("merged", display("merged", "q"))
        assertEquals("closed", display("closed", "q"))
        assertEquals("draft", display("draft", "q"))
        assertEquals("open", display("open", "z"))
        assertEquals("open", display("open", "c"))
    }

    @Test fun `agentRoleId survives cache round trip and stays null on older rows`() {
        val row = session().copy(agentRoleId = "role-planner")
        val saved = CatalogJson.putSession(row)
        assertEquals("role-planner", saved.getString("agentRoleId"))
        assertEquals(row, CatalogJson.session(JSONObject(saved.toString())))

        val legacy = JSONObject(CatalogJson.putSession(session()).toString())
        assertEquals(false, legacy.has("agentRoleId"))
        assertNull(CatalogJson.session(legacy).agentRoleId)
    }

    @Test fun `bot session metadata, workspace bots, and bot avatars survive cache round trip`() {
        val chatMarker = SessionBotMarker(
            version = 1,
            botId = "bot:primary:ws1:u1",
            contextKind = "chat",
            contextKey = "main",
            pendingDecisionAt = 1700000000000L,
            pendingDecisionTitle = "Approve release",
        )
        val botSession = session().copy(bot = chatMarker, openedByBotId = "bot:specialist:u1:ops")
        val savedSession = CatalogJson.putSession(botSession)
        val restoredChat = CatalogJson.session(JSONObject(savedSession.toString()))
        // Default "chat" contextKind normalizes to null while preserving all other fields.
        assertEquals(botSession.copy(bot = chatMarker.copy(contextKind = null)), restoredChat)
        assertEquals(true, restoredChat.isBot)
        assertEquals(false, restoredChat.isBotBackgroundContext)

        val triggerMarker = SessionBotMarker(version = 1, botId = "bot:specialist:u1:ops", contextKind = "trigger", contextKey = "tr-1")
        val triggerSession = session().copy(bot = triggerMarker)
        val restoredTrigger = CatalogJson.session(JSONObject(CatalogJson.putSession(triggerSession).toString()))
        assertEquals(triggerSession, restoredTrigger)
        assertEquals(true, restoredTrigger.isBotBackgroundContext)

        val bot = WorkspaceBot(
            id = "bot:specialist:u1:ops",
            kind = "specialist",
            ownerUserId = "u1",
            visibility = "workspace",
            name = "Ops Bot",
            description = "Deploys releases",
            avatarRev = "rev-1",
            activeSessionId = "s-ops",
            machineId = "m1",
            agentConfigId = "cfg-1",
            isArchived = false,
            createdAt = 100L,
            updatedAt = 200L,
            revision = 3,
        )
        val avatars = mapOf(bot.id to "data:image/png;base64,iVBORw0KGgo=")
        val snapshot = CatalogSnapshot(
            revision = 1L,
            projects = emptyList(),
            sessions = listOf(botSession),
            machineIds = listOf("m1"),
            bots = listOf(bot),
            botAvatars = avatars,
        )
        val meta = JSONObject(CatalogJson.putMetadata(snapshot).toString())
        val restored = CatalogJson.snapshot(1L, meta, emptyList(), listOf(botSession))
        assertEquals(listOf(bot), restored.bots)
        assertEquals(avatars, restored.botAvatars)
    }
}
