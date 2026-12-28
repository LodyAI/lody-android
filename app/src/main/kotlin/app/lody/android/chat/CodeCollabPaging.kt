package app.lody.android.chat

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.lody.android.R
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.CodeCollabCoverage
import app.lody.android.runtime.FileDiff
import app.lody.android.runtime.RuntimeErrorCategory
import app.lody.android.runtime.RuntimeException as LodyRuntimeException
import app.lody.android.runtime.rust.MobileClientException

/** Inline error state for a paged "Load more" operation. */
internal sealed interface LoadMoreError {
    /** The server snapshot/cursor changed or a cross-generation/duplicate page was detected; must reload from page 1. */
    data object Stale : LoadMoreError

    /** Access was denied or revoked; already-loaded items/content must be cleared and never retried. */
    data object PermissionDenied : LoadMoreError

    /** Loading the next page failed; when [retryable] is true the same cursor can be retried. */
    data class Failed(@StringRes val message: Int, val retryable: Boolean) : LoadMoreError
}

private val staleCodeCollabReasons = setOf(
    "stale",
    "context_mismatch",
    "handle_expired",
    "invalid_cursor",
    "cursor_expired",
)

private val permissionDeniedReasons = setOf(
    "permission_denied",
    "forbidden",
    "unauthorized",
)

private val sessionArchivedReasons = setOf(
    "session_archived",
)

private val trailingCodeTokenRegex = Regex("""([A-Za-z0-9_]+)\s*$""")

private fun extractErrorTokens(error: Throwable): List<String> = buildList {
    fun addTokens(raw: String?) {
        if (raw.isNullOrBlank()) return
        val trimmed = raw.trim()
        add(trimmed.lowercase())
        val afterColon = trimmed.substringAfterLast(':').trim()
        if (afterColon.isNotEmpty() && afterColon != trimmed) {
            add(afterColon.lowercase())
        }
        trailingCodeTokenRegex.find(trimmed)?.groupValues?.getOrNull(1)?.let { token ->
            add(token.lowercase())
        }
    }
    var current: Throwable? = error
    var depth = 0
    while (current != null && depth < 4) {
        if (current is LodyRuntimeException) addTokens(current.fault.code)
        if (current is MobileClientException) addTokens(current.code)
        addTokens(current.message)
        current = current.cause
        depth += 1
    }
}

internal fun isStaleCodeCollabReason(reason: String?): Boolean =
    reason?.trim()?.lowercase()?.let { it in staleCodeCollabReasons } == true

internal fun isPermissionDeniedCodeCollabReason(reason: String?): Boolean =
    reason?.trim()?.lowercase()?.let { it in permissionDeniedReasons } == true

internal fun isSessionArchivedCodeCollabReason(reason: String?): Boolean =
    reason?.trim()?.lowercase()?.let { it in sessionArchivedReasons } == true

internal fun isStaleCodeCollabFailure(error: Throwable): Boolean =
    extractErrorTokens(error).any { it in staleCodeCollabReasons }

internal fun isPermissionDeniedCodeCollabFailure(error: Throwable): Boolean {
    val fault = (error as? LodyRuntimeException)?.fault
    if (fault?.category == RuntimeErrorCategory.AUTH) return true
    return extractErrorTokens(error).any { it in permissionDeniedReasons }
}

internal fun isSessionArchivedCodeCollabFailure(error: Throwable): Boolean =
    extractErrorTokens(error).any { it in sessionArchivedReasons }

/**
 * Copy contents, Copy patch, and Preview operate on the full file/diff; refuse them whenever
 * either side is missing, a continuation cursor remains, coverage is partial/limited, a load is
 * in flight, or the diff became stale or revoked (including frame-0 `ready` before `activePaged`).
 */
