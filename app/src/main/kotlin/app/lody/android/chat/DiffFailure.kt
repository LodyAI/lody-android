package app.lody.android.chat

import androidx.annotation.StringRes
import app.lody.android.R

private data class UnavailableSpec(@StringRes val message: Int, val retryable: Boolean)

private val diffUnavailableSpecs = mapOf(
    "not_changed" to UnavailableSpec(R.string.chat_diff_not_changed, retryable = false),
    "base_unavailable" to UnavailableSpec(R.string.chat_diff_no_base, retryable = false),
    "transient_io" to UnavailableSpec(R.string.chat_diff_read_failed, retryable = true),
    "turn_unavailable" to UnavailableSpec(R.string.chat_diff_turn_unavailable, retryable = true),
    "unsupported_binary" to UnavailableSpec(R.string.chat_diff_binary, retryable = false),
    "not_tracked" to UnavailableSpec(R.string.chat_diff_not_tracked, retryable = false),
    "permission_denied" to UnavailableSpec(R.string.chat_diff_permission_denied, retryable = false),
    "forbidden" to UnavailableSpec(R.string.chat_diff_permission_denied, retryable = false),
    "session_archived" to UnavailableSpec(R.string.chat_error_session_archived, retryable = false),
    "stale" to UnavailableSpec(R.string.chat_diff_stale, retryable = false),
    "context_mismatch" to UnavailableSpec(R.string.chat_diff_stale, retryable = false),
    "handle_expired" to UnavailableSpec(R.string.chat_diff_stale, retryable = false),
    "busy" to UnavailableSpec(R.string.chat_diff_read_failed, retryable = true),
    "budget_too_small" to UnavailableSpec(R.string.chat_diff_too_large, retryable = false),
)

private val workspaceUnavailableSpecs = mapOf(
    "base_unavailable" to UnavailableSpec(R.string.chat_diff_no_base, retryable = false),
    "not_a_git_worktree" to UnavailableSpec(R.string.chat_diff_scope_not_git, retryable = false),
    "no_commits" to UnavailableSpec(R.string.chat_diff_scope_no_commits, retryable = false),
    "permission_denied" to UnavailableSpec(R.string.chat_diff_permission_denied, retryable = false),
    "forbidden" to UnavailableSpec(R.string.chat_diff_permission_denied, retryable = false),
    "session_archived" to UnavailableSpec(R.string.chat_error_session_archived, retryable = false),
    "stale" to UnavailableSpec(R.string.code_collab_list_stale, retryable = false),
    "context_mismatch" to UnavailableSpec(R.string.code_collab_list_stale, retryable = false),
    "busy" to UnavailableSpec(R.string.chat_diff_workspace_unavailable, retryable = true),
)

/**
 * The computer sends an in-band reason for a diff it could not build, and each one means
 * something different to the reader: the file stopped differing, there is no baseline, a read
 * failed, the turn's evidence is not ready, or the file has no tracked version. Only an unknown
 * reason is a connection problem. Mirrors iOS `FileDiffController.reasons`.
 */
@StringRes
internal fun diffUnavailableMessage(reason: String?): Int =
    diffUnavailableSpecs[reason]?.message ?: R.string.chat_diff_unavailable

/** Permanent diff reasons (`not_changed`, `base_unavailable`, `unsupported_binary`, `not_tracked`) never auto-retry. */
internal fun diffUnavailableRetryable(reason: String?): Boolean =
    diffUnavailableSpecs[reason]?.retryable ?: true

/** The list has one actionable reason; everything else is a load/network failure. */
@StringRes
internal fun workspaceUnavailableMessage(reason: String?): Int =
    workspaceUnavailableSpecs[reason]?.message ?: R.string.chat_diff_workspace_unavailable

/** Permanent workspace-list reasons (`base_unavailable`, `not_a_git_worktree`, `no_commits`) never auto-retry. */
internal fun workspaceUnavailableRetryable(reason: String?): Boolean =
    workspaceUnavailableSpecs[reason]?.retryable ?: true

/** One debug-only log line: which session and path failed, and the reason or runtime fault. */
internal fun diffFailureLog(sessionId: String, path: String?, reason: String?, error: Throwable? = null): String = buildString {
    append("session=").append(sessionId)
    path?.let { append(" path=").append(it) }
    reason?.let { append(" reason=").append(it) }
    error?.let { append(" error=").append(it.message ?: it::class.java.simpleName) }
}
