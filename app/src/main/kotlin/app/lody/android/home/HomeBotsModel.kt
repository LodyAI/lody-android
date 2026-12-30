package app.lody.android.home

import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.WorkspaceBot

/** One Bot row shown in the Home Bots section (Primary Bot, My Bots, or Team Bots). */
data class HomeBotRow(
    val id: String,
    val botId: String?,
    /** Navigable session id; for a teammate's shared Bot, strictly this user's own member chat session. */
    val sessionId: String?,
    val name: String,
    val description: String? = null,
    val avatarDataUrl: String? = null,
    val isPrimary: Boolean = false,
    val isShared: Boolean = false,
    val isOwner: Boolean = true,
    val ownerId: String? = null,
    val machineId: String? = null,
    val attention: ChatAttention? = null,
    /** Count of open child sessions opened by this Bot that currently wait on or failed for the user. */
    val needsYouCount: Int = 0,
    /** Count of open child sessions opened by this Bot that are currently running. */
    val workingCount: Int = 0,
    val activityAt: Long? = null,
) {
    val unread: Boolean get() = attention == ChatAttention.Unread
    private val directAttentionCount: Int
        get() = if (
            attention == ChatAttention.Waiting ||
            attention == ChatAttention.Failed ||
            attention == ChatAttention.Unread
        ) 1 else 0
    /** Aggregate attention badge count for this Bot row and the Bots navigation tab (Desktop #5477). */
    val badgeCount: Int
        get() = maxOf(needsYouCount, directAttentionCount)
}

/** Structured Home Bots section shown in the dedicated Bots tab (Desktop #5477). */
data class HomeBotsSection(
    val primary: HomeBotRow? = null,
    val myBots: List<HomeBotRow> = emptyList(),
    val teamBots: List<HomeBotRow> = emptyList(),
) {
    val isEmpty: Boolean get() = primary == null && myBots.isEmpty() && teamBots.isEmpty()
    val totalCount: Int get() = (if (primary != null) 1 else 0) + myBots.size + teamBots.size
    val totalBadgeCount: Int
        get() = (primary?.badgeCount ?: 0) + myBots.sumOf { it.badgeCount } + teamBots.sumOf { it.badgeCount }
}

/** Resolved Bot metadata attached to [app.lody.android.chat.ChatContext] when opening a Bot conversation. */
data class ResolvedBotSession(
    val botId: String?,
    val name: String,
    val description: String? = null,
    val avatarDataUrl: String? = null,
    val isPrimary: Boolean = false,
    val isShared: Boolean = false,
    val isOwner: Boolean = true,
    val ownerId: String? = null,
    val machineId: String? = null,
)

/**
 * Pure projection of [CatalogSnapshot.bots], [CatalogSnapshot.botAvatars], and Bot-tagged sessions
 * into the Home Bots section and conversation-level Bot identity.
 *
 * Security invariant: a non-owner opening a teammate's shared specialist Bot MUST only receive
 * their own dedicated member chat session (`session.userId == currentUserId && session.id != bot.activeSessionId`),
 * never the owner's private `bot.activeSessionId`.
 */
object HomeBotsModel {
    const val MY_BOTS_COLLAPSE_KEY = "bots:my"
    const val TEAM_BOTS_COLLAPSE_KEY = "bots:team"
    const val DEFAULT_BOT_NAME = "Lody Bot"

