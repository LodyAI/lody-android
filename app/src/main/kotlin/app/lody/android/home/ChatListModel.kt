package app.lody.android.home

import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.StatusClock
import app.lody.android.runtime.StatusTier
import app.lody.android.runtime.StatusViewLayout
import app.lody.android.runtime.StatusViewRow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** What a chat (or a collapsed group) wants from the user, if anything. Web `SessionRowStatusIndicator` order. */
enum class ChatAttention { Running, Waiting, Failed, Unread }

/**
 * One Home row. [place] is the project (or repo) name, empty for unassigned chats (which set
 * [placeIsChat] so rows still show the Chat placeholder); [activityAt]
 * is epoch ms (last message, else creation) and drives buckets and the trailing age. [prStatus]
 * is the latest pull request's display status (open / queued / merged / closed / draft), empty when
 * there is none.
 */
data class ChatItem(
    val id: String,
    val title: String,
    val attention: ChatAttention?,
    val place: String = "",
    val placeIsRepo: Boolean = false,
    val placeIsChat: Boolean = false,
    val repository: String? = null,
    val branch: String = "",
    val prStatus: String = "",
    val activityAt: Long? = null,
    /** CI on the latest PR's head: pass / fail / pending, empty when unknown. */
    val prCi: String = "",
    val projectId: String = "",
    val pinned: Boolean = false,
    val pinSectionId: String? = null,
    /** From the runtime's Status view layout; null when the list has no layout row for it. */
    val tier: StatusTier? = null,
    /** While in Later: when it wakes (the row's countdown). */
    val snoozedUntil: Long? = null,
    val woken: Boolean = false,
    /** Quiet for seven days in Focus or the Pinned area (the layout's display-only idle mark). */
    val idle: Boolean = false,
    /** Later / Settle / Move to Focus / reorder in Focus. */
    val canManage: Boolean = false,
    /** Pin, unpin and pin placement; never for a row its parent places. */
    val canPrefer: Boolean = false,
    /** The parent places this row (the layout's `followsParent`): no Later, pin or order of its own. */
    val followsParent: Boolean = false,
    /** An open internal Tab has output this person has not read (the layout row knows only the root's). */
    val tabUnread: Boolean = false,
    /** The session's own snooze / settle metadata, for rows the layout carries under a pinned opener. */
    val ownSnoozedUntil: Long? = null,
    val lastReadAt: Long? = null,
    val ownSettled: Boolean = false,
    /** The parent row the runtime resolved (catalog `statusView.parents`), if any. */
    val openerId: String? = null,
    /** Set by [ChatListModel.nest]: shown nested under this row id. */
    val nestedUnder: String? = null,
    val lastChild: Boolean = false,
    /** Has nested rows right below it (the family toggle's row). */
    val treeParent: Boolean = false,
    /** How many rows are nested under this one; the family toggle's count. */
    val childCount: Int = 0,
    /** Hidden children only; never replaces the parent row status. */
    val childAttention: ChatAttention? = null,
    /** Folded children per status (waiting, working, failed, unread), for the opener's description. */
    val childCounts: Map<ChatAttention, Int> = emptyMap(),
    val ownerId: String? = null,
    val settledAt: Long? = null,
    /** Non-null for a Settled placeholder representing an unsettled parent; tapping opens this id. */
    val placeholderForId: String? = null,
) {
    val unread: Boolean get() = attention == ChatAttention.Unread
    val isPlaceholder: Boolean get() = placeholderForId != null
}

/** Activity buckets, matching iOS `InboxSections.activityBucket`. */
enum class TimeBucket { Today, Yesterday, Week, Month, Older }

data class TimeSection(val bucket: TimeBucket, val chats: List<ChatItem>)

/** Whose chats Home lists: only the signed-in user's, or the workspace's. iOS: `HomeScope`. */
enum class HomeScope(val key: String) { Mine("mine"), Team("team") }

/**
 * How Home groups chats. Time and project groups are newest activity first; the Status view
 * (Focus / Later / Settled) is listed exactly as the runtime's layout orders it. iOS: `HomeGrouping`.
 */
enum class HomeGrouping(val key: String) { Time("time"), Project("project"), Status("status") }

/**
 * One Home group; the screen localizes [header]. A [collapsed] group shows only its label; its
 * [chats] stay for the project index's status tint.
 */
data class HomeSection(
    val id: String,
    val header: Header,
    val chats: List<ChatItem>,
    val repository: String? = null,
    val collapsed: Boolean = false,
    /** A pin section's rows that the view scope hid (named under its rows while expanded). */
    val hiddenCount: Int = 0,
    /** Rows name their project: the global Settled group of the time and project groupings. */
    val showsPlace: Boolean = false,
    /** Top-level root preview cap (5 for Pinned/Time/Project, 20 for Settled); null leaves uncapped. */
    val previewLimit: Int? = null,
) {
    val conversationCount: Int get() = chats.count { !it.isPlaceholder }
    val rootCount: Int get() = chats.count { it.nestedUnder == null }
    private fun visibleRootLimit(revealedExtra: Int): Int? =
        previewLimit?.let { it + revealedExtra.coerceAtLeast(0) }
    fun hasMore(revealedExtra: Int): Boolean {
        if (collapsed) return false
        val limit = visibleRootLimit(revealedExtra) ?: return false
        return rootCount > limit
    }
    fun hasLess(revealedExtra: Int): Boolean {
        if (collapsed) return false
        val cap = previewLimit ?: return false
        return revealedExtra > 0 && rootCount > cap
    }
    /** Whether the section ends with the label naming rows the view scope hid (only while expanded). */
    val showsHiddenLabel: Boolean get() = !collapsed && hiddenCount > 0
    /** The rows HomeList appends after the section's rows: its fold toggles and hidden-count label. */
    fun trailerRows(revealedExtra: Int = 0): Int =
        (if (hasMore(revealedExtra)) 1 else 0) +
            (if (hasLess(revealedExtra)) 1 else 0) +
            (if (showsHiddenLabel) 1 else 0)
    fun firstHiddenRootId(revealedExtra: Int = 0): String? {
        val limit = visibleRootLimit(revealedExtra) ?: return null
        return chats.asSequence().filter { it.nestedUnder == null && !it.isPlaceholder }.drop(limit).firstOrNull()?.id
    }
    fun visibleChats(revealedExtra: Int = 0): List<ChatItem> {
        if (collapsed) return emptyList()
        val limit = visibleRootLimit(revealedExtra) ?: return chats
        if (rootCount <= limit) return chats
        val roots = chats.filter { it.nestedUnder == null }.take(limit).mapTo(mutableSetOf()) { it.id }
        return chats.filter { it.id in roots || it.nestedUnder in roots }
    }

    sealed interface Header {
        data class Bucket(val bucket: TimeBucket) : Header
        data class Project(val projectId: String, val name: String) : Header
        /** A pin section: [sectionId] null is the default section (titled "Pinned"). */
        data class Pinned(val sectionId: String? = null, val name: String? = null) : Header
        data object Chats : Header
        /** A Status view tier (never [StatusTier.Pinned]; pinned rows sit under [Pinned]). */
        data class Tier(val tier: StatusTier) : Header
    }
}

