package app.lody.android.cloud

import app.lody.android.BackendEnvironment
import app.lody.android.auth.Account
import app.lody.android.auth.AccountController
import app.lody.android.auth.CloudAuthApi
import app.lody.android.auth.Credential
import app.lody.android.auth.CredentialStore
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.chat.GitHubHttp
import app.lody.android.home.HomeOnboardingPairing
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MachinePairingTest {
    private val scope = RuntimeScope("user", "workspace")

    @Test fun creationUsesPublicContractAndReportsRegistration() = runTest {
        val transport = PairingTransport(statuses = listOf("pending", "claimed", "registered"))
        val states = pairing(transport).connect(scope).toList()

        assertEquals(1, transport.creates)
        val waiting = states.first() as MachinePairingState.Waiting
        assertEquals("$ONBOARDING_INSTALL_COMMAND --auth 'pairing-token'", waiting.command)
        assertEquals(30 * 60 * 1000L, waiting.expiresAt)
        assertEquals(listOf(MachinePairingState.Claimed, MachinePairingState.Connected), states.drop(1))
        assertTrue(transport.cancellations.isEmpty())
    }

    @Test fun dismissalDuringCreationCancelsTheReturnedRequest() = runTest {
        val transport = PairingTransport()
        val creation = CompletableDeferred<Unit>()
        transport.awaitCreate = { creation.await() }
        val states = mutableListOf<MachinePairingState>()
        val service = pairing(transport)
        val collection = launch { service.connect(scope).toList(states) }
        runCurrent()
        assertEquals(1, transport.creates)

        collection.cancel()
        creation.complete(Unit)
        collection.join()
        assertTrue(states.isEmpty())
        assertEquals(listOf("request-1"), transport.cancellations)
    }

    @Test fun expiryStopsOfferingTheCommandAndAnotherAttemptGetsANewRequest() = runTest {
        val transport = PairingTransport(lifetime = 4_000)
        val service = pairing(transport)
        val first = service.connect(scope).toList()
        assertEquals(MachinePairingState.Expired, first.last())
        assertEquals(listOf("request-1"), transport.cancellations)

        transport.statuses.add("registered")
        transport.lifetime = testScheduler.currentTime + 4_000
        val next = service.connect(scope).toList()
        assertEquals(MachinePairingState.Connected, next.last())
        assertEquals(2, transport.creates)
        assertEquals(listOf("request-1"), transport.cancellations)
    }

    @Test fun leavingDuringCreationAndReturningKeepsTheSameCommandAndResumesPolling() = runTest {
        val transport = PairingTransport(statuses = listOf("pending", "claimed", "registered"))
        val create = CompletableDeferred<Unit>()
        transport.awaitCreate = { create.await() }
        val guide = guide(transport)
        guide.enterGuide()
        runCurrent()
        guide.leaveGuide()
        create.complete(Unit)
        runCurrent()
        val waiting = guide.state as MachinePairingState.Waiting
        advanceTimeBy(10_000)
        assertEquals(0, transport.polls)
        assertTrue(transport.cancellations.isEmpty())

        guide.enterGuide()
        runCurrent()
        assertSame(waiting, guide.state)
        assertEquals(1, transport.polls)
        advanceTimeBy(2_000)
        runCurrent()
        assertSame(MachinePairingState.Claimed, guide.state)
        guide.leaveGuide()
        advanceTimeBy(5_000)
        assertEquals(2, transport.polls)
        guide.enterGuide()
        runCurrent()
        assertSame(MachinePairingState.Connected, guide.state)
        assertEquals(1, transport.creates)
        assertTrue(transport.cancellations.isEmpty())
    }

    @Test fun explicitCancelDuringCreationRevokesTheRequestAndLeavesRegenerationToTheUser() = runTest {
        val transport = PairingTransport()
        val create = CompletableDeferred<Unit>()
        transport.awaitCreate = { create.await() }
        val guide = guide(transport)
        guide.enterGuide()
        runCurrent()
        guide.dismiss()
        create.complete(Unit)
        runCurrent()
        guide.leaveGuide()
        guide.enterGuide()
        runCurrent()
        assertSame(MachinePairingState.Fallback, guide.state)
        assertEquals(1, transport.creates)
        assertEquals(listOf("request-1"), transport.cancellations)

        guide.generate()
        runCurrent()
        assertEquals(2, transport.creates)
        assertTrue(guide.state is MachinePairingState.Waiting)
    }

    @Test fun aRefreshedDeadlineEndsTheHiddenRequestWithoutStartingAnother() = runTest {
        val transport = PairingTransport(lifetime = 4_000, statusExpiresAt = 7_000)
        val guide = guide(transport)
        guide.enterGuide()
        runCurrent()
        assertEquals(7_000L, (guide.state as MachinePairingState.Waiting).expiresAt)
        guide.leaveGuide()
        advanceTimeBy(5_000)
        assertTrue(guide.state is MachinePairingState.Waiting)
        advanceTimeBy(2_000)
        runCurrent()
        guide.enterGuide()
        runCurrent()
        assertSame(MachinePairingState.Expired, guide.state)
        assertEquals(1, transport.creates)
        assertEquals(1, transport.polls)
        assertEquals(listOf("request-1"), transport.cancellations)
    }

    private suspend fun TestScope.guide(transport: PairingTransport): HomeOnboardingPairing {
        val service = pairing(transport)
        return HomeOnboardingPairing(scope, backgroundScope) { key, visible ->
            service.connect(key) { visible.first { it } }
        }
    }

    @Test fun creationFailureAndEncryptedWorkspacesUseFallback() = runTest {
        val failed = PairingTransport(createStatus = 503)
        assertEquals(listOf(MachinePairingState.Fallback), pairing(failed).connect(scope).toList())
        assertEquals(1, failed.creates)

        val encrypted = PairingTransport()
        val service = pairing(encrypted, WorkspaceContentMode.E2EE)
        assertEquals(listOf(MachinePairingState.Fallback), service.connect(scope).toList())
        assertEquals(0, encrypted.creates)
    }

    @Test fun installerQuotesShellCharactersAndRejectsLineBreaks() {
        assertEquals("$ONBOARDING_INSTALL_COMMAND --auth 'a'\"'\"'b'", pairingInstallCommand("a'b"))
        assertNull(pairingInstallCommand("a\nb"))
        assertNull(pairingInstallCommand(""))
    }

    private suspend fun TestScope.pairing(
        transport: PairingTransport,
        mode: WorkspaceContentMode = WorkspaceContentMode.PLAINTEXT,
    ): MachinePairing {
        val api = object : CloudAuthApi {
            override suspend fun account(credential: Credential) =
                Account(scope.accountId, "User", listOf(Workspace(scope.workspaceId, "Workspace", contentMode = mode)))
            override suspend fun grant(credential: Credential, workspaceId: String) = error("Unexpected grant")
            override suspend fun signOut(credential: Credential) = Unit
        }
        val store = object : CredentialStore {
            override suspend fun read() = Credential("account-token")
            override suspend fun write(credential: Credential) = Unit
            override suspend fun clear() = Unit
        }
        val account = AccountController(api, store, backgroundScope)
        account.restore().join()
        return MachinePairing(
            account, MachinePairingCloud(ConvexCloud(transport, transport), transport),
            now = { testScheduler.currentTime },
        )
    }

    private class PairingTransport(
        var lifetime: Long = 30 * 60 * 1000L,
        private val createStatus: Int = 200,
        private val statusExpiresAt: Long? = null,
        statuses: List<String> = emptyList(),
    ) : GitHubHttp {
        val statuses = ArrayDeque(statuses)
        var polls = 0
        var creates = 0
        var awaitCreate: suspend () -> Unit = {}
        val cancellations = mutableListOf<String>()

        override suspend fun request(method: String, url: String, token: String, body: JSONObject?): Pair<Int, String> =
            when (url) {
                "${BackendEnvironment.site}/api/cli/machine-pairing/create" -> {
                    assertEquals("POST", method)
                    assertEquals("account-token", token)
                    assertEquals("workspace", body?.getString("workspaceId"))
                    creates++
                    awaitCreate()
                    createStatus to """{"request":{"id":"request-$creates","expiresAt":$lifetime},"token":"pairing-token"}"""
                }
                "${BackendEnvironment.site}/api/auth/convex/token" -> {
                    assertEquals("GET", method)
                    assertEquals("account-token", token)
                    200 to """{"token":"convex-jwt"}"""
                }
                "${BackendEnvironment.convex}/api/query" -> {
                    val id = assertConvexCall(method, token, body, "machinePairing:getRequest")
                    assertEquals("request-$creates", id)
                    polls++
                    val value = JSONObject().put("status", statuses.removeFirstOrNull() ?: "pending")
                    statusExpiresAt?.let { value.put("expiresAt", it) }
                    200 to """{"status":"success","value":$value}"""
                }
                "${BackendEnvironment.convex}/api/mutation" -> {
                    cancellations += assertConvexCall(method, token, body, "machinePairing:cancelRequest")
                    200 to """{"status":"success","value":{"success":true}}"""
                }
                else -> error("Unexpected request URL")
            }

        private fun assertConvexCall(method: String, token: String, body: JSONObject?, path: String): String {
            assertEquals("POST", method)
            assertEquals("convex-jwt", token)
            assertEquals(path, body?.getString("path"))
            return requireNotNull(body).getJSONArray("args").getJSONObject(0).getString("requestId")
        }
    }
}
