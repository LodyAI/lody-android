package app.lody.android.home

import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.WorkspaceBot

/** Access tier governing which conversations a Bot hosts for the current viewer (Desktop `BotSessionHostAccess`). */
enum class BotSessionHostAccess { OwnPrivate, OwnTeam, SharedTeam }

/** A visible Bot the current user can open, and how its hosted conversations are identified. */
data class BotSessionHost(
    val botId: String,
    /** The Bot's active chat session id (matching Desktop `useBotHostedSessions`). */
    val chatSessionId: String?,
    val access: BotSessionHostAccess,
)

/** Urgency bucket for a Bot-hosted conversation, matching Desktop `BotTaskBoardBucket` order. */
enum class HomeBotHostedBucket { NeedsYou, Working, Review, Done }

/** One active conversation hosted under a Bot row in the Bots tab / Bot header menu. */
data class HomeBotHostedSession(
    val id: String,
    val botId: String,
    val title: String,
    val attention: ChatAttention?,
    val bucket: HomeBotHostedBucket,
    val place: String = "",
    val branch: String = "",
    val activityAt: Long? = null,
    val cliType: String? = null,
    val agentType: String? = null,
)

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
    /** Count of open hosted sessions owned by this Bot that currently wait on or failed for the user. */
    val needsYouCount: Int = 0,
    /** Count of open hosted sessions owned by this Bot that are currently running. */
    val workingCount: Int = 0,
    val activityAt: Long? = null,
    /** Active non-Bot conversations hosted under this Bot, ordered by urgency then newest activity. */
    val hostedSessions: List<HomeBotHostedSession> = emptyList(),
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
    /** Session id -> host Bot id for every conversation hosted by a visible Bot (kept out of Chats). */
    val hostedSessionsBySessionId: Map<String, String> = emptyMap(),
) {
    val isEmpty: Boolean get() = primary == null && myBots.isEmpty() && teamBots.isEmpty()
    val totalCount: Int get() = (if (primary != null) 1 else 0) + myBots.size + teamBots.size
    val totalBadgeCount: Int
        get() = (primary?.badgeCount ?: 0) + myBots.sumOf { it.badgeCount } + teamBots.sumOf { it.badgeCount }
}

/** Resolved Bot metadata attached to [app.lody.android.chat.ChatContext] when opening a Bot or Bot-hosted conversation. */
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
    /** Safe navigable Bot chat session id (for a teammate's shared Bot, strictly their own member chat). */
    val sessionId: String? = null,
)

/**
 * Pure projection of [CatalogSnapshot.bots], [CatalogSnapshot.botAvatars], and Bot-tagged sessions
 * into the Home Bots section, Bot-hosted session attribution, and conversation-level Bot identity.
 *
 * Mirrors Desktop `packages/components/src/lib/bot-hosted-sessions.ts` and
 * `packages/components/src/hooks/use-bot-hosted-sessions.ts`:
 * - A conversation belongs to a Bot (and leaves the ordinary Chats list) only when a visible Bot
 *   started it, when a Bot-hosted conversation opened it transitively, or when it is an owner-only
 *   background context (channel / trigger / collab request).
 * - User-started conversations that were later handed to a Bot stay in Chats (distinguished by
 *   immutable `openedBySessionId`).
 * - When a workspace has no visible Bots, `resolveBotHostedSessions` returns an empty map so Chats
 *   never hides any conversation.
 *
 * Security invariant: a non-owner opening a teammate's shared specialist Bot MUST only receive
 * their own dedicated member chat session (`session.userId == currentUserId && session.id != bot.activeSessionId`),
 * never the owner's private `bot.activeSessionId`.
 */
object HomeBotsModel {
    const val MY_BOTS_COLLAPSE_KEY = "bots:my"
    const val TEAM_BOTS_COLLAPSE_KEY = "bots:team"
    const val DEFAULT_BOT_NAME = "Lody Bot"
    const val VISIBLE_HOSTED_SESSIONS = 4

    fun hostedCollapseKey(botId: String): String = "bot:hosted:$botId"

