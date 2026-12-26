package app.lody.android.auth

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.*
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.net.Proxy
import java.util.UUID

/** ConvexMobile 0.9.0 has no Android trust configuration hook. Use the app's
 * normal HTTPS trust only for local self-hosts, without redirects or a proxy. */
internal object LoopbackMembershipSocket {
    private val originPattern = Regex("""https://(127\.0\.0\.1|localhost|\[::1])(:[0-9]{1,5})?/?""")

    fun endpoint(origin: String): String? {
        val match = originPattern.matchEntire(origin) ?: return null
        val port = match.groupValues[2]
        if (port.isNotEmpty() && port.drop(1).toInt() !in 1..65535) return null
        return "wss://${match.groupValues[1]}$port/api/1.33.1/sync"
    }

    internal val client by lazy {
        OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false)
            .proxy(Proxy.NO_PROXY)
            .dns { host -> Dns.SYSTEM.lookup(host).filter { it.isLoopbackAddress } }
            .build()
    }

    // A fresh Convex session on every collection. AccountController owns retry/backoff.
    fun changes(
        origin: String,
        jwt: suspend () -> String,
        sockets: WebSocket.Factory? = null,
    ): Flow<Unit>? {
        val url = endpoint(origin) ?: return null
        return flow {
            val token = jwt()
            currentCoroutineContext().ensureActive()
            require(token.isNotBlank())
            listen(url, token, sockets ?: client)
        }.conflate()
    }

    private suspend fun FlowCollector<Unit>.listen(url: String, token: String, sockets: WebSocket.Factory) {
        val frames = Channel<String>(8)
        val socket = sockets.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            fun fail() { frames.close(AuthFailure("workspace_subscription_failed")) }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = fail()
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = fail()
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = fail()
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length > 1024 * 1024 || frames.trySend(text).isFailure) fail()
            }
        })
        try {
            // OkHttp queues these until the authenticated TLS upgrade succeeds.
            for (message in handshake(token)) {
                currentCoroutineContext().ensureActive()
                if (!socket.send(message)) throw AuthFailure("workspace_subscription_failed")
            }
            while (true) {
                // Convex sends Ping during idle periods. A silent socket needs a new session.
                val frame = withTimeoutOrNull(60_000) { frames.receive() }
                    ?: throw AuthFailure("workspace_subscription_failed")
                if (invalidates(frame)) emit(Unit)
            }
        } finally {
            socket.cancel()
            frames.cancel()
        }
    }

    // convex 1.33.1 src/browser/sync/protocol.ts. No local replica, mutations or query changes.
    private fun handshake(token: String): List<String> {
        val additions = JSONArray()
        membershipQueries.forEachIndexed { id, path ->
            additions.put(JSONObject().put("type", "Add").put("queryId", id)
                .put("udfPath", path).put("args", JSONArray().put(JSONObject())))
        }
        return listOf(
            JSONObject().put("type", "Connect").put("sessionId", UUID.randomUUID().toString())
                .put("connectionCount", 0).put("lastCloseReason", JSONObject.NULL).put("clientTs", System.currentTimeMillis()),
            JSONObject().put("type", "Authenticate").put("tokenType", "User").put("value", token).put("baseVersion", 0),
            JSONObject().put("type", "ModifyQuerySet").put("baseVersion", 0).put("newVersion", 1).put("modifications", additions),
        ).map { it.toString() }
    }

    // Query values never enter account state. Reject errors (including expired auth)
    // and unsupported messages so the next collection fetches a fresh JWT and snapshot.
    internal fun invalidates(frame: String): Boolean {
        val message = JSONObject(frame)
        if (message.opt("type") == "Ping") return false
        require(message.opt("type") == "Transition")
        val changes = message.getJSONArray("modifications")
        if (changes.length() == 0) return false
        val version = message.getJSONObject("endVersion")
        require(version.opt("identity") == 1 && version.opt("querySet") == 1)
        repeat(changes.length()) { index ->
            val update = changes.getJSONObject(index)
            require(update.opt("type") == "QueryUpdated" && !update.isNull("value"))
            val id = update.opt("queryId")
            require(id is Int && id in membershipQueries.indices)
        }
        return true
    }
}