data class ChatGroup(val id: String, val name: String, val kind: Kind, val chats: List<ChatItem>) {
    enum class Kind { Pinned, Chats, Project }

    /** Live work (waiting, running) outranks terminal outcomes (unseen failed, unread). */
    val mostUrgent: ChatAttention?
        get() = listOf(ChatAttention.Waiting, ChatAttention.Running, ChatAttention.Failed, ChatAttention.Unread)
            .firstOrNull { wanted -> chats.any { it.attention == wanted } }
}

/**
 * Home list projection. Mirrors the iOS `InboxSections.projects` grouping: pinned chats
 * first, projects by name, unassigned chats last; archived chats are hidden.
 */
object ChatListModel {
    const val PINNED_ID = "pinned"
    const val CHATS_ID = "chats"

    /** Groups beyond this many chats show a "Show N more" row (iOS shows the same 5). */
    const val VISIBLE_CHATS = 5

    private val running = setOf("running", "initializing", "processing", "in_progress", "queued")
    private val waiting = setOf("requestPermission", "waiting")

    fun attention(status: String): ChatAttention? = when (status) {
        in running -> ChatAttention.Running
        in waiting -> ChatAttention.Waiting
        "error" -> ChatAttention.Failed
        else -> null
    }

    /**
     * The latest finished turn failed and has not been closed, archived, or viewed yet
     * (web `hasUnseenFailedLatestTurn`): the failure marker still names the turn handled last
     * and does not match `lastSeenFailedUserMsgId`.
     */
    fun latestTurnFailed(session: CatalogSession): Boolean =
        !session.isTabClosed &&
            !session.archived &&
            session.lastFailedUserMsgId != null &&
            session.lastFailedUserMsgId == session.lastHandledUserMsgId &&
            session.lastSeenFailedUserMsgId != session.lastFailedUserMsgId

    /**
     * Live execution states (`waiting`, `running`) outrank terminal outcomes (`failed`, `unread`),
     * so an active or approval-blocked chat is never masked by a historical turn failure.
     */
    fun attention(session: CatalogSession): ChatAttention? {
        val status = attention(session.status)
        return when {
            status == ChatAttention.Waiting -> status
            status == ChatAttention.Running -> status
            session.awaitingUserSince != null || (!session.isTabClosed && !session.archived && session.autoDelivery?.state?.isStalled == true) -> ChatAttention.Waiting
            status == ChatAttention.Failed -> status
            latestTurnFailed(session) -> ChatAttention.Failed
            isUnread(session) -> ChatAttention.Unread
            else -> null
        }
    }

    /** The catalog's CI letters as web reads them: s pass; f / e fail; p / x pending. */
    fun ci(letter: String?): String = when (letter) {
        "s" -> "pass"
        "f", "e" -> "fail"
        "p" -> "pending"
        "x" -> "expected"
        else -> ""
    }

