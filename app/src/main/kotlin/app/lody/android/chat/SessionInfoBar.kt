package app.lody.android.chat

import app.lody.android.runtime.CatalogProjectRun
import app.lody.android.runtime.CatalogPullRequest
import app.lody.android.runtime.CatalogSession

class SessionPullRequestUpdates {
    private val confirmed = mutableMapOf<Pair<String, Int>, String>()
    /** Merge states read straight from GitHub after Ready for review, until the catalog has one. */
    private val merges = mutableMapOf<Pair<String, Int>, String>()
    /**
     * The write in flight. Its PR keeps the catalog's status until GitHub acknowledges it; the
     * action bar shows progress meanwhile instead of claiming a merge that may still fail.
     */
    private var pending: Pair<CatalogPullRequest, Boolean>? = null
    fun writes(pr: CatalogPullRequest): Boolean = pending?.let { key(it.first) == key(pr) } == true
    fun begin(pr: CatalogPullRequest, merged: Boolean) { pending = pr to merged }
    fun finish(success: Boolean) {
        if (success) pending?.let { (pr, merged) -> confirm(pr, merged) }
        pending = null
    }
    private fun key(pr: CatalogPullRequest) = pr.repository.lowercase() to pr.number
    /** Only acknowledged writes override stale catalog frames, until the catalog catches up. */
    fun confirm(pr: CatalogPullRequest, merged: Boolean) {
        confirmed[key(pr)] = if (merged) "merged" else "open"
    }
    /**
     * A draft has no merge state, and the computer's poller may not refresh the PR for minutes,
     * so the merge state GitHub computes after Ready for review is read directly (web
     * `useGitHubPrDetails` does the same) and held until the catalog reports one of its own.
     */
    fun observeMerge(pr: CatalogPullRequest, merge: String) {
        if (merge in setOf("c", "b", "d", "h", "u")) merges[key(pr)] = merge
    }
    fun apply(session: CatalogSession): CatalogSession = session.copy(pullRequests = session.pullRequests.map { pr ->
        val id = key(pr)
        val status = confirmed[id] ?: return@map pr
        if (pr.status == status || (status == "open" && pr.status != "draft")) {
            confirmed.remove(id)
            pr
        } else pr.copy(status = status)
    }.map { pr ->
        val id = key(pr)
        val merge = merges[id] ?: return@map pr
        // The catalog's own state wins once it has one; a closed, merged or re-drafted PR drops it.
        if (pr.merge != null || pr.status != "open") {
            merges.remove(id)
            pr
        } else pr.copy(merge = merge)
    })
}

/**
 * GitHub's merge queue (catalog merge state `q`, Lody `resolveSessionPullRequestDisplayStatus`)
 * where the PR panel and Merge meet GitHub reads. GitHub REST cannot see the queue, so the synced
 * catalog stays the authority for `q`. iOS: `PullRequestQueue`.
 */
object PullRequestQueue {
    /**
     * A PR read from GitHub for the panel: its status and merge state refresh [synced]. While the
     * read is `open` the catalog may be ahead of it: a synced merged, closed or draft lifecycle wins
     * (the read is the older one), and an open read keeps the synced `q`. Otherwise, including a link
     * the catalog does not know (empty status), GitHub's state stands.
     */
    fun withDetail(synced: CatalogPullRequest, status: String, merge: String?): CatalogPullRequest = when {
        status == "open" && synced.status in setOf("merged", "closed", "draft") -> synced
        else -> synced.copy(status = status, merge = if (status == "open" && synced.merge == "q") "q" else merge)
    }

    /**
     * The PR to merge at the final confirmation: [target] re-resolved from the latest [synced] PRs.
     * Null when it is now queued or no longer open, so the confirmation closes without a request.
     * A PR the catalog does not list keeps the confirmed snapshot.
     */
    fun mergeTarget(target: CatalogPullRequest, synced: List<CatalogPullRequest>): CatalogPullRequest? {
        val latest = synced.lastOrNull { it.number == target.number && it.repository.equals(target.repository, ignoreCase = true) }
        return (latest ?: target).takeIf { it.displayStatus == "open" }
    }
}

/**
 * Reads GitHub's merge state after Ready for review. GitHub computes it in the background
 * (`unknown` meanwhile), so a few spaced reads replace waiting on the computer's PR poller.
 * Bounded; a failed read ends it quietly, since the catalog still converges on its own. iOS:
 * `PullRequestMergeSettle`.
 */
object PullRequestMergeSettle {
    const val ATTEMPTS = 15
    const val INTERVAL_MS = 2_000L
    private val Known = mapOf("clean" to "c", "blocked" to "b", "dirty" to "d", "behind" to "h", "unstable" to "u", "has_hooks" to "u")

    /** GitHub REST `mergeable_state` mapped like the CLI poller's `mapMergeState`; null while pending. */
    fun code(state: String?, mergeable: Boolean?, draft: Boolean): String? = when {
        draft -> null
        state != null && state in Known -> Known.getValue(state)
        mergeable == false -> "d"
        else -> null
    }

