package app.lody.android.home

import app.lody.android.auth.Account
import app.lody.android.auth.AccountController
import app.lody.android.auth.CloudAuthApi
import app.lody.android.auth.Credential
import app.lody.android.auth.CredentialStore
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceRole
import app.lody.android.cloud.ConvexCloud
import app.lody.android.cloud.WorkspaceBilling
import app.lody.android.cloud.WorkspaceCreationAvailability
import app.lody.android.cloud.WorkspaceDeleteBillingGuard
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.ShortLivedGrant
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
            WorkspaceMembersCloud.makeWorkspaceSlug("  Acme Team!  ") { "1234abcd" },
        )
        assertEquals(
            "workspace-deadbeef",
            WorkspaceMembersCloud.makeWorkspaceSlug("---") { "deadbeef" },
        )
        assertEquals(
            "${"a".repeat(40)}-cafebabe",
            WorkspaceMembersCloud.makeWorkspaceSlug("a".repeat(60)) { "cafebabe" },
        )
    }

    @Test
    fun `Better Auth org wire helpers format requests and parse roles strictly`() = runTest {
        val calls = mutableListOf<Triple<String, String, String?>>()
        val call: WorkspaceMembersCall = { method, path, body ->
            calls += Triple(method, path, body?.toString())
            when {
                path == "/organization/create" -> JSONObject()
                    .put("id", "ws_new")
                    .put("name", body!!.getString("name"))
                    .put("slug", body.getString("slug"))
                    .toString()
                path == "/organization/update" -> JSONObject()
                    .put("id", body!!.getString("organizationId"))
                    .put("name", body.getJSONObject("data").optString("name", "Alpha"))
                    .put("logo", body.getJSONObject("data").optString("logo", ""))
                    .toString()
                path == "/organization/delete" -> JSONObject().put("id", body!!.getString("organizationId")).toString()
                path == "/organization/get-full-organization?organizationId=ws_new" -> JSONObject()
                    .put("id", "ws_new")
                    .put(
                        "members",
                        JSONArray()
                            .put(JSONObject().put("userId", "u_admin").put("role", "member, admin"))
                            .put(JSONObject().put("userId", "u_owner").put("role", "owner")),
                    )
                    .toString()
                path == "/organization/get-full-organization?organizationId=ws_mismatch" -> JSONObject()
                    .put("id", "ws_other")
                    .put("members", JSONArray().put(JSONObject().put("userId", "u_owner").put("role", "owner")))
                    .toString()
                else -> error("unexpected path $path")
            }
        }

        val created = WorkspaceMembersCloud.createWorkspace("  New Team  ", "new-team-abc", call)
        assertEquals("ws_new", created.id)
        assertEquals("New Team", created.name)
        assertEquals("new-team-abc", created.slug)

        val renamed = WorkspaceMembersCloud.updateWorkspaceName("ws_new", "Renamed Team", call)
        assertEquals("Renamed Team", renamed.name)

        val withLogo = WorkspaceMembersCloud.updateWorkspaceLogo("ws_new", "https://cloud.lody.ai/api/avatars/av_1", call)
        assertEquals("https://cloud.lody.ai/api/avatars/av_1", withLogo.image)

        assertEquals(WorkspaceRole.ADMIN, WorkspaceMembersCloud.myRole("ws_new", "u_admin", call))
        assertEquals(WorkspaceRole.OWNER, WorkspaceMembersCloud.myRole("ws_new", "u_owner", call))
        assertNull("Mismatched org id must not grant a role", WorkspaceMembersCloud.myRole("ws_mismatch", "u_owner", call))

        WorkspaceMembersCloud.deleteWorkspace("ws_new", call)

        assertEquals(
            listOf(
                "POST" to "/organization/create",
                "POST" to "/organization/update",
                "POST" to "/organization/update",
                "GET" to "/organization/get-full-organization?organizationId=ws_new",
                "GET" to "/organization/get-full-organization?organizationId=ws_new",
                "GET" to "/organization/get-full-organization?organizationId=ws_mismatch",
                "POST" to "/organization/delete",
            ),
            calls.map { it.first to it.second },
        )
    }

    @Test
    fun `parseUploadedAvatarUrl validates opaque avatarId and rejects traversal`() {
        val url = WorkspaceIconHttpClient.parseUploadedAvatarUrl(
            """{"avatar":{"avatarId":"abc_123-XYZ"}}""",
            workerOrigin = "https://worker.lody.ai/",
        )
        assertEquals("https://worker.lody.ai/api/avatars/abc_123-XYZ", url)

        assertThrows(WorkspaceMembersFailure::class.java) {
            WorkspaceIconHttpClient.parseUploadedAvatarUrl("""{"avatar":{"avatarId":"../escape"}}""", "https://worker.lody.ai")
        }
        assertThrows(WorkspaceMembersFailure::class.java) {
            WorkspaceIconHttpClient.parseUploadedAvatarUrl("""{}""", "https://worker.lody.ai")
        }
    }

    @Test
    fun `WorkspaceRole and WorkspaceGeneralAccess enforce role precedence and billing guard`() {
        assertEquals(WorkspaceRole.OWNER, WorkspaceRole.parse("member, owner"))
        assertEquals(WorkspaceRole.ADMIN, WorkspaceRole.parse("member, admin"))
        assertEquals(WorkspaceRole.MEMBER, WorkspaceRole.parse("member"))
        assertNull(WorkspaceRole.parse("  "))

        assertEquals(WorkspaceGeneralAccess.Ready.ReadOnly, WorkspaceGeneralAccess.resolve(WorkspaceRole.MEMBER, WorkspaceDeleteBillingGuard.ActiveSubscription))
        assertEquals(WorkspaceGeneralAccess.Ready.Editor, WorkspaceGeneralAccess.resolve(WorkspaceRole.ADMIN, WorkspaceDeleteBillingGuard.ActiveSubscription))
        assertEquals(
            WorkspaceGeneralAccess.Ready.Owner(WorkspaceDeletePolicy.BlockedActiveSubscription),
            WorkspaceGeneralAccess.resolve(WorkspaceRole.OWNER, WorkspaceDeleteBillingGuard.ActiveSubscription),
        )
        assertEquals(
            WorkspaceGeneralAccess.Ready.Owner(WorkspaceDeletePolicy.CancelScheduled(1234L)),
            WorkspaceGeneralAccess.resolve(WorkspaceRole.OWNER, WorkspaceDeleteBillingGuard.CancelScheduled(1234L)),
        )
        assertEquals(
            WorkspaceGeneralAccess.Ready.Owner(WorkspaceDeletePolicy.Allowed),
            WorkspaceGeneralAccess.resolve(WorkspaceRole.OWNER, null),
        )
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
    fun `ConvexCloud extractErrorCode matches structured codes and ignores unrelated subscription text`() {
        assertEquals(
            "workspace_deletion_in_progress",
            ConvexCloud.extractErrorCode(JSONObject().put("errorData", JSONObject().put("code", "WORKSPACE_DELETION_IN_PROGRESS"))),
        )
        assertEquals(
            "active_subscription",
            ConvexCloud.extractErrorCode(JSONObject().put("errorMessage", "Cannot delete: active_subscription")),
        )
        assertNull(
            ConvexCloud.extractErrorCode(JSONObject().put("errorMessage", "realtime_subscription_dropped")),
        )
    }

    @Test
    fun `encrypted delete routes through Convex action requiring deleted=true and failures preserve workspace`() = runTest {
        val wsE2ee = Workspace("ws_e2ee", "Secret", contentMode = WorkspaceContentMode.E2EE)
        val wsPlain = Workspace("ws_plain", "Plain", contentMode = WorkspaceContentMode.PLAINTEXT)
        val fakeApi = object : CloudAuthApi {
            override fun workspaceMode(workspaceId: String) = if (workspaceId == "ws_e2ee") WorkspaceContentMode.E2EE else WorkspaceContentMode.PLAINTEXT
            override suspend fun account(credential: Credential) = Account("u1", "Alice", listOf(wsE2ee, wsPlain))
            override suspend fun grant(credential: Credential, workspaceId: String) = ShortLivedGrant("g", "https://gw.lody.ai", 3600)
            override suspend fun signOut(credential: Credential) {}
        }
        val fakeStore = object : CredentialStore {
            override suspend fun read() = Credential("tok-1")
            override suspend fun write(credential: Credential) {}
            override suspend fun clear() {}
        }
        val account = AccountController(fakeApi, fakeStore, backgroundScope)
        account.restore().join()
        advanceUntilIdle()

        var convexDeletedReply = """{"status":"success","value":{"deleted":false}}"""
        val convexPaths = mutableListOf<String>()
        val convex = ConvexCloud(
            writes = { _, url, _, body ->
                if (url.endsWith("/convex/token")) 200 to """{"token":"jwt-1"}"""
                else {
                    convexPaths += body!!.getString("path")
                    200 to convexDeletedReply
                }
            },
        )
        val selected = mutableListOf<Workspace>()
        val service = LiveWorkspaceOrganizationService(
            account = account,
            billing = WorkspaceBilling(convex),
            convex = convex,
            select = { selected += it },
            writes = { _, _, _, _ -> 403 to """{"code":"active_subscription"}""" },
        )

        // Plaintext delete failure preserves workspace and surfaces typed code.
        val plainErr = runCatching { service.deleteWorkspace(RuntimeScope("u1", "ws_plain"), encrypted = false) }.exceptionOrNull() as? WorkspaceMembersFailure
        assertTrue(plainErr?.isActiveSubscription == true)
        assertEquals(listOf("ws_e2ee", "ws_plain"), account.state.value.account?.workspaces?.map { it.id })

        // E2EE delete rejects deleted != true without dropping local workspace.
        val invalidErr = runCatching { service.deleteWorkspace(RuntimeScope("u1", "ws_e2ee"), encrypted = true) }.exceptionOrNull() as? WorkspaceMembersFailure
        assertEquals("invalid", invalidErr?.code)
        assertEquals(listOf("e2eeWorkspaces:deleteWorkspace"), convexPaths)
        assertEquals(listOf("ws_e2ee", "ws_plain"), account.state.value.account?.workspaces?.map { it.id })

        // E2EE delete succeeds only when deleted == true, dropping workspace and selecting fallback.
        convexDeletedReply = """{"status":"success","value":{"deleted":true}}"""
        service.deleteWorkspace(RuntimeScope("u1", "ws_e2ee"), encrypted = true)
        assertEquals(listOf("ws_plain"), account.state.value.account?.workspaces?.map { it.id })
        assertEquals("ws_plain", selected.single().id)
    }
}