    /**
     * Home in the view menu's grouping; archived chats are hidden. With [owner] ("My tasks"),
     * only chats whose session meta `userId` is that user are listed. Optional [machineIds] and
     * [ownerIds] filters apply orthogonally across all groupings, filter Pinned sections (recording
     * hidden counts), and filter cross-machine parent–child conversations per session.
     */
    fun home(
        snapshot: CatalogSnapshot,
        grouping: HomeGrouping,
        owner: String? = null,
        today: LocalDate = LocalDate.now(),
        zone: ZoneId = ZoneId.systemDefault(),
        /** The view menu's Archived switch: only archived chats, in activity buckets (iOS `InboxSections.archived`). */
        archived: Boolean = false,
        /** Multi-select machine filter; empty shows all machines. */
        machineIds: Set<String> = emptySet(),
        /** Multi-select owner filter; non-empty overrides single-user [owner] scope. */
        ownerIds: Set<String> = emptySet(),
    ): List<HomeSection> {
        val hasExtraFilters = machineIds.isNotEmpty() || ownerIds.isNotEmpty()
        val allSessions = all(snapshot)
        fun matchesFilters(session: CatalogSession): Boolean =
            (machineIds.isEmpty() || session.machineId in machineIds) &&
                (ownerIds.isEmpty() || session.userId in ownerIds)
        fun matchesId(id: String): Boolean = allSessions[id]?.let(::matchesFilters) ?: false

        // Keep internal Tabs intact so conversationAttention / tabUnread always preserve Tab state
        // through owner and machine filters; non-Tab conversations filter per session when filters
        // are active, while pure "My tasks" without extra filters keeps complete matching families.
        val baseScoped = if (ownerIds.isEmpty() && owner != null) {
            val mine = snapshot.sessions.filter { it.userId == owner }.mapTo(mutableSetOf()) { it.id }
            val included = families(snapshot, archived).filter { family -> family.any { it.id in mine } }.flatten().mapTo(mutableSetOf()) { it.id }
            snapshot.copy(sessions = snapshot.sessions.filter { conversation(it.id, allSessions) in included })
        } else snapshot

        val scoped = if (hasExtraFilters) {
            baseScoped.copy(sessions = baseScoped.sessions.filter { isTab(it) || matchesFilters(it) })
        } else baseScoped

        // Archived chats: no Pinned group and no project or status grouping.
        if (archived) return timeline(scoped, today, zone, archived = true)
            .map { HomeSection("bucket-${it.bucket}", HomeSection.Header.Bucket(it.bucket), it.chats) }

        // The runtime's layout owns the Pinned area in every grouping and the whole Status view.
        val layout = snapshot.statusView?.let { if (ownerIds.isEmpty() && owner != null) it.mine else it.team }
        if (layout != null) {
            val items = homeItems(snapshot).associateBy { it.id }
            // The default section is shown only while it holds rows or hidden rows; named sections
            // stay so rows can be moved into them.
            val pinned = layout.pinned.mapNotNull { group ->
                val keptRows = if (hasExtraFilters) filterLayoutRows(group.rows, ::matchesId) else group.rows
                val extraHidden = if (hasExtraFilters) {
                    (flatten(group.rows).count { it.id in items } - flatten(keptRows).count { it.id in items }).coerceAtLeast(0)
                } else 0
                val hiddenCount = group.hiddenCount + extraHidden
                if (group.sectionId == null && keptRows.isEmpty() && hiddenCount == 0) null
                else HomeSection(
                    pinSectionKey(group.sectionId),
                    HomeSection.Header.Pinned(group.sectionId, group.name),
                    rows(keptRows, items),
                    hiddenCount = hiddenCount,
                    previewLimit = PREVIEW_LIMIT,
                )
            }
            val rest = if (grouping == HomeGrouping.Status) {
                val filteredLayout = if (hasExtraFilters) {
                    layout.copy(
                        focus = filterLayoutRows(layout.focus, ::matchesId),
                        later = filterLayoutRows(layout.later, ::matchesId),
                        settled = filterLayoutRows(layout.settled, ::matchesId),
                    )
                } else layout
                tiers(filteredLayout, items, pending(snapshot, layout, owner, ownerIds, machineIds, items))
            } else {
                // Explicitly snoozed and settled conversations leave their time or project group
                // for global Later (when non-empty) and Settled sections at the end. Keep base
                // pinned, later, settled, and teammate rows lifted so they never leak into active buckets.
                val later = flatten(layout.later).mapTo(mutableSetOf()) { it.id }
                val settled = flatten(layout.settled).mapTo(mutableSetOf()) { it.id }
                val teamLifted = if (ownerIds.isEmpty() && owner != null) {
                    val team = snapshot.statusView.team
                    (team.pinned.flatMap { flatten(it.rows) } + flatten(team.later) + flatten(team.settled))
                        .mapNotNullTo(mutableSetOf()) { row -> row.id.takeIf { allSessions[it]?.userId != owner } }
                } else emptySet()
                val lifted = layout.pinned.flatMap { group -> flatten(group.rows) }.mapTo(mutableSetOf()) { it.id } + later + settled + teamLifted
                val scopedAll = all(scoped)
                val listed = scoped.sessions.filterNot { it.id in lifted || conversation(it.id, scopedAll) in lifted }
                // Time and project groups keep native grouping while honoring woken snooze timestamps and layout facts.
                val laidOut = flatten(layout.focus).associateBy { it.id }
                val activityOverrides = laidOut.mapNotNull { (id, row) -> row.activityAt?.takeIf { it > 0 }?.let { id to it } }.toMap()
                val groups = grouped(scoped.copy(sessions = listed), grouping, today, zone, activityOverrides).map { section ->
                    section.copy(chats = section.chats.map { chat -> laidOut[chat.id]?.let { laid(chat, it) } ?: chat })
                }
                val laterFiltered = if (hasExtraFilters) filterLayoutRows(layout.later, ::matchesId) else layout.later
                val laterRows = rows(laterFiltered, items)
                val settledFiltered = if (hasExtraFilters) filterLayoutRows(layout.settled, ::matchesId) else layout.settled
                val settledItems = settledRows(settledFiltered, items, allSessions)
                groups + listOfNotNull(
                    HomeSection(tierKey(StatusTier.Later), HomeSection.Header.Tier(StatusTier.Later), laterRows, showsPlace = true).takeIf { laterRows.isNotEmpty() },
                    HomeSection(tierKey(StatusTier.Settled), HomeSection.Header.Tier(StatusTier.Settled), settledItems, showsPlace = true, previewLimit = SETTLED_LIMIT),
                )
            }
            return pinned + rest
        }
        val basePinnedIds = baseScoped.sessions.filter { !isTab(it) && it.pinned }.mapTo(mutableSetOf()) { it.id }
        val basePinned = families(baseScoped).filter { family -> family.any { it.id in basePinnedIds } }.flatten()
        val lifted = basePinned.mapTo(mutableSetOf()) { it.id }
        val pinned = if (hasExtraFilters) nest(basePinned.filter { matchesId(it.id) }) else basePinned
        val pinnedHidden = (basePinned.size - pinned.size).coerceAtLeast(0)
        val scopedAll = all(scoped)
        val rest = grouped(scoped.copy(sessions = scoped.sessions.filterNot { it.id in lifted || conversation(it.id, scopedAll) in lifted }), grouping, today, zone)
        return if (pinned.isEmpty() && pinnedHidden == 0) rest
        else listOf(HomeSection(PINNED_ID, HomeSection.Header.Pinned(), pinned, hiddenCount = pinnedHidden, previewLimit = PREVIEW_LIMIT)) + rest
    }

    /**
     * Without a runtime layout (an older runtime or cache) the Status view cannot be shown, and the
     * native client never classifies tiers itself: it lists by time until a layout arrives.
     */
    private fun grouped(
        snapshot: CatalogSnapshot,
        grouping: HomeGrouping,
        today: LocalDate,
        zone: ZoneId,
        activityOverrides: Map<String, Long> = emptyMap(),
    ): List<HomeSection> =
        when (grouping) {
            HomeGrouping.Time, HomeGrouping.Status -> timeline(snapshot, today, zone, activityOverrides = activityOverrides).map {
                HomeSection("bucket-${it.bucket}", HomeSection.Header.Bucket(it.bucket), it.chats, previewLimit = PREVIEW_LIMIT)
            }
            HomeGrouping.Project -> byProject(snapshot, activityOverrides = activityOverrides)
        }

    /** Stable section ids: the default pin section keeps the former Pinned group's id (and its collapse). */
    fun pinSectionKey(sectionId: String?) = if (sectionId == null) PINNED_ID else "pin-$sectionId"

    fun tierKey(tier: StatusTier) = "status-${tier.key}"

    /** Later and Settled start collapsed (device-local; the stored set records changes from this default). */
    fun collapsedByDefault(sectionId: String) = sectionId == tierKey(StatusTier.Later) || sectionId == tierKey(StatusTier.Settled)

    /**
     * Focus and Settled always list. Later appears only when nonempty.
     * [pending] (new chats the runtime has not read back yet) lead Focus, where a new chat opens.
     */
    private fun tiers(layout: StatusViewLayout, items: Map<String, ChatItem>, pending: List<ChatItem> = emptyList()): List<HomeSection> {
        val allById = items.mapValues { it.value }
        return listOf(StatusTier.Focus to layout.focus, StatusTier.Later to layout.later, StatusTier.Settled to layout.settled)
            .filter { (tier, rows) -> tier != StatusTier.Later || rows.isNotEmpty() }
            .map { (tier, rows) ->
                val sectionChats = when (tier) {
                    StatusTier.Focus -> pending + rows(rows, items)
                    StatusTier.Settled -> settledRows(rows, allById, emptyMap())
                    else -> rows(rows, items)
                }
                HomeSection(
                    tierKey(tier),
                    HomeSection.Header.Tier(tier),
                    sectionChats,
                    previewLimit = if (tier == StatusTier.Settled) SETTLED_LIMIT else null,
                )
            }
    }

