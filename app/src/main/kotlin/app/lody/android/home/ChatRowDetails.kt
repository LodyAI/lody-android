package app.lody.android.home

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import app.lody.android.R
import app.lody.android.designsystem.LodyIcons

/** What a chat row's second line shows; iOS counterpart: `ChatRowDetails`. None selected leaves the title line alone. */
enum class ChatRowDetail(val key: String, @StringRes val label: Int) {
    Project("project", R.string.home_view_project),
    PullRequest("pullRequest", R.string.home_view_pull_request),
    Branch("branch", R.string.home_view_branch);

    val icon: ImageVector
        get() = when (this) {
            Project -> LodyIcons.Folder
            PullRequest -> LodyIcons.PullRequest
            Branch -> LodyIcons.Branch
        }
}

/** Display preferences, so they live in plain SharedPreferences (no account data). */
object HomeGroupings {
    private const val FILE = "home"
    private const val KEY = "chatGrouping"
    private const val SCOPE_PREFIX = "chatScope:"

    fun scopeKey(userId: String?, workspaceId: String?): String? {
        val ws = workspaceId?.takeIf { it.isNotBlank() } ?: return null
        val uid = userId?.takeIf { it.isNotBlank() }
        return if (uid != null) "$uid:$ws" else ws
    }

    /**
     * Per-workspace task scope. Defaults to Team tasks so joining any new workspace shows all
     * team tasks until narrowed in that workspace.
     */
    fun loadScope(context: Context, workspaceKey: String?): HomeScope {
        val key = workspaceKey?.takeIf { it.isNotBlank() } ?: return HomeScope.Team
        val stored = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(SCOPE_PREFIX + key, null)
        return HomeScope.entries.firstOrNull { it.key == stored } ?: HomeScope.Team
    }

    fun saveScope(context: Context, workspaceKey: String?, scope: HomeScope) {
        val key = workspaceKey?.takeIf { it.isNotBlank() } ?: return
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(SCOPE_PREFIX + key, scope.key).apply()
    }

    /** Defaults to status, so what needs the person leads. */
    fun load(context: Context): HomeGrouping {
        val stored = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null)
        return HomeGrouping.entries.firstOrNull { it.key == stored } ?: HomeGrouping.Status
    }

    fun save(context: Context, grouping: HomeGrouping) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, grouping.key).apply()
    }
}

/** Openers whose nested chats are hidden; default unfolded, as on web. */
object FoldedOpeners {
    private const val FILE = "home"
    private const val KEY = "foldedOpeners"

    fun load(context: Context): Set<String> =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getStringSet(KEY, null)?.toSet().orEmpty()

    fun save(context: Context, ids: Set<String>) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putStringSet(KEY, ids).apply()
    }
}

/** Home group labels the person collapsed, by section id; archived buckets are prefixed. iOS: `ChatGroupFolds`. */
object CollapsedGroups {
    private const val FILE = "home"
    private const val KEY = "collapsedGroups"

    fun load(context: Context): Set<String> =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getStringSet(KEY, null)?.toSet().orEmpty()

    fun save(context: Context, ids: Set<String>) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putStringSet(KEY, ids).apply()
    }
}

object ChatRowDetails {
    private const val FILE = "home"
    private const val KEY = "chatRowDetails"
    /** Rows start on one line; the second line appears only when someone opts into project / branch. */
    val defaults = setOf(ChatRowDetail.PullRequest)

    fun load(context: Context): Set<ChatRowDetail> {
        val stored = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getStringSet(KEY, null) ?: return defaults
        return ChatRowDetail.entries.filterTo(mutableSetOf()) { it.key in stored }
    }

    fun save(context: Context, details: Set<ChatRowDetail>) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putStringSet(KEY, details.mapTo(mutableSetOf()) { it.key }).apply()
    }
}
