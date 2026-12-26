package app.lody.android.auth

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import okhttp3.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.TimeUnit

class LoopbackMembershipSocketTest {
    @Test fun onlyExactLocalHttpsOriginsSelectTheAdapter() {
        for (host in listOf("127.0.0.1", "[::1]", "localhost")) {
            assertEquals("wss://$host/api/1.33.1/sync", LoopbackMembershipSocket.endpoint("https://$host"))
            assertEquals("wss://$host:48152/api/1.33.1/sync", LoopbackMembershipSocket.endpoint("https://$host:48152/"))
        }
        for (bad in listOf("http://localhost", "https://example.org", "https://10.0.2.2",
            "https://127.0.0.2", "https://127.1", "https://localhost.example.org", "https://localhost.",
            "https://localhost@remote", "https://user@localhost", "https://localhost:0", "https://localhost:65536",
            "https://localhost/path", "https://localhost?", "https://127.0.0.1/#", "https://[::1]//")) {
            assertNull(bad, LoopbackMembershipSocket.endpoint(bad))
        }
    }

    @Test fun acceptsOnlyAuthenticatedUpdatesForOurQueries() {
        val socket = LoopbackMembershipSocket
        assertFalse(socket.invalidates("""{"type":"Ping"}"""))
        assertFalse(socket.invalidates("""{"type":"Transition","modifications":[]}"""))
        assertTrue(socket.invalidates(transition(0)))
        assertTrue(socket.invalidates(transition(1)))
        for (bad in listOf(
            transition(2), transition(0).replace("QueryUpdated", "QueryFailed"),
            transition(1).replace("\"identity\":1", "\"identity\":0"),
            transition(1).replace("\"querySet\":1", "\"querySet\":0"),
            transition(1, "null"),
            """{"type":"AuthError","error":"expired"}""", """{"type":"FatalError"}""", "invalid",
        )) {
            assertTrue(bad, runCatching { socket.invalidates(bad) }.isFailure)
        }
    }