internal fun isCompleteDiffForFullActions(
    diff: FileDiff?,
    loadMoreError: LoadMoreError? = null,
    loadingMore: Boolean = false,
): Boolean {
    if (diff == null || loadingMore) return false
    if (loadMoreError is LoadMoreError.PermissionDenied || loadMoreError is LoadMoreError.Stale) return false
    if (diff.unavailable != null || diff.tooLarge) return false
    if (diff.oldText == null || diff.newText == null) return false
    if (diff.hasMore || diff.isLimited || diff.coverage == CodeCollabCoverage.Partial) return false
    return true
}

private fun isPageTrulyLimited(
    coverage: CodeCollabCoverage?,
    truncated: Boolean,
    nextCursor: String?,
): Boolean = when (coverage) {
    CodeCollabCoverage.Limited -> true
    CodeCollabCoverage.Complete, CodeCollabCoverage.Partial -> false
    null -> truncated && nextCursor == null
}

/**
 * Pure state for a paged Code Collab list (`listDir` or `workspaceChanges`).
 * Fenced by [scopeKey] and [generation] so async responses from a previous session, folder,
 * diff scope, or refresh generation are never mixed into the current list.
 */
internal data class PagedListState<T>(
    val scopeKey: String,
    val generation: Int,
    val items: List<T>,
    val nextCursor: String? = null,
    val seenCursors: Set<String> = emptySet(),
    val coverage: CodeCollabCoverage? = null,
    val truncated: Boolean = false,
    val loadingMore: Boolean = false,
    val loadMoreError: LoadMoreError? = null,
) {
    val hasMore: Boolean
        get() = !nextCursor.isNullOrEmpty() &&
            loadMoreError !is LoadMoreError.Stale &&
            loadMoreError !is LoadMoreError.PermissionDenied
    val isLimited: Boolean
        get() = when (coverage) {
            CodeCollabCoverage.Limited -> true
            CodeCollabCoverage.Complete, CodeCollabCoverage.Partial -> false
            null -> truncated && !hasMore
        }
    val isPartial: Boolean get() = hasMore || isLimited || coverage == CodeCollabCoverage.Partial
}

internal object PagedListReducer {
    fun <T> initial(
        scopeKey: String,
        generation: Int,
        items: List<T>,
        nextCursor: String? = null,
        coverage: CodeCollabCoverage? = null,
        truncated: Boolean = false,
    ): PagedListState<T> {
        val normalizedCursor = nextCursor?.takeIf { it.isNotBlank() }
        val trulyLimited = isPageTrulyLimited(coverage, truncated, normalizedCursor)
        val normalizedCoverage = when {
            coverage == CodeCollabCoverage.Limited -> CodeCollabCoverage.Limited
            coverage == CodeCollabCoverage.Complete -> if (normalizedCursor != null) CodeCollabCoverage.Partial else CodeCollabCoverage.Complete
            coverage == CodeCollabCoverage.Partial -> CodeCollabCoverage.Partial
            normalizedCursor != null -> CodeCollabCoverage.Partial
            else -> null
        }
        return PagedListState(
            scopeKey = scopeKey,
            generation = generation,
            items = items,
            nextCursor = normalizedCursor,
            coverage = normalizedCoverage,
            truncated = trulyLimited && coverage == null,
        )
    }

    fun <T> beginLoadMore(
        state: PagedListState<T>,
        expectedScopeKey: String,
        expectedGeneration: Int,
    ): Pair<PagedListState<T>, String?> {
        if (state.scopeKey != expectedScopeKey || state.generation != expectedGeneration) return state to null
        if (state.loadingMore || !state.hasMore) return state to null
        val cursor = state.nextCursor ?: return state to null
        return state.copy(loadingMore = true, loadMoreError = null) to cursor
    }