    /**
     * Settled rows grouped by unsettled `placeholderParentId` in first-seen order, emitting one
     * dimmed placeholder parent row above its flattened depth-1 settled children.
     */
    private fun settledRows(
        rows: List<StatusViewRow>,
        items: Map<String, ChatItem>,
        allSessions: Map<String, CatalogSession>,
    ): List<ChatItem> {
        val settledIds = flatten(rows).mapTo(mutableSetOf()) { it.id }
        val entries = mutableListOf<Pair<String?, MutableList<StatusViewRow>>>()
        val groupByParent = mutableMapOf<String, MutableList<StatusViewRow>>()
        for (row in rows) {
            val parentId = row.placeholderParentId
            val parentItem = parentId?.let { items[it] }
            val parentArchived = parentId?.let { allSessions[it]?.archived == true } ?: false
            if (parentId != null && parentItem != null && !parentArchived && parentId !in settledIds) {
                val existing = groupByParent[parentId]
                if (existing != null) existing += row
                else {
                    val created = mutableListOf(row)
                    groupByParent[parentId] = created
                    entries += parentId to created
                }
            } else {
                entries += null to mutableListOf(row)
            }
        }
        return entries.flatMap { (parentId, groupRows) ->
            if (parentId == null) return@flatMap rows(groupRows, items)
            val parent = items[parentId] ?: return@flatMap rows(groupRows, items)
            val placeholderId = "placeholder:$parentId"
            val kids = groupRows.flatMap { listOf(it) + flatten(it.children) }
                .mapNotNull { kid -> items[kid.id]?.let { kid to it } }
            if (kids.isEmpty()) return@flatMap emptyList()
            val placeholder = ChatItem(
                id = placeholderId,
                title = parent.title,
                attention = null,
                nestedUnder = null,
                lastChild = false,
                treeParent = true,
                childCount = kids.size,
                placeholderForId = parentId,
            )
            listOf(placeholder) + kids.mapIndexed { index, (kid, item) ->
                laid(item, kid).copy(
                    nestedUnder = placeholderId,
                    lastChild = index == kids.lastIndex,
                    treeParent = false,
                    childCount = 0,
                )
            }
        }
    }

    /**
     * Unpinned top-level conversations no layout lists yet: a chat created on this phone shows at
     * the top of Focus at once (where the runtime's `newSessionOrder` puts it) instead of after its
     * read back. Only that optimistic placement is native: they keep the catalog's order (newest
     * creation first, as each new chat takes the top) and take no status action until listed.
     * Pinned ones stay hidden (a pinned row may be waiting for its section to be read).
     */
    private fun pending(
        snapshot: CatalogSnapshot,
        layout: StatusViewLayout,
        owner: String?,
        ownerIds: Set<String>,
        machineIds: Set<String>,
        items: Map<String, ChatItem>,
    ): List<ChatItem> {
        val listed = (snapshot.statusView?.team?.ids.orEmpty() + layout.ids).toSet()
        val parents = parents(snapshot)
        return snapshot.sessions
            .filter {
                !it.archived && !isTab(it) && !it.pinned && it.id !in listed && it.id !in parents &&
                    (machineIds.isEmpty() || it.machineId in machineIds) &&
                    if (ownerIds.isNotEmpty()) it.userId in ownerIds else (owner == null || it.userId == null || it.userId == owner)
            }
            .mapNotNull { items[it.id]?.copy(tier = StatusTier.Focus, nestedUnder = null, treeParent = false, childCount = 0) }
    }

    /**
     * Filters a Status-view row tree per session: a matching parent keeps only matching children,
     * and a matching child whose parent is filtered out promotes to top level in the same partition.
     */
    private fun filterLayoutRows(rows: List<StatusViewRow>, keep: (String) -> Boolean): List<StatusViewRow> =
        rows.flatMap { row ->
            val keptChildren = filterLayoutRows(row.children, keep)
            if (keep(row.id)) listOf(row.copy(children = keptChildren)) else keptChildren
        }

    /** The runtime's resolved parent rows; empty without a layout (an older runtime or cache), so nothing nests. */
    private fun parents(snapshot: CatalogSnapshot): Map<String, String> = snapshot.statusView?.parents.orEmpty()

    /**
     * Layout rows in layout order, each root followed by its opened children one level down (as
     * [nest] shapes families). Rows the catalog no longer carries are skipped; unread and the
     * activity time come from the layout (a woken conversation stays unread until read).
     */
    private fun rows(rows: List<StatusViewRow>, items: Map<String, ChatItem>): List<ChatItem> = rows.flatMap { row ->
        val root = items[row.id] ?: return@flatMap emptyList()
        val kids = row.children.flatMap { listOf(it) + flatten(it.children) }.mapNotNull { kid -> items[kid.id]?.let { kid to it } }
        listOf(laid(root, row).copy(nestedUnder = null, lastChild = false, treeParent = kids.isNotEmpty(), childCount = kids.size)) +
            kids.mapIndexed { index, (kid, item) ->
                val samePlace = item.place == root.place && item.placeIsChat == root.placeIsChat
                laid(item, kid).copy(
                    nestedUnder = root.id, lastChild = index == kids.lastIndex, treeParent = false, childCount = 0,
                    place = item.place.takeUnless { samePlace }.orEmpty(),
                    placeIsChat = item.placeIsChat && !samePlace,
                )
            }
    }

    private fun flatten(rows: List<StatusViewRow>): List<StatusViewRow> = rows.flatMap { listOf(it) + flatten(it.children) }

    /**
     * Unread is the layout's (a woken conversation stays unread until read) or an open Tab's: the
     * layout row knows only the root conversation, so a Tab's unread output must not be cleared.
     */
    private fun laid(item: ChatItem, row: StatusViewRow): ChatItem = item.copy(
        attention = when {
            item.attention == null && row.unread -> ChatAttention.Unread
            item.attention == ChatAttention.Unread && !row.unread && !item.tabUnread -> null
            else -> item.attention
        },
        activityAt = row.activityAt.takeIf { it > 0 } ?: item.activityAt,
        tier = row.tier,
        pinned = row.tier == StatusTier.Pinned && !row.followsParent && item.pinSectionId == null && item.pinned,
        snoozedUntil = row.snoozedUntil,
        woken = row.woken && ((item.ownSnoozedUntil?.let { (item.lastReadAt ?: Long.MIN_VALUE) < it }) ?: true),
        idle = row.idle,
        canManage = row.canManage,
        canPrefer = row.canPin,
        followsParent = row.followsParent,
    )

    private fun all(snapshot: CatalogSnapshot) = snapshot.sessions.associateBy { it.id }

    /** The workspace-scope layout row for a conversation (a Tab resolves to its conversation), if listed. */
    fun layoutRow(snapshot: CatalogSnapshot, id: String): StatusViewRow? {
        val layout = snapshot.statusView?.team ?: return null
        val conversation = conversation(id, all(snapshot))
        return flatten(layout.pinned.flatMap { it.rows } + layout.focus + layout.later + layout.settled).firstOrNull { it.id == conversation }
    }

    data class ReadReceipt(
        val sessionId: String,
        val lastReadAt: Long? = null,
        val seenFailedUserMsgId: String? = null,
    )