    /** Builds visible [BotSessionHost] entries from non-archived [CatalogSnapshot.bots], matching Desktop `useBotHostedSessions`. */
    fun buildSessionHosts(
        snapshot: CatalogSnapshot?,
        currentUserId: String?,
    ): List<BotSessionHost> {
        if (snapshot == null || snapshot.bots.isEmpty()) return emptyList()
        val hosts = mutableListOf<BotSessionHost>()
        for (bot in snapshot.bots) {
            if (bot.isArchived) continue
            val isOwner = currentUserId == null || bot.ownerUserId == currentUserId
            when {
                bot.isPrimary -> if (isOwner) {
                    hosts += BotSessionHost(bot.id, bot.activeSessionId, BotSessionHostAccess.OwnPrivate)
                }
                isOwner -> hosts += BotSessionHost(
                    bot.id,
                    bot.activeSessionId,
                    if (bot.isShared) BotSessionHostAccess.OwnTeam else BotSessionHostAccess.OwnPrivate,
                )
                bot.isShared -> hosts += BotSessionHost(bot.id, bot.activeSessionId, BotSessionHostAccess.SharedTeam)
            }
        }
        return hosts
    }

    /** Convenience overload computing `sessionId -> botId` directly from [snapshot] and [currentUserId]. */
    fun resolveBotHostedSessions(
        snapshot: CatalogSnapshot?,
        currentUserId: String?,
    ): Map<String, String> {
        if (snapshot == null) return emptyMap()
        val hosts = buildSessionHosts(snapshot, currentUserId)
        if (hosts.isEmpty()) return emptyMap()
        return resolveBotHostedSessions(snapshot.sessions, hosts, currentUserId)
    }

    /**
     * Exact Kotlin port of Desktop `resolveBotHostedSessions` (`packages/components/src/lib/bot-hosted-sessions.ts`).
     *
     * [sessions] should include archived sessions so transitive `openedBySessionId` chains survive
     * archived intermediates.
     */
    fun resolveBotHostedSessions(
        sessions: List<CatalogSession>,
        hosts: List<BotSessionHost>,
        currentUserId: String?,
    ): Map<String, String> {
        if (hosts.isEmpty() || sessions.isEmpty()) return emptyMap()
        val hostByBotId = hosts.associateBy { it.botId }
        val botIdByChatId = buildMap {
            for (host in hosts) {
                val chatId = host.chatSessionId?.takeIf { it.isNotBlank() } ?: continue
                put(chatId, host.botId)
            }
        }
        val byId = sessions.associateBy { it.id }
        val resolved = HashMap<String, String?>(sessions.size)

        fun hostsBackground(botId: String): Boolean {
            val access = hostByBotId[botId]?.access
            return access == BotSessionHostAccess.OwnPrivate || access == BotSessionHostAccess.OwnTeam
        }

        fun hostsConversation(botId: String, inMyScope: Boolean): Boolean {
            val access = hostByBotId[botId]?.access
            return access == BotSessionHostAccess.OwnTeam ||
                access == BotSessionHostAccess.SharedTeam ||
                (access == BotSessionHostAccess.OwnPrivate && inMyScope)
        }

        fun resolveHost(session: CatalogSession): String? {
            if (resolved.containsKey(session.id)) return resolved[session.id]
            // Cycle guard for circular opener references.
            resolved[session.id] = null
            val host: String? = run {
                val chatHost = botIdByChatId[session.id]
                if (chatHost != null) return@run chatHost
                if (session.isBot) {
                    val botId = session.bot?.botId?.takeIf { it.isNotBlank() }
                    return@run if (botId != null && hostsBackground(botId)) botId else null
                }
                val parentId = session.parentSessionId?.takeIf { it.isNotBlank() }
                if (parentId != null) {
                    val parent = byId[parentId]
                    return@run parent?.let(::resolveHost)
                }
                val inMyScope = isSessionInMyScope(session, currentUserId)
                val opener = session.openedBySessionId?.takeIf { it.isNotBlank() }?.let(byId::get)
                    ?: session.openedByRootSessionId?.takeIf { it.isNotBlank() }?.let(byId::get)
                val openerHost = opener?.let(::resolveHost)
                val stampedBotId = session.openedByBotId?.takeIf { it.isNotBlank() }
                if (stampedBotId != null && hostsConversation(stampedBotId, inMyScope)) {
                    // A Bot also stamps itself on a conversation it was handed. The opener, which
                    // never changes, tells that apart from one the Bot started. Keep children of
                    // owner-only background contexts (channels/triggers) hidden from non-owners.
                    val openedByHiddenBackground =
                        opener != null && opener.isBotBackgroundContext && !hostsBackground(stampedBotId)
                    val startedByUser = if (opener != null) {
                        openerHost == null && !opener.isBot
                    } else {
                        session.openedBySessionId.isNullOrBlank()
                    }
                    if (!openedByHiddenBackground && !startedByUser) return@run stampedBotId
                }
                if (openerHost != null && hostsConversation(openerHost, inMyScope)) openerHost else null
            }
            resolved[session.id] = host
            return host
        }

        val hosted = LinkedHashMap<String, String>()
        for (session in sessions) {
            if (!session.parentSessionId.isNullOrEmpty()) continue
            if (session.isBot && !session.isBotBackgroundContext) continue
            val botId = resolveHost(session)
            if (botId != null) hosted[session.id] = botId
        }
        return hosted
    }