    @Test fun realTlsUpgradeAndConvexHandshake() = runBlocking {
        val leaf = HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(leaf).build()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(leaf.certificate).build()
        val trusted = LoopbackMembershipSocket.client.newBuilder()
            .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
        val messages = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
        MockWebServer().use { server ->
            server.useHttps(serverTls.sslSocketFactory(), false)
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val origin = "https://127.0.0.1:${server.port}"
            val jwt = suspend { "fixture" }
            withTimeout(10_000) {
                // The unmodified platform trust must reject the ephemeral certificate.
                try {
                    LoopbackMembershipSocket.changes(origin, jwt)!!.first()
                    fail("untrusted upgrade")
                } catch (_: AuthFailure) {}
                server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        messages.add(JSONObject(text))
                        if (messages.size == 3) {
                            webSocket.send("""{"type":"Ping"}""")
                            webSocket.send(transition(1))
                        }
                    }
                }))
                LoopbackMembershipSocket.changes(origin, jwt, trusted)!!.first()
            }
            val request = server.takeRequest(1, TimeUnit.SECONDS)!!
            assertEquals("/api/1.33.1/sync", request.path)
            assertNull(request.getHeader("Authorization"))
            assertNull(request.getHeader("Cookie"))
            val (connect, auth, queries) = messages
            assertEquals("Connect", connect.getString("type"))
            UUID.fromString(connect.getString("sessionId"))
            assertEquals(0, connect.getInt("connectionCount"))
            assertEquals(JSONObject.NULL, connect.get("lastCloseReason"))
            assertTrue(connect.getLong("clientTs") > 0)
            assertEquals("Authenticate", auth.getString("type"))
            assertEquals("User", auth.getString("tokenType"))
            assertEquals("fixture", auth.getString("value"))
            assertEquals(0, auth.getInt("baseVersion"))
            assertEquals("ModifyQuerySet", queries.getString("type"))
            assertEquals(0, queries.getInt("baseVersion"))
            assertEquals(1, queries.getInt("newVersion"))
            val adds = queries.getJSONArray("modifications")
            assertEquals(2, adds.length())
            listOf("auth:getMyWorkspaceMembershipFingerprint", "e2eeMembers:workspaces").forEachIndexed { id, path ->
                val add = adds.getJSONObject(id)
                assertEquals("Add", add.getString("type"))
                assertEquals(id, add.getInt("queryId"))
                assertEquals(path, add.getString("udfPath"))
                assertEquals("[{}]", add.getJSONArray("args").toString())
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun foregroundDirectoryChangesReconnectAndFollowTheVerifiedAccount() = runTest {
        val plain = Workspace("plain", "Plain", contentMode = WorkspaceContentMode.PLAINTEXT)
        val secret = Workspace("secret", "Secret", contentMode = WorkspaceContentMode.E2EE)
        var directory = listOf(plain)
        var reads = 0
        var tokens = 0
        val sockets = mutableListOf<Socket>()
        val factory = object : WebSocket.Factory {
            override fun newWebSocket(request: Request, listener: WebSocketListener) =
                Socket(request, listener).also { sockets.add(it) }
        }
        val api = object : CloudAuthApi {
            override suspend fun email(email: String, password: String) = Credential(email)
            override suspend fun account(credential: Credential) = Account(credential.token, "Fixture", listOf(plain))
            override suspend fun joinedWorkspaces(credential: Credential, previous: List<Workspace>) =
                directory.also { reads++ }
            override suspend fun signOut(credential: Credential) = Unit
            override suspend fun grant(credential: Credential, workspaceId: String): Nothing = error("unexpected grant")
        }
        val store = object : CredentialStore {
            override suspend fun read(): Credential? = null
            override suspend fun write(credential: Credential) = Unit
            override suspend fun clear() = Unit
        }
        val foreground = MutableStateFlow(true)
        val missing = mutableListOf<String>()
        val controller = AccountController(api, store, backgroundScope)
        controller.onEncryptedMembershipMissing = { missing.add(it) }
        controller.watchWorkspaces(foreground) { credential ->
            LoopbackMembershipSocket.changes("https://localhost", {
                "${credential.token}-${++tokens}"
            }, factory)!!
        }
        runCurrent()
        assertTrue(sockets.isEmpty())
        controller.login("one", "fixture").join()
        runCurrent()
        val first = sockets.single()
        assertEquals("one-1", first.sent[1].getString("value"))
        assertEquals(1, reads)
        first.receive("""{"type":"Ping"}""")
        runCurrent()
        assertEquals(1, reads)

        // Only the directory decides membership, even if the query suggests the opposite.
        directory = listOf(plain, secret)
        first.receive(transition(1))
        runCurrent()
        assertEquals(directory, controller.state.value.account!!.workspaces)
        directory = listOf(plain)
        first.receive(transition(1, """[{"id":"secret"}]"""))
        runCurrent()
        assertEquals(directory, controller.state.value.account!!.workspaces)
        assertEquals(listOf("secret"), missing)
        assertEquals(setOf("plain"), controller.authSnapshot()!!.plaintextWorkspaceIds)

        first.receive("""{"type":"AuthError","error":"expired"}""")
        runCurrent()
        assertTrue(first.cancelled)
        advanceTimeBy(1000)
        runCurrent()
        val second = sockets[1]
        assertEquals("one-2", second.sent[1].getString("value"))
        assertNotEquals(first.sent[0].getString("sessionId"), second.sent[0].getString("sessionId"))
        assertEquals(3, reads)
        second.receive(transition(0))
        runCurrent()
        assertEquals(4, reads)
        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(second.cancelled)
        advanceTimeBy(1000)
        runCurrent()
        val third = sockets[2]
        controller.login("two", "fixture").join()
        runCurrent()
        assertTrue(third.cancelled)
        val fourth = sockets[3]
        assertEquals("two-4", fourth.sent[1].getString("value"))
        third.receive(transition(1))
        runCurrent()
        assertEquals(5, reads)
        foreground.value = false
        runCurrent()
        assertTrue(fourth.cancelled)
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(4, sockets.size)
        assertEquals(5, reads)
        foreground.value = true
        runCurrent()
        assertEquals(6, reads)
        controller.logout().join()
        runCurrent()
        assertTrue(sockets[4].cancelled)
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(5, sockets.size)
        assertNull(controller.authSnapshot())
    }

    private class Socket(private val request: Request, private val listener: WebSocketListener) : WebSocket {
        val sent = mutableListOf<JSONObject>()
        var cancelled = false
        fun receive(frame: String) = listener.onMessage(this, frame)
        override fun request() = request
        override fun queueSize() = 0L
        override fun send(text: String) = sent.add(JSONObject(text))
        override fun send(bytes: okio.ByteString): Boolean = error("unexpected binary frame")
        override fun cancel() { cancelled = true }
        override fun close(code: Int, reason: String?) = true
    }

    private fun transition(id: Int, value: String = "[]") = """{"type":"Transition",
            "startVersion":{"querySet":0,"identity":0,"ts":"AAAAAAAAAAA="},
            "endVersion":{"querySet":1,"identity":1,"ts":"AQAAAAAAAAA="},
            "modifications":[{"type":"QueryUpdated","queryId":$id,"value":$value,"logLines":[],"journal":null}]}"""
}