    data class MarkAllReadPlan(
        val conversationCount: Int = 0,
        val receipts: List<ReadReceipt> = emptyList(),
    ) {
        val isEmpty: Boolean get() = receipts.isEmpty()
    }

    /**
     * Plans the ordered read receipts for "Mark all as read" in the current non-archived Chats scope.
     * Mirrors iOS `InboxSections.markAllReadPlan` and desktop `planSidebarMarkAllRead`: covers every
     * scoped non-archived conversation (including collapsed groups, folded openers and rows beyond
     * [SETTLED_LIMIT]), includes woken snoozes, and orders unread open internal Tabs before their
     * parent conversation so child unread dots clear cleanly without racing parent rollup.
     */
    fun markAllReadPlan(
        snapshot: CatalogSnapshot,
        owner: String? = null,
        machineIds: Set<String> = emptySet(),
        ownerIds: Set<String> = emptySet(),
        now: Long = StatusClock.now(),
        sessionIds: Set<String>? = null,
    ): MarkAllReadPlan {
        val hasExtraFilters = machineIds.isNotEmpty() || ownerIds.isNotEmpty()
        val allSessions = all(snapshot)
        fun matchesFilters(session: CatalogSession): Boolean =
            (machineIds.isEmpty() || session.machineId in machineIds) &&
                (ownerIds.isEmpty() || session.userId in ownerIds)
        fun matchesId(id: String): Boolean = allSessions[id]?.let(::matchesFilters) ?: false

        val scopedIds = LinkedHashSet<String>()
        val layout = snapshot.statusView?.let { if (ownerIds.isEmpty() && owner != null) it.mine else it.team }
        val layoutRowsById = mutableMapOf<String, StatusViewRow>()

        if (layout != null) {
            val allLayoutRows = buildList {
                layout.pinned.forEach { group ->
                    val kept = if (hasExtraFilters) filterLayoutRows(group.rows, ::matchesId) else group.rows
                    addAll(flatten(kept))
                }
                listOf(layout.focus, layout.later, layout.settled).forEach { tier ->
                    val kept = if (hasExtraFilters) filterLayoutRows(tier, ::matchesId) else tier
                    addAll(flatten(kept))
                }
            }
            for (row in allLayoutRows) {
                scopedIds += row.id
                layoutRowsById.putIfAbsent(row.id, row)
            }
        } else {
            val baseScoped = if (ownerIds.isEmpty() && owner != null) {
                val mine = snapshot.sessions.filter { it.userId == owner }.mapTo(mutableSetOf()) { it.id }
                val included = families(snapshot, archived = false).filter { family -> family.any { it.id in mine } }.flatten().mapTo(mutableSetOf()) { it.id }
                snapshot.copy(sessions = snapshot.sessions.filter { conversation(it.id, allSessions) in included })
            } else snapshot
            val scoped = if (hasExtraFilters) {
                baseScoped.copy(sessions = baseScoped.sessions.filter { isTab(it) || matchesFilters(it) })
            } else baseScoped
            for (session in scoped.sessions) {
                if (!session.archived && !isTab(session)) scopedIds += session.id
            }
        }
        if (sessionIds != null) {
            scopedIds.retainAll(sessionIds)
            scopedIds.addAll(sessionIds)
        }

        val tabsByOwner = mutableMapOf<String, MutableList<CatalogSession>>()
        for (tab in snapshot.sessions) {
            if (!isTab(tab) || tab.archived || tab.isTabClosed || tab.childSessionPlacement == "side-panel") continue
            val rootId = conversation(tab.id, allSessions)
            val root = allSessions[rootId] ?: continue
            if (isTab(root) || root.archived || root.machineId != tab.machineId) continue
            tabsByOwner.getOrPut(rootId) { mutableListOf() } += tab
        }

        val receipts = mutableListOf<ReadReceipt>()
        val receiptIndex = mutableMapOf<String, Int>()
        var conversationCount = 0

        fun addReceipt(sessionId: String, lastReadAt: Long) {
            val existingIndex = receiptIndex[sessionId]
            if (existingIndex != null) {
                val existing = receipts[existingIndex]
                val next = maxOf(existing.lastReadAt ?: Long.MIN_VALUE, lastReadAt)
                receipts[existingIndex] = existing.copy(lastReadAt = next)
            } else {
                receiptIndex[sessionId] = receipts.size
                receipts += ReadReceipt(sessionId = sessionId, lastReadAt = lastReadAt)
            }
        }

        for (id in scopedIds) {
            val session = allSessions[id] ?: continue
            if (session.archived || isTab(session)) continue
            var conversationUnread = false

            for (tab in tabsByOwner[id].orEmpty()) {
                if (!isUnread(tab)) continue
                val tabAt = tab.effectiveUnreadAt ?: continue
                addReceipt(tab.id, tabAt)
                conversationUnread = true
            }

            var ownWatermark: Long? = if (isUnread(session)) session.effectiveUnreadAt else null
            val lastRead = session.lastReadAt ?: Long.MIN_VALUE
            val layoutRow = layoutRowsById[id]
            val layoutActivity = layoutRow?.activityAt
            if (layoutRow != null && layoutRow.unread && layoutActivity != null && layoutActivity > lastRead) {
                ownWatermark = maxOf(ownWatermark ?: Long.MIN_VALUE, layoutActivity)
            }
            if (ownWatermark != null) {
                addReceipt(session.id, ownWatermark)
                conversationUnread = true
            }

            if (conversationUnread) {
                conversationCount += 1
            }
        }

        return MarkAllReadPlan(conversationCount = conversationCount, receipts = receipts)
    }

    /**
     * The read receipts and seen-failure acknowledgements opening [id] owes: the opened session
     * up to its last message or its expired snooze ([now] on the server clock), plus its unseen
     * `lastFailedUserMsgId` when its latest turn failed; and when [id] is a Tab, its conversation
     * up to that conversation's expired snooze (the wake-up was seen, its own messages were not).
     */
    fun readReceipts(snapshot: CatalogSnapshot, id: String?, now: Long): List<ReadReceipt> {
        val all = all(snapshot)
        val session = all[id] ?: return emptyList()
        fun woke(target: CatalogSession) = target.snoozedUntil?.takeIf { it <= now }
        fun owedAt(target: CatalogSession, at: Long?) = at?.takeIf { it > (target.lastReadAt ?: Long.MIN_VALUE) }
        val ownReadAt = owedAt(session, listOfNotNull(session.effectiveUnreadAt, woke(session)).maxOrNull())
        val ownSeenFailed = if (latestTurnFailed(session)) session.lastFailedUserMsgId else null
        val own = if (ownReadAt != null || ownSeenFailed != null) ReadReceipt(session.id, ownReadAt, ownSeenFailed) else null
        val root = all[conversation(session.id, all)]?.takeIf { it.id != session.id }
        val rootReceipt = root?.let { owedAt(it, woke(it))?.let { at -> ReadReceipt(it.id, at) } }
        return listOfNotNull(own, rootReceipt)
    }