    fun build(
        snapshot: CatalogSnapshot?,
        currentUserId: String?,
        machineIds: Set<String> = emptySet(),
        ownerIds: Set<String> = emptySet(),
    ): HomeBotsSection {
        if (snapshot == null) return HomeBotsSection()
        val sessionsById = snapshot.sessions.associateBy { it.id }
        val childActivityByBot = countChildActivity(snapshot.sessions)

        fun matchesFilters(machineId: String?, ownerId: String?): Boolean {
            if (machineIds.isNotEmpty() && (machineId.isNullOrBlank() || machineId !in machineIds)) return false
            if (ownerIds.isNotEmpty() && (ownerId.isNullOrBlank() || ownerId !in ownerIds)) return false
            return true
        }

        val activeBots = snapshot.bots.filter { !it.isArchived }
        val representedBotIds = activeBots.mapTo(mutableSetOf()) { it.id }
        val representedSessionIds = mutableSetOf<String>()

        var primary: HomeBotRow? = null
        val myBots = mutableListOf<HomeBotRow>()
        val teamBots = mutableListOf<HomeBotRow>()

        for (bot in activeBots) {
            val isOwner = currentUserId == null || bot.ownerUserId == currentUserId
            if (bot.isPrimary) {
                if (!isOwner) continue
                val session = bot.activeSessionId.let(sessionsById::get)?.takeUnless { it.archived }
                session?.id?.let { representedSessionIds += it }
                val effectiveMachine = session?.machineId?.takeIf { it.isNotBlank() } ?: bot.machineId
                if (!matchesFilters(effectiveMachine, bot.ownerUserId)) continue
                val candidate = toRow(
                    bot = bot,
                    session = session,
                    avatarDataUrl = snapshot.botAvatars[bot.id],
                    isOwner = true,
                    needsYouCount = childActivityByBot[bot.id]?.needsYou ?: 0,
                    workingCount = childActivityByBot[bot.id]?.working ?: 0,
                )
                if (primary == null || (candidate.activityAt ?: Long.MIN_VALUE) > (primary.activityAt ?: Long.MIN_VALUE)) {
                    primary = candidate
                }
                continue
            }

            if (isOwner) {
                val session = bot.activeSessionId.let(sessionsById::get)?.takeUnless { it.archived }
                session?.id?.let { representedSessionIds += it }
                val effectiveMachine = session?.machineId?.takeIf { it.isNotBlank() } ?: bot.machineId
                if (!matchesFilters(effectiveMachine, bot.ownerUserId)) continue
                myBots += toRow(
                    bot = bot,
                    session = session,
                    avatarDataUrl = snapshot.botAvatars[bot.id],
                    isOwner = true,
                    needsYouCount = childActivityByBot[bot.id]?.needsYou ?: 0,
                    workingCount = childActivityByBot[bot.id]?.working ?: 0,
                )
            } else if (bot.isShared) {
                val memberSession = findMemberChatSession(snapshot.sessions, bot, currentUserId)
                memberSession?.id?.let { representedSessionIds += it }
                val effectiveMachine = memberSession?.machineId?.takeIf { it.isNotBlank() } ?: bot.machineId
                if (!matchesFilters(effectiveMachine, bot.ownerUserId)) continue
                teamBots += toRow(
                    bot = bot,
                    session = memberSession,
                    avatarDataUrl = snapshot.botAvatars[bot.id],
                    isOwner = false,
                    needsYouCount = 0,
                    workingCount = 0,
                )
            }
        }

        // Fallback: surface orphan non-background Bot sessions owned by the current user when the
        // `:wf:workspace` bot record has not arrived yet (e.g., cached meta-only snapshot).
        for (session in snapshot.sessions) {
            if (session.archived || ChatListModel.isTab(session) || !session.isBot || session.isBotBackgroundContext) continue
            if (session.id in representedSessionIds) continue
            val botId = session.bot?.botId
            if (botId != null && botId in representedBotIds) continue
            if (currentUserId != null && session.userId != null && session.userId != currentUserId) continue
            if (!matchesFilters(session.machineId, session.userId)) continue

            val inferredPrimary = botId?.startsWith("bot:primary:") == true
            val row = HomeBotRow(
                id = "orphan:${session.id}",
                botId = botId,
                sessionId = session.id,
                name = session.title.trim().ifEmpty { DEFAULT_BOT_NAME },
                avatarDataUrl = botId?.let { snapshot.botAvatars[it] },
                isPrimary = inferredPrimary,
                isShared = false,
                isOwner = true,
                ownerId = session.userId,
                machineId = session.machineId.takeIf { it.isNotBlank() },
                attention = botSessionAttention(session),
                needsYouCount = botId?.let { childActivityByBot[it]?.needsYou } ?: 0,
                workingCount = botId?.let { childActivityByBot[it]?.working } ?: 0,
                activityAt = ChatListModel.activityAt(session),
            )
            if (inferredPrimary && primary == null) {
                primary = row
            } else {
                myBots += row
            }
        }

        val order = compareByDescending<HomeBotRow> { it.activityAt ?: Long.MIN_VALUE }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            .thenBy { it.id }
        myBots.sortWith(order)
        teamBots.sortWith(order)
        return HomeBotsSection(primary = primary, myBots = myBots, teamBots = teamBots)
    }

