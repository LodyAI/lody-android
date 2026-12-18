package app.lody.android.create

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BranchStateTest {
    @Test fun sleepingCloudCanStartWithoutLiveBranchListing() {
        val pending = BranchState()
        assertTrue(pending.canStartLocalWorktree(listingSupported = true, sleepingCloud = true))
        assertFalse(pending.canStartLocalWorktree(listingSupported = true, sleepingCloud = false))
        assertTrue(pending.canStartLocalWorktree(listingSupported = false, sleepingCloud = false))
        val listed = BranchState(BranchPage(listOf("feature")))
        assertFalse(listed.canStartLocalWorktree(listingSupported = true, sleepingCloud = true))
        assertTrue(listed.select("feature").canStartLocalWorktree(listingSupported = true, sleepingCloud = true))
    }

    @Test fun cacheAppearsBeforeRefreshAndSelectionWins() {
        val cache = BranchCache(BranchPage(listOf("main", "feature"), "main"), "feature")
        val restored = BranchState().restore(cache)
        assertEquals("feature", restored.selected)
        val chosen = restored.select("main")
        val fresh = chosen.accept(BranchPage(listOf("main", "new"), "new", 2), 1)
        assertEquals("main", fresh.selected)
        assertEquals(listOf("main", "new"), fresh.page!!.names)
        assertEquals(listOf("main", "new", "later"), fresh.accept(BranchPage(listOf("new", "later")), 2).page!!.names)
    }
    @Test fun missingCacheAndEmptyRepoDoNotInventABranch() {
        assertEquals("", BranchState().restore(null).selected)
        assertEquals("", BranchState().accept(BranchPage(emptyList()), 1).selected)
        assertEquals("", BranchState().select("invented").selected)
    }
    @Test fun lateCacheCannotOverwriteCurrentSelection() {
        val state = BranchState().accept(BranchPage(listOf("main", "feature")), 1).select("feature")
        assertEquals("feature", state.restore(BranchCache(BranchPage(listOf("main")), "main")).selected)
    }
    @Test fun localPagesMergeAndKeepTheCurrentSelection() {
        val main = "lody:branch:local:main"
        val remote = "lody:branch:remote:origin:feature"
        val first = BranchPage(names = listOf(main, remote), defaultBranch = main, nextCursor = "page-2", pinned = listOf(main), current = main)
        val state = BranchState().accept(first, 1)
        assertEquals(main, state.selected)
        assertEquals(listOf(main, remote), state.page!!.ordered)
        val more = state.accept(BranchPage(listOf("lody:branch:local:dev"), nextCursor = "page-3"), 2)
        assertEquals(listOf(main, remote, "lody:branch:local:dev"), more.page!!.ordered)
        assertEquals("page-3", more.page!!.nextCursor)
        assertEquals(main, more.selected)
    }
    @Test fun localCacheRestoresTheOpaqueSelection() {
        val selector = "lody:branch:remote:origin:fix"
        val restored = BranchState().restore(BranchCache(BranchPage(listOf(selector), selector), selector))
        assertEquals(selector, restored.selected)
    }
    @Test fun aTruncatedCacheKeepsASelectionFromALaterPage() {
        val later = "lody:branch:local:later"
        val partial = BranchPage(listOf("lody:branch:local:main"), "lody:branch:local:main", nextCursor = "page-2")
        assertEquals(later, BranchState().restore(BranchCache(partial, later)).selected)
        val complete = BranchPage(listOf("lody:branch:local:main"), "lody:branch:local:main")
        assertEquals("lody:branch:local:main", BranchState().restore(BranchCache(complete, later)).selected)
    }
    @Test fun aCompleteRefreshDropsADeletedSelection() {
        val state = BranchState().accept(BranchPage(listOf("main", "gone")), 1).select("gone")
        assertEquals("gone", state.selected)
        assertEquals("main", state.accept(BranchPage(listOf("main", "new")), 1).selected)
        // A partial page may still lead to the branch; keep it until the list is complete.
        assertEquals("gone", state.accept(BranchPage(listOf("main"), nextCursor = "page-2"), 1).selected)
    }
    @Test fun aRestoredSelectionFromALaterPageStaysInTheList() {
        val later = "lody:branch:local:later"
        val partial = BranchPage(listOf("lody:branch:local:main"), nextCursor = "page-2")
        val restored = BranchState().restore(BranchCache(partial, later))
        assertEquals(later, restored.selected)
        assertEquals(listOf("lody:branch:local:main", later), restored.choices)
    }
    @Test fun nonGitFolderNeedsNoBranch() {
        val state = BranchState().accept(BranchPage(emptyList(), git = false), 1)
        assertFalse(state.page!!.git)
        assertEquals("", state.selected)
    }
    @Test fun aPageWithoutADefaultFallsBackLikeWeb() {
        assertEquals("main", BranchState().accept(BranchPage(listOf("develop", "main")), 1).selected)
        assertEquals("lody:branch:local:master", BranchState().accept(BranchPage(listOf("lody:branch:local:dev", "lody:branch:local:master")), 1).selected)
        assertEquals("lody:branch:local:dev", BranchState().accept(BranchPage(listOf("lody:branch:local:dev"), current = "lody:branch:local:dev"), 1).selected)
        assertEquals("first", BranchState().accept(BranchPage(listOf("first", "second")), 1).selected)
    }
    @Test fun branchJsonDropsMalformedSelectorsAndKeepsGitFlag() {
        assertFalse(BranchJson.page(JSONObject().put("git", false)).git)
        val page = BranchJson.page(
            JSONObject()
                .put("names", JSONArray(listOf("lody:branch:local:main", "", 7)))
                .put("pinned", JSONArray(listOf("lody:branch:local:main")))
                .put("current", "lody:branch:local:main")
                .put("defaultBranch", "lody:branch:local:main")
                .put("nextCursor", "page-2"),
        )
        assertEquals(listOf("lody:branch:local:main"), page.names)
        assertEquals("page-2", page.nextCursor)
        assertEquals("lody:branch:local:main", page.current)
        assertTrue(page.git)
    }
}