    fun <T, K> applyNextPage(
        state: PagedListState<T>,
        expectedScopeKey: String,
        expectedGeneration: Int,
        requestedCursor: String,
        pageItems: List<T>,
        nextCursor: String?,
        coverage: CodeCollabCoverage?,
        truncated: Boolean,
        keySelector: (T) -> K,
        comparator: Comparator<T>? = null,
    ): PagedListState<T> {
        if (state.scopeKey != expectedScopeKey || state.generation != expectedGeneration) return state
        if (!state.loadingMore || state.nextCursor != requestedCursor) return state
        val normalizedNext = nextCursor?.takeIf { it.isNotBlank() }
        if (normalizedNext != null && (normalizedNext == requestedCursor || normalizedNext in state.seenCursors)) {
            return state.copy(
                nextCursor = null,
                loadingMore = false,
                loadMoreError = LoadMoreError.Stale,
            )
        }
        val seenKeys = LinkedHashSet<K>(state.items.size + pageItems.size)
        val merged = ArrayList<T>(state.items.size + pageItems.size)
        for (item in state.items) {
            if (seenKeys.add(keySelector(item))) merged.add(item)
        }
        for (item in pageItems) {
            if (seenKeys.add(keySelector(item))) merged.add(item)
        }
        if (comparator != null) merged.sortWith(comparator)

        // Only true `limited` (explicit `coverage == limited`, or legacy `truncated && nextCursor == null`)
        // is sticky across pages. Compat `truncated == true` alongside `partial + nextCursor` must recover
        // to `complete` once the final page arrives with `coverage == complete` and no cursor.
        val stickyLimited = state.isLimited || isPageTrulyLimited(coverage, truncated, normalizedNext)
        val mergedCoverage = when {
            stickyLimited -> CodeCollabCoverage.Limited
            normalizedNext != null -> CodeCollabCoverage.Partial
            coverage != null -> coverage
            else -> CodeCollabCoverage.Complete
        }
        return state.copy(
            items = merged,
            nextCursor = normalizedNext,
            seenCursors = state.seenCursors + requestedCursor,
            coverage = mergedCoverage,
            truncated = stickyLimited && state.coverage == null && coverage == null,
            loadingMore = false,
            loadMoreError = null,
        )
    }

    fun <T> failLoadMore(
        state: PagedListState<T>,
        expectedScopeKey: String,
        expectedGeneration: Int,
        requestedCursor: String,
        error: LoadMoreError,
    ): PagedListState<T> {
        if (state.scopeKey != expectedScopeKey || state.generation != expectedGeneration) return state
        if (!state.loadingMore || state.nextCursor != requestedCursor) return state
        if (error is LoadMoreError.PermissionDenied) {
            return state.copy(
                items = emptyList(),
                nextCursor = null,
                loadingMore = false,
                loadMoreError = LoadMoreError.PermissionDenied,
            )
        }
        val keepCursor = error is LoadMoreError.Failed && error.retryable
        return state.copy(
            nextCursor = if (keepCursor) state.nextCursor else null,
            loadingMore = false,
            loadMoreError = error,
        )
    }
}

/**
 * Pure state for a windowed Code Collab diff (`fileDiff` or `turnDiff`).
 * Appends subsequent UTF-8 windows in order and rejects cross-generation, path/base mismatch,
 * or duplicate-cursor mixing.
 */
internal data class PagedDiffState(
    val scopeKey: String,
    val generation: Int,
    val diff: FileDiff,
    val seenCursors: Set<String> = emptySet(),
    val loadingMore: Boolean = false,
    val loadMoreError: LoadMoreError? = null,
) {
    val hasMore: Boolean
        get() = diff.hasMore &&
            loadMoreError !is LoadMoreError.Stale &&
            loadMoreError !is LoadMoreError.PermissionDenied
    val isLimited: Boolean get() = diff.isLimited
    val isPartial: Boolean get() = hasMore || isLimited || diff.coverage == CodeCollabCoverage.Partial
}

