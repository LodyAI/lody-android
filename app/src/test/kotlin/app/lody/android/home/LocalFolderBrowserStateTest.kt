package app.lody.android.home

import app.lody.android.R
import app.lody.android.runtime.CatalogProject
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocalFolderBrowserStateTest {
    private val scope = RuntimeScope("u1", "ws1")
    private val mac = AddMachine(id = "m1", name = "My Mac", os = "darwin", online = true, supportsCreateDirectory = true, canAdd = true)
    private val teammate = AddMachine(id = "m2", name = "Teammate", os = "linux", online = true, supportsCreateDirectory = false, canAdd = false)

    private class FakeProjectAdding(
        var machinesList: List<AddMachine> = emptyList(),
        var rootsHandler: suspend (String) -> FolderRoots = {
            FolderRoots(platform = "darwin", pathSeparator = "/", homeDir = "/Users/dev")
        },
        var browseHandler: suspend (String, String?, String?) -> FolderListing = { _, path, _ ->
            val current = path ?: "/Users/dev"
            FolderListing(path = current, parent = "/", entries = emptyList(), next = null)
        },
        var createHandler: suspend (String, String, String) -> String = { _, parent, name -> "$parent/$name" },
        var addHandler: suspend (String, String) -> AddedLocalProject = { machineId, path ->
            AddedLocalProject(CatalogProject("$machineId:local:p1", machineId, path.substringAfterLast('/'), path))
        },
    ) : ProjectAdding {
        var cancelCalls = 0
        var addCalls = 0

        override suspend fun machines(scope: RuntimeScope, browser: String) = machinesList
        override suspend fun roots(scope: RuntimeScope, browser: String, machineId: String) = rootsHandler(machineId)
        override suspend fun browse(scope: RuntimeScope, browser: String, machineId: String, path: String?, cursor: String?) =
            browseHandler(machineId, path, cursor)

        override suspend fun createDirectory(scope: RuntimeScope, browser: String, machineId: String, parentPath: String, name: String) =
            createHandler(machineId, parentPath, name)

        override suspend fun add(scope: RuntimeScope, browser: String, machineId: String, path: String): AddedLocalProject {
            addCalls += 1
            return addHandler(machineId, path)
        }

        override fun cancel(scope: RuntimeScope, browser: String) {
            cancelCalls += 1
        }

        override suspend fun repositories(scope: RuntimeScope) = GitHubRepoList(false, emptyList())
        override suspend fun enable(scope: RuntimeScope, repo: String) = Unit
        override suspend fun installUrl(scope: RuntimeScope) = ""
    }

    @Test
    fun autoSelectsInitialMachineAndToleratesUnsupportedRoots() = runTest {
        val service = FakeProjectAdding(
            machinesList = listOf(mac, teammate),
            rootsHandler = { throw ProjectAddFailure("unsupported_method") },
            browseHandler = { _, path, _ ->
                FolderListing(
                    path = path ?: "/Users/dev",
                    parent = "/Users",
                    entries = listOf(FolderEntry("repo", "/Users/dev/repo", unreadable = false, isGit = true)),
                    next = null,
                )
            },
        )
        val state = LocalFolderBrowserState(service, scope, this, initialMachineId = "m1", browserId = "b1")
        state.start()
        advanceUntilIdle()

        val browse = state.step as LocalFolderStep.Browse
        assertEquals("m1", browse.machine.id)
        assertTrue(browse.canSwitchMachine)
        assertEquals("/Users/dev", browse.listing?.path)
        assertEquals(null, browse.roots)
        assertEquals(null, browse.errorRes)
    }

    @Test
    fun ownerOnlyMachineShowsNoticeWithoutOpeningFolder() = runTest {
        val service = FakeProjectAdding(machinesList = listOf(mac, teammate))
        val state = LocalFolderBrowserState(service, scope, this, browserId = "b2")
        state.start()
        advanceUntilIdle()

        state.pickMachine(teammate)
        val pick = state.step as LocalFolderStep.PickMachine
        assertTrue(pick.ownerBlocked)
    }

    @Test
    fun homeWarningRequiresSecondTapResetsOnNavigationAndSuppressesPostAddCancel() = runTest {
        val service = FakeProjectAdding(machinesList = listOf(mac))
        val state = LocalFolderBrowserState(service, scope, this, browserId = "b3")
        state.start()
        advanceUntilIdle()

        var added: AddedLocalProject? = null
        // First tap on home folder requests confirmation without registering.
        state.submitAdd(onSuccess = { added = it })
        advanceUntilIdle()
        assertEquals(0, service.addCalls)
        assertEquals(BrowsePanel.ConfirmHome, (state.step as LocalFolderStep.Browse).panel)

        // Navigating to a project folder clears ConfirmHome automatically.
        state.openFolder(mac, "/Users/dev/app")
        advanceUntilIdle()
        assertEquals(BrowsePanel.None, (state.step as LocalFolderStep.Browse).panel)

        // Adding a non-home folder registers immediately and suppresses cancel on dispose.
        state.submitAdd(onSuccess = { added = it })
        advanceUntilIdle()
        assertEquals(1, service.addCalls)
        assertEquals("/Users/dev/app", added?.project?.rootPath)

        state.dispose()
        assertEquals(0, service.cancelCalls)
    }

    @Test
    fun createDirectorySurfacesStructuredErrorThenEntersCreatedFolder() = runTest {
        var failFirst = true
        val service = FakeProjectAdding(
            machinesList = listOf(mac),
            createHandler = { _, parent, name ->
                if (failFirst) {
                    failFirst = false
                    throw ProjectAddFailure("already_exists")
                }
                "$parent/$name"
            },
        )
        val state = LocalFolderBrowserState(service, scope, this, browserId = "b4")
        state.start()
        advanceUntilIdle()

        state.toggleNewFolder()
        state.updateNewFolderName("app")
        state.submitNewFolder()
        advanceUntilIdle()

        val failedPanel = (state.step as LocalFolderStep.Browse).panel as BrowsePanel.NewFolder
        assertEquals(R.string.projects_local_new_folder_exists, failedPanel.errorRes)

        state.updateNewFolderName("app-2")
        state.submitNewFolder()
        advanceUntilIdle()

        val browse = state.step as LocalFolderStep.Browse
        assertEquals(BrowsePanel.None, browse.panel)
        assertEquals("/Users/dev/app-2", browse.listing?.path)
    }

    @Test
    fun staleLoadMoreIsFencedWhenNavigatingAwayAndDisposeCancelsOnce() = runTest {
        val pageTwo = CompletableDeferred<FolderListing>()
        val service = FakeProjectAdding(
            machinesList = listOf(mac),
            browseHandler = { _, path, cursor ->
                if (cursor == "c2") {
                    pageTwo.await()
                } else {
                    FolderListing(
                        path = path ?: "/Users/dev",
                        parent = "/Users",
                        entries = listOf(FolderEntry("first", "${path ?: "/Users/dev"}/first", unreadable = false)),
                        next = if (path == null) "c2" else null,
                    )
                }
            },
        )
        val state = LocalFolderBrowserState(service, scope, this, browserId = "b5")
        state.start()
        advanceUntilIdle()

        state.loadMore()
        assertTrue((state.step as LocalFolderStep.Browse).loadingMore)

        // Navigating to another folder cancels loadMore and clears loadingMore.
        state.openFolder(mac, "/Users/dev/other")
        advanceUntilIdle()
        pageTwo.complete(
            FolderListing(
                path = "/Users/dev",
                parent = "/Users",
                entries = listOf(FolderEntry("stale", "/Users/dev/stale", unreadable = false)),
                next = null,
            ),
        )
        advanceUntilIdle()

        val browse = state.step as LocalFolderStep.Browse
        assertFalse(browse.loadingMore)
        assertEquals("/Users/dev/other", browse.listing?.path)
        assertTrue(browse.listing?.entries?.none { it.name == "stale" } == true)

        state.dispose()
        state.dispose()
        assertEquals(1, service.cancelCalls)
    }
}