    /** Excludes candidates whose lifecycle tree reaches an unarchived non-Tab outside [candidates], and deduplicates covered descendants. */
    fun safeBatchArchiveTargets(candidates: List<String>, sessions: List<CatalogSession>): List<String> {
        if (candidates.isEmpty()) return emptyList()
        val candidateSet = candidates.toSet()
        val byId = sessions.associateBy { it.id }
        val lifecycles = candidates.associateWith { archiveLifecycleIds(sessions, it) }
        val safe = candidates.filter { id ->
            lifecycles[id].orEmpty().none { memberId ->
                memberId != id && memberId !in candidateSet && byId[memberId]?.let { !it.archived && !isTab(it) } == true
            }
        }
        val safeSet = safe.toSet()
        val covered = mutableSetOf<String>()
        for (id in safe) {
            for (memberId in lifecycles[id].orEmpty()) {
                if (memberId != id && memberId in safeSet) covered += memberId
            }
        }
        return safe.filter { it !in covered }
    }

    /** Safe settled batch-archive targets older than [days] days (`null` = all manageable settled rows). */
    fun settledArchiveTargets(
        section: HomeSection,
        sessions: List<CatalogSession>,
        now: Long,
        days: Int? = null,
    ): List<String> {
        val cutoff = days?.let { now - it.toLong() * 86_400_000L }
        val candidates = section.chats.mapNotNull { chat ->
            if (chat.isPlaceholder || !chat.canManage) return@mapNotNull null
            val settledAt = chat.settledAt?.takeIf { it > 0L } ?: return@mapNotNull null
            if (cutoff != null && settledAt >= cutoff) return@mapNotNull null
            chat.id
        }
        return safeBatchArchiveTargets(candidates, sessions)
    }

    /** One group per project, most recently active first; unassigned chats form the "Chats" group. */
    fun byProject(snapshot: CatalogSnapshot, activityOverrides: Map<String, Long> = emptyMap()): List<HomeSection> {
        val projects = snapshot.projects.associateBy { it.id }
        return families(snapshot, activityOverrides = activityOverrides)
            .groupBy { family -> family.first().let { if (isChat(it.projectId)) CHATS_ID else it.projectId } }
            .map { (key, chats) ->
                val header = if (key == CHATS_ID) HomeSection.Header.Chats else HomeSection.Header.Project(key, projects[key]?.name.orEmpty())
                HomeSection("project-$key", header, chats.flatten(),
                    projects[key]?.repoFullName?.takeIf { it.isNotBlank() }
                        ?: key.removePrefix("github:").takeIf { key.startsWith("github:") && '/' in it }
                        ?: chats.firstOrNull()?.firstOrNull()?.repository,
                    previewLimit = PREVIEW_LIMIT,
                )
            }
    }

    /** Non-Settled capped sections (Pinned, Time, Project) fold past 5 top-level roots. */
    const val PREVIEW_LIMIT = 5
    /** Settled conversations beyond this many fold behind "Show more" (the shared default, as iOS). */
    const val SETTLED_LIMIT = 20

    /** Non-archived (or, with [archived], only archived) rows, newest activity first, carrying their project for the detail line. */
    private fun homeItems(
        snapshot: CatalogSnapshot,
        archived: Boolean = false,
        activityOverrides: Map<String, Long> = emptyMap(),
    ): List<ChatItem> {
        val projects = snapshot.projects.associateBy { it.id }
        val parents = parents(snapshot)
        val attention = conversationAttention(snapshot.sessions)
        val tabUnread = tabUnread(snapshot.sessions)
        return snapshot.sessions
            .filter { it.archived == archived && !isTab(it) }
            .map { session ->
                val unassigned = isChat(session.projectId)
                val project = projects[session.projectId]?.takeUnless { isChat(it.id) }
                val overrideAt = activityOverrides[session.id]
                val effectiveAt = if (overrideAt != null) maxOf(activityAt(session) ?: Long.MIN_VALUE, overrideAt).takeIf { it != Long.MIN_VALUE } else activityAt(session)
                item(session, project?.name.orEmpty(), project?.repoFullName != null, attention[session.id], placeIsChat = unassigned)
                    .copy(openerId = parents[session.id], repository = project?.repoFullName, tabUnread = session.id in tabUnread, activityAt = effectiveAt)
            }
            .sortedByDescending { it.activityAt ?: Long.MIN_VALUE }
    }

    /** Build families before any display bucket; only the root participates in grouping. */
    private fun families(
        snapshot: CatalogSnapshot,
        archived: Boolean = false,
        activityOverrides: Map<String, Long> = emptyMap(),
    ): List<List<ChatItem>> =
        nest(homeItems(snapshot, archived, activityOverrides)).groupBy { it.nestedUnder ?: it.id }.values.toList()

    /**
     * A Tab or side chat (`parentSessionId`) belongs to its parent conversation, not the list
     * (web `sessionListAtom` drops them from the sidebar entirely; iOS `SessionRows.isTab`).
     */
    fun isTab(session: CatalogSession): Boolean = !session.parentSessionId.isNullOrEmpty()

    /** Display-only aggregation; closing a Tab suppresses unread and failure alerts, not ongoing work. */
    private fun conversationAttention(sessions: List<CatalogSession>): Map<String, ChatAttention?> {
        val all = sessions.associateBy { it.id }
        val priority = listOf(ChatAttention.Waiting, ChatAttention.Running, ChatAttention.Failed, ChatAttention.Unread)
        val result = sessions.filterNot(::isTab).associate { it.id to attention(it) }.toMutableMap()
        for (tab in sessions) {
            if (!isTab(tab) || tab.archived || tab.childSessionPlacement == "side-panel") continue
            val owner = all[conversation(tab.id, all)] ?: continue
            if (isTab(owner) || owner.archived || owner.machineId != tab.machineId) continue
            val candidate = attention(tab) ?: continue
            val current = result[owner.id]
            if (current == null || priority.indexOf(candidate) < priority.indexOf(current)) result[owner.id] = candidate
        }
        return result
    }

    /** Where a pinned row sat: its pin section (null is the default) and the root it sat in front of. */
    data class PinPlace(val sectionId: String?, val beforeId: String?)