    /** Filters visible Bots for search mode by name, description, or machine name. */
    fun search(
        snapshot: CatalogSnapshot?,
        currentUserId: String?,
        query: String,
    ): HomeBotsSection {
        val term = query.trim()
        val built = build(snapshot, currentUserId)
        if (term.isEmpty() || built.isEmpty) return built
        val machineNames = snapshot?.machineNames.orEmpty()
        fun matches(row: HomeBotRow): Boolean {
            val machineName = row.machineId?.let(machineNames::get)
            return row.name.contains(term, ignoreCase = true) ||
                row.description?.contains(term, ignoreCase = true) == true ||
                machineName?.contains(term, ignoreCase = true) == true
        }
        return HomeBotsSection(
            primary = built.primary?.takeIf(::matches),
            myBots = built.myBots.filter(::matches),
            teamBots = built.teamBots.filter(::matches),
        )
    }

    /**
     * Resolves Bot identity for an open conversation. Returns `null` for ordinary (non-Bot) sessions.
     */
    fun resolveBotForSession(
        snapshot: CatalogSnapshot?,
        sessionId: String,
        currentUserId: String?,
    ): ResolvedBotSession? {
        if (snapshot == null || sessionId.isBlank()) return null
        val session = snapshot.sessions.firstOrNull { it.id == sessionId }
        val botByActive = snapshot.bots.firstOrNull { !it.isArchived && it.activeSessionId == sessionId }
        val botByMarker = session?.bot?.botId?.let { id -> snapshot.bots.firstOrNull { it.id == id } }
        val bot = botByActive ?: botByMarker
        if (bot != null) {
            return ResolvedBotSession(
                botId = bot.id,
                name = bot.name.trim().ifEmpty { DEFAULT_BOT_NAME },
                description = bot.description?.takeIf { it.isNotBlank() },
                avatarDataUrl = snapshot.botAvatars[bot.id],
                isPrimary = bot.isPrimary,
                isShared = bot.isShared,
                isOwner = currentUserId == null || bot.ownerUserId == currentUserId,
                ownerId = bot.ownerUserId.takeIf { it.isNotBlank() },
                machineId = session?.machineId?.takeIf { it.isNotBlank() } ?: bot.machineId,
            )
        }
        if (session?.isBot == true) {
            val botId = session.bot?.botId
            return ResolvedBotSession(
                botId = botId,
                name = session.title.trim().ifEmpty { DEFAULT_BOT_NAME },
                avatarDataUrl = botId?.let { snapshot.botAvatars[it] },
                isPrimary = botId?.startsWith("bot:primary:") == true,
                isShared = false,
                isOwner = currentUserId == null || session.userId == null || session.userId == currentUserId,
                ownerId = session.userId,
                machineId = session.machineId.takeIf { it.isNotBlank() },
            )
        }
        return null
    }

