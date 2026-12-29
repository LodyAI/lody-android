package app.lody.android.home

import app.lody.android.auth.WorkspaceMember
import app.lody.android.runtime.CatalogProject
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.SessionBotMarker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class ChatListModelBotFilterTest {
    private val today = LocalDate.of(2026, 6, 1)

    private fun snapshotWithBotsAndAgents(): CatalogSnapshot {
        val project = CatalogProject("github:acme/app", "m1", "app", "/work/app", repoFullName = "acme/app")
        val sessions = listOf(
            CatalogSession(
                id = "bot-primary",
                machineId = "m1",
                projectId = "ws:unassigned",
                title = "Lody Bot",
                status = "idle",
                archived = false,
                pinned = true,
                createdAt = "2026-06-01T10:00:00Z",
                lastMessageAt = 2000L,
                userId = "u1",
                bot = SessionBotMarker(botId = "bot:primary:ws:u1", contextKind = "chat"),
            ),
            CatalogSession(
                id = "bot-trigger",
                machineId = "m2",
                projectId = project.id,
                title = "Trigger background",
                status = "running",
                archived = false,
                pinned = false,
                createdAt = "2026-06-01T10:05:00Z",
                lastMessageAt = 3000L,
                userId = "u2",
                bot = SessionBotMarker(botId = "bot:specialist:u2:t", contextKind = "trigger"),
            ),
            CatalogSession(
                id = "lody-agent-session",
                machineId = "m1",
                projectId = project.id,
                title = "Refactor parser",
                status = "idle",
                archived = false,
                pinned = false,
                createdAt = "2026-06-01T10:10:00Z",
                lastMessageAt = 4000L,
                userId = "u1",
                cliType = "builtin",
                agentType = "sorbet",
            ),
            CatalogSession(
                id = "claude-session",
                machineId = "m1",
                projectId = project.id,
                title = "Fix tests",
                status = "idle",
                archived = false,
                pinned = false,
                createdAt = "2026-06-01T10:12:00Z",
                lastMessageAt = 5000L,
                userId = "u1",
                cliType = "builtin",
                agentType = "claude",
            ),
        )
        return CatalogSnapshot(
            revision = 1L,
            projects = listOf(project),
            sessions = sessions,
            machineIds = listOf("m1"),
            machineNames = mapOf("m1" to "Mac", "m2" to "BotBox"),
        )
    }

    @Test fun excludesBotSessionsEverywhereAndMarksOrdinaryLodyAgentSessions() {
        val snap = snapshotWithBotsAndAgents()

        for (grouping in HomeGrouping.entries) {
            val ids = ChatListModel.home(snap, grouping, today = today, zone = ZoneOffset.UTC)
                .flatMap { it.chats }
                .map { it.id }
            assertEquals("grouping=$grouping", setOf("lody-agent-session", "claude-session"), ids.toSet())
        }

        val items = ChatListModel.timeline(snap, today, ZoneOffset.UTC).flatMap { it.chats }.associateBy { it.id }
        assertTrue(items.getValue("lody-agent-session").isLodyAgent)
        assertFalse(items.getValue("claude-session").isLodyAgent)

        assertEquals(setOf("lody-agent-session", "claude-session"), ChatListModel.groups(snap).flatMap { it.chats }.map { it.id }.toSet())
        assertEquals(listOf("claude-session"), ChatListModel.parentCandidates(snap, "lody-agent-session").map { it.id })
        assertEquals(2, ChatListModel.markAllReadPlan(snap, now = 10_000L).conversationCount)

        // Machine filter must not surface m2 solely because of a background Bot trigger session.
        val machines = HomeFilterModel.machineCandidates(snap, onlineMachineIds = setOf("m1"))
        assertEquals(listOf("m1"), machines.map { it.id })
        assertEquals(2, machines.single().sessionCount)

        // Owner filter counts only ordinary sessions, not Bot trigger sessions.
        val owners = HomeFilterModel.ownerCandidates(
            snap,
            members = mapOf(
                "u1" to WorkspaceMember("u1", "Alice"),
                "u2" to WorkspaceMember("u2", "Bob"),
            ),
            currentUserId = "u1",
        ).associateBy { it.id }
        assertEquals(2, owners.getValue("u1").sessionCount)
        assertEquals(0, owners.getValue("u2").sessionCount)

        // Project cards ignore Bot sessions too.
        val cards = ProjectCards.build(snap, owner = null, source = ProjectSource.All, hideEmpty = true)
        assertEquals(2, cards.single().open)
    }
}