    /**
     * The commands an Undo sends to put [ids] back as they were before a Later, Settle or Move to
     * Focus. Each session is restored on its own (never as a tree): a future snooze is snoozed
     * again, an explicit settle settled again, anything else (including a snooze that expired since)
     * moved back to Focus. [rootTier] is the root's tier before the action, for an implicit Settled.
     * A row that was pinned (settling unpins it) is then pinned again at its place in [pins].
     * A row its parent places ([follows]) only has to leave Settled to be back under it.
     */
    fun restore(
        sessions: List<CatalogSession>,
        ids: List<String>,
        rootTier: StatusTier?,
        now: Long,
        pins: Map<String, PinPlace> = emptyMap(),
        follows: Set<String> = emptySet(),
    ): List<app.lody.android.runtime.StatusViewCommand> {
        val all = sessions.associateBy { it.id }
        return ids.flatMapIndexed { index, id ->
            val session = all[id] ?: return@flatMapIndexed emptyList()
            if (id in follows) return@flatMapIndexed listOf(app.lody.android.runtime.StatusViewCommand.MoveToFocus(id, false))
            val until = session.snoozedUntil?.takeIf { it > now }
            val tier = when {
                until != null -> app.lody.android.runtime.StatusViewCommand.Snooze(id, until, false)
                session.settledAt != null || (index == 0 && rootTier == StatusTier.Settled) -> app.lody.android.runtime.StatusViewCommand.Settle(id, false)
                else -> app.lody.android.runtime.StatusViewCommand.MoveToFocus(id, false)
            }
            val pin = pins[id]?.takeIf { session.pinned }?.let { place ->
                app.lody.android.runtime.StatusViewCommand.Move(id, app.lody.android.runtime.StatusViewTarget.Pinned(place.sectionId), place.beforeId)
            }
            listOfNotNull(tier, pin)
        }
    }

    /** The unsettled rows of [layout] that go wherever their parent goes. */
    fun following(layout: StatusViewLayout?): Set<String> = layout?.let {
        flatten(it.pinned.flatMap { group -> group.rows } + it.focus + it.later)
            .filter { row -> row.followsParent }.mapTo(mutableSetOf()) { row -> row.id }
    }.orEmpty()

    /** Where each pinned row of [layout] sits, for an Undo that pins it back. */
    fun pinPlaces(layout: StatusViewLayout?): Map<String, PinPlace> = layout?.pinned.orEmpty().flatMap { group ->
        group.rows.flatMapIndexed { index, row ->
            val place = PinPlace(group.sectionId, group.rows.getOrNull(index + 1)?.id)
            flatten(listOf(row)).map { it.id to place }
        }
    }.toMap()

    /** Conversations whose open internal Tabs (same machine, not side panels) have unread output. */
    private fun tabUnread(sessions: List<CatalogSession>): Set<String> {
        val all = sessions.associateBy { it.id }
        return sessions.filter { tab -> isTab(tab) && !tab.archived && tab.childSessionPlacement != "side-panel" && isUnread(tab) }
            .mapNotNull { tab -> all[conversation(tab.id, all)]?.takeIf { !isTab(it) && !it.archived && it.machineId == tab.machineId }?.id }
            .toSet()
    }

    /**
     * The conversation's sub-conversations at any depth and in any tier (non-archived, Tabs
     * excluded) by the runtime's parent rule: what Later, Settle and Move to Focus may carry along,
     * the same tree the runtime's planner follows.
     */
    fun openedTree(snapshot: CatalogSnapshot, id: String): List<CatalogSession> = openedTree(snapshot.sessions, parents(snapshot), id)

    fun openedTree(sessions: List<CatalogSession>, parents: Map<String, String>, id: String): List<CatalogSession> {
        val byOpener = sessions.filter { !it.archived && !isTab(it) }.groupBy { parents[it.id] }
        val out = mutableListOf<CatalogSession>()
        val seen = mutableSetOf(id)
        var frontier = listOf(id)
        while (frontier.isNotEmpty()) {
            val next = frontier.flatMap { byOpener[it].orEmpty() }.filter { seen.add(it.id) }
            out += next
            frontier = next.map { it.id }
        }
        return out
    }

    /**
     * Visible sub-conversation row ids rendered under [id] in the same Status view partition
     * (same Focus / Later / Settled tier, or same Pinned section). A nested row has none.
     */
    fun visibleChildIds(layout: StatusViewLayout?, id: String): List<String> {
        if (layout == null) return emptyList()
        val lists = layout.pinned.map { it.rows } + listOf(layout.focus, layout.later, layout.settled)
        for (rows in lists) {
            for (row in rows) {
                if (row.id == id) return row.children.map { it.id }
                if (row.children.any { it.id == id }) return emptyList()
            }
        }
        return emptyList()
    }

    /**
     * The conversations [id] may take as its parent (desktop `filterValidParentConversationCandidates`):
     * active conversations other than itself and its sub-conversations at any depth, by the
     * runtime's parent rule, newest activity first. The runtime validates the choice again.
     */
    fun parentCandidates(snapshot: CatalogSnapshot, id: String): List<CatalogSession> {
        val excluded = openedTree(snapshot, id).mapTo(mutableSetOf(id)) { it.id }
        return snapshot.sessions.filter { !it.archived && !isTab(it) && it.id !in excluded }
            .sortedByDescending { activityAt(it) ?: Long.MIN_VALUE }
    }

    /** The row [id] nests under by the runtime's parent rule, if any. */
    fun parentOf(snapshot: CatalogSnapshot, id: String): String? = parents(snapshot)[id]

    /** The listed conversation a session id stands for: a Tab resolves to its parent. */
    private fun conversation(id: String, all: Map<String, CatalogSession>): String {
        var current = id
        val seen = mutableSetOf(current)
        while (true) {
            val parent = all[current]?.parentSessionId?.takeIf { it.isNotEmpty() } ?: return current
            if (!seen.add(parent)) return current
            current = parent
        }
    }

    /**
     * Nests each chat under its root opener when that opener is in the same group (one level, as
     * on web and iOS). A family takes its freshest member's place; members keep their order.
     */
    fun nest(chats: List<ChatItem>): List<ChatItem> {
        val byId = chats.associateBy { it.id }
        fun root(chat: ChatItem): String {
            val seen = mutableSetOf(chat.id)
            var current = chat
            while (true) {
                val next = current.openerId?.let(byId::get) ?: return current.id
                if (!seen.add(next.id)) return chat.id
                current = next
            }
        }
        val order = mutableListOf<String>()
        val children = mutableMapOf<String, MutableList<ChatItem>>()
        for (chat in chats) {
            val id = root(chat)
            if (id !in children) {
                children[id] = mutableListOf()
                order += id
            }
            if (id != chat.id) children.getValue(id) += chat
        }
        return order.flatMap { id ->
            val opener = byId.getValue(id)
            val kids = children.getValue(id)
            listOf(opener.copy(treeParent = kids.isNotEmpty(), childCount = kids.size, nestedUnder = null, lastChild = false)) +
                kids.mapIndexed { index, kid ->
                    // A child almost always shares its opener's project: show it only when it differs.
                    val samePlace = kid.place == opener.place && kid.placeIsChat == opener.placeIsChat
                    val place = kid.place.takeUnless { samePlace }.orEmpty()
                    kid.copy(nestedUnder = id, lastChild = index == kids.lastIndex, treeParent = false, childCount = 0, place = place, placeIsChat = kid.placeIsChat && !samePlace)
                }
        }
    }

