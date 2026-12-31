package app.lody.android.prs

import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.runtime.CatalogPullRequest
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.StatusTier
import app.lody.android.runtime.StatusViewRow
import java.net.URI

enum class PrOverviewProvider(val wire: String) {
    GitHub("github"),
    GitLab("gitlab");

    companion object {
        fun of(raw: String?): PrOverviewProvider? = entries.firstOrNull { it.wire == raw }
    }
}

enum class PrOverviewStatus(val wire: String, val priority: Int) {
    Draft("draft", 0),
    Open("open", 1),
    Closed("closed", 2),
    Merged("merged", 3);

    val isTerminal: Boolean get() = this == Merged || this == Closed

    companion object {
        fun of(raw: String?): PrOverviewStatus = entries.firstOrNull { it.wire == raw } ?: Open
    }
}

enum class PrOverviewDisplayStatus(val wire: String) {
    Open("open"),
    Draft("draft"),
    Queued("queued"),
    Merged("merged"),
    Closed("closed");

    val isOpenLike: Boolean get() = this == Open || this == Draft || this == Queued
}

enum class PrOverviewStateFilter(val wire: String) {
    Open("open"),
    Merged("merged"),
    Closed("closed"),
    All("all"),
}

enum class PrOverviewAttentionFilter(val wire: String) {
    All("all"),
    SettledUnmerged("settled_unmerged"),
    NeedsAction("needs_action"),
}

enum class PrOverviewGroupMode(val wire: String) {
    Repo("repo"),
    Flat("flat"),
}

enum class PrOverviewSortMode(val wire: String) {
    Attention("attention"),
    Updated("updated"),
}

enum class PrOverviewSessionState(val rank: Int) {
    Waiting(0),
    Working(1),
    Failed(2),
    Unread(3),
    Focus(4),
    Later(5),
    Settled(6),
    Archived(7),
}

enum class PrOverviewReviewDecision(val wire: String) {
    Approved("APPROVED"),
    ChangesRequested("CHANGES_REQUESTED"),
    ReviewRequired("REVIEW_REQUIRED");

    companion object {
        fun of(raw: String?): PrOverviewReviewDecision? = entries.firstOrNull { it.wire == raw }
    }
}

enum class PrOverviewSource {
    SessionOnly,
    RemoteOnly,
    Both,
}

data class PrOverviewLinkedSession(
    val sessionId: String,
    val title: String,
    val userId: String? = null,
    val machineId: String? = null,
    val branchName: String? = null,
    val state: PrOverviewSessionState,
    val isArchived: Boolean,
    val isCurrentWorkPr: Boolean,
    val lastActivityAtMs: Long,
)

data class RemotePrSummary(
    val key: String,
    val provider: PrOverviewProvider,
    val baseUrl: String,
    val repoFullName: String,
    val repoKey: String,
    val number: Int,
    val url: String,
    val title: String,
    val status: PrOverviewStatus,
    val displayStatus: PrOverviewDisplayStatus,
    val authorLogin: String? = null,
    val authorAvatarUrl: String? = null,
    val headRefName: String? = null,
    val baseRefName: String? = null,
    val updatedAtMs: Long = 0L,
    val createdAtMs: Long? = null,
    val ci: String? = null,
    val merge: String? = null,
    val reviewDecision: PrOverviewReviewDecision? = null,
    val commentCount: Int? = null,
    val additions: Int? = null,
    val deletions: Int? = null,
)

data class PrOverviewKnownRepo(
    val provider: PrOverviewProvider,
    val baseUrl: String,
    val repoFullName: String,
) {
    val repoKey: String get() = PullRequestsOverviewModel.remoteRepoKey(provider, baseUrl, repoFullName)
}

data class PrOverviewItem(
    val key: String,
    val provider: PrOverviewProvider,
    val baseUrl: String,
    val repoFullName: String,
    val repoKey: String,
    val number: Int,
    val url: String,
    val title: String,
    val remoteTitle: String?,
    val status: PrOverviewStatus,
    val displayStatus: PrOverviewDisplayStatus,
    val ci: String?,
    val merge: String?,
    val reviewDecision: PrOverviewReviewDecision?,
    val authorLogin: String?,
    val authorAvatarUrl: String?,
    val headRefName: String?,
    val baseRefName: String?,
    val providerUpdatedAtMs: Long,
    val updatedAtMs: Long,
    val createdAtMs: Long?,
    val commentCount: Int?,
    val additions: Int?,
    val deletions: Int?,
    val source: PrOverviewSource,
    val linkedSessions: List<PrOverviewLinkedSession>,
    val primarySession: PrOverviewLinkedSession?,
    val settledButUnmerged: Boolean,
    val allLinkedArchived: Boolean,
    val mergedWithActiveSessions: Boolean,
    val needsAttention: Boolean,
    val attentionRank: Int,
) {
    val formattedNumber: String get() = if (provider == PrOverviewProvider.GitLab) "!$number" else "#$number"
}

data class PrOverviewRepoOption(
    val repoKey: String,
    val provider: PrOverviewProvider,
    val baseUrl: String,
    val repoFullName: String,
    val openCount: Int,
    val attentionCount: Int,
    val settledUnmergedCount: Int,
    val totalCount: Int,
    val latestUpdatedAtMs: Long,
)

