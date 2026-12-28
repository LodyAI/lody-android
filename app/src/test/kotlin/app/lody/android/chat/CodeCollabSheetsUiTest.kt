package app.lody.android.chat

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.CodeCollabCoverage
import app.lody.android.runtime.CodeCollabPaging
import app.lody.android.runtime.DirectoryEntry
import app.lody.android.runtime.DirectoryListing
import app.lody.android.runtime.FileChange
import app.lody.android.runtime.FileContent
import app.lody.android.runtime.FileDiff
import app.lody.android.runtime.RuntimeErrorCategory
import app.lody.android.runtime.RuntimeException as LodyRuntimeException
import app.lody.android.runtime.RuntimeFault
import app.lody.android.runtime.WorkspaceChange
import app.lody.android.runtime.WorkspaceChanges
import app.lody.android.runtime.rust.MobileClientException
import app.lody.android.runtime.rust.mapRustClientException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class CodeCollabSheetsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun projectFilesSheetLoadsFirstPageOnDemandAndSupportsExplicitLoadMoreAndRetry() {
        val requests = mutableListOf<Triple<String, String?, Int?>>()
        var failSecondPageOnce = true

        compose.setContent {
            LodyTheme {
                ProjectFilesSheet(
                    listDir = { path, cursor, limit ->
                        requests += Triple(path, cursor, limit)
                        when (cursor) {
                            null -> DirectoryListing(
                                entries = listOf(DirectoryEntry("first.kt", false)),
                                truncated = false,
                                nextCursor = "c1",
                                coverage = CodeCollabCoverage.Partial,
                            )
                            "c1" -> {
                                if (failSecondPageOnce) {
                                    failSecondPageOnce = false
                                    throw LodyRuntimeException(RuntimeFault("timeout", RuntimeErrorCategory.NETWORK))
                                }
                                DirectoryListing(
                                    entries = listOf(DirectoryEntry("second.kt", false)),
                                    truncated = false,
                                    nextCursor = null,
                                    coverage = CodeCollabCoverage.Complete,
                                )
                            }
                            else -> error("unexpected cursor: $cursor")
                        }
                    },
                    readFile = { FileContent.Failed(it, "unused") },
                    imageCachePrefix = "test-session",
                    openExternal = {},
                    onDismiss = {},
                    sessionKey = "acc:ws:s1",
                )
            }
        }

        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("first.kt")).fetchSemanticsNodes().isNotEmpty()
        }
        // Only the first page was requested on open (no auto-exhaustion).
        assertEquals(listOf(Triple("", null, CodeCollabPaging.DEFAULT_LIMIT)), requests)
        compose.onNodeWithText("Load more").assertIsDisplayed().performClick()

        // Retryable failure preserves already-loaded items and shows Retry.
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("Retry")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("first.kt").assertIsDisplayed()
        compose.onNodeWithText("Retry").performClick()

        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("second.kt")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("first.kt").assertIsDisplayed()
        compose.onNodeWithText("second.kt").assertIsDisplayed()
        assertEquals(3, requests.size)
        assertEquals("c1", requests[1].second)
        assertEquals("c1", requests[2].second)
    }

    @Test
    fun workspaceChangesSheetLoadsDiffOnDemandAndAppendsDiffWindows() {
        val changeRequests = mutableListOf<Pair<String?, Int?>>()
        val diffRequests = mutableListOf<Pair<String, String?>>()

        compose.setContent {
            LodyTheme {
                WorkspaceChangesSheet(
                    loadChanges = { cursor, limit ->
                        changeRequests += cursor to limit
                        when (cursor) {
                            null -> WorkspaceChanges.Ready(
                                files = listOf(WorkspaceChange("src/App.kt", added = 1, removed = 1)),
                                nextCursor = "wc1",
                                coverage = CodeCollabCoverage.Partial,
                            )
                            "wc1" -> WorkspaceChanges.Ready(
                                files = listOf(WorkspaceChange("src/More.kt", added = 2, removed = 0)),
                                nextCursor = null,
                                coverage = CodeCollabCoverage.Complete,
                            )
                            else -> error("unexpected cursor: $cursor")
                        }
                    },
                    loadDiff = { path, cursor ->
                        diffRequests += path to cursor
                        when (cursor) {
                            null -> FileDiff(
                                path = path,
                                oldText = "unchanged\n",
                                newText = "unchanged\n",
                                base = "current",
                                nextCursor = "d1",
                                coverage = CodeCollabCoverage.Partial,
                            )
                            "d1" -> FileDiff(
                                path = path,
                                oldText = "old-2\n",
                                newText = "new-2\n",
                                base = "current",
                                nextCursor = null,
                                coverage = CodeCollabCoverage.Complete,
                            )
                            else -> error("unexpected diff cursor: $cursor")
                        }
                    },
                    onDismiss = {},
                    sessionKey = "acc:ws:s1",
                )
            }
        }

        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("App.kt")).fetchSemanticsNodes().isNotEmpty()
        }
        // Diff body is never fetched until user opens a file.
        assertEquals(0, diffRequests.size)
        assertEquals(listOf<Pair<String?, Int?>>(null to CodeCollabPaging.DEFAULT_LIMIT), changeRequests)

        compose.onNodeWithText("Load more").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("More.kt")).fetchSemanticsNodes().isNotEmpty()
        }

        // Open file diff on demand.
        compose.onNodeWithText("App.kt").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("Showing the loaded part of this diff."))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("No line changes.").assertDoesNotExist()
        assertEquals(listOf("src/App.kt" to null), diffRequests)

        // Explicitly load next diff window.
        compose.onNodeWithText("Load more").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("new-2")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("old-2").assertIsDisplayed()
        compose.onNodeWithText("unchanged").assertIsDisplayed()
        compose.onNodeWithText("Load more").assertDoesNotExist()
        assertEquals(listOf("src/App.kt" to null, "src/App.kt" to "d1"), diffRequests)
    }

    @Test
    fun completeDiffWithIdenticalContentsShowsNoLineChanges() {
        compose.setContent {
            LodyTheme {
                FilesSheet(
                    entryId = "turn",
                    files = listOf(FileChange("src/Unchanged.kt", 0, 0)),
                    loadDiff = { _, path, cursor ->
                        check(cursor == null)
                        FileDiff(
                            path = path,
                            oldText = "same content\n",
                            newText = "same content\n",
                            added = 0,
                            removed = 0,
                            coverage = CodeCollabCoverage.Complete,
                        )
                    },
                    onDismiss = {},
                )
            }
        }

        compose.onNodeWithText("Unchanged.kt").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("No line changes."))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("No line changes.").assertIsDisplayed()
        compose.onNodeWithText("Load more").assertDoesNotExist()
    }

    @Test
    fun switchingSessionFencesStaleInFlightDirectoryPage() {
        var sessionKey by mutableStateOf("acc:ws:s1")
        val s1Page2 = CompletableDeferred<DirectoryListing>()

        compose.setContent {
            LodyTheme {
                ProjectFilesSheet(
                    listDir = { _, cursor, _ ->
                        when {
                            sessionKey == "acc:ws:s1" && cursor == null -> DirectoryListing(
                                entries = listOf(DirectoryEntry("s1-first.kt", false)),
                                truncated = false,
                                nextCursor = "s1-c1",
                                coverage = CodeCollabCoverage.Partial,
                            )
                            sessionKey == "acc:ws:s1" && cursor == "s1-c1" -> s1Page2.await()
                            else -> DirectoryListing(
                                entries = listOf(DirectoryEntry("s2-only.kt", false)),
                                truncated = false,
                                nextCursor = null,
                                coverage = CodeCollabCoverage.Complete,
                            )
                        }
                    },
                    readFile = { FileContent.Failed(it, "unused") },
                    imageCachePrefix = sessionKey,
                    openExternal = {},
                    onDismiss = {},
                    sessionKey = sessionKey,
                )
            }
        }

        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("s1-first.kt")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Load more").performClick()
        compose.mainClock.advanceTimeByFrame()

        // Switch session while s1's page 2 is still in flight, then complete s1's deferred.
        sessionKey = "acc:ws:s2"
        compose.mainClock.advanceTimeByFrame()
        s1Page2.complete(
            DirectoryListing(
                entries = listOf(DirectoryEntry("s1-leaked.kt", false)),
                truncated = false,
                nextCursor = null,
                coverage = CodeCollabCoverage.Complete,
            ),
        )
        compose.mainClock.autoAdvance = true

        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("s2-only.kt")).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(
            0,
            compose.onAllNodes(androidx.compose.ui.test.hasText("s1-leaked.kt")).fetchSemanticsNodes().size,
        )
    }

    @Test
    fun permissionRevocationOnLoadMoreClearsLoadedDirectoryRowsWithoutRetry() {
        compose.setContent {
            LodyTheme {
                ProjectFilesSheet(
                    listDir = { _, cursor, _ ->
                        when (cursor) {
                            null -> DirectoryListing(
                                entries = listOf(DirectoryEntry("private.kt", false)),
                                truncated = true,
                                nextCursor = "c1",
                                coverage = CodeCollabCoverage.Partial,
                            )
                            else -> throw mapRustClientException(
                                MobileClientException("internal", "rpc failed: permission_denied"),
                            )
                        }
                    },
                    readFile = { FileContent.Failed(it, "unused") },
                    imageCachePrefix = "revoked-session",
                    openExternal = {},
                    onDismiss = {},
                    sessionKey = "acc:ws:revoked",
                )
            }
        }

        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("private.kt")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Load more").performClick()

        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("private.kt")).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(
            0,
            compose.onAllNodes(androidx.compose.ui.test.hasText("Retry")).fetchSemanticsNodes().size,
        )
    }

    @Test
    fun diffMoreMenuDisablesCopyAndPreviewUntilCompleteAndDisablesAgainOnStale() {
        compose.setContent {
            LodyTheme {
                WorkspaceChangesSheet(
                    loadChanges = { _, _ ->
                        WorkspaceChanges.Ready(
                            files = listOf(WorkspaceChange("src/Part.kt", added = 1, removed = 1)),
                            nextCursor = null,
                            coverage = CodeCollabCoverage.Complete,
                        )
                    },
                    loadDiff = { path, cursor ->
                        when (cursor) {
                            null -> FileDiff(
                                path = path,
                                oldText = "old-1\n",
                                newText = "new-1\n",
                                base = "current",
                                nextCursor = "d1",
                                coverage = CodeCollabCoverage.Partial,
                                truncated = true,
                            )
                            "d1" -> FileDiff(
                                path = path,
                                oldText = "old-2\n",
                                newText = "new-2\n",
                                base = "current",
                                nextCursor = null,
                                coverage = CodeCollabCoverage.Complete,
                                truncated = false,
                            )
                            else -> error("unexpected cursor: $cursor")
                        }
                    },
                    onDismiss = {},
                    sessionKey = "acc:ws:diff-menu",
                )
            }
        }

        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("Part.kt")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Part.kt").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("new-1")).fetchSemanticsNodes().isNotEmpty()
        }

        // While partial, Copy Contents / Copy Patch / Preview file must be disabled.
        compose.onNodeWithContentDescription("More diff actions").performClick()
        compose.onNodeWithText("Copy Contents").assertIsNotEnabled()
        compose.onNodeWithText("Copy Patch").assertIsNotEnabled()
        compose.onNodeWithText("Preview file").assertIsNotEnabled()
        // Dismiss menu by clicking Copy File Name (enabled).
        compose.onNodeWithText("Copy File Name").assertIsEnabled().performClick()

        // Load remaining window so diff becomes complete.
        compose.onNodeWithText("Load more").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("new-2")).fetchSemanticsNodes().isNotEmpty()
        }

        // Once complete, Copy Contents / Copy Patch / Preview file become enabled.
        compose.onNodeWithContentDescription("More diff actions").performClick()
        compose.onNodeWithText("Copy Contents").assertIsEnabled()
        compose.onNodeWithText("Copy Patch").assertIsEnabled()
        compose.onNodeWithText("Preview file").assertIsEnabled()
    }
}
