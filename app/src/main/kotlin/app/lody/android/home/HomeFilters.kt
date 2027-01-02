package app.lody.android.home

import android.content.Context
import app.lody.android.auth.WorkspaceMember
import app.lody.android.runtime.CatalogSnapshot

/** One machine candidate in the Home Machine Filter sheet. */
data class HomeMachineCandidate(
    val id: String,
    val name: String,
    val os: String? = null,
    /** `true` online, `false` offline, `null` when live presence is not yet known. */
    val online: Boolean? = null,
    val sessionCount: Int = 0,
)

/** One member candidate in the Home Owner Filter sheet. */
data class HomeOwnerCandidate(
    val id: String,
    val displayName: String,
    val imageUrl: String? = null,
    val isMe: Boolean = false,
    val sessionCount: Int = 0,
) {
    /** Compact chip label (first word / token when available). */
    val shortName: String
        get() = displayName.trim().substringBefore(' ').ifEmpty { displayName }
}

/**
 * Pure candidate-list, pruning and active-filter rules for the Home Machine and Owner filters.
 *
 * - Machines: online machines first (even with 0 sessions), offline machines with visible sessions
 *   below (searchable); offline machines with 0 sessions are omitted. Hidden when `<= 1` candidate.
 * - Owners: workspace members sorted with the signed-in user first, then active owners by count.
 */
object HomeFilterModel {

    /**
     * Candidate machines for [snapshot] in the current [archived] view mode.
     *
     * Never narrows by the machine filter itself so users can inspect and toggle every candidate.
     */
    fun machineCandidates(
        snapshot: CatalogSnapshot?,
        onlineMachineIds: Set<String>?,
        archived: Boolean = false,
        excludedSessionIds: Set<String> = emptySet(),
    ): List<HomeMachineCandidate> {
        if (snapshot == null) return emptyList()
        val sessionCounts = mutableMapOf<String, Int>()
        for (session in snapshot.sessions) {
            if (session.archived != archived || ChatListModel.isTab(session) || ChatListModel.isBot(session) || session.id in excludedSessionIds) continue
            if (session.machineId.isBlank()) continue
            sessionCounts[session.machineId] = (sessionCounts[session.machineId] ?: 0) + 1
        }
        val knownIds = linkedSetOf<String>()
        snapshot.machineIds.filterTo(knownIds) { it.isNotBlank() }
        sessionCounts.keys.forEach { knownIds += it }
        onlineMachineIds?.filterTo(knownIds) { it.isNotBlank() }

        fun displayName(id: String): String = snapshot.machineNames[id]?.takeIf { it.isNotBlank() } ?: id

        if (onlineMachineIds != null) {
            val online = mutableListOf<HomeMachineCandidate>()
            val offline = mutableListOf<HomeMachineCandidate>()
            for (id in knownIds) {
                val count = sessionCounts[id] ?: 0
                val isOnline = id in onlineMachineIds
                if (isOnline) {
                    online += HomeMachineCandidate(
                        id = id,
                        name = displayName(id),
                        os = snapshot.machineOs[id],
                        online = true,
                        sessionCount = count,
                    )
                } else if (count > 0) {
                    // Omit offline machines with 0 visible sessions.
                    offline += HomeMachineCandidate(
                        id = id,
                        name = displayName(id),
                        os = snapshot.machineOs[id],
                        online = false,
                        sessionCount = count,
                    )
                }
            }
            online.sortWith(compareBy<HomeMachineCandidate> { it.name.lowercase() }.thenBy { it.id })
            offline.sortWith(compareByDescending<HomeMachineCandidate> { it.sessionCount }.thenBy { it.name.lowercase() }.thenBy { it.id })
            return online + offline
        }

        // Presence not yet live (offline/cached catalog): keep catalog machines and session hosts
        // without fabricating online/offline status.
        return knownIds.map { id ->
            HomeMachineCandidate(
                id = id,
                name = displayName(id),
                os = snapshot.machineOs[id],
                online = null,
                sessionCount = sessionCounts[id] ?: 0,
            )
        }.sortedWith(compareByDescending<HomeMachineCandidate> { it.sessionCount }.thenBy { it.name.lowercase() }.thenBy { it.id })
    }

