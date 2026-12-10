package app.lody.android.home

import app.lody.android.auth.Account
import app.lody.android.auth.AccountController
import app.lody.android.auth.CloudAuthApi
import app.lody.android.auth.Credential
import app.lody.android.auth.CredentialStore
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.catalog.CatalogRepository
import app.lody.android.catalog.CatalogState
import app.lody.android.catalog.CatalogStore
import app.lody.android.catalog.ConnectionPhase
import app.lody.android.catalog.SavedCatalog
import app.lody.android.cloud.WorkspaceBilling
import app.lody.android.cloud.WorkspaceCreationAvailability
import app.lody.android.cloud.WorkspaceDeleteBillingGuard
import app.lody.android.runtime.RuntimeOwner
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.ShortLivedGrant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceManagementTest {

    @Test
    fun `makeWorkspaceSlug normalizes and falls back like iOS and Web`() {
        assertEquals(
            "acme-team-1234abcd",
            WorkspaceManagementCloud.makeWorkspaceSlug("  Acme Team!  ") { "1234abcd" },
        )
        assertEquals(
            "workspace-deadbeef",
            WorkspaceManagementCloud.makeWorkspaceSlug("---") { "deadbeef" },
        )
        assertEquals(
            "${"a".repeat(40)}-cafebabe",
            WorkspaceManagementCloud.makeWorkspaceSlug("a".repeat(60)) { "cafebabe" },
        )
    }

    @Test
    fun `create, update name, update logo, and delete call expected Better Auth endpoints`() = runTest {
        val calls = mutableListOf<Triple<String, String, String?>>()
        val call: WorkspaceMembersCall = { method, path, body ->
            calls += Triple(method, path, body?.toString())
            when (path) {
                "/organization/create" -> JSONObject()
                    .put("id", "ws_new")
                    .put("name", body!!.getString("name"))
                    .put("slug", body.getString("slug"))
                    .toString()
                "/organization/update" -> JSONObject()
                    .put("id", body!!.getString("organizationId"))
                    .put("name", body.getJSONObject("data").optString("name", "Alpha"))
                    .put("logo", body.getJSONObject("data").optString("logo", ""))
                    .toString()
                "/organization/delete" -> JSONObject().put("id", body!!.getString("organizationId")).toString()
                else -> error("unexpected path $path")
            }
        }

        val created = WorkspaceManagementCloud.createWorkspace("  New Team  ", "new-team-abc", call)
        assertEquals("ws_new", created.id)
        assertEquals("New Team", created.name)
        assertEquals("new-team-abc", created.slug)

        val renamed = WorkspaceManagementCloud.updateWorkspaceName("ws_new", "Renamed Team", call)
        assertEquals("Renamed Team", renamed.name)

        val withLogo = WorkspaceManagementCloud.updateWorkspaceLogo("ws_new", "https://cloud.lody.ai/api/avatars/av_1", call)
        assertEquals("https://cloud.lody.ai/api/avatars/av_1", withLogo.image)

        WorkspaceManagementCloud.deleteWorkspace("ws_new", call)

        assertEquals(
            listOf("/organization/create", "/organization/update", "/organization/update", "/organization/delete"),
            calls.map { it.second },
        )
        assertTrue(calls.all { it.first == "POST" })
    }

    @Test
    fun `parseUploadedAvatarUrl validates opaque avatarId and builds worker download URL`() {
        val url = WorkspaceManagementCloud.parseUploadedAvatarUrl(
            """{"avatar":{"avatarId":"abc_123-XYZ"}}""",
            workerOrigin = "https://worker.lody.ai/",
        )
        assertEquals("https://worker.lody.ai/api/avatars/abc_123-XYZ", url)

        assertThrows(WorkspaceManagementFailure::class.java) {
            WorkspaceManagementCloud.parseUploadedAvatarUrl("""{"avatar":{"avatarId":"../escape"}}""", "https://worker.lody.ai")
        }
        assertThrows(WorkspaceManagementFailure::class.java) {
            WorkspaceManagementCloud.parseUploadedAvatarUrl("""{}""", "https://worker.lody.ai")
        }
    }

    @Test
    fun `billing availability and delete billing guard match Web rules`() {
        val blocked = WorkspaceBilling.parseCreationAvailability(
            JSONObject()
                .put("canCreateFree", false)
                .put("current", 2)
                .put("limit", 2)
                .put("pendingWorkspace", JSONObject().put("workspaceId", "ws_p")),
        )
        assertEquals(WorkspaceCreationAvailability(false, 2, 2, true), blocked)
        assertNull(WorkspaceBilling.parseCreationAvailability(JSONObject().put("canCreateFree", true)))

        val now = 1_700_000_000_000L
        assertNull(WorkspaceBilling.parseDeleteBillingGuard(JSONObject().put("effectivePlanTier", "free"), now))
        assertNull(
            WorkspaceBilling.parseDeleteBillingGuard(
                JSONObject()
                    .put("effectivePlanTier", "plus")
                    .put("entitlementSource", "stripe_gift")
                    .put("autoRenewAfterGift", false)
                    .put("cancelAtPeriodEnd", false),
                now,
            ),
        )
        assertEquals(
            WorkspaceDeleteBillingGuard.ActiveSubscription,
            WorkspaceBilling.parseDeleteBillingGuard(
                JSONObject()
                    .put("effectivePlanTier", "plus")
                    .put("entitlementSource", "stripe_subscription")
                    .put("cancelAtPeriodEnd", false),
                now,
            ),
        )
        val futureGift = now + 86_400_000L
        val periodEnd = now + 3_600_000L
        assertEquals(
            WorkspaceDeleteBillingGuard.CancelScheduled(futureGift),
            WorkspaceBilling.parseDeleteBillingGuard(
                JSONObject()
                    .put("effectivePlanTier", "plus")
                    .put("entitlementSource", "stripe_gift")
                    .put("autoRenewAfterGift", true)
                    .put("cancelAtPeriodEnd", true)
                    .put("giftEndsAt", futureGift)
                    .put("currentPeriodEnd", periodEnd),
                now,
            ),
        )
        assertEquals(
            WorkspaceDeleteBillingGuard.CancelScheduled(periodEnd),
            WorkspaceBilling.parseDeleteBillingGuard(
                JSONObject()
                    .put("effectivePlanTier", "plus")
                    .put("cancelAtPeriodEnd", true)
                    .put("giftEndsAt", now - 10_000L)
                    .put("currentPeriodEnd", periodEnd),
                now,
            ),
        )
    }

    @Test
    fun `live service create, rename, icon upload, and delete synchronize account state and fallback`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val wsA = Workspace("ws_a", "Alpha", image = null, slug = "alpha", contentMode = WorkspaceContentMode.PLAINTEXT)
        val wsB = Workspace("ws_b", "Beta", image = null, slug = "beta", contentMode = WorkspaceContentMode.PLAINTEXT)
        val fakeApi = object : CloudAuthApi {
            override fun workspaceMode(workspaceId: String) = WorkspaceContentMode.PLAINTEXT
            override suspend fun workspaceModes(credential: Credential, workspaces: List<Workspace>) =
                workspaces.map { it.copy(contentMode = WorkspaceContentMode.PLAINTEXT) }
            override suspend fun account(credential: Credential) = Account("u1", "Alice", listOf(wsA, wsB), email = "alice@lody.ai")
            override suspend fun grant(credential: Credential, workspaceId: String) = ShortLivedGrant("g", "https://gw.lody.ai", 3600)
            override suspend fun signOut(credential: Credential) {}
        }
        val fakeStore = object : CredentialStore {
            private var saved: Credential? = Credential("tok-1")
            override suspend fun read() = saved
            override suspend fun write(credential: Credential) { saved = credential }
            override suspend fun clear() { saved = null }
        }
        val accountController = AccountController(fakeApi, fakeStore, backgroundScope)
        accountController.restore().join()
        advanceUntilIdle()

        val selected = mutableListOf<Workspace>()
        val billing = WorkspaceBilling(
            http = { _, url, _, _ ->
                if (url.endsWith("/convex/token")) 200 to """{"token":"jwt-1"}"""
                else 200 to """{"status":"success","value":{"canCreateFree":true,"current":2,"limit":5}}"""
            },
            writes = { _, _, _, _ -> 200 to """{"status":"success","value":{"deleted":true}}""" },
        )
        val service = LiveWorkspaceManagementService(
            account = accountController,
            billing = billing,
            select = { selected += it },
            reads = { _, url, _, _ ->
                when {
                    "list-members" in url -> 200 to JSONObject()
                        .put("members", JSONArray().put(
                            JSONObject().put("id", "m1").put("userId", "u1").put("role", "owner")
                                .put("user", JSONObject().put("id", "u1").put("name", "Alice").put("email", "alice@lody.ai")),
                        ))
                        .put("total", 1)
                        .toString()
                    "list-invitations" in url -> 200 to "[]"
                    else -> 404 to "{}"
                }
            },
            writes = { _, url, _, body ->
                when {
                    url.endsWith("/organization/create") -> 200 to JSONObject()
                        .put("id", "ws_c")
                        .put("name", body!!.getString("name"))
                        .put("slug", body.getString("slug"))
                        .toString()
                    url.endsWith("/organization/update") -> 200 to JSONObject()
                        .put("id", body!!.getString("organizationId"))
                        .put("name", body.getJSONObject("data").optString("name", "Gamma"))
                        .put("logo", body.getJSONObject("data").optString("logo", ""))
                        .toString()
                    url.endsWith("/organization/delete") -> 200 to """{"id":"ws_c"}"""
                    else -> 404 to "{}"
                }
            },
            iconUpload = { _, workspaceId, _ -> "https://worker.lody.ai/api/avatars/av_$workspaceId" },
        )

        // 1. Role check returns OWNER.
        assertEquals(WorkspaceGeneralRole.OWNER, service.role(RuntimeScope("u1", "ws_a")))

        // 2. Create workspace adopts into account, classifies as PLAINTEXT, and selects it.
        val created = service.createWorkspace("u1", "Gamma")
        assertEquals("ws_c", created.id)
        assertEquals(WorkspaceContentMode.PLAINTEXT, created.contentMode)
        assertEquals(listOf("ws_a", "ws_b", "ws_c"), accountController.state.value.account?.workspaces?.map { it.id })
        assertEquals("ws_c", selected.last().id)

        // 3. Rename updates workspace metadata immediately while preserving contentMode.
        service.renameWorkspace(RuntimeScope("u1", "ws_c"), "Gamma Renamed")
        val afterRename = accountController.state.value.account?.workspaces?.first { it.id == "ws_c" }
        assertEquals("Gamma Renamed", afterRename?.name)
        assertEquals(WorkspaceContentMode.PLAINTEXT, afterRename?.contentMode)

        // 4. Icon upload updates workspace image immediately while preserving name and contentMode.
        val uploadedUrl = service.uploadWorkspaceIcon(RuntimeScope("u1", "ws_c"), byteArrayOf(1, 2, 3))
        assertEquals("https://worker.lody.ai/api/avatars/av_ws_c", uploadedUrl)
        val afterIcon = accountController.state.value.account?.workspaces?.first { it.id == "ws_c" }
        assertEquals(uploadedUrl, afterIcon?.image)
        assertEquals("Gamma Renamed", afterIcon?.name)
        assertEquals(WorkspaceContentMode.PLAINTEXT, afterIcon?.contentMode)

        // 5. Delete removes workspace and selects fallback workspace ws_a.
        service.deleteWorkspace(RuntimeScope("u1", "ws_c"), encrypted = false)
        assertEquals(listOf("ws_a", "ws_b"), accountController.state.value.account?.workspaces?.map { it.id })
        assertEquals("ws_a", selected.last().id)
    }

    @Test
    fun `delete failure does not drop workspace from account`() = runTest {
        val wsA = Workspace("ws_a", "Alpha", contentMode = WorkspaceContentMode.PLAINTEXT)
        val fakeApi = object : CloudAuthApi {
            override fun workspaceMode(workspaceId: String) = WorkspaceContentMode.PLAINTEXT
            override suspend fun account(credential: Credential) = Account("u1", "Alice", listOf(wsA))
            override suspend fun grant(credential: Credential, workspaceId: String) = ShortLivedGrant("g", "https://gw.lody.ai", 3600)
            override suspend fun signOut(credential: Credential) {}
        }
        val fakeStore = object : CredentialStore {
            override suspend fun read() = Credential("tok-1")
            override suspend fun write(credential: Credential) {}
            override suspend fun clear() {}
        }
        val accountController = AccountController(fakeApi, fakeStore, backgroundScope)
        accountController.restore().join()
        advanceUntilIdle()

        val billing = WorkspaceBilling(
            http = { _, _, _, _ -> 500 to "{}" },
            writes = { _, _, _, _ -> 500 to "{}" },
        )
        val service = LiveWorkspaceManagementService(
            account = accountController,
            billing = billing,
            select = {},
            writes = { _, _, _, _ -> 403 to """{"code":"active_subscription"}""" },
        )

        val err = try {
            service.deleteWorkspace(RuntimeScope("u1", "ws_a"), encrypted = false)
            null
        } catch (failure: WorkspaceManagementFailure) {
            failure
        }
        assertEquals("active_subscription", err?.code)
        assertEquals(listOf("ws_a"), accountController.state.value.account?.workspaces?.map { it.id })
    }
}
