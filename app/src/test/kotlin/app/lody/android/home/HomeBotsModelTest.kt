package app.lody.android.home

import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.SessionBotMarker
import app.lody.android.runtime.WorkspaceBot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeBotsModelTest {
    private fun session(
        id: String,
        title: String = id,
        userId: String? = "u1",
        machineId: String = "m1",
        status: String = "idle",
        archived: Boolean = false,
        bot: SessionBotMarker? = null,
        openedByBotId: String? = null,
        lastMessageAt: Long? = null,
        lastReadAt: Long? = null,
    ) = CatalogSession(
        id = id,
        machineId = machineId,
        projectId = "ws:unassigned",
        title = title,
        status = status,
        archived = archived,
        pinned = false,
        createdAt = "2026-06-01T10:00:00Z",
        lastMessageAt = lastMessageAt,
        lastReadAt = lastReadAt,
        userId = userId,
        bot = bot,
        openedByBotId = openedByBotId,
    )

    @Test fun splitsPrimaryMyBotsAndTeamBotsAndProtectsOwnerActiveSession() {
        val primaryBot = WorkspaceBot(
            id = "bot:primary:ws:u1",
            kind = "primary",
            ownerUserId = "u1",
            visibility = "private",
            name = "Lody Bot",
            activeSessionId = "s-primary",
            machineId = "m1",
            updatedAt = 500L,
        )
        val mySpecialist = WorkspaceBot(
            id = "bot:specialist:u1:code",
            kind = "specialist",
            ownerUserId = "u1",
            visibility = "private",
            name = "Code Bot",
            activeSessionId = "s-code",
            machineId = "m1",
            updatedAt = 400L,
        )
        val teamSharedWithChat = WorkspaceBot(
            id = "bot:specialist:u2:ops",
            kind = "specialist",
            ownerUserId = "u2",
            visibility = "workspace",
            name = "Ops Bot",
            activeSessionId = "s-u2-owner-private",
            machineId = "m2",
            updatedAt = 600L,
        )
        val teamSharedNoChat = WorkspaceBot(
            id = "bot:specialist:u2:design",
            kind = "specialist",
            ownerUserId = "u2",
            visibility = "workspace",
            name = "Design Bot",
            activeSessionId = "s-u2-design-private",
            machineId = "m2",
            updatedAt = 300L,
        )
        val teammatePrivate = WorkspaceBot(
            id = "bot:specialist:u2:secret",
            kind = "specialist",
            ownerUserId = "u2",
            visibility = "private",
            name = "Secret Bot",
            activeSessionId = "s-u2-secret",
            machineId = "m2",
        )
        val archivedBot = WorkspaceBot(
            id = "bot:specialist:u1:old",
            kind = "specialist",
            ownerUserId = "u1",
            visibility = "private",
            name = "Old Bot",
            activeSessionId = "s-old",
            machineId = "m1",
            isArchived = true,
        )

        val snapshot = CatalogSnapshot(
            revision = 1L,
            projects = emptyList(),
            sessions = listOf(
                session("s-primary", "Lody Bot", userId = "u1", machineId = "m1", bot = SessionBotMarker(botId = primaryBot.id, contextKind = "chat", pendingDecisionAt = 999L)),
                session("s-code", "Code Bot", userId = "u1", machineId = "m1", bot = SessionBotMarker(botId = mySpecialist.id, contextKind = "chat"), lastMessageAt = 900L),
                // Owner's private session for Ops Bot — must NEVER be assigned to u1
                session("s-u2-owner-private", "Ops Bot", userId = "u2", machineId = "m2", bot = SessionBotMarker(botId = teamSharedWithChat.id, contextKind = "chat")),
                // u1's dedicated member chat with Ops Bot
                session("s-u1-ops-chat", "Ops Bot", userId = "u1", machineId = "m2", bot = SessionBotMarker(botId = teamSharedWithChat.id, contextKind = "chat"), lastMessageAt = 700L),
                // Background trigger session — must not be picked as chat or orphan
                session("s-u1-ops-trigger", "Trigger", userId = "u1", machineId = "m2", bot = SessionBotMarker(botId = teamSharedWithChat.id, contextKind = "trigger"), lastMessageAt = 1000L),
                // Owner's private session for Design Bot — u1 has no member chat yet
                session("s-u2-design-private", "Design Bot", userId = "u2", machineId = "m2", bot = SessionBotMarker(botId = teamSharedNoChat.id, contextKind = "chat")),
                // Child sessions opened by primaryBot
                session("child-waiting", "Need approval", status = "waiting", openedByBotId = primaryBot.id),
                session("child-failed", "Build failed", status = "error", openedByBotId = primaryBot.id),
                session("child-running", "Checking CI", status = "running", openedByBotId = primaryBot.id),
                session("child-idle", "Done", status = "idle", openedByBotId = primaryBot.id),
            ),
            machineIds = listOf("m1", "m2"),
            bots = listOf(primaryBot, mySpecialist, teamSharedWithChat, teamSharedNoChat, teammatePrivate, archivedBot),
            botAvatars = mapOf(primaryBot.id to "data:image/png;base64,AAA="),
        )

        val section = HomeBotsModel.build(snapshot, currentUserId = "u1")
        assertEquals(primaryBot.id, section.primary?.id)
        assertEquals("s-primary", section.primary?.sessionId)
        assertEquals(ChatAttention.Waiting, section.primary?.attention)
        assertEquals(2, section.primary?.needsYouCount)
        assertEquals(1, section.primary?.workingCount)
        assertEquals(2, section.primary?.badgeCount)
        assertEquals("data:image/png;base64,AAA=", section.primary?.avatarDataUrl)

        assertEquals(listOf(mySpecialist.id), section.myBots.map { it.id })
        assertEquals(ChatAttention.Unread, section.myBots.single().attention)
        assertEquals(1, section.myBots.single().badgeCount)

        assertEquals(listOf(teamSharedWithChat.id, teamSharedNoChat.id), section.teamBots.map { it.id })
        assertEquals("s-u1-ops-chat", section.teamBots[0].sessionId)
        assertEquals(1, section.teamBots[0].badgeCount)
        assertNull(section.teamBots[1].sessionId)
        assertEquals(0, section.teamBots[1].badgeCount)
        assertEquals(4, section.totalBadgeCount)
    }

    @Test fun stalePendingDecisionClearedByLastReadAtAndDoesNotMaskRunning() {
        val readIdleBot = WorkspaceBot(
            id = "bot:primary:ws:u1",
            kind = "primary",
            ownerUserId = "u1",
            visibility = "private",
            name = "Lody",
            activeSessionId = "s-read-idle",
            machineId = "m1",
        )
        val runningBot = WorkspaceBot(
            id = "bot:specialist:u1:eval",
            kind = "specialist",
            ownerUserId = "u1",
            visibility = "private",
            name = "Eval Bot",
            activeSessionId = "s-running",
            machineId = "m1",
        )
        val unreadDecisionBot = WorkspaceBot(
            id = "bot:specialist:u1:release",
            kind = "specialist",
            ownerUserId = "u1",
            visibility = "private",
            name = "Release Bot",
            activeSessionId = "s-unread-decision",
            machineId = "m1",
        )
        val snapshot = CatalogSnapshot(
            revision = 1L,
            projects = emptyList(),
            sessions = listOf(
                // Historical pendingDecisionAt already covered by lastReadAt -> must NOT show Waiting
                session(
                    "s-read-idle", "Lody", status = "idle",
                    lastMessageAt = 900L, lastReadAt = 1000L,
                    bot = SessionBotMarker(botId = readIdleBot.id, contextKind = "chat", pendingDecisionAt = 1000L),
                ),
                // Running Bot with even an unread pendingDecisionAt -> Running takes precedence over decision hint
                session(
                    "s-running", "Eval Bot", status = "running",
                    lastMessageAt = 900L, lastReadAt = 800L,
                    bot = SessionBotMarker(botId = runningBot.id, contextKind = "chat", pendingDecisionAt = 950L),
                ),
                // Genuinely unread decision card (pendingDecisionAt > lastReadAt) -> Waiting + badge 1
                session(
                    "s-unread-decision", "Release Bot", status = "idle",
                    lastMessageAt = 1000L, lastReadAt = 900L,
                    bot = SessionBotMarker(botId = unreadDecisionBot.id, contextKind = "chat", pendingDecisionAt = 1005L),
                ),
            ),
            machineIds = listOf("m1"),
            bots = listOf(readIdleBot, runningBot, unreadDecisionBot),
        )

        val section = HomeBotsModel.build(snapshot, currentUserId = "u1")
        assertNull(section.primary?.attention)
        assertEquals(0, section.primary?.badgeCount)

        val evalRow = section.myBots.first { it.id == runningBot.id }
        assertEquals(ChatAttention.Running, evalRow.attention)
        assertEquals(0, evalRow.badgeCount)

        val releaseRow = section.myBots.first { it.id == unreadDecisionBot.id }
        assertEquals(ChatAttention.Waiting, releaseRow.attention)
        assertEquals(1, releaseRow.badgeCount)
        assertEquals(1, section.totalBadgeCount)

        // Opening the unread decision Bot advances read receipt past pendingDecisionAt even when > lastMessageAt
        val receipts = ChatListModel.readReceipts(snapshot, "s-unread-decision", now = 2000L)
        assertEquals(1, receipts.size)
        assertEquals(1005L, receipts.single().lastReadAt)

        // Local TabBrowsing watermark also covers pendingDecisionAt immediately
        val store = mutableMapOf<String, String>()
        val browsing = app.lody.android.chat.TabBrowsing(store::get) { k, v -> store[k] = v }
        val scope = app.lody.android.runtime.RuntimeScope("u1", "ws")
        val target = snapshot.sessions.first { it.id == "s-unread-decision" }
        browsing.visit(scope, target, snapshot.sessions)
        val viewed = browsing.viewed(scope, target)
        assertEquals(1005L, viewed.lastReadAt)
        assertEquals(false, HomeBotsModel.hasUnreadPendingDecision(viewed))
    }

    @Test fun botsTabVisibilityGatedOnWorkspaceBots() {
        assertEquals(
            listOf(HomeTab.Chats, HomeTab.Today, HomeTab.PullRequests, HomeTab.Schedules, HomeTab.Settings),
            visibleHomeTabs(hasBots = false),
        )
        assertEquals(
            listOf(HomeTab.Bots, HomeTab.Chats, HomeTab.Today, HomeTab.PullRequests, HomeTab.Schedules, HomeTab.Settings),
            visibleHomeTabs(hasBots = true),
        )
        assertEquals(
            listOf(
                RegularDetailDestination.Chats,
                RegularDetailDestination.Today,
                RegularDetailDestination.PullRequests,
                RegularDetailDestination.Schedules,
            ),
            visibleRegularDestinations(hasBots = false),
        )
        assertEquals(
            listOf(
                RegularDetailDestination.Bots,
                RegularDetailDestination.Chats,
                RegularDetailDestination.Today,
                RegularDetailDestination.PullRequests,
                RegularDetailDestination.Schedules,
            ),
            visibleRegularDestinations(hasBots = true),
        )
        assertEquals(HomeTab.Bots, RegularDetailDestination.Bots.toHomeTab())
    }

    @Test fun surfacesOrphanNonBackgroundBotSessionsAndIgnoresBackgroundContexts() {
        val snapshot = CatalogSnapshot(
            revision = 1L,
            projects = emptyList(),
            sessions = listOf(
                session("s-orphan-primary", "My Primary", userId = "u1", bot = SessionBotMarker(botId = "bot:primary:ws:u1", contextKind = "chat")),
                session("s-orphan-bg", "Cron", userId = "u1", bot = SessionBotMarker(botId = "bot:specialist:u1:bg", contextKind = "trigger")),
                session("s-orphan-other", "Other User", userId = "u2", bot = SessionBotMarker(botId = "bot:specialist:u2:x", contextKind = "chat")),
            ),
            machineIds = listOf("m1"),
        )
        val section = HomeBotsModel.build(snapshot, currentUserId = "u1")
        assertEquals("s-orphan-primary", section.primary?.sessionId)
        assertTrue(section.myBots.isEmpty())
        assertTrue(section.teamBots.isEmpty())
    }

    @Test fun searchAndResolveBotForSessionAndIndexOffset() {
        val bot = WorkspaceBot(
            id = "bot:specialist:u1:release",
            kind = "specialist",
            ownerUserId = "u1",
            visibility = "workspace",
            name = "Release Captain",
            description = "Automates cutovers",
            activeSessionId = "s-rel",
            machineId = "m-prod",
        )
        val snapshot = CatalogSnapshot(
            revision = 1L,
            projects = emptyList(),
            sessions = listOf(
                session("s-rel", "Release Captain", machineId = "m-prod", bot = SessionBotMarker(botId = bot.id, contextKind = "chat")),
                session("s-regular", "Ordinary task", machineId = "m-prod"),
            ),
            machineIds = listOf("m-prod"),
            machineNames = mapOf("m-prod" to "Mac Studio"),
            bots = listOf(bot),
        )

        assertEquals(1, HomeBotsModel.search(snapshot, "u1", "cutover").myBots.size)
        assertEquals(1, HomeBotsModel.search(snapshot, "u1", "studio").myBots.size)
        assertTrue(HomeBotsModel.search(snapshot, "u1", "nope").isEmpty)

        val resolved = HomeBotsModel.resolveBotForSession(snapshot, "s-rel", "u1")
        assertEquals("Release Captain", resolved?.name)
        assertEquals(true, resolved?.isOwner)
        assertNull(HomeBotsModel.resolveBotForSession(snapshot, "s-regular", "u1"))

        val section = HomeBotsModel.build(snapshot, "u1")
        // 1 header ("My Bots") + 1 row when expanded; 1 header when collapsed.
        assertEquals(2, homeBotsItemCount(section, myBotsCollapsed = false, teamBotsCollapsed = false))
        assertEquals(1, homeBotsItemCount(section, myBotsCollapsed = true, teamBotsCollapsed = false))

        val homeSections = listOf(
            HomeSection("a", HomeSection.Header.Project("Alpha"), listOf(ChatItem("1", "One", null))),
            HomeSection("b", HomeSection.Header.Project("Beta"), listOf(ChatItem("2", "Two", null))),
        )
        assertEquals(listOf(2, 4), projectIndexTargets(homeSections, settledExpanded = false, leadingItemOffset = 2))
    }
}