data class PrOverviewGroup(
    val repoKey: String,
    val provider: PrOverviewProvider,
    val baseUrl: String,
    val repoFullName: String,
    val openCount: Int,
    val attentionCount: Int,
    val items: List<PrOverviewItem>,
)

data class PrOverviewFilter(
    val repoKey: String = "all",
    val state: PrOverviewStateFilter = PrOverviewStateFilter.Open,
    val attention: PrOverviewAttentionFilter = PrOverviewAttentionFilter.All,
    val linkedOnly: Boolean = false,
    val query: String = "",
)

data class PrOverviewStateCounts(
    val open: Int = 0,
    val merged: Int = 0,
    val closed: Int = 0,
    val all: Int = 0,
    val settledUnmerged: Int = 0,
    val needsAttention: Int = 0,
)

data class PrMachineCandidate(
    val machineId: String,
    val canListGitHubPrs: Boolean,
    val canListGitLabMrs: Boolean,
    val localRepoKeys: Set<String>,
)

sealed interface PrRemoteFetchPlan {
    val repoKey: String

    data class Hosted(override val repoKey: String, val repoFullName: String) : PrRemoteFetchPlan
    data class MachineGitHub(
        override val repoKey: String,
        val repoFullName: String,
        val machineId: String,
        val allowPublicFallback: Boolean,
    ) : PrRemoteFetchPlan
    data class MachineGitLab(
        override val repoKey: String,
        val repoFullName: String,
        val baseUrl: String,
        val machineId: String,
    ) : PrRemoteFetchPlan
    data class PublicGitHub(override val repoKey: String, val repoFullName: String) : PrRemoteFetchPlan
}

data class PrCreateTarget(val projectId: String?, val context: String?)

object PullRequestsOverviewModel {
    const val DEFAULT_GITHUB_BASE_URL = "https://github.com"
    const val DEFAULT_GITLAB_BASE_URL = "https://gitlab.com"
    const val HEARTBEAT_TTL_MS = 90_000L
    const val DEFAULT_MAX_ALL_REPOS = 8
    const val DEFAULT_MAX_PUBLIC_REPOS = 4

    fun remoteRepoKey(provider: PrOverviewProvider, baseUrl: String, repoPath: String): String {
        val cleanBase = baseUrl.trim().trimEnd('/').lowercase()
        val cleanPath = repoPath.trim().trim('/').lowercase()
        return "${provider.wire}|$cleanBase|$cleanPath"
    }

    fun canonicalPullRequestUrl(
        provider: PrOverviewProvider,
        baseUrl: String,
        repoFullName: String,
        number: Int,
    ): String {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val cleanRepo = repoFullName.trim().trim('/')
        return if (provider == PrOverviewProvider.GitLab) {
            "$cleanBase/$cleanRepo/-/merge_requests/$number"
        } else {
            "$DEFAULT_GITHUB_BASE_URL/$cleanRepo/pull/$number"
        }
    }