internal object PagedDiffReducer {
    fun initial(
        scopeKey: String,
        generation: Int,
        diff: FileDiff,
    ): PagedDiffState {
        val normalizedCursor = diff.nextCursor?.takeIf { it.isNotBlank() }
        val trulyLimited = isPageTrulyLimited(diff.coverage, diff.truncated, normalizedCursor)
        val normalizedCoverage = when {
            diff.coverage == CodeCollabCoverage.Limited -> CodeCollabCoverage.Limited
            diff.coverage == CodeCollabCoverage.Complete -> if (normalizedCursor != null) CodeCollabCoverage.Partial else CodeCollabCoverage.Complete
            diff.coverage == CodeCollabCoverage.Partial -> CodeCollabCoverage.Partial
            normalizedCursor != null -> CodeCollabCoverage.Partial
            else -> null
        }
        return PagedDiffState(
            scopeKey = scopeKey,
            generation = generation,
            diff = diff.copy(
                nextCursor = normalizedCursor,
                coverage = normalizedCoverage,
                truncated = trulyLimited && diff.coverage == null,
            ),
        )
    }

    fun beginLoadMore(
        state: PagedDiffState,
        expectedScopeKey: String,
        expectedGeneration: Int,
    ): Pair<PagedDiffState, String?> {
        if (state.scopeKey != expectedScopeKey || state.generation != expectedGeneration) return state to null
        if (state.loadingMore || !state.hasMore) return state to null
        val cursor = state.diff.nextCursor ?: return state to null
        return state.copy(loadingMore = true, loadMoreError = null) to cursor
    }

    fun applyNextWindow(
        state: PagedDiffState,
        expectedScopeKey: String,
        expectedGeneration: Int,
        requestedCursor: String,
        nextWindow: FileDiff,
    ): PagedDiffState {
        if (state.scopeKey != expectedScopeKey || state.generation != expectedGeneration) return state
        if (!state.loadingMore || state.diff.nextCursor != requestedCursor) return state

        val unavailable = nextWindow.unavailable
        if (unavailable != null) {
            if (isPermissionDeniedCodeCollabReason(unavailable)) {
                return failLoadMore(state, expectedScopeKey, expectedGeneration, requestedCursor, LoadMoreError.PermissionDenied)
            }
            if (isStaleCodeCollabReason(unavailable)) {
                return state.copy(
                    diff = state.diff.copy(nextCursor = null),
                    loadingMore = false,
                    loadMoreError = LoadMoreError.Stale,
                )
            }
            val retryable = diffUnavailableRetryable(unavailable)
            return state.copy(
                diff = if (retryable) state.diff else state.diff.copy(nextCursor = null),
                loadingMore = false,
                loadMoreError = LoadMoreError.Failed(diffUnavailableMessage(unavailable), retryable = retryable),
            )
        }

        val pathMismatch = nextWindow.path.isNotEmpty() && state.diff.path.isNotEmpty() && nextWindow.path != state.diff.path
        val baseMismatch = state.diff.base != null && nextWindow.base != null && nextWindow.base != state.diff.base
        val normalizedNext = nextWindow.nextCursor?.takeIf { it.isNotBlank() }
        val cursorLoop = normalizedNext != null && (normalizedNext == requestedCursor || normalizedNext in state.seenCursors)
        if (pathMismatch || baseMismatch || cursorLoop) {
            return state.copy(
                diff = state.diff.copy(nextCursor = null),
                loadingMore = false,
                loadMoreError = LoadMoreError.Stale,
            )
        }

        if (nextWindow.tooLarge || nextWindow.oldText == null || nextWindow.newText == null) {
            return state.copy(
                diff = state.diff.copy(
                    nextCursor = null,
                    coverage = CodeCollabCoverage.Limited,
                    truncated = true,
                ),
                loadingMore = false,
                loadMoreError = LoadMoreError.Failed(
                    message = if (nextWindow.tooLarge) R.string.chat_diff_too_large else R.string.code_collab_diff_load_more_failed,
                    retryable = false,
                ),
            )
        }

        val stickyLimited = state.isLimited || isPageTrulyLimited(nextWindow.coverage, nextWindow.truncated, normalizedNext)
        val mergedCoverage = when {
            stickyLimited -> CodeCollabCoverage.Limited
            normalizedNext != null -> CodeCollabCoverage.Partial
            nextWindow.coverage != null -> nextWindow.coverage
            else -> CodeCollabCoverage.Complete
        }

        val mergedDiff = state.diff.copy(
            oldText = (state.diff.oldText ?: "") + nextWindow.oldText,
            newText = (state.diff.newText ?: "") + nextWindow.newText,
            added = nextWindow.added ?: state.diff.added,
            removed = nextWindow.removed ?: state.diff.removed,
            base = state.diff.base ?: nextWindow.base,
            nextCursor = normalizedNext,
            coverage = mergedCoverage,
            truncated = stickyLimited && state.diff.coverage == null && nextWindow.coverage == null,
        )
        return state.copy(
            diff = mergedDiff,
            seenCursors = state.seenCursors + requestedCursor,
            loadingMore = false,
            loadMoreError = null,
        )
    }

