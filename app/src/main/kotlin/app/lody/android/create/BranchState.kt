package app.lody.android.create

import org.json.JSONObject

/**
 * One page of branch choices. GitHub pages by [nextPage]; a local project pages by [nextCursor].
 * Local Git selectors stay opaque (`lody:branch:…`); [pinned] and [current] lead the list.
 */
data class BranchPage(
    val names: List<String>,
    val defaultBranch: String? = null,
    val nextPage: Int? = null,
    /** A local project's next-page token from `local-project/list-branches`. */
    val nextCursor: String? = null,
    val pinned: List<String> = emptyList(),
    val current: String? = null,
    /** False for a folder that is not a Git repository: it has no branch to choose. */
    val git: Boolean = true,
) {
    val hasMore: Boolean get() = nextPage != null || nextCursor != null
    /** Display order: pinned and the current branch first, then the page (web's ordering). */
    val ordered: List<String> get() = (pinned + listOfNotNull(current) + names).distinct()
    /** Web `resolveLocalProjectBranchSelection`: default, main/master, current, then the first. */
    val initialSelection: String
        get() {
            val available = ordered
            defaultBranch?.takeIf { it in available }?.let { return it }
            listOf("main", "lody:branch:local:main", "master", "lody:branch:local:master")
                .firstOrNull { it in available }?.let { return it }
            current?.takeIf { it in available }?.let { return it }
            return available.firstOrNull().orEmpty()
        }
}

data class BranchCache(val page: BranchPage, val selected: String = "")

data class BranchState(val page: BranchPage? = null, val selected: String = "") {
    // A sleeping cloud machine cannot list branches until the first message wakes it.
    // Omitting the local base branch lets the daemon use the checkout's HEAD.
    fun canStartLocalWorktree(listingSupported: Boolean, sleepingCloud: Boolean): Boolean =
        !listingSupported || (page == null && sleepingCloud) ||
            page?.let { !it.git || choices.isEmpty() || selected.isNotBlank() } == true

    /** The page in display order, keeping a restored selection that came from a later page. */
    val choices: List<String>
        get() {
            val ordered = page?.ordered.orEmpty()
            return if (selected.isEmpty() || selected in ordered) ordered else ordered + selected
        }

    fun restore(cache: BranchCache?): BranchState {
        if (cache == null || page != null) return this
        return accept(cache.page, 1).let { restored ->
            // A partial list may not contain a selection made on a later page (web keeps it too).
            if (selected.isEmpty() && cache.selected.isNotEmpty() &&
                (cache.selected in cache.page.ordered || cache.page.hasMore)
            ) restored.copy(selected = cache.selected) else restored
        }
    }

    fun select(name: String) = if (name in choices) copy(selected = name) else this

    fun accept(value: BranchPage, number: Int): BranchState {
        val merged = if (number == 1 || page == null) value else value.copy(
            names = (page.names + value.names).distinct(),
            defaultBranch = value.defaultBranch ?: page.defaultBranch,
            pinned = (page.pinned + value.pinned).distinct(),
            current = value.current ?: page.current,
        )
        // A complete list no longer offering the selection means the branch is gone: fall back.
        val kept = selected.takeIf { it.isNotEmpty() && (merged.hasMore || it in merged.ordered) }
        return copy(page = merged, selected = kept ?: merged.initialSelection)
    }
}

/** Parses the bridge's `localProjectBranches` page; malformed rows are dropped, never trusted. */
object BranchJson {
    private const val LIMIT = 1000
    private const val MAX_SELECTOR = 4096

    fun page(json: JSONObject): BranchPage {
        if (json.opt("git") == false) return BranchPage(emptyList(), git = false)
        fun selectors(key: String) = json.optJSONArray(key)?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                (array.opt(index) as? String)?.takeIf { it.isNotBlank() && it.length <= MAX_SELECTOR }
            }.distinct().take(LIMIT)
        }.orEmpty()
        fun text(key: String) = (json.opt(key) as? String)?.takeIf { it.isNotBlank() && it.length <= MAX_SELECTOR }
        return BranchPage(
            names = selectors("names"),
            defaultBranch = text("defaultBranch"),
            nextCursor = text("nextCursor"),
            pinned = selectors("pinned"),
            current = text("current"),
        )
    }
}