    /**
     * Auto-prunes removed or ineligible machines from a persisted workspace selection.
     *
     * - Before any [snapshot] loads, keeps [selected] intact so cold-start never wipes saved prefs.
     * - While live presence is still unknown (`onlineMachineIds == null`), prunes only machines
     *   absent from both `snapshot.machineIds` and non-Tab sessions.
     * - Once live presence arrives, prunes to the workspace's open-chat candidate machines (online
     *   machines plus offline machines that still have open sessions).
     */
    fun prunePersistedMachines(
        selected: Set<String>,
        snapshot: CatalogSnapshot?,
        onlineMachineIds: Set<String>?,
        excludedSessionIds: Set<String> = emptySet(),
    ): Set<String> {
        if (selected.isEmpty() || snapshot == null) return selected
        val validIds: Set<String> = if (onlineMachineIds != null) {
            machineCandidates(snapshot, onlineMachineIds, archived = false, excludedSessionIds = excludedSessionIds).mapTo(mutableSetOf()) { it.id }
        } else {
            val known = snapshot.machineIds.filterTo(mutableSetOf()) { it.isNotBlank() }
            for (session in snapshot.sessions) {
                if (!session.archived && !ChatListModel.isTab(session) && !ChatListModel.isBot(session) && session.id !in excludedSessionIds && session.machineId.isNotBlank()) {
                    known += session.machineId
                }
            }
            known
        }
        val pruned = selected.filterTo(linkedSetOf()) { it in validIds }
        return if (pruned.size == selected.size) selected else pruned
    }

    /**
     * Active machine filter applied to the list. Hidden (and inactive) when the workspace has
     * `<= 1` candidate machine so users are never stuck with an invisible filter.
     */
    fun effectiveMachineFilter(
        selected: Set<String>,
        candidates: List<HomeMachineCandidate>,
    ): Set<String> {
        if (selected.isEmpty() || candidates.size <= 1) return emptySet()
        val candidateIds = candidates.mapTo(mutableSetOf()) { it.id }
        return selected.filterTo(linkedSetOf()) { it in candidateIds }
    }

    /**
     * Candidate owners for the workspace: all known workspace members (plus any non-Tab session
     * owners present in [members]), sorted with the signed-in user first, then active owners by
     * session count descending and display name ascending.
     */
    fun ownerCandidates(
        snapshot: CatalogSnapshot?,
        members: Map<String, WorkspaceMember>,
        currentUserId: String?,
        archived: Boolean = false,
        excludedSessionIds: Set<String> = emptySet(),
    ): List<HomeOwnerCandidate> {
        val sessionCounts = mutableMapOf<String, Int>()
        if (snapshot != null) {
            for (session in snapshot.sessions) {
                if (session.archived != archived || ChatListModel.isTab(session) || ChatListModel.isBot(session) || session.id in excludedSessionIds) continue
                val uid = session.userId?.takeIf { it.isNotBlank() } ?: continue
                sessionCounts[uid] = (sessionCounts[uid] ?: 0) + 1
            }
        }
        return members.values.map { member ->
            HomeOwnerCandidate(
                id = member.id,
                displayName = member.name.ifBlank { member.id },
                imageUrl = member.image,
                isMe = member.id == currentUserId,
                sessionCount = sessionCounts[member.id] ?: 0,
            )
        }.sortedWith(
            compareByDescending<HomeOwnerCandidate> { it.isMe }
                .thenByDescending { it.sessionCount > 0 }
                .thenByDescending { it.sessionCount }
                .thenBy { it.displayName.lowercase() }
                .thenBy { it.id },
        )
    }

    /** Prunes removed members once [candidates] has loaded. */
    fun pruneOwners(selected: Set<String>, candidates: List<HomeOwnerCandidate>): Set<String> {
        if (selected.isEmpty() || candidates.isEmpty()) return selected
        val validIds = candidates.mapTo(mutableSetOf()) { it.id }
        val pruned = selected.filterTo(linkedSetOf()) { it in validIds }
        return if (pruned.size == selected.size) selected else pruned
    }

    /** Active owner filter applied to the list; inactive when `<= 1` candidate member exists. */
    fun effectiveOwnerFilter(
        selected: Set<String>,
        candidates: List<HomeOwnerCandidate>,
    ): Set<String> {
        if (selected.isEmpty() || candidates.size <= 1) return emptySet()
        val candidateIds = candidates.mapTo(mutableSetOf()) { it.id }
        return selected.filterTo(linkedSetOf()) { it in candidateIds }
    }
}

/**
 * Per-workspace persisted Machine Filter selection in SharedPreferences (display/filter preference,
 * no credentials or message content).
 */
object HomeMachineFilters {
    private const val FILE = "home"
    private const val KEY_PREFIX = "machineFilter:"

    fun load(context: Context, workspaceId: String?): Set<String> {
        val id = workspaceId?.takeIf { it.isNotBlank() } ?: return emptySet()
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getStringSet(KEY_PREFIX + id, null)
            ?.filterTo(linkedSetOf()) { it.isNotBlank() }
            .orEmpty()
    }

    fun save(context: Context, workspaceId: String?, machineIds: Set<String>) {
        val id = workspaceId?.takeIf { it.isNotBlank() } ?: return
        val editor = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
        val cleaned = machineIds.filterTo(linkedSetOf()) { it.isNotBlank() }
        if (cleaned.isEmpty()) {
            editor.remove(KEY_PREFIX + id)
        } else {
            editor.putStringSet(KEY_PREFIX + id, cleaned)
        }
        editor.apply()
    }
}