    suspend fun run(attempts: Int = ATTEMPTS, read: suspend () -> String?, sleep: suspend () -> Unit): String? {
        repeat(attempts) { attempt ->
            try {
                if (attempt > 0) sleep()
                read()?.let { return it }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { return null }
        }
        return null
    }
}

/**
 * Web `SessionInfoBar` (the action bar above the composer), reduced to what the catalog carries:
 * the repository context (PR, CI, branch, ±diff) and the repository actions, ranked like
 * `resolveSessionInfoBarGitHubActionIds`. Merge and Ready for review write to GitHub directly
 * with the workspace's brokered grant ([GitHubPullRequestWrites]); the rest send an agent prompt.
 * Goal and schedule stay on web: the catalog carries neither. iOS: `SessionInfoBar`.
 */
data class SessionInfoBar(
    val repository: String,
    val branch: String,
    val pullRequest: CatalogPullRequest?,
    val added: Int,
    val removed: Int,
    /** Priority order: the first is the bar's one text button, the rest hang off its menu. */
    val actions: List<Action>,
    /**
     * A Project group conversation: the context lists every member with its own PR instead of one
     * repository, and the actions apply to the whole group (iOS `SessionInfoBar.group`).
     */
    val group: CatalogProjectRun? = null,
    val files: Int? = null,
    /**
     * Every PR the conversation holds, across repositories: the primary PR first, other
     * associations newest first, then links the computer has not confirmed, oldest first
     * (web `resolveSessionPullRequestLinkList`).
     */
    val links: List<LinkItem> = emptyList(),
) {
    /** One row of the linked-PR list; [pullRequest] is absent while the link is unconfirmed. */
    data class LinkItem(
        val url: String, val repository: String?, val number: Int?,
        val pullRequest: CatalogPullRequest? = null, val reason: String? = null, val primary: Boolean = false,
    )

    enum class Action {
        CreatePr, CreateDraftPr, CommitAndPush, ResolveConflicts, FixCi, ReadyForReview, Merge, AutoDeliver;

        /** Direct writes or modal triggers rather than agent prompts. */
        val direct: Boolean get() = this == Merge || this == ReadyForReview || this == AutoDeliver
    }

    val hasDiff: Boolean get() = hasChanges(added, removed, files)
    val hasContext: Boolean get() = group != null || repository.isNotEmpty() || branch.isNotEmpty() || hasDiff || links.isNotEmpty()

    val pullRequestUrl: String
        get() = pullRequest?.let { it.url ?: "https://github.com/${it.repository}/pull/${it.number}" }.orEmpty()

    /** Localized templates, resolved by the screen (web's quick-action prompts). */
    data class Prompts(
        val createPrOrigin: String,
        val createDraftPrOrigin: String,
        val createPr: String,
        val createDraftPr: String,
        val upkeep: String,
        val commitAndPush: String,
        /** `%1$s` repository, `%2$s` PR label, `%3$s` URL. */
        val resolveConflicts: String,
        /** `%1$s` repository, `%2$s` PR label, `%3$s` URL. */
        val fixCi: String,
    )

    /** The turn an action sends; empty when the action needs a PR that is gone. */
    fun prompt(action: Action, prompts: Prompts): String = when (action) {
        Action.CreatePr -> "${prompts.createPrOrigin}\n\n${scoped("${prompts.createPr}\n\n${prompts.upkeep}")}"
        Action.CreateDraftPr -> "${prompts.createDraftPrOrigin}\n\n${scoped("${prompts.createDraftPr}\n\n${prompts.upkeep}")}"
        Action.CommitAndPush -> scoped(prompts.commitAndPush)
        Action.ResolveConflicts -> pullRequest?.let { prompts.resolveConflicts.format(it.repository, "#${it.number}", pullRequestUrl) }.orEmpty()
        Action.FixCi -> pullRequest?.let { prompts.fixCi.format(it.repository, "#${it.number}", pullRequestUrl) }.orEmpty()
        Action.ReadyForReview, Action.Merge, Action.AutoDeliver -> ""
    }

    /** Web `withProjectGroupPrScope`: a group conversation publishes every changed member. */
    private fun scoped(prompt: String): String = if (group == null) prompt else "$prompt\n\n$PROJECT_GROUP_SCOPE"

    companion object {
        private fun hasChanges(add: Int, del: Int, files: Int?): Boolean = files?.let { it > 0 } ?: (add + del > 0)

        /**
         * Web `withProjectGroupPrScope` (`packages/shared/src/pr-prompts.ts`), sent untranslated as web
         * does: it instructs the agent rather than reading back to the user.
         */
        val PROJECT_GROUP_SCOPE = listOf(
            "This conversation is a Project group: its directory is not a Git repository, and its member repositories are listed in this conversation.",
            "The request applies to each member repository with changes or unpublished commits.",
        ).joinToString(" ")

        fun of(session: CatalogSession, repository: String, busy: Boolean, canAutoDeliver: Boolean = false): SessionInfoBar {
            session.projectRun?.takeIf { it.members.isNotEmpty() }?.let { run ->
                return SessionInfoBar(
                    "", "", null, session.diffAdded, session.diffRemoved,
                    if (busy) emptyList() else groupActions(session, run, canAutoDeliver), run, files = session.diffFiles,
                )
            }
            // The machine appends associations; the last one for this repository is the current PR, and
            // without one there the conversation's latest PR in any repository
            // (web `resolveSessionPrimaryPullRequest`).
            val pr = session.pullRequests.lastOrNull { repository.isNotEmpty() && it.repository.equals(repository, ignoreCase = true) }
                ?: session.pullRequests.lastOrNull()
            return SessionInfoBar(
                repository, session.branchName.orEmpty(), pr, session.diffAdded, session.diffRemoved,
                actions(session, pr, repository, busy, canAutoDeliver), files = session.diffFiles, links = links(session, pr),
            )
        }

        fun links(session: CatalogSession, primary: CatalogPullRequest?): List<LinkItem> {
            fun item(pr: CatalogPullRequest) = LinkItem(
                pr.url ?: "https://github.com/${pr.repository}/pull/${pr.number}", pr.repository, pr.number, pr, primary = pr == primary,
            )
            val others = session.pullRequests.filter { it != primary }.asReversed().map(::item)
            val pending = session.pullRequestLinks.map { LinkItem(it.url, it.repository, it.number, reason = it.reason) }
            return listOfNotNull(primary?.let(::item)) + others + pending
        }

        /**
         * Web keeps Create PR and Commit & Push conversation-wide for a group; PR-bound actions
         * (merge, ready, CI, conflicts) belong to one member's PR and live on that PR's panel.
         */
        fun groupActions(session: CatalogSession, run: CatalogProjectRun, canAutoDeliver: Boolean = false): List<Action> {
            val unpublished = session.workspaceDirty || session.workspaceUnpushed || run.members.any { it.dirty || it.unpushed }
            val reported = run.members.any { it.diffAdded != null || it.dirty || it.unpushed }
            // A changed repository without an open PR still needs one. Members used in place have no PR.
            val needsPullRequest = if (reported) {
                run.members.any { member ->
                    val open = member.pullRequest?.status.let { it == "open" || it == "draft" }
                    val changed = hasChanges(member.diffAdded ?: 0, member.diffRemoved ?: 0, member.diffFiles) || member.dirty || member.unpushed
                    !member.inPlace && member.repoFullName != null && changed && !open
                }
            } else {
                run.pullRequests.isEmpty() && (unpublished || hasChanges(session.diffAdded, session.diffRemoved, session.diffFiles))
            }
            val create = if (needsPullRequest) listOf(Action.CreatePr, Action.CreateDraftPr) else emptyList()
            val commit = if (unpublished) listOf(Action.CommitAndPush) else emptyList()
            // Without any PR, creating one leads; once PRs exist, unpublished work outranks the rest.
            val base = if (run.pullRequests.isEmpty()) create + commit else commit + create
            val hasOpenPr = run.pullRequests.any { it.status == "open" || it.status == "draft" }
            return if (canAutoDeliver && (hasOpenPr || needsPullRequest || unpublished)) base + Action.AutoDeliver else base
        }

        fun actions(session: CatalogSession, pr: CatalogPullRequest?, repository: String, busy: Boolean, canAutoDeliver: Boolean = false): List<Action> {
            if (repository.isEmpty() || busy) return emptyList()
            val dirty = session.workspaceDirty
            if (pr == null) {
                // Create PR needs anything to base a PR on, committed or not; Commit & Push needs uncommitted work.
                val changed = dirty || hasChanges(session.diffAdded, session.diffRemoved, session.diffFiles)
                val base = (if (changed) listOf(Action.CreatePr, Action.CreateDraftPr) else emptyList()) +
                    (if (dirty) listOf(Action.CommitAndPush) else emptyList())
                return if (changed && canAutoDeliver) base + Action.AutoDeliver else base
            }
            if (pr.status == "merged" || pr.status == "closed") return emptyList()
            // Unpublished work outranks everything: the PR head is not the author's latest work.
            val actions = mutableListOf<Action>()
            if (dirty || session.workspaceUnpushed) actions += Action.CommitAndPush
            // A draft has no merge gate to clear; readiness is the user's call.
            if (pr.status == "draft") return actions + Action.ReadyForReview
            if (pr.merge == "d") actions += Action.ResolveConflicts
            if (pr.ci == "f" || pr.ci == "e") actions += Action.FixCi
            // Web `resolveSessionInfoBarGitHubActionIds`: Merge whenever GitHub would accept it, clean
            // or unstable (checks running or failing but not required). A demoted merge stays in the menu.
            if (pr.merge == "c" || pr.merge == "u") actions += Action.Merge
            if (canAutoDeliver) actions += Action.AutoDeliver
            return actions
        }
    }
}