    fun safeHttpUrl(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.length > 1024) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank()) return null
        if (!uri.rawUserInfo.isNullOrEmpty()) return null
        return trimmed
    }

    fun displayStatus(status: PrOverviewStatus, merge: String?): PrOverviewDisplayStatus {
        if (status == PrOverviewStatus.Open && merge == "q") return PrOverviewDisplayStatus.Queued
        return when (status) {
            PrOverviewStatus.Open -> PrOverviewDisplayStatus.Open
            PrOverviewStatus.Draft -> PrOverviewDisplayStatus.Draft
            PrOverviewStatus.Merged -> PrOverviewDisplayStatus.Merged
            PrOverviewStatus.Closed -> PrOverviewDisplayStatus.Closed
        }
    }

    // MARK: - Layer 1: Zero-Auth Session Inversion

    fun buildSessionPullRequestIndex(
        snapshot: CatalogSnapshot?,
        nowMs: Long,
        defaultSessionTitle: String = "Untitled",
    ): List<PrOverviewItem> {
        if (snapshot == null) return emptyList()
        val sessionsById = snapshot.sessions.associateBy { it.id }
        val statusLayout = snapshot.statusView?.team ?: snapshot.statusView?.mine
        val statusRows: Map<String, StatusViewRow> = if (statusLayout != null) {
            (statusLayout.pinned.flatMap { it.rows } + statusLayout.focus + statusLayout.later + statusLayout.settled)
                .flatMap { listOf(it) + it.children }
                .associateBy { it.id }
        } else {
            emptyMap()
        }

        class MutableRecord(
            val key: String,
            val provider: PrOverviewProvider,
            val baseUrl: String,
            val repoFullName: String,
            val repoKey: String,
            val number: Int,
            val url: String,
            var status: PrOverviewStatus,
            var displayStatus: PrOverviewDisplayStatus,
            var ci: String?,
            var merge: String?,
            var providerUpdatedAtMs: Long,
            var updatedAtMs: Long,
            var headRefName: String?,
            val sessionsByOwnerId: LinkedHashMap<String, PrOverviewLinkedSession>,
        )

        val byKey = linkedMapOf<String, MutableRecord>()

        for (session in snapshot.sessions) {
            val ownerSession = session.parentSessionId?.let { sessionsById[it] } ?: session
            val prs = collectSessionPullRequests(session)
            if (prs.isEmpty()) continue

            val ownerState = resolveSessionState(ownerSession, statusRows[ownerSession.id], nowMs)
            val ownerActivityMs = maxOf(ownerSession.activityAt ?: 0L, session.activityAt ?: 0L)
            val cleanBranch = (session.branchName ?: ownerSession.branchName)?.trim()?.takeIf { it.isNotEmpty() }
            val displayTitle = ownerSession.title.trim().ifEmpty { defaultSessionTitle }
            val machineId = ownerSession.machineId.takeIf { it.isNotEmpty() }

            prs.forEachIndexed { index, pr ->
                if (pr.number <= 0 || pr.repository.isBlank()) return@forEachIndexed
                val provider = if (pr.isGitLab) PrOverviewProvider.GitLab else PrOverviewProvider.GitHub
                val baseUrl = if (provider == PrOverviewProvider.GitLab) {
                    pr.baseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: DEFAULT_GITLAB_BASE_URL
                } else {
                    DEFAULT_GITHUB_BASE_URL
                }
                val canonicalUrl = canonicalPullRequestUrl(provider, baseUrl, pr.repository, pr.number)
                val key = canonicalUrl.lowercase()
                val repoKey = remoteRepoKey(provider, baseUrl, pr.repository)
                val status = PrOverviewStatus.of(pr.status)
                val merge = if (status.isTerminal) null else pr.merge
                val resolvedDisplay = displayStatus(status, merge)
                val linkedEntry = PrOverviewLinkedSession(
                    sessionId = ownerSession.id,
                    title = displayTitle,
                    userId = ownerSession.userId,
                    machineId = machineId,
                    branchName = cleanBranch,
                    state = ownerState,
                    isArchived = ownerSession.archived,
                    isCurrentWorkPr = index == prs.lastIndex,
                    lastActivityAtMs = ownerActivityMs,
                )

                val existing = byKey[key]
                if (existing != null) {
                    val prev = existing.sessionsByOwnerId[ownerSession.id]
                    if (prev != null) {
                        existing.sessionsByOwnerId[ownerSession.id] = prev.copy(
                            isCurrentWorkPr = prev.isCurrentWorkPr || linkedEntry.isCurrentWorkPr,
                            lastActivityAtMs = maxOf(prev.lastActivityAtMs, linkedEntry.lastActivityAtMs),
                            branchName = prev.branchName ?: linkedEntry.branchName,
                        )
                    } else {
                        existing.sessionsByOwnerId[ownerSession.id] = linkedEntry
                    }

                    if (status.priority > existing.status.priority) {
                        existing.status = status
                        if (pr.ci != null) existing.ci = pr.ci
                        if (existing.status.isTerminal) {
                            existing.merge = null
                        } else if (pr.merge != null) {
                            existing.merge = pr.merge
                        }
                        existing.displayStatus = displayStatus(existing.status, existing.merge)
                    } else {
                        if (existing.ci == null && pr.ci != null) existing.ci = pr.ci
                        if (!existing.status.isTerminal && existing.merge == null && pr.merge != null) {
                            existing.merge = pr.merge
                            existing.displayStatus = displayStatus(existing.status, existing.merge)
                        }
                    }
                    if (existing.headRefName == null) existing.headRefName = cleanBranch
                    existing.updatedAtMs = maxOf(existing.updatedAtMs, ownerActivityMs)
                } else {
                    byKey[key] = MutableRecord(
                        key = key,
                        provider = provider,
                        baseUrl = baseUrl,
                        repoFullName = pr.repository,
                        repoKey = repoKey,
                        number = pr.number,
                        url = canonicalUrl,
                        status = status,
                        displayStatus = resolvedDisplay,
                        ci = pr.ci,
                        merge = merge,
                        providerUpdatedAtMs = 0L,
                        updatedAtMs = ownerActivityMs,
                        headRefName = cleanBranch,
                        sessionsByOwnerId = linkedMapOf(ownerSession.id to linkedEntry),
                    )
                }
            }
        }

        return byKey.values.map { record ->
            finalizeItem(
                key = record.key,
                provider = record.provider,
                baseUrl = record.baseUrl,
                repoFullName = record.repoFullName,
                repoKey = record.repoKey,
                number = record.number,
                url = record.url,
                remoteTitle = null,
                status = record.status,
                displayStatus = record.displayStatus,
                ci = record.ci,
                merge = record.merge,
                reviewDecision = null,
                authorLogin = null,
                authorAvatarUrl = null,
                headRefName = record.headRefName,
                baseRefName = null,
                providerUpdatedAtMs = record.providerUpdatedAtMs,
                updatedAtMs = record.updatedAtMs,
                createdAtMs = null,
                commentCount = null,
                additions = null,
                deletions = null,
                source = PrOverviewSource.SessionOnly,
                linkedSessions = record.sessionsByOwnerId.values.toList(),
            )
        }
    }

    private fun collectSessionPullRequests(session: CatalogSession): List<CatalogPullRequest> {
        val out = mutableListOf<CatalogPullRequest>()
        val seen = hashSetOf<String>()
        for (pr in session.pullRequests) {
            if (seen.add(pr.resolvedUrl.lowercase())) out += pr
        }
        session.projectRun?.members.orEmpty().forEach { member ->
            val pr = member.pullRequest ?: return@forEach
            if (seen.add(pr.resolvedUrl.lowercase())) out += pr
        }
        return out
    }

    fun resolveSessionState(
        session: CatalogSession,
        statusRow: StatusViewRow?,
        nowMs: Long,
    ): PrOverviewSessionState {
        if (session.archived) return PrOverviewSessionState.Archived
        if (session.status == "requestPermission" || session.awaitingUserSince != null) {
            return PrOverviewSessionState.Waiting
        }
        if (session.status == "running" || session.status == "initializing") {
            val seen = session.lastRunningSeen
            if (seen == null || (nowMs - seen) <= HEARTBEAT_TTL_MS) {
                return PrOverviewSessionState.Working
            }
        }
        val latestTurnFailed = session.lastFailedUserMsgId != null &&
            session.lastFailedUserMsgId == session.lastHandledUserMsgId &&
            session.lastSeenFailedUserMsgId != session.lastFailedUserMsgId
        if (latestTurnFailed) return PrOverviewSessionState.Failed

        if (statusRow != null) {
            return when (statusRow.tier) {
                StatusTier.Settled -> PrOverviewSessionState.Settled
                StatusTier.Later -> PrOverviewSessionState.Later
                StatusTier.Pinned, StatusTier.Focus -> if (!session.isAttachedConversation && statusRow.unread) PrOverviewSessionState.Unread else PrOverviewSessionState.Focus
            }
        }

        val activityAt = session.activityAt ?: 0L
        val snoozed = session.snoozedUntil
        if (snoozed != null && snoozed > nowMs) return PrOverviewSessionState.Later
        val settledAt = session.settledAt
        if (settledAt != null) {
            val restored = session.focusRestoredAt ?: Long.MIN_VALUE
            if (settledAt >= activityAt && settledAt >= restored) {
                return PrOverviewSessionState.Settled
            }
        }
        val lastMessage = session.unreadAt
        if (lastMessage != null) {
            val readAt = session.lastReadAt ?: Long.MIN_VALUE
            if (lastMessage > readAt) return PrOverviewSessionState.Unread
        }
        return PrOverviewSessionState.Focus
    }

    // MARK: - Layer 2: Full Outer Join

    fun mergeRemotePullRequests(
        sessionItems: List<PrOverviewItem>,
        remotePrs: List<RemotePrSummary>,
    ): List<PrOverviewItem> {
        val byKey = linkedMapOf<String, PrOverviewItem>()
        for (item in sessionItems) byKey[item.key] = item

        for (remote in remotePrs) {
            val canonicalUrl = safeHttpUrl(
                canonicalPullRequestUrl(remote.provider, remote.baseUrl, remote.repoFullName, remote.number),
            ) ?: continue
            val key = canonicalUrl.lowercase()
            val repoKey = remoteRepoKey(remote.provider, remote.baseUrl, remote.repoFullName)
            val existing = byKey[key]
            if (existing != null) {
                val remoteFresher = remote.updatedAtMs >= existing.providerUpdatedAtMs
                val status = if (remoteFresher) remote.status else existing.status
                val terminal = status.isTerminal
                val ci = if (remoteFresher) (remote.ci ?: existing.ci) else (existing.ci ?: remote.ci)
                val merge = when {
                    terminal -> null
                    remoteFresher -> remote.merge ?: existing.merge
                    else -> existing.merge ?: remote.merge
                }
                val resolvedDisplay = displayStatus(status, merge)
                val resolvedTitle = remote.title.ifBlank { null } ?: existing.remoteTitle
                val resolvedRepo = remote.repoFullName.ifBlank { existing.repoFullName }

                byKey[key] = finalizeItem(
                    key = existing.key,
                    provider = existing.provider,
                    baseUrl = existing.baseUrl,
                    repoFullName = resolvedRepo,
                    repoKey = existing.repoKey,
                    number = existing.number,
                    url = canonicalUrl,
                    remoteTitle = resolvedTitle,
                    status = status,
                    displayStatus = resolvedDisplay,
                    ci = ci,
                    merge = merge,
                    reviewDecision = remote.reviewDecision ?: existing.reviewDecision,
                    authorLogin = remote.authorLogin ?: existing.authorLogin,
                    authorAvatarUrl = remote.authorAvatarUrl ?: existing.authorAvatarUrl,
                    headRefName = remote.headRefName ?: existing.headRefName,
                    baseRefName = remote.baseRefName ?: existing.baseRefName,
                    providerUpdatedAtMs = maxOf(existing.providerUpdatedAtMs, remote.updatedAtMs),
                    updatedAtMs = maxOf(existing.updatedAtMs, remote.updatedAtMs),
                    createdAtMs = remote.createdAtMs ?: existing.createdAtMs,
                    commentCount = remote.commentCount ?: existing.commentCount,
                    additions = remote.additions ?: existing.additions,
                    deletions = remote.deletions ?: existing.deletions,
                    source = PrOverviewSource.Both,
                    linkedSessions = existing.linkedSessions,
                )
            } else {
                val merge = if (remote.status.isTerminal) null else remote.merge
                val resolvedDisplay = displayStatus(remote.status, merge)
                byKey[key] = finalizeItem(
                    key = key,
                    provider = remote.provider,
                    baseUrl = remote.baseUrl,
                    repoFullName = remote.repoFullName,
                    repoKey = repoKey,
                    number = remote.number,
                    url = canonicalUrl,
                    remoteTitle = remote.title,
                    status = remote.status,
                    displayStatus = resolvedDisplay,
                    ci = remote.ci,
                    merge = merge,
                    reviewDecision = remote.reviewDecision,
                    authorLogin = remote.authorLogin,
                    authorAvatarUrl = remote.authorAvatarUrl,
                    headRefName = remote.headRefName,
                    baseRefName = remote.baseRefName,
                    providerUpdatedAtMs = remote.updatedAtMs,
                    updatedAtMs = remote.updatedAtMs,
                    createdAtMs = remote.createdAtMs,
                    commentCount = remote.commentCount,
                    additions = remote.additions,
                    deletions = remote.deletions,
                    source = PrOverviewSource.RemoteOnly,
                    linkedSessions = emptyList(),
                )
            }
        }

        return byKey.values.toList()
    }

    // MARK: - Attention Ranking & Finalization

    private val linkedSessionComparator = Comparator<PrOverviewLinkedSession> { lhs, rhs ->
        if (lhs.isCurrentWorkPr != rhs.isCurrentWorkPr) return@Comparator if (lhs.isCurrentWorkPr) -1 else 1
        if (lhs.isArchived != rhs.isArchived) return@Comparator if (!lhs.isArchived) -1 else 1
        if (lhs.state.rank != rhs.state.rank) return@Comparator lhs.state.rank.compareTo(rhs.state.rank)
        if (lhs.lastActivityAtMs != rhs.lastActivityAtMs) return@Comparator rhs.lastActivityAtMs.compareTo(lhs.lastActivityAtMs)
        lhs.sessionId.compareTo(rhs.sessionId)
    }

    private fun finalizeItem(
        key: String,
        provider: PrOverviewProvider,
        baseUrl: String,
        repoFullName: String,
        repoKey: String,
        number: Int,
        url: String,
        remoteTitle: String?,
        status: PrOverviewStatus,
        displayStatus: PrOverviewDisplayStatus,
        ci: String?,
        merge: String?,
        reviewDecision: PrOverviewReviewDecision?,
        authorLogin: String?,
        authorAvatarUrl: String?,
        headRefName: String?,
        baseRefName: String?,
        providerUpdatedAtMs: Long,
        updatedAtMs: Long,
        createdAtMs: Long?,
        commentCount: Int?,
        additions: Int?,
        deletions: Int?,
        source: PrOverviewSource,
        linkedSessions: List<PrOverviewLinkedSession>,
    ): PrOverviewItem {
        val sortedSessions = linkedSessions.sortedWith(linkedSessionComparator)
        val primarySession = sortedSessions.firstOrNull()

        val isOpen = displayStatus.isOpenLike
        val hasLinked = sortedSessions.isNotEmpty()
        val allLinkedArchived = hasLinked && sortedSessions.all { it.isArchived }
        val settledButUnmerged = (displayStatus == PrOverviewDisplayStatus.Open || displayStatus == PrOverviewDisplayStatus.Draft) &&
            hasLinked &&
            sortedSessions.all { it.state == PrOverviewSessionState.Settled || it.state == PrOverviewSessionState.Archived }
        val mergedWithActiveSessions = (displayStatus == PrOverviewDisplayStatus.Merged || displayStatus == PrOverviewDisplayStatus.Closed) &&
            sortedSessions.any { !it.isArchived }

        val hasCiFailure = ci == "f" || ci == "e"
        val hasConflict = merge == "d"
        val hasChangesRequested = reviewDecision == PrOverviewReviewDecision.ChangesRequested
        val isBlockedOutsidePendingCi = merge == "b" && ci != "p" && ci != "x"
        val isReadyToMerge = displayStatus == PrOverviewDisplayStatus.Open && merge == "c" && (ci == null || ci == "s")

        val needsAttention = isOpen && (
            hasCiFailure || hasConflict || hasChangesRequested || settledButUnmerged || isBlockedOutsidePendingCi
            )

        val attentionRank = when {
            isOpen && (hasCiFailure || hasConflict || hasChangesRequested) -> 0
            isOpen && settledButUnmerged -> 1
            isOpen && isBlockedOutsidePendingCi -> 2
            isOpen && isReadyToMerge -> 3
            isOpen && displayStatus == PrOverviewDisplayStatus.Queued -> 4
            isOpen -> 5
            mergedWithActiveSessions -> 6
            else -> 7
        }

        val trimmedRemote = remoteTitle?.trim().orEmpty()
        val trimmedSession = primarySession?.title?.trim().orEmpty()
        val title = when {
            trimmedRemote.isNotEmpty() -> trimmedRemote
            trimmedSession.isNotEmpty() -> trimmedSession
            else -> {
                val sep = if (provider == PrOverviewProvider.GitLab) "!" else "#"
                "$repoFullName$sep$number"
            }
        }

        return PrOverviewItem(
            key = key,
            provider = provider,
            baseUrl = baseUrl,
            repoFullName = repoFullName,
            repoKey = repoKey,
            number = number,
            url = url,
            title = title,
            remoteTitle = trimmedRemote.ifEmpty { null },
            status = status,
            displayStatus = displayStatus,
            ci = ci,
            merge = merge,
            reviewDecision = reviewDecision,
            authorLogin = authorLogin,
            authorAvatarUrl = authorAvatarUrl,
            headRefName = headRefName,
            baseRefName = baseRefName,
            providerUpdatedAtMs = providerUpdatedAtMs,
            updatedAtMs = updatedAtMs,
            createdAtMs = createdAtMs,
            commentCount = commentCount,
            additions = additions,
            deletions = deletions,
            source = source,
            linkedSessions = sortedSessions,
            primarySession = primarySession,
            settledButUnmerged = settledButUnmerged,
            allLinkedArchived = allLinkedArchived,
            mergedWithActiveSessions = mergedWithActiveSessions,
            needsAttention = needsAttention,
            attentionRank = attentionRank,
        )
    }

    // MARK: - Known Repos, Counts, Filtering, Grouping & Sorting

    fun knownRepos(snapshot: CatalogSnapshot?): List<PrOverviewKnownRepo> {
        if (snapshot == null) return emptyList()
        val seen = hashSetOf<String>()
        val out = mutableListOf<PrOverviewKnownRepo>()
        fun append(repo: PrOverviewKnownRepo) {
            if (repo.repoFullName.isBlank()) return
            if (seen.add(repo.repoKey)) out += repo
        }
        for (project in snapshot.projects) {
            project.remoteRepo?.let { remote ->
                PrOverviewProvider.of(remote.provider)?.let { provider ->
                    append(PrOverviewKnownRepo(provider, remote.baseUrl, remote.repoPath))
                }
            }
            project.repoFullName?.takeIf { it.isNotBlank() }?.let { repo ->
                append(PrOverviewKnownRepo(PrOverviewProvider.GitHub, DEFAULT_GITHUB_BASE_URL, repo))
            }
            for (repo in project.repositories) {
                append(PrOverviewKnownRepo(PrOverviewProvider.GitHub, DEFAULT_GITHUB_BASE_URL, repo))
            }
        }
        return out
    }

    fun buildRepoOptions(
        items: List<PrOverviewItem>,
        knownRepos: List<PrOverviewKnownRepo> = emptyList(),
    ): List<PrOverviewRepoOption> {
        val byKey = linkedMapOf<String, PrOverviewRepoOption>()
        fun ensure(provider: PrOverviewProvider, baseUrl: String, repoFullName: String): String {
            val key = remoteRepoKey(provider, baseUrl, repoFullName)
            if (key !in byKey) {
                byKey[key] = PrOverviewRepoOption(key, provider, baseUrl, repoFullName, 0, 0, 0, 0, 0L)
            }
            return key
        }
        for (known in knownRepos) {
            val clean = known.repoFullName.trim()
            if (clean.isNotEmpty()) ensure(known.provider, known.baseUrl, clean)
        }
        for (item in items) {
            val key = ensure(item.provider, item.baseUrl, item.repoFullName)
            val opt = byKey[key] ?: continue
            byKey[key] = opt.copy(
                totalCount = opt.totalCount + 1,
                openCount = opt.openCount + if (item.displayStatus.isOpenLike) 1 else 0,
                attentionCount = opt.attentionCount + if (item.needsAttention) 1 else 0,
                settledUnmergedCount = opt.settledUnmergedCount + if (item.settledButUnmerged) 1 else 0,
                latestUpdatedAtMs = maxOf(opt.latestUpdatedAtMs, item.updatedAtMs),
            )
        }
        return byKey.values.sortedWith(
            compareByDescending<PrOverviewRepoOption> { it.attentionCount }
                .thenByDescending { it.openCount }
                .thenByDescending { it.latestUpdatedAtMs }
                .thenBy { it.repoFullName.lowercase() },
        )
    }

    fun stateCounts(items: List<PrOverviewItem>, repoKey: String): PrOverviewStateCounts {
        var open = 0
        var merged = 0
        var closed = 0
        var settled = 0
        var attention = 0
        var total = 0
        for (item in items) {
            if (repoKey != "all" && repoKey.isNotEmpty() && item.repoKey != repoKey) continue
            total += 1
            when (item.displayStatus) {
                PrOverviewDisplayStatus.Open, PrOverviewDisplayStatus.Draft, PrOverviewDisplayStatus.Queued -> open += 1
                PrOverviewDisplayStatus.Merged -> merged += 1
                PrOverviewDisplayStatus.Closed -> closed += 1
            }
            if (item.settledButUnmerged) settled += 1
            if (item.needsAttention) attention += 1
        }
        return PrOverviewStateCounts(open, merged, closed, total, settled, attention)
    }

    fun filterItems(items: List<PrOverviewItem>, filter: PrOverviewFilter): List<PrOverviewItem> {
        val query = filter.query.trim().lowercase()
        return items.filter { item ->
            if (filter.repoKey != "all" && filter.repoKey.isNotEmpty() && item.repoKey != filter.repoKey) return@filter false
            val stateOk = when (filter.state) {
                PrOverviewStateFilter.Open -> item.displayStatus.isOpenLike
                PrOverviewStateFilter.Merged -> item.displayStatus == PrOverviewDisplayStatus.Merged
                PrOverviewStateFilter.Closed -> item.displayStatus == PrOverviewDisplayStatus.Closed
                PrOverviewStateFilter.All -> true
            }
            if (!stateOk) return@filter false
            if (filter.linkedOnly && item.linkedSessions.isEmpty()) return@filter false
            val attentionOk = when (filter.attention) {
                PrOverviewAttentionFilter.All -> true
                PrOverviewAttentionFilter.SettledUnmerged -> item.settledButUnmerged
                PrOverviewAttentionFilter.NeedsAction -> item.needsAttention
            }
            if (!attentionOk) return@filter false
            if (query.isNotEmpty() && !matchesQuery(item, query)) return@filter false
            true
        }
    }

    private fun matchesQuery(item: PrOverviewItem, normalizedQuery: String): Boolean {
        if (item.title.lowercase().contains(normalizedQuery)) return true
        if (item.remoteTitle?.lowercase()?.contains(normalizedQuery) == true) return true
        if (item.repoFullName.lowercase().contains(normalizedQuery)) return true
        if ("#${item.number}".contains(normalizedQuery) || "!${item.number}".contains(normalizedQuery) || item.number.toString() == normalizedQuery) {
            return true
        }
        if (item.headRefName?.lowercase()?.contains(normalizedQuery) == true) return true
        if (item.authorLogin?.lowercase()?.contains(normalizedQuery) == true) return true
        return item.linkedSessions.any { session ->
            session.title.lowercase().contains(normalizedQuery) ||
                session.branchName?.lowercase()?.contains(normalizedQuery) == true
        }
    }

    fun groupAndSort(
        items: List<PrOverviewItem>,
        groupMode: PrOverviewGroupMode,
        sortMode: PrOverviewSortMode,
    ): List<PrOverviewGroup> {
        val sorted = items.sortedWith(
            Comparator { lhs, rhs ->
                if (sortMode == PrOverviewSortMode.Attention && lhs.attentionRank != rhs.attentionRank) {
                    return@Comparator lhs.attentionRank.compareTo(rhs.attentionRank)
                }
                if (lhs.updatedAtMs != rhs.updatedAtMs) {
                    return@Comparator rhs.updatedAtMs.compareTo(lhs.updatedAtMs)
                }
                rhs.number.compareTo(lhs.number)
            },
        )
        if (sorted.isEmpty()) return emptyList()
        if (groupMode == PrOverviewGroupMode.Flat) {
            val first = sorted.first()
            return listOf(
                PrOverviewGroup(
                    repoKey = "__all__",
                    provider = first.provider,
                    baseUrl = first.baseUrl,
                    repoFullName = "",
                    openCount = sorted.count { it.displayStatus.isOpenLike },
                    attentionCount = sorted.count { it.needsAttention },
                    items = sorted,
                ),
            )
        }

        val byRepo = linkedMapOf<String, MutableList<PrOverviewItem>>()
        for (item in sorted) {
            byRepo.getOrPut(item.repoKey) { mutableListOf() }.add(item)
        }
        return byRepo.entries.map { (repoKey, groupItems) ->
            val first = groupItems.first()
            PrOverviewGroup(
                repoKey = repoKey,
                provider = first.provider,
                baseUrl = first.baseUrl,
                repoFullName = first.repoFullName,
                openCount = groupItems.count { it.displayStatus.isOpenLike },
                attentionCount = groupItems.count { it.needsAttention },
                items = groupItems,
            )
        }.sortedWith(
            Comparator { lhs, rhs ->
                if (sortMode == PrOverviewSortMode.Attention) {
                    val lBest = lhs.items.firstOrNull()?.attentionRank ?: 99
                    val rBest = rhs.items.firstOrNull()?.attentionRank ?: 99
                    if (lBest != rBest) return@Comparator lBest.compareTo(rBest)
                }
                val lUpdated = lhs.items.firstOrNull()?.updatedAtMs ?: 0L
                val rUpdated = rhs.items.firstOrNull()?.updatedAtMs ?: 0L
                if (lUpdated != rUpdated) return@Comparator rUpdated.compareTo(lUpdated)
                lhs.repoFullName.compareTo(rhs.repoFullName, ignoreCase = true)
            },
        )
    }

    // MARK: - Privacy / E2EE Fetch Planner

    fun planRemoteFetches(
        mode: WorkspaceContentMode,
        e2eeUnlocked: Boolean,
        hostedReposSettled: Boolean,
        hostedRepos: List<String>,
        candidateRepos: List<PrOverviewKnownRepo>,
        machineCandidates: List<PrMachineCandidate>,
        preferredMachineByRepoKey: Map<String, String> = emptyMap(),
        selectedRepoKey: String = "all",
        maxAllRepos: Int = DEFAULT_MAX_ALL_REPOS,
        maxPublicRepos: Int = DEFAULT_MAX_PUBLIC_REPOS,
    ): List<PrRemoteFetchPlan> {
        if (mode == WorkspaceContentMode.UNKNOWN) return emptyList()
        if (mode == WorkspaceContentMode.E2EE && !e2eeUnlocked) return emptyList()

        val isPlaintext = mode == WorkspaceContentMode.PLAINTEXT
        val allowHosted = isPlaintext
        val allowPublicFallback = isPlaintext && hostedReposSettled

        val hostedByKey = linkedMapOf<String, String>()
        if (allowHosted) {
            for (fullName in hostedRepos) {
                val trimmed = fullName.trim()
                if (trimmed.isEmpty()) continue
                val key = remoteRepoKey(PrOverviewProvider.GitHub, DEFAULT_GITHUB_BASE_URL, trimmed)
                hostedByKey.putIfAbsent(key, trimmed)
            }
        }

        val orderedByKey = linkedMapOf<String, PrOverviewKnownRepo>()
        for (repo in candidateRepos) {
            if (repo.provider == PrOverviewProvider.GitHub && repo.baseUrl.trimEnd('/').lowercase() != DEFAULT_GITHUB_BASE_URL) {
                continue
            }
            val normalizedBase = if (repo.provider == PrOverviewProvider.GitHub) DEFAULT_GITHUB_BASE_URL else repo.baseUrl.trimEnd('/')
            val key = remoteRepoKey(repo.provider, normalizedBase, repo.repoFullName)
            orderedByKey.putIfAbsent(key, PrOverviewKnownRepo(repo.provider, normalizedBase, repo.repoFullName))
        }
        if (allowHosted) {
            for (fullName in hostedRepos) {
                val trimmed = fullName.trim()
                if (trimmed.isEmpty()) continue
                val key = remoteRepoKey(PrOverviewProvider.GitHub, DEFAULT_GITHUB_BASE_URL, trimmed)
                orderedByKey.putIfAbsent(key, PrOverviewKnownRepo(PrOverviewProvider.GitHub, DEFAULT_GITHUB_BASE_URL, trimmed))
            }
        }

        fun pickMachine(provider: PrOverviewProvider, repoKey: String): PrMachineCandidate? {
            val eligible = machineCandidates.filter { candidate ->
                if (provider == PrOverviewProvider.GitHub) candidate.canListGitHubPrs else candidate.canListGitLabMrs
            }
            if (eligible.isEmpty()) return null
            eligible.firstOrNull { repoKey in it.localRepoKeys }?.let { return it }
            preferredMachineByRepoKey[repoKey]?.let { pref ->
                eligible.firstOrNull { it.machineId == pref }?.let { return it }
            }
            return eligible.first()
        }

        fun toPlan(key: String, repo: PrOverviewKnownRepo): PrRemoteFetchPlan? {
            if (repo.provider == PrOverviewProvider.GitLab) {
                val machine = pickMachine(PrOverviewProvider.GitLab, key) ?: return null
                return PrRemoteFetchPlan.MachineGitLab(key, repo.repoFullName, repo.baseUrl, machine.machineId)
            }
            if (allowHosted) {
                hostedByKey[key]?.let { hostedName ->
                    return PrRemoteFetchPlan.Hosted(key, hostedName)
                }
            }
            if (mode == WorkspaceContentMode.E2EE) {
                val machine = pickMachine(PrOverviewProvider.GitHub, key) ?: return null
                return PrRemoteFetchPlan.MachineGitHub(key, repo.repoFullName, machine.machineId, allowPublicFallback = false)
            }
            if (allowPublicFallback) {
                return PrRemoteFetchPlan.PublicGitHub(key, repo.repoFullName)
            }
            return null
        }

        if (selectedRepoKey != "all" && selectedRepoKey.isNotEmpty()) {
            val selected = orderedByKey[selectedRepoKey] ?: return emptyList()
            val plan = toPlan(selectedRepoKey, selected) ?: return emptyList()
            return listOf(plan)
        }

        val hostedPlans = mutableListOf<PrRemoteFetchPlan>()
        val machinePlans = mutableListOf<PrRemoteFetchPlan>()
        val publicPlans = mutableListOf<PrRemoteFetchPlan>()
        for ((key, repo) in orderedByKey) {
            when (val plan = toPlan(key, repo) ?: continue) {
                is PrRemoteFetchPlan.Hosted -> hostedPlans += plan
                is PrRemoteFetchPlan.MachineGitHub, is PrRemoteFetchPlan.MachineGitLab -> machinePlans += plan
                is PrRemoteFetchPlan.PublicGitHub -> publicPlans += plan
            }
        }

        val selectedHosted = hostedPlans.take(maxAllRepos)
        val afterHosted = (maxAllRepos - selectedHosted.size).coerceAtLeast(0)
        val selectedMachine = machinePlans.take(afterHosted)
        val afterMachine = (afterHosted - selectedMachine.size).coerceAtLeast(0)
        val selectedPublic = publicPlans.take(minOf(afterMachine, maxPublicRepos))
        return selectedHosted + selectedMachine + selectedPublic
    }

    fun resolveCreateTarget(
        item: PrOverviewItem,
        snapshot: CatalogSnapshot?,
        onlineMachineIds: Set<String>,
        allowHostedGitHub: Boolean,
    ): PrCreateTarget {
        val targetKey = item.repoKey
        val localCandidates = snapshot?.projects.orEmpty().filter { project ->
            if (project.machineId.isEmpty() || project.id.startsWith("group:")) return@filter false
            val remote = project.remoteRepo
            if (remote != null) {
                val provider = PrOverviewProvider.of(remote.provider)
                if (provider != null && remoteRepoKey(provider, remote.baseUrl, remote.repoPath) == targetKey) {
                    return@filter true
                }
            }
            if (item.provider == PrOverviewProvider.GitHub && !project.repoFullName.isNullOrBlank()) {
                return@filter remoteRepoKey(PrOverviewProvider.GitHub, DEFAULT_GITHUB_BASE_URL, project.repoFullName) == targetKey
            }
            false
        }
        localCandidates.firstOrNull { it.machineId in onlineMachineIds }?.let {
            return PrCreateTarget(it.id, "local")
        }
        localCandidates.firstOrNull()?.let {
            return PrCreateTarget(it.id, "local")
        }
        if (allowHostedGitHub && item.provider == PrOverviewProvider.GitHub) {
            return PrCreateTarget("github:${item.repoFullName}", "github")
        }
        return PrCreateTarget(null, null)
    }
}