    fun isUnread(session: CatalogSession): Boolean {
        if (session.isTabClosed) return false
        val message = session.effectiveUnreadAt ?: return false
        return session.lastReadAt?.let { message > it } ?: true
    }

    fun activityAt(session: CatalogSession): Long? = session.activityAt

    fun isChat(projectId: String) = projectId.endsWith(":unassigned")

    fun groups(snapshot: CatalogSnapshot): List<ChatGroup> {
        val attention = conversationAttention(snapshot.sessions)
        val visible = snapshot.sessions.filter { !it.archived && !isTab(it) }.sortedByDescending { activityAt(it) ?: Long.MIN_VALUE }
        val (pinned, rest) = visible.partition { it.pinned }
        val groups = mutableListOf<ChatGroup>()
        if (pinned.isNotEmpty()) groups += ChatGroup(PINNED_ID, "", ChatGroup.Kind.Pinned, pinned.map { item(it, displayAttention = attention[it.id]) })
        snapshot.projects
            .filterNot { isChat(it.id) }
            .sortedBy { it.name.lowercase() }
            .forEach { project ->
                val chats = rest.filter { it.projectId == project.id }
                if (chats.isNotEmpty()) groups += ChatGroup(project.id, project.name, ChatGroup.Kind.Project, chats.map { item(it, displayAttention = attention[it.id]) })
            }
        val chats = rest.filter { isChat(it.projectId) }
        if (chats.isNotEmpty()) groups += ChatGroup(CHATS_ID, "", ChatGroup.Kind.Chats, chats.map { item(it, displayAttention = attention[it.id]) })
        return groups
    }

    /** Home "by time": non-archived (or, with [archived], only archived) chats in activity buckets, newest first. */
    fun timeline(
        snapshot: CatalogSnapshot,
        today: LocalDate = LocalDate.now(),
        zone: ZoneId = ZoneId.systemDefault(),
        archived: Boolean = false,
        activityOverrides: Map<String, Long> = emptyMap(),
    ): List<TimeSection> {
        return families(snapshot, archived, activityOverrides)
            .groupBy { bucket(it.first().activityAt, today, zone) }
            .toSortedMap()
            .map { (bucket, chats) -> TimeSection(bucket, chats.flatten()) }
    }

    fun bucket(createdAt: String, today: LocalDate, zone: ZoneId): TimeBucket =
        bucket(runCatching { Instant.parse(createdAt).toEpochMilli() }.getOrNull(), today, zone)

    fun bucket(at: Long?, today: LocalDate, zone: ZoneId): TimeBucket {
        val date = at?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: return TimeBucket.Older
        val days = ChronoUnit.DAYS.between(date, today)
        return when {
            days <= 0 -> TimeBucket.Today
            days == 1L -> TimeBucket.Yesterday
            days <= 7 -> TimeBucket.Week
            days <= 30 -> TimeBucket.Month
            else -> TimeBucket.Older
        }
    }

    /** Units of the trailing age; under a week it is now / minutes / hours / days, then a date. */
    sealed interface Age {
        data object Now : Age
        data class Minutes(val value: Long) : Age
        data class Hours(val value: Long) : Age
        data class Days(val value: Long) : Age
        data class Date(val date: LocalDate) : Age
    }

    /** Mirrors iOS `LodyRelativeTime.compact`. */
    fun age(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): Age {
        val elapsed = now - at
        return when {
            elapsed < MINUTE -> Age.Now
            elapsed < HOUR -> Age.Minutes(elapsed / MINUTE)
            elapsed < DAY -> Age.Hours(elapsed / HOUR)
            elapsed < 7 * DAY -> Age.Days(elapsed / DAY)
            else -> Age.Date(Instant.ofEpochMilli(at).atZone(zone).toLocalDate())
        }
    }

    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR

    fun searchTimeline(sections: List<TimeSection>, query: String): List<TimeSection> {
        val term = query.trim()
        if (term.isEmpty()) return sections
        return sections.mapNotNull { section ->
            section.chats.filter { it.title.contains(term, ignoreCase = true) || it.place.contains(term, ignoreCase = true) }
                .takeIf { it.isNotEmpty() }
                ?.let { section.copy(chats = nest(it)) }
        }
    }

    /**
     * Hides the nested chats of [folded] openers and summarizes children separately.
     */
    fun fold(chats: List<ChatItem>, folded: Set<String>): List<ChatItem> {
        if (folded.isEmpty()) return chats
        val family = chats.filter { it.nestedUnder in folded }.groupBy { it.nestedUnder }
        return chats.mapNotNull { chat ->
            when {
                chat.nestedUnder in folded -> null
                chat.treeParent && chat.id in folded -> family[chat.id].orEmpty().let { kids ->
                    chat.copy(childAttention = mostUrgent(kids), childCounts = FOLDED_PRIORITY.associateWith { wanted -> kids.count { it.attention == wanted } }.filterValues { it > 0 })
                }
                else -> chat
            }
        }
    }

    /** Desktop's folded-parent order: Waiting > Working > Failed > Unread. */
    val FOLDED_PRIORITY = listOf(ChatAttention.Waiting, ChatAttention.Running, ChatAttention.Failed, ChatAttention.Unread)

    private fun mostUrgent(chats: List<ChatItem>): ChatAttention? =
        FOLDED_PRIORITY.firstOrNull { wanted -> chats.any { it.attention == wanted } }

    /** Keeps only matching chats; groups without matches drop out. */
    fun search(groups: List<ChatGroup>, query: String): List<ChatGroup> {
        val term = query.trim()
        if (term.isEmpty()) return groups
        return groups.mapNotNull { group ->
            group.chats.filter { it.title.contains(term, ignoreCase = true) }
                .takeIf { it.isNotEmpty() }
                ?.let { group.copy(chats = it) }
        }
    }

    private fun item(
        session: CatalogSession,
        place: String = "",
        placeIsRepo: Boolean = false,
        displayAttention: ChatAttention? = attention(session),
        placeIsChat: Boolean = false,
    ) = ChatItem(
        id = session.id,
        ownerId = session.userId,
        title = session.title,
        attention = displayAttention,
        place = place,
        placeIsRepo = placeIsRepo,
        placeIsChat = placeIsChat,
        branch = session.branchName.orEmpty(),
        prStatus = session.pullRequests.lastOrNull()?.displayStatus.orEmpty(),
        activityAt = activityAt(session),
        prCi = ci(session.pullRequests.lastOrNull()?.ci),
        projectId = session.projectId,
        pinned = session.pinned,
        pinSectionId = session.pinSectionId,
        ownSnoozedUntil = session.snoozedUntil,
        lastReadAt = session.lastReadAt,
        ownSettled = session.settledAt != null,
        settledAt = session.settledAt,
    )
}
