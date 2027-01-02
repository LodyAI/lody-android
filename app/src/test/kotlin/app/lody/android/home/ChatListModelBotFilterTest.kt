package app.lody.android.home

import app.lody.android.auth.WorkspaceMember
import app.lody.android.runtime.CatalogProject
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.SessionBotMarker
import app.lody.android.runtime.StatusTier
import app.lody.android.runtime.StatusView
import app.lody.android.runtime.StatusViewLayout
import app.lody.android.runtime.StatusViewPinGroup
import app.lody.android.runtime.StatusViewRow
import app.lody.android.runtime.WorkspaceBot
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

    @Test fun separatesBotHostedSessionsFromChatsWhileKeepingHandedOverUserSessions() {
        val project = CatalogProject("github:acme/app", "m1", "app", "/work/app", repoFullName = "acme/app")
        val bot = WorkspaceBot(
            id = "bot:primary:ws:u1",
            kind = "primary",
            ownerUserId = "u1",
            visibility = "private",
            name = "Lody",
            activeSessionId = "bot-chat",
            machineId = "m1",
        )
        val sessions = listOf(
            CatalogSession(
                id = "bot-chat",
                machineId = "m1",
                projectId = "ws:unassigned",
                title = "Lody",
                status = "idle",
                archived = false,
                pinned = false,
                createdAt = "2026-06-01T10:00:00Z",
                lastMessageAt = 1000L,
                userId = "u1",
                bot = SessionBotMarker(botId = bot.id),
            ),
            CatalogSession(
                id = "bot-hosted-child",
                machineId = "m2",
                projectId = project.id,
                title = "Bot dispatched PR fix",
                status = "running",
                archived = false,
                pinned = true,
                createdAt = "2026-06-01T10:05:00Z",
                lastMessageAt = 2000L,
                userId = "u1",
                openedByBotId = bot.id,
                openedBySessionId = "bot-chat",
            ),
            CatalogSession(
                id = "bot-hosted-grandchild",
                machineId = "m2",
                projectId = project.id,
                title = "Follow-up from child",
                status = "idle",
                archived = false,
                pinned = false,
                createdAt = "2026-06-01T10:06:00Z",
                lastMessageAt = 2500L,
                userId = "u1",
                openedBySessionId = "bot-hosted-child",
            ),
            CatalogSession(
                id = "user-handed",
                machineId = "m1",
                projectId = project.id,
                title = "User started then handed to Bot",
                status = "idle",
                archived = false,
                pinned = false,
                createdAt = "2026-06-01T10:10:00Z",
                lastMessageAt = 3000L,
                userId = "u1",
                openedByBotId = bot.id,
            ),
            CatalogSession(
                id = "ordinary-chat",
                machineId = "m1",
                projectId = project.id,
                title = "Ordinary session",
                status = "idle",
                archived = false,
                pinned = false,
                createdAt = "2026-06-01T10:15:00Z",
                lastMessageAt = 4000L,
                userId = "u1",
            ),
        )
        val layout = StatusViewLayout(
            pinned = listOf(
                StatusViewPinGroup(
                    sectionId = null,
                    name = null,
                    rows = listOf(StatusViewRow("bot-hosted-child", StatusTier.Pinned, activityAt = 2000L, unread = true)),
                ),
            ),
            focus = listOf(
                StatusViewRow("bot-hosted-grandchild", StatusTier.Focus, activityAt = 2500L, unread = true),
                StatusViewRow("user-handed", StatusTier.Focus, activityAt = 3000L, unread = true),
                StatusViewRow("ordinary-chat", StatusTier.Focus, activityAt = 4000L, unread = true),
            ),
            later = emptyList(),
            settled = emptyList(),
            canManageSections = true,
        )
        val snap = CatalogSnapshot(
            revision = 2L,
            projects = listOf(project),
            sessions = sessions,
            machineIds = listOf("m1"),
            machineNames = mapOf("m1" to "Mac", "m2" to "BotBox"),
            statusView = StatusView(mine = layout, team = layout),
            bots = listOf(bot),
        )

        val hosted = HomeBotsModel.resolveBotHostedSessions(snap, currentUserId = "u1")
        assertEquals(mapOf("bot-hosted-child" to bot.id, "bot-hosted-grandchild" to bot.id), hosted)
        val excluded = hosted.keys

        // Ordinary Chats keeps user-handed & ordinary-chat, and excludes bot-hosted-child & grandchild across ALL groupings.
        val expectedChatIds = setOf("user-handed", "ordinary-chat")
        for (grouping in HomeGrouping.entries) {
            val sections = ChatListModel.home(snap, grouping, today = today, zone = ZoneOffset.UTC, excludedSessionIds = excluded)
            assertEquals("grouping=$grouping", expectedChatIds, sections.flatMap { it.chats }.map { it.id }.toSet())
            // Default Pinned group holding only an excluded Bot-hosted session drops cleanly with no phantom hiddenCount.
            assertTrue("grouping=$grouping pinned should drop", sections.none { it.header is HomeSection.Header.Pinned })
        }

        // Timeline (Chats search), groups, markAllReadPlan, parentCandidates, filters, and project cards all exclude Bot-hosted sessions.
        assertEquals(expectedChatIds, ChatListModel.timeline(snap, today, ZoneOffset.UTC, excludedSessionIds = excluded).flatMap { it.chats }.map { it.id }.toSet())
        assertEquals(expectedChatIds, ChatListModel.groups(snap, excludedSessionIds = excluded).flatMap { it.chats }.map { it.id }.toSet())
        assertEquals(2, ChatListModel.markAllReadPlan(snap, now = 10_000L, excludedSessionIds = excluded).conversationCount)
        assertEquals(listOf("user-handed"), ChatListModel.parentCandidates(snap, "ordinary-chat", excludedSessionIds = excluded).map { it.id })

        val machines = HomeFilterModel.machineCandidates(snap, onlineMachineIds = setOf("m1"), excludedSessionIds = excluded)
        assertEquals(listOf("m1"), machines.map { it.id })
        assertEquals(2, machines.single().sessionCount)

        val owners = HomeFilterModel.ownerCandidates(snap, mapOf("u1" to WorkspaceMember("u1", "Alice")), "u1", excludedSessionIds = excluded)
        assertEquals(2, owners.single().sessionCount)

        val cards = ProjectCards.build(snap, owner = null, source = ProjectSource.All, hideEmpty = true, excludedSessionIds = excluded)
        assertEquals(2, cards.single().open)

        // When the Bot is archived/invisible, resolveBotHostedSessions returns empty and Chats never orphans those sessions.
        val archivedBotSnap = snap.copy(bots = listOf(bot.copy(isArchived = true)))
        assertTrue(HomeBotsModel.resolveBotHostedSessions(archivedBotSnap, "u1").isEmpty())
        assertEquals(
            setOf("bot-hosted-child", "bot-hosted-grandchild", "user-handed", "ordinary-chat"),
            ChatListModel.home(archivedBotSnap, HomeGrouping.Status, today = today, zone = ZoneOffset.UTC).flatMap { it.chats }.map { it.id }.toSet(),
        )
    }
}