    fun failLoadMore(
        state: PagedDiffState,
        expectedScopeKey: String,
        expectedGeneration: Int,
        requestedCursor: String,
        error: LoadMoreError,
    ): PagedDiffState {
        if (state.scopeKey != expectedScopeKey || state.generation != expectedGeneration) return state
        if (!state.loadingMore || state.diff.nextCursor != requestedCursor) return state
        if (error is LoadMoreError.PermissionDenied) {
            return state.copy(
                diff = state.diff.copy(
                    oldText = null,
                    newText = null,
                    added = null,
                    removed = null,
                    unavailable = "permission_denied",
                    nextCursor = null,
                ),
                loadingMore = false,
                loadMoreError = LoadMoreError.PermissionDenied,
            )
        }
        val keepCursor = error is LoadMoreError.Failed && error.retryable
        return state.copy(
            diff = if (keepCursor) state.diff else state.diff.copy(nextCursor = null),
            loadingMore = false,
            loadMoreError = error,
        )
    }
}

/**
 * Shared footer for paged Code Collab lists and diffs: shows explicit "Load more", inline error
 * with "Retry", stale/cross-generation notice with "Reload", and partial/truncated captions.
 */
@Composable
internal fun CodeCollabPagingFooter(
    hasMore: Boolean,
    loadingMore: Boolean,
    loadMoreError: LoadMoreError?,
    @StringRes statusCaption: Int?,
    @StringRes staleMessage: Int,
    onLoadMore: () -> Unit,
    onReload: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!hasMore && !loadingMore && loadMoreError == null && statusCaption == null) return
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = TranscriptMargin, vertical = LodySpacing.md),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        if (statusCaption != null) {
            Text(
                text = stringResource(statusCaption),
                style = type.caption,
                color = colors.textTertiary,
            )
        }
        when (loadMoreError) {
            LoadMoreError.Stale -> {
                Text(
                    text = stringResource(staleMessage),
                    style = type.caption,
                    color = colors.textSecondary,
                )
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.code_collab_reload),
                    onClick = onReload,
                )
            }
            LoadMoreError.PermissionDenied -> {
                Text(
                    text = stringResource(R.string.chat_diff_permission_denied),
                    style = type.caption,
                    color = colors.textSecondary,
                )
            }
            is LoadMoreError.Failed -> {
                Text(
                    text = stringResource(loadMoreError.message),
                    style = type.caption,
                    color = colors.textSecondary,
                )
                if (loadMoreError.retryable && hasMore) {
                    LodyGlassCapsuleButton(
                        text = stringResource(R.string.code_collab_retry),
                        loading = loadingMore,
                        onClick = onLoadMore,
                    )
                }
            }
            null -> if (hasMore || loadingMore) {
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.code_collab_load_more),
                    loading = loadingMore,
                    onClick = onLoadMore,
                )
            }
        }
    }
}
