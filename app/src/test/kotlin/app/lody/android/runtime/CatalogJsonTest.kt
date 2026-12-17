package app.lody.android.runtime

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CatalogJsonTest {
    private fun session(baseBranch: String? = null) = CatalogSession(
        id = "s", machineId = "m", projectId = "p", title = "t", status = "idle",
        archived = false, pinned = false, createdAt = "2026-01-01T00:00:00Z",
        branchName = "feat/x", baseBranch = baseBranch,
    )

    @Test fun `the Copy menu retains the branch and base branch after a cache round trip`() {
        val row = session(baseBranch = "main")
        val saved = CatalogJson.putSession(row)
        assertEquals("main", saved.getString("baseBranch"))
        assertEquals(row, CatalogJson.session(JSONObject(saved.toString())))
    }

    @Test fun `a row without a base branch reads null and writes nothing`() {
        assertNull(CatalogJson.session(session(), JSONObject()).baseBranch)
        assertEquals(false, CatalogJson.putSession(session()).has("baseBranch"))
    }

    @Test fun `a PR in the merge queue reads as queued and survives the cache round trip`() {
        val queued = CatalogPullRequest("lody/zed", 7, "open", "p", "https://github.com/lody/zed/pull/7", "q")
        val row = session().copy(pullRequests = listOf(queued))
        val restored = CatalogJson.session(JSONObject(CatalogJson.putSession(row).toString()))
        assertEquals("queued", restored.pullRequests.single().displayStatus)
    }

    @Test fun `queued is shown only for an open PR and an unknown merge state stays open`() {
        fun display(status: String, merge: String?) = CatalogPullRequest("lody/zed", 7, status, merge = merge).displayStatus
        assertEquals("queued", display("open", "q"))
        assertEquals("merged", display("merged", "q"))
        assertEquals("closed", display("closed", "q"))
        assertEquals("draft", display("draft", "q"))
        assertEquals("open", display("open", "z"))
        assertEquals("open", display("open", "c"))
    }
}
