package app.lody.android.chat

import app.lody.android.R
import app.lody.android.runtime.CodeCollabCoverage
import app.lody.android.runtime.DirectoryEntry
import app.lody.android.runtime.FileDiff
import app.lody.android.runtime.RuntimeErrorCategory
import app.lody.android.runtime.RuntimeException as LodyRuntimeException
import app.lody.android.runtime.RuntimeFault
import app.lody.android.runtime.WorkspaceChange
import app.lody.android.runtime.WorkspaceChanges
import app.lody.android.runtime.isRetryableRead
import app.lody.android.runtime.rust.MobileClientException
import app.lody.android.runtime.rust.mapRustClientException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeCollabPagingTest {
    private val dirComparator = compareBy<DirectoryEntry> { !it.directory }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }

    @Test
    fun pagedListLoadsNextPagesDeduplicatesAndKeepsSortedOrder() {
        val initial = PagedListReducer.initial(
            scopeKey = "acc:ws:s1:src",
            generation = 1,
            items = listOf(DirectoryEntry("b.kt", false), DirectoryEntry("z", true)),
            nextCursor = "c1",
            coverage = CodeCollabCoverage.Partial,
            truncated = false,
        )
        assertTrue(initial.hasMore)
        assertTrue(initial.isPartial)
        assertFalse(initial.isLimited)

        val (loading, cursor) = PagedListReducer.beginLoadMore(initial, "acc:ws:s1:src", 1)
        assertEquals("c1", cursor)
        assertTrue(loading.loadingMore)

        // Second click while already loading is ignored.
        val (_, ignoredCursor) = PagedListReducer.beginLoadMore(loading, "acc:ws:s1:src", 1)
        assertNull(ignoredCursor)

        val page2 = PagedListReducer.applyNextPage(
            state = loading,
            expectedScopeKey = "acc:ws:s1:src",
            expectedGeneration = 1,
            requestedCursor = "c1",
            pageItems = listOf(
                DirectoryEntry("a", true),
                DirectoryEntry("b.kt", false), // duplicate across page boundary
                DirectoryEntry("a.kt", false),
            ),
            nextCursor = null,
            coverage = CodeCollabCoverage.Complete,
            truncated = false,
            keySelector = { it.directory to it.name },
            comparator = dirComparator,
        )
        assertFalse(page2.loadingMore)
        assertFalse(page2.hasMore)
        assertEquals(CodeCollabCoverage.Complete, page2.coverage)
        assertEquals(
            listOf(
                DirectoryEntry("a", true),
                DirectoryEntry("z", true),
                DirectoryEntry("a.kt", false),
                DirectoryEntry("b.kt", false),
            ),
            page2.items,
        )
    }

    @Test
    fun pagedListFencesSessionSwitchAndGenerationChanges() {
        val initial = PagedListReducer.initial(
            scopeKey = "acc:ws:s1:src",
            generation = 2,
            items = listOf(DirectoryEntry("one.kt", false)),
            nextCursor = "c1",
            coverage = CodeCollabCoverage.Partial,
            truncated = false,
        )
        val (loading, _) = PagedListReducer.beginLoadMore(initial, "acc:ws:s1:src", 2)

        // Response from another session or older generation must not mutate current state.
        val wrongSession = PagedListReducer.applyNextPage(
            state = loading,
            expectedScopeKey = "acc:ws:s2:src",
            expectedGeneration = 2,
            requestedCursor = "c1",
            pageItems = listOf(DirectoryEntry("leaked.kt", false)),
            nextCursor = "c2",
            coverage = CodeCollabCoverage.Partial,
            truncated = false,
            keySelector = { it.directory to it.name },
        )
        assertEquals(loading, wrongSession)

        val oldGen = PagedListReducer.applyNextPage(
            state = loading,
            expectedScopeKey = "acc:ws:s1:src",
            expectedGeneration = 1,
            requestedCursor = "c1",
            pageItems = listOf(DirectoryEntry("old.kt", false)),
            nextCursor = "c2",
            coverage = CodeCollabCoverage.Partial,
            truncated = false,
            keySelector = { it.directory to it.name },
        )
        assertEquals(loading, oldGen)
    }

    @Test
    fun pagedListRejectsLoopingOrDuplicateCursorAsStaleWithoutDroppingItems() {
        val initial = PagedListReducer.initial(
            scopeKey = "s1:branch",
            generation = 1,
            items = listOf(WorkspaceChange("a.kt", 1, 0)),
            nextCursor = "c1",
            coverage = CodeCollabCoverage.Partial,
            truncated = false,
        )
        val (loading, _) = PagedListReducer.beginLoadMore(initial, "s1:branch", 1)
        val looped = PagedListReducer.applyNextPage(
            state = loading,
            expectedScopeKey = "s1:branch",
            expectedGeneration = 1,
            requestedCursor = "c1",
            pageItems = listOf(WorkspaceChange("b.kt", 2, 1)),
            nextCursor = "c1", // looping cursor
            coverage = CodeCollabCoverage.Partial,
            truncated = false,
            keySelector = { it.path },
        )
        assertEquals(LoadMoreError.Stale, looped.loadMoreError)
        assertNull(looped.nextCursor)
        assertFalse(looped.hasMore)
        assertEquals(listOf(WorkspaceChange("a.kt", 1, 0)), looped.items)
    }

    @Test
    fun pagedListRetryableFailurePreservesItemsAndCursorWhileStaleClearsCursor() {
        val initial = PagedListReducer.initial(
            scopeKey = "s1:branch",
            generation = 1,
            items = listOf(WorkspaceChange("a.kt", 1, 0)),
            nextCursor = "c1",
            coverage = CodeCollabCoverage.Partial,
            truncated = false,
        )
        val (loading, _) = PagedListReducer.beginLoadMore(initial, "s1:branch", 1)
        val failed = PagedListReducer.failLoadMore(
            loading,
            "s1:branch",
            1,
            "c1",
            LoadMoreError.Failed(R.string.code_collab_load_more_failed, retryable = true),
        )
        assertFalse(failed.loadingMore)
        assertTrue(failed.hasMore)
        assertEquals("c1", failed.nextCursor)
        assertEquals(1, failed.items.size)

        // Retry with the same cursor succeeds.
        val (retrying, retryCursor) = PagedListReducer.beginLoadMore(failed, "s1:branch", 1)
        assertEquals("c1", retryCursor)
        val stale = PagedListReducer.failLoadMore(retrying, "s1:branch", 1, "c1", LoadMoreError.Stale)
        assertEquals(LoadMoreError.Stale, stale.loadMoreError)
        assertNull(stale.nextCursor)
        assertFalse(stale.hasMore)
        assertEquals(1, stale.items.size)
    }

    @Test
    fun pagedListLimitedCoverageIsStickyAcrossPages() {
        val initial = PagedListReducer.initial(
            scopeKey = "s1:src",
            generation = 1,
            items = listOf(DirectoryEntry("a.kt", false)),
            nextCursor = "c1",
            coverage = CodeCollabCoverage.Limited,
            truncated = false,
        )
        val (loading, _) = PagedListReducer.beginLoadMore(initial, "s1:src", 1)
        val page2 = PagedListReducer.applyNextPage(
            state = loading,
            expectedScopeKey = "s1:src",
            expectedGeneration = 1,
            requestedCursor = "c1",
            pageItems = listOf(DirectoryEntry("b.kt", false)),
            nextCursor = null,
            coverage = CodeCollabCoverage.Complete,
            truncated = false,
            keySelector = { it.directory to it.name },
        )
        assertEquals(CodeCollabCoverage.Limited, page2.coverage)
        assertTrue(page2.isLimited)
    }

    @Test
    fun pagedDiffAppendsUtf8WindowsInOrderAndRejectsCrossGenerationMixing() {
        val first = FileDiff(
            path = "src/Main.kt",
            oldText = "line1\n",
            newText = "line1-new\n",
            added = 2,
            removed = 2,
            base = "current",
            nextCursor = "w1",
            coverage = CodeCollabCoverage.Partial,
        )
        val initial = PagedDiffReducer.initial("s1:src/Main.kt", 1, first)
        val (loading1, c1) = PagedDiffReducer.beginLoadMore(initial, "s1:src/Main.kt", 1)
        assertEquals("w1", c1)

        val second = FileDiff(
            path = "src/Main.kt",
            oldText = "line2\n",
            newText = "line2-new\n",
            base = "current",
            nextCursor = "w2",
            coverage = CodeCollabCoverage.Partial,
        )
        val afterSecond = PagedDiffReducer.applyNextWindow(loading1, "s1:src/Main.kt", 1, "w1", second)
        assertEquals("line1\nline2\n", afterSecond.diff.oldText)
        assertEquals("line1-new\nline2-new\n", afterSecond.diff.newText)
        assertEquals("w2", afterSecond.diff.nextCursor)
        assertNull(afterSecond.loadMoreError)

        // Base mismatch (cross-generation) must be rejected without corrupting loaded text.
        val (loading2, c2) = PagedDiffReducer.beginLoadMore(afterSecond, "s1:src/Main.kt", 1)
        assertEquals("w2", c2)
        val mismatchedBase = FileDiff(
            path = "src/Main.kt",
            oldText = "wrong\n",
            newText = "wrong\n",
            base = "turn",
            nextCursor = null,
        )
        val rejected = PagedDiffReducer.applyNextWindow(loading2, "s1:src/Main.kt", 1, "w2", mismatchedBase)
        assertEquals(LoadMoreError.Stale, rejected.loadMoreError)
        assertEquals("line1\nline2\n", rejected.diff.oldText)
        assertEquals("line1-new\nline2-new\n", rejected.diff.newText)
        assertNull(rejected.diff.nextCursor)
    }

    @Test
    fun pagedDiffRejectsPathMismatchAndDuplicateCursorAndStaleUnavailable() {
        val first = FileDiff(
            path = "a.kt",
            oldText = "a\n",
            newText = "b\n",
            nextCursor = "w1",
            coverage = CodeCollabCoverage.Partial,
        )
        val initial = PagedDiffReducer.initial("s1:a.kt", 1, first)
        val (loading, _) = PagedDiffReducer.beginLoadMore(initial, "s1:a.kt", 1)

        val wrongPath = PagedDiffReducer.applyNextWindow(
            loading, "s1:a.kt", 1, "w1",
            FileDiff(path = "other.kt", oldText = "x", newText = "y"),
        )
        assertEquals(LoadMoreError.Stale, wrongPath.loadMoreError)
        assertEquals("a\n", wrongPath.diff.oldText)

        val duplicateCursor = PagedDiffReducer.applyNextWindow(
            loading, "s1:a.kt", 1, "w1",
            FileDiff(path = "a.kt", oldText = "x", newText = "y", nextCursor = "w1"),
        )
        assertEquals(LoadMoreError.Stale, duplicateCursor.loadMoreError)
        assertEquals("a\n", duplicateCursor.diff.oldText)

        val staleUnavailable = PagedDiffReducer.applyNextWindow(
            loading, "s1:a.kt", 1, "w1",
            FileDiff(path = "a.kt", oldText = null, newText = null, unavailable = "context_mismatch"),
        )
        assertEquals(LoadMoreError.Stale, staleUnavailable.loadMoreError)
        assertEquals("a\n", staleUnavailable.diff.oldText)
    }

    @Test
    fun uncommittedSummaryOmitsTotalsWhenListIsPartialOrLimited() {
        val complete = WorkspaceChanges.Ready(
            files = listOf(WorkspaceChange("a.kt", added = 3, removed = 1)),
            nextCursor = null,
            coverage = CodeCollabCoverage.Complete,
        )
        assertNotNull(uncommittedSummary(complete).totals)
        assertEquals(3, uncommittedSummary(complete).totals?.added)

        val partial = complete.copy(nextCursor = "c1", coverage = CodeCollabCoverage.Partial)
        assertEquals(1, uncommittedSummary(partial).files)
        assertNull(uncommittedSummary(partial).totals)

        val limited = complete.copy(nextCursor = null, coverage = CodeCollabCoverage.Limited)
        assertEquals(1, uncommittedSummary(limited).files)
        assertNull(uncommittedSummary(limited).totals)
    }

    @Test
    fun failureClassificationDoesNotAutoRetryPermissionDeniedForbiddenSessionArchivedOrStale() {
        assertEquals(R.string.chat_diff_permission_denied, diffUnavailableMessage("permission_denied"))
        assertEquals(R.string.chat_diff_permission_denied, diffUnavailableMessage("forbidden"))
        assertEquals(R.string.chat_error_session_archived, diffUnavailableMessage("session_archived"))
        assertFalse(diffUnavailableRetryable("permission_denied"))
        assertFalse(diffUnavailableRetryable("forbidden"))
        assertFalse(diffUnavailableRetryable("session_archived"))
        assertFalse(diffUnavailableRetryable("stale"))
        assertFalse(diffUnavailableRetryable("context_mismatch"))
        assertFalse(diffUnavailableRetryable("handle_expired"))
        assertFalse(diffUnavailableRetryable("budget_too_small"))
        assertTrue(diffUnavailableRetryable("busy"))

        assertEquals(R.string.chat_diff_permission_denied, workspaceUnavailableMessage("permission_denied"))
        assertEquals(R.string.chat_diff_permission_denied, workspaceUnavailableMessage("forbidden"))
        assertEquals(R.string.chat_error_session_archived, workspaceUnavailableMessage("session_archived"))
        assertFalse(workspaceUnavailableRetryable("permission_denied"))
        assertFalse(workspaceUnavailableRetryable("forbidden"))
        assertFalse(workspaceUnavailableRetryable("session_archived"))
        assertFalse(workspaceUnavailableRetryable("stale"))
        assertTrue(workspaceUnavailableRetryable("busy"))

        val authError = LodyRuntimeException(RuntimeFault("permission_denied", RuntimeErrorCategory.AUTH))
        assertTrue(isPermissionDeniedCodeCollabFailure(authError))
        assertFalse(isSessionArchivedCodeCollabFailure(authError))
        assertFalse(isStaleCodeCollabFailure(authError))

        val forbiddenRuntimeError = LodyRuntimeException(RuntimeFault("runtime_command_failed:forbidden", RuntimeErrorCategory.RUNTIME))
        assertTrue(isPermissionDeniedCodeCollabFailure(forbiddenRuntimeError))
        assertFalse(isSessionArchivedCodeCollabFailure(forbiddenRuntimeError))
        assertFalse(forbiddenRuntimeError.isRetryableRead())
        assertFalse(ProjectFiles.isRetryable(forbiddenRuntimeError))

        val archivedRuntimeError = LodyRuntimeException(RuntimeFault("runtime_command_failed:session_archived", RuntimeErrorCategory.RUNTIME))
        assertTrue(isSessionArchivedCodeCollabReason("session_archived"))
        assertTrue(isSessionArchivedCodeCollabFailure(archivedRuntimeError))
        assertFalse(isPermissionDeniedCodeCollabFailure(archivedRuntimeError))
        assertFalse(archivedRuntimeError.isRetryableRead())
        assertFalse(ProjectFiles.isRetryable(archivedRuntimeError))

        val uniffiArchived = mapRustClientException(
            MobileClientException("internal", "code-collab/v3-query failed: session_archived"),
        )
        assertEquals("session_archived", uniffiArchived.fault.code)
        assertFalse(uniffiArchived.isRetryableRead())
        assertFalse(ProjectFiles.isRetryable(uniffiArchived))
        assertTrue(isSessionArchivedCodeCollabFailure(uniffiArchived))
        assertFalse(isPermissionDeniedCodeCollabFailure(uniffiArchived))

        val staleError = LodyRuntimeException(RuntimeFault("runtime_command_failed:stale", RuntimeErrorCategory.RUNTIME))
        assertTrue(isStaleCodeCollabFailure(staleError))
        assertFalse(staleError.isRetryableRead())
        assertFalse(ProjectFiles.isRetryable(staleError))
    }

    @Test
    fun partialPageWithCompatTruncatedRecoversToCompleteWhenFinalPageArrives() {
        val page1 = PagedListReducer.initial(
            scopeKey = "s1:src",
            generation = 1,
            items = listOf(DirectoryEntry("a.kt", false)),
            nextCursor = "c1",
            coverage = CodeCollabCoverage.Partial,
            truncated = true, // Rust/iOS compat flag for legacy clients
        )
        assertTrue(page1.hasMore)
        assertFalse(page1.isLimited)
        assertEquals(CodeCollabCoverage.Partial, page1.coverage)

        val (loading, cursor) = PagedListReducer.beginLoadMore(page1, "s1:src", 1)
        assertEquals("c1", cursor)
        val page2 = PagedListReducer.applyNextPage(
            state = loading,
            expectedScopeKey = "s1:src",
            expectedGeneration = 1,
            requestedCursor = "c1",
            pageItems = listOf(DirectoryEntry("b.kt", false)),
            nextCursor = null,
            coverage = CodeCollabCoverage.Complete,
            truncated = false,
            keySelector = { it.directory to it.name },
        )
        assertEquals(CodeCollabCoverage.Complete, page2.coverage)
        assertFalse(page2.isLimited)
        assertFalse(page2.isPartial)
        assertFalse(page2.truncated)

        // Same recovery for PagedDiffReducer.
        val diffPage1 = PagedDiffReducer.initial(
            scopeKey = "s1:a.kt",
            generation = 1,
            diff = FileDiff(
                path = "a.kt",
                oldText = "1\n",
                newText = "1x\n",
                nextCursor = "d1",
                coverage = CodeCollabCoverage.Partial,
                truncated = true,
            ),
        )
        assertFalse(diffPage1.isLimited)
        val (diffLoading, d1) = PagedDiffReducer.beginLoadMore(diffPage1, "s1:a.kt", 1)
        assertEquals("d1", d1)
        val diffPage2 = PagedDiffReducer.applyNextWindow(
            state = diffLoading,
            expectedScopeKey = "s1:a.kt",
            expectedGeneration = 1,
            requestedCursor = "d1",
            nextWindow = FileDiff(
                path = "a.kt",
                oldText = "2\n",
                newText = "2x\n",
                nextCursor = null,
                coverage = CodeCollabCoverage.Complete,
                truncated = false,
            ),
        )
        assertEquals(CodeCollabCoverage.Complete, diffPage2.diff.coverage)
        assertFalse(diffPage2.isLimited)
        assertFalse(diffPage2.isPartial)
        assertFalse(diffPage2.diff.truncated)
    }

    @Test
    fun missingCoverageTreatsOnlyTruncatedWithoutNextCursorAsLimited() {
        val legacyFinalTruncated = PagedListReducer.initial(
            scopeKey = "s1:legacy",
            generation = 1,
            items = listOf(DirectoryEntry("a.kt", false)),
            nextCursor = null,
            coverage = null,
            truncated = true,
        )
        assertTrue(legacyFinalTruncated.isLimited)
        assertTrue(legacyFinalTruncated.truncated)

        val compatPagedNoCoverage = PagedListReducer.initial(
            scopeKey = "s1:compat",
            generation = 1,
            items = listOf(DirectoryEntry("a.kt", false)),
            nextCursor = "c1",
            coverage = null,
            truncated = true,
        )
        assertFalse(compatPagedNoCoverage.isLimited)
        val (loading, _) = PagedListReducer.beginLoadMore(compatPagedNoCoverage, "s1:compat", 1)
        val done = PagedListReducer.applyNextPage(
            state = loading,
            expectedScopeKey = "s1:compat",
            expectedGeneration = 1,
            requestedCursor = "c1",
            pageItems = listOf(DirectoryEntry("b.kt", false)),
            nextCursor = null,
            coverage = null,
            truncated = false,
            keySelector = { it.directory to it.name },
        )
        assertFalse(done.isLimited)
        assertFalse(done.isPartial)
        assertEquals(CodeCollabCoverage.Complete, done.coverage)
    }

    @Test
    fun uniffiInternalAndConflictMessagesClassifyStaleAndPermissionDeniedWithoutRetryingOrRetainingPages() {
        val uniffiPermission = mapRustClientException(
            MobileClientException("internal", "code-collab/v3-query failed: permission_denied"),
        )
        assertEquals(RuntimeErrorCategory.AUTH, uniffiPermission.fault.category)
        assertEquals("permission_denied", uniffiPermission.fault.code)
        assertFalse(uniffiPermission.isRetryableRead())
        assertFalse(ProjectFiles.isRetryable(uniffiPermission))
        assertTrue(isPermissionDeniedCodeCollabFailure(uniffiPermission))

        val uniffiStale = mapRustClientException(
            MobileClientException("conflict", "code-collab/v3-diff cursor invalid: stale"),
        )
        assertEquals(RuntimeErrorCategory.CANCELLED, uniffiStale.fault.category)
        assertEquals("stale", uniffiStale.fault.code)
        assertFalse(uniffiStale.isRetryableRead())
        assertFalse(ProjectFiles.isRetryable(uniffiStale))
        assertTrue(isStaleCodeCollabFailure(uniffiStale))

        // Revocation on loadMore must clear previously loaded list items and diff content.
        val listInit = PagedListReducer.initial(
            scopeKey = "s1:src",
            generation = 1,
            items = listOf(DirectoryEntry("secret.kt", false)),
            nextCursor = "c1",
            coverage = CodeCollabCoverage.Partial,
        )
        val (listLoading, _) = PagedListReducer.beginLoadMore(listInit, "s1:src", 1)
        val listRevoked = PagedListReducer.failLoadMore(listLoading, "s1:src", 1, "c1", LoadMoreError.PermissionDenied)
        assertEquals(LoadMoreError.PermissionDenied, listRevoked.loadMoreError)
        assertTrue(listRevoked.items.isEmpty())
        assertNull(listRevoked.nextCursor)
        assertFalse(listRevoked.hasMore)

        val diffInit = PagedDiffReducer.initial(
            scopeKey = "s1:secret.kt",
            generation = 1,
            diff = FileDiff("secret.kt", "old", "new", added = 1, removed = 1, nextCursor = "d1", coverage = CodeCollabCoverage.Partial),
        )
        val (diffLoading, _) = PagedDiffReducer.beginLoadMore(diffInit, "s1:secret.kt", 1)
        val diffRevoked = PagedDiffReducer.failLoadMore(diffLoading, "s1:secret.kt", 1, "d1", LoadMoreError.PermissionDenied)
        assertEquals(LoadMoreError.PermissionDenied, diffRevoked.loadMoreError)
        assertNull(diffRevoked.diff.oldText)
        assertNull(diffRevoked.diff.newText)
        assertNull(diffRevoked.diff.nextCursor)
        assertFalse(diffRevoked.hasMore)
    }

    @Test
    fun fullDiffActionsRequireCompleteUnrevokedNonStaleDiffWithBothSides() {
        val complete = FileDiff("a.kt", "old\n", "new\n", nextCursor = null, coverage = CodeCollabCoverage.Complete)
        assertTrue(isCompleteDiffForFullActions(complete))

        // Frame-0 ready before activePaged: partial or nextCursor must disable full actions.
        val partial = complete.copy(nextCursor = "d1", coverage = CodeCollabCoverage.Partial)
        assertFalse(isCompleteDiffForFullActions(partial, loadMoreError = null, loadingMore = false))

        // Partial coverage without cursor or limited/truncated must disable full actions.
        assertFalse(isCompleteDiffForFullActions(complete.copy(coverage = CodeCollabCoverage.Partial)))
        assertFalse(isCompleteDiffForFullActions(complete.copy(coverage = CodeCollabCoverage.Limited)))
        assertFalse(isCompleteDiffForFullActions(complete.copy(coverage = null, truncated = true)))

        // Missing either side, tooLarge, loadingMore, stale, or revoked must disable full actions.
        assertFalse(isCompleteDiffForFullActions(complete.copy(oldText = null)))
        assertFalse(isCompleteDiffForFullActions(complete.copy(newText = null)))
        assertFalse(isCompleteDiffForFullActions(complete.copy(tooLarge = true)))
        assertFalse(isCompleteDiffForFullActions(complete, loadingMore = true))
        assertFalse(isCompleteDiffForFullActions(complete, loadMoreError = LoadMoreError.Stale))
        assertFalse(isCompleteDiffForFullActions(complete, loadMoreError = LoadMoreError.PermissionDenied))
    }
}