    fun build(
        snapshot: CatalogSnapshot?,
        currentUserId: String?,
        machineIds: Set<String> = emptySet(),
        ownerIds: Set<String> = emptySet(),
    ): HomeBotsSection {
        if (snapshot == null) return HomeBotsSection()
        val sessionsById = snapshot.sessions.associateBy { it.id }
        val hostedBySessionId = resolveBotHostedSessions(snapshot, currentUserId)
        val hostedByBot = buildHostedSessionsByBot(snapshot, hostedBySessionId)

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
            val botHosted = hostedByBot[bot.id].orEmpty()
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
                    hostedSessions = botHosted,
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
                    hostedSessions = botHosted,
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
                    hostedSessions = botHosted,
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
            val botHosted = botId?.let { hostedByBot[it] }.orEmpty()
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
                needsYouCount = botHosted.count { it.bucket == HomeBotHostedBucket.NeedsYou },
                workingCount = botHosted.count { it.bucket == HomeBotHostedBucket.Working },
                activityAt = ChatListModel.activityAt(session),
                hostedSessions = botHosted,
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
        return HomeBotsSection(
            primary = primary,
            myBots = myBots,
            teamBots = teamBots,
            hostedSessionsBySessionId = hostedBySessionId,
        )
    }

    /** Filters visible Bots and their hosted sessions for search mode by Bot metadata or hosted session text. */
    fun search(
        snapshot: CatalogSnapshot?,
        currentUserId: String?,
        query: String,
    ): HomeBotsSection {
        val term = query.trim()
        val built = build(snapshot, currentUserId)
        if (term.isEmpty() || built.isEmpty) return built
        val machineNames = snapshot?.machineNames.orEmpty()
        fun matchesBot(row: HomeBotRow): Boolean {
            val machineName = row.machineId?.let(machineNames::get)
            return row.name.contains(term, ignoreCase = true) ||
                row.description?.contains(term, ignoreCase = true) == true ||
                machineName?.contains(term, ignoreCase = true) == true
        }
        fun matchesHosted(hosted: HomeBotHostedSession): Boolean =
            hosted.title.contains(term, ignoreCase = true) ||
                hosted.place.contains(term, ignoreCase = true) ||
                hosted.branch.contains(term, ignoreCase = true)
        fun filterRow(row: HomeBotRow): HomeBotRow? {
            if (matchesBot(row)) return row
            val matchedHosted = row.hostedSessions.filter(::matchesHosted)
            return if (matchedHosted.isNotEmpty()) row.copy(hostedSessions = matchedHosted) else null
        }
        return HomeBotsSection(
            primary = built.primary?.let(::filterRow),
            myBots = built.myBots.mapNotNull(::filterRow),
            teamBots = built.teamBots.mapNotNull(::filterRow),
            hostedSessionsBySessionId = built.hostedSessionsBySessionId,
        )
    }