    /**
     * Finds the current user's dedicated non-archived chat session with a teammate's shared Bot
     * (mirrors desktop `findBotMemberChatSession`), never returning the owner's `bot.activeSessionId`.
     */
    internal fun findMemberChatSession(
        sessions: List<CatalogSession>,
        bot: WorkspaceBot,
        currentUserId: String?,
    ): CatalogSession? {
        if (currentUserId.isNullOrBlank()) return null
        return sessions.asSequence()
            .filter { s ->
                !s.archived &&
                    !ChatListModel.isTab(s) &&
                    s.id != bot.activeSessionId &&
                    s.userId == currentUserId &&
                    s.bot?.botId == bot.id &&
                    !s.isBotBackgroundContext &&
                    (bot.machineId.isNullOrBlank() || s.machineId == bot.machineId)
            }
            .maxByOrNull { ChatListModel.activityAt(it) ?: Long.MIN_VALUE }
    }

    private data class ChildActivity(val needsYou: Int = 0, val working: Int = 0)

    private fun toRow(
        bot: WorkspaceBot,
        session: CatalogSession?,
        avatarDataUrl: String?,
        isOwner: Boolean,
        needsYouCount: Int,
        workingCount: Int,
    ): HomeBotRow {
        val activityAt = listOfNotNull(
            session?.let { ChatListModel.activityAt(it) },
            bot.updatedAt.takeIf { it > 0L },
            bot.createdAt.takeIf { it > 0L },
        ).maxOrNull()
        return HomeBotRow(
            id = bot.id,
            botId = bot.id,
            sessionId = session?.id,
            name = bot.name.trim().ifEmpty { DEFAULT_BOT_NAME },
            description = bot.description?.takeIf { it.isNotBlank() },
            avatarDataUrl = avatarDataUrl,
            isPrimary = bot.isPrimary,
            isShared = bot.isShared,
            isOwner = isOwner,
            ownerId = bot.ownerUserId.takeIf { it.isNotBlank() },
            machineId = session?.machineId?.takeIf { it.isNotBlank() } ?: bot.machineId,
            attention = session?.let(::botSessionAttention),
            needsYouCount = needsYouCount,
            workingCount = workingCount,
            activityAt = activityAt,
        )
    }

    /**
     * `SessionMeta.bot.pendingDecisionAt` is a monotonic watermark stamped whenever a Bot sends an
     * interactive card and is never cleared back to null by the daemon; match Desktop
     * (`bot-inbox-source.tsx`) by treating it as active only while newer than `lastReadAt`.
     */
    internal fun hasUnreadPendingDecision(session: CatalogSession): Boolean {
        val pendingAt = session.bot?.pendingDecisionAt ?: return false
        if (pendingAt <= 0L) return false
        val lastReadAt = session.lastReadAt ?: 0L
        return pendingAt > lastReadAt
    }

    private fun botSessionAttention(session: CatalogSession): ChatAttention? {
        val base = ChatListModel.attention(session)
        return when {
            base == ChatAttention.Waiting -> ChatAttention.Waiting
            base == ChatAttention.Running -> ChatAttention.Running
            base == ChatAttention.Failed -> ChatAttention.Failed
            hasUnreadPendingDecision(session) -> ChatAttention.Waiting
            else -> base
        }
    }

    private fun countChildActivity(sessions: List<CatalogSession>): Map<String, ChildActivity> {
        val counts = mutableMapOf<String, ChildActivity>()
        for (session in sessions) {
            if (session.archived || ChatListModel.isTab(session) || session.isBot) continue
            val botId = session.openedByBotId?.takeIf { it.isNotBlank() } ?: continue
            val attention = ChatListModel.attention(session)
            val prev = counts[botId] ?: ChildActivity()
            when (attention) {
                ChatAttention.Waiting, ChatAttention.Failed -> counts[botId] = prev.copy(needsYou = prev.needsYou + 1)
                ChatAttention.Running -> counts[botId] = prev.copy(working = prev.working + 1)
                else -> Unit
            }
        }
        return counts
    }
}
