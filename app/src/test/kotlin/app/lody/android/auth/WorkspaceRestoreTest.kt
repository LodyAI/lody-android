package app.lody.android.auth

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.lody.android.catalog.AtomicCatalogStore
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class WorkspaceRestoreTest {
    private val plain = listOf("first", "second").map { Workspace(it, it, contentMode = WorkspaceContentMode.PLAINTEXT) }
    private val invited = Workspace("invited", "Secret", contentMode = WorkspaceContentMode.E2EE, genesisHash = "genesis")
    private val cached = Account("member", "Member", plain + invited)
    private val credentials = object : CredentialStore {
        override suspend fun read() = Credential("saved")
        override suspend fun write(credential: Credential) = error("unexpected write")
        override suspend fun clear() = error("unexpected clear")
    }

    private suspend fun selected(id: String) = AtomicCatalogStore(ApplicationProvider.getApplicationContext(), "restore").apply {
        saveAccount(cached)
        select(RuntimeScope(cached.id, id))
    }

    private val joined = HttpReply(200, """{"status":"success","value":[{"id":"invited","name":"Secret","genesisHash":"genesis"}]}""")
    private fun api(
        user: String = "member",
        organizations: String = """[{"id":"first","name":"first"},{"id":"second","name":"second"}]""",
        members: () -> HttpReply,
    ) = CloudAuthHttp(WorkspaceModePins(), { "Fixture" }) { path, credential, body ->
        when (path) {
            "/api/auth/get-session" -> HttpReply(200, """{"user":{"id":"$user","name":"Member"}}""")
            "/api/auth/organization/list" -> HttpReply(200, organizations)
            "/api/auth/convex/token" -> HttpReply(200, """{"token":"jwt"}""")
            "/api/query" -> {
                assertEquals("jwt", credential?.token)
                val query = JSONObject(body!!)
                when (query.getString("path")) {
                    "e2eeMembers:workspaces" -> members()
                    "e2eeWorkspaces:describe" -> {
                        val id = query.getJSONArray("args").getJSONObject(0).getString("workspaceId")
                        HttpReply(200, """{"status":"success","value":{"workspaceId":"$id","admission":"legacy-unclassified"}}""")
                    }
                    else -> throw AssertionError("unexpected query")
                }
            }
            else -> throw AssertionError("unexpected request")
        }
    }

    @Test fun firstVerifiedAccountRetainsInvitationBeforeAnyForegroundRefresh() = runTest {
        val store = selected(invited.id)
        val controller = AccountController(api { joined }, credentials, backgroundScope, store)
        controller.restore().join()
        assertTrue(controller.state.value.verified)
        assertEquals(cached, controller.state.value.account)
        assertEquals(AccountContext(cached, invited.id), store.readContext())
        assertEquals(setOf("first", "second"), controller.authSnapshot()!!.plaintextWorkspaceIds)
    }

    @Test fun encryptedMembershipWinsWithNoOrganizationOrAnOverlappingOrganization() = runTest {
        for (organizations in listOf("[]", """[{"id":"invited","name":"Old"}]""")) {
            val api = api(organizations = organizations) { joined }
            assertEquals(listOf(invited), api.account(Credential("saved")).workspaces)
            assertEquals(WorkspaceContentMode.E2EE, api.workspaceMode(invited.id))
        }
    }

    @Test fun confirmedRemovalDropsSelectionAndAccess() = runTest {
        val store = selected(invited.id)
        val removed = api { HttpReply(200, """{"status":"success","value":[]}""") }
        val controller = AccountController(removed, credentials, backgroundScope, store)
        controller.restore().join()
        assertTrue(controller.state.value.verified)
        assertEquals(plain, controller.state.value.account!!.workspaces)
        assertNull(store.readContext()!!.workspaceId)
    }

    @Test fun membershipOutageCannotAuthorizeCachedInvitationOrBlockOrdinarySelection() = runTest {
        val store = selected("second")
        val controller = AccountController(api { HttpReply(503, "") }, credentials, backgroundScope, store)
        controller.restore().join()
        assertTrue(controller.state.value.verified)
        assertEquals(plain, controller.state.value.account!!.workspaces)
        assertEquals("second", store.readContext()!!.workspaceId)
    }

    @Test fun differentAccountCannotInheritSelectionEvenForSharedWorkspace() = runTest {
        val store = selected(invited.id)
        val controller = AccountController(api("other") { joined }, credentials, backgroundScope, store)
        controller.restore().join()
        assertEquals("other", controller.state.value.account!!.id)
        assertNull(store.readContext()!!.workspaceId)
    }
}