    /**
     * Resolves Bot identity for an open Bot conversation. Returns `null` for ordinary or Bot-hosted
     * coding sessions (see [resolveHostBotForSession] for the Bot hosting a coding session).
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
            val isOwner = currentUserId == null || bot.ownerUserId == currentUserId
            val navigableSessionId = if (isOwner) {
                session?.id ?: bot.activeSessionId
            } else {
                findMemberChatSession(snapshot.sessions, bot, currentUserId)?.id
            }
            return ResolvedBotSession(
                botId = bot.id,
                name = bot.name.trim().ifEmpty { DEFAULT_BOT_NAME },
                description = bot.description?.takeIf { it.isNotBlank() },
                avatarDataUrl = snapshot.botAvatars[bot.id],
                isPrimary = bot.isPrimary,
                isShared = bot.isShared,
                isOwner = isOwner,
                ownerId = bot.ownerUserId.takeIf { it.isNotBlank() },
                machineId = session?.machineId?.takeIf { it.isNotBlank() } ?: bot.machineId,
                sessionId = navigableSessionId,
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
                sessionId = session.id,
            )
        }
        return null
    }

    /**
     * Resolves the hosting Bot for a Bot-hosted coding conversation (or one of its internal Tabs).
     * Returns `null` for direct Bot chat sessions (use [resolveBotForSession]) and ordinary Chats.
     */
    fun resolveHostBotForSession(
        snapshot: CatalogSnapshot?,
        sessionId: String,
        currentUserId: String?,
    ): ResolvedBotSession? {
        if (snapshot == null || sessionId.isBlank()) return null
        val byId = snapshot.sessions.associateBy { it.id }
        var rootId = sessionId
        val seen = mutableSetOf(rootId)
        while (true) {
            val parent = byId[rootId]?.parentSessionId?.takeIf { it.isNotBlank() } ?: break
            if (!seen.add(parent)) break
            rootId = parent
        }
        if (resolveBotForSession(snapshot, rootId, currentUserId) != null) return null
        val hostBotId = resolveBotHostedSessions(snapshot, currentUserId)[rootId] ?: return null
        val bot = snapshot.bots.firstOrNull { !it.isArchived && it.id == hostBotId } ?: return null
        val isOwner = currentUserId == null || bot.ownerUserId == currentUserId
        val navigableSessionId = if (isOwner) {
            bot.activeSessionId.takeIf { activeId -> byId[activeId]?.archived != true }
        } else {
            findMemberChatSession(snapshot.sessions, bot, currentUserId)?.id
        }
        return ResolvedBotSession(
            botId = bot.id,
            name = bot.name.trim().ifEmpty { DEFAULT_BOT_NAME },
            description = bot.description?.takeIf { it.isNotBlank() },
            avatarDataUrl = snapshot.botAvatars[bot.id],
            isPrimary = bot.isPrimary,
            isShared = bot.isShared,
            isOwner = isOwner,
            ownerId = bot.ownerUserId.takeIf { it.isNotBlank() },
            machineId = bot.machineId,
            sessionId = navigableSessionId,
        )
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

    private fun isSessionInMyScope(session: CatalogSession, currentUserId: String?): Boolean =
        !currentUserId.isNullOrBlank() && session.userId == currentUserId

    private fun buildHostedSessionsByBot(
        snapshot: CatalogSnapshot,
        hostedBySessionId: Map<String, String>,
    ): Map<String, List<HomeBotHostedSession>> {
        if (hostedBySessionId.isEmpty()) return emptyMap()
        val projectsById = snapshot.projects.associateBy { it.id }
        val attentionBySession = ChatListModel.conversationAttention(snapshot.sessions)
        val activityBySession = ChatListModel.conversationActivity(snapshot.sessions)
        val grouped = LinkedHashMap<String, MutableList<HomeBotHostedSession>>()
        for (session in snapshot.sessions) {
            if (session.archived || ChatListModel.isTab(session) || session.isBot) continue
            val botId = hostedBySessionId[session.id] ?: continue
            val attention = attentionBySession[session.id] ?: ChatListModel.attention(session)
            val bucket = when (attention) {
                ChatAttention.Waiting, ChatAttention.Failed -> HomeBotHostedBucket.NeedsYou
                ChatAttention.Running -> HomeBotHostedBucket.Working
                ChatAttention.Unread -> HomeBotHostedBucket.Review
                null -> HomeBotHostedBucket.Done
            }
            val project = projectsById[session.projectId]?.takeUnless { ChatListModel.isChat(it.id) }
            val row = HomeBotHostedSession(
                id = session.id,
                botId = botId,
                title = session.title.trim(),
                attention = attention,
                bucket = bucket,
                place = project?.name.orEmpty(),
                branch = session.branchName.orEmpty(),
                activityAt = activityBySession[session.id] ?: ChatListModel.activityAt(session),
                cliType = session.cliType,
                agentType = session.agentType,
            )
            grouped.getOrPut(botId) { mutableListOf() } += row
        }
        val order = compareBy<HomeBotHostedSession> { it.bucket.ordinal }
            .thenByDescending { it.activityAt ?: Long.MIN_VALUE }
            .thenBy { it.id }
        grouped.values.forEach { it.sortWith(order) }
        return grouped
    }

    private fun toRow(
        bot: WorkspaceBot,
        session: CatalogSession?,
        avatarDataUrl: String?,
        isOwner: Boolean,
        hostedSessions: List<HomeBotHostedSession>,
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
            needsYouCount = hostedSessions.count { it.bucket == HomeBotHostedBucket.NeedsYou },
            workingCount = hostedSessions.count { it.bucket == HomeBotHostedBucket.Working },
            activityAt = activityAt,
            hostedSessions = hostedSessions,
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
}
