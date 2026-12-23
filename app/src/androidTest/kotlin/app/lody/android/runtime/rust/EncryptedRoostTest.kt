package app.lody.android.runtime.rust

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lody.android.BackendEnvironment
import app.lody.android.e2ee.AndroidKeystoreKekCustody
import app.lody.android.runtime.CreateRequest
import app.lody.android.runtime.RuntimeCommand
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.SendTextRequest
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.URI
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Opt in through the companion self-host driver on a disposable emulator. */
@RunWith(AndroidJUnit4::class)
class EncryptedRoostTest {
    private val events = LinkedBlockingQueue<String>()

    private fun <T : Any> await(label: String, probe: (String) -> T?): T {
        val deadline = SystemClock.elapsedRealtime() + 60_000
        while (SystemClock.elapsedRealtime() < deadline) {
            probe(events.poll(250, TimeUnit.MILLISECONDS).orEmpty())?.let { return it }
        }
        error("Timed out waiting for $label")
    }

    private fun id() = UUID.randomUUID().toString()

    @Test
    fun rustDaemonRoundTrip() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("roost") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "roost-test")
        val cfg = JSONObject(File(root, "config").readText())
        val site = URI(BackendEnvironment.site)
        check(site.scheme == "https" && site.host == "127.0.0.1" && site.toString() == cfg.getString("site"))
        check(BackendEnvironment.convex == cfg.getString("control") && BackendEnvironment.worker == cfg.getString("worker"))
        val user = cfg.getString("user")
        val machine = cfg.getString("machine")
        val marker = cfg.getString("marker")
        val client = UniFfiMobileClientFactory.create(
            MobileClientConfig("", File(root, id()).path, instanceId = cfg.getString("instance"), userId = user),
        )
        val keys = AndroidKeystoreKekCustody(context)
        keys.ensureKek(user)
        val custody = object : MobileKekCustodyBridge {
            private fun aad(ns: String, key: String) = "lody-e2ee/mobile-kek/v1\u0000$ns\u0000$key".toByteArray()
            override fun wrapKek(namespace: String, keyId: String, plaintextKek: ByteArray) =
                keys.wrap(user, namespace, keyId, aad(namespace, keyId), plaintextKek)
            override fun unwrapKek(namespace: String, keyId: String, wrappedKek: ByteArray) =
                keys.unwrap(user, namespace, keyId, aad(namespace, keyId), wrappedKek)
            override fun deleteKek(namespace: String, keyId: String) = keys.deleteKek(user, namespace, keyId)
        }
        val observed = mutableListOf<String>()
        val listener = object : MobileEventListener {
            override fun onClientEvent(event: MobileClientEvent) {
                val runtime = event.kind as? MobileClientEventKind.Runtime ?: return
                events.offer(runtime.eventJson)
            }
            override fun onExternalDocUpdate(update: MobileExternalDocUpdate) = Unit
        }
        val auth = object : MobileAuthBridge {
            override fun currentAuthToken(serverId: String) = cfg.getString("token")
        }
        fun execute(envelope: String): JSONObject {
            val reply = JSONObject(client.executeJson(envelope)).getJSONObject("reply")
            return reply.optJSONObject("data") ?: reply
        }
        fun rpc(method: String, params: JSONObject) = execute(runtimeEnvelope(method, params))
        client.start(auth, custody, null, listener)
        try {
            client.setActive(true)
            val ws = rpc("e2eeCreateWorkspace", JSONObject().put("name", "Android Roost")).getString("workspaceId")
            val scope = RuntimeScope(user, ws)
            fun params() = JSONObject().put("workspaceId", ws)
            fun command(domain: String, action: String, session: String? = null) =
                execute(JSONObject().put("schemaVersion", 1).put("command", JSONObject()
                    .put("domain", domain).put("action", action).put("workspace_id", ws)
                    .put("session_id", session).put("payload", JSONObject())).toString())
            fun session(cmd: RuntimeCommand): JSONObject {
                val (method, args) = checkNotNull(sessionCall(scope, cmd, preferRoost = true))
                return rpc(method, args)
            }
            command("e2ee", "sync_ledger")
            rpc("hello", params().put("protocol", 1).put("generation", 1))
            client.requestCatalog(ws)
            await("workspace catalog") { it.takeIf { e -> e.contains("catalogDelta") && e.contains(ws) } }
            val offer = rpc("e2eeMachineOffer", params().put("operation", "create").put("machineId", machine)
                .put("deploymentUrl", BackendEnvironment.convex).put("ingressUrl", BackendEnvironment.worker))
            File(root, "offer.tmp").apply {
                writeText(offer.getString("offer"))
                check(renameTo(File(root, "offer")))
            }
            fun operation(op: String) = params().put("operation", op).put("offerId", offer.getString("offerId"))
            val claim = await("machine claim") {
                rpc("e2eeMachineOffer", operation("poll")).takeIf { it.optString("status") == "claimed" }
            }
            check(!claim.getBoolean("autoApproved") && claim.getString("machineId") == machine)
            val approved = rpc("e2eeMachineOffer", operation("approve").put("machineId", machine)
                .put("confirmationSummary", claim.getString("confirmationSummary")))
            check(approved.getString("status") == "approved")
            command("e2ee", "sync_ledger")
            val projectFile = File(root, "project")
            val project = await("paired project") { event ->
                if (event.isNotEmpty()) observed += event
                if (projectFile.exists()) projectFile.readText().ifBlank { null } else null
            }
            val agent = "mobile-roost-agent"
            // The first catalog read can race the grant refresh after approval.
            fun refreshCatalog() = await("encrypted catalog refresh") { event ->
                if (event.isNotEmpty()) observed += event
                try {
                    client.requestCatalog(ws)
                    true
                } catch (e: MobileClientException) {
                    if (e.code != "upstream_unavailable") throw e
                    null
                }
            }
            refreshCatalog()
            await("machine and agent") { event ->
                if (event.isNotEmpty()) observed += event
                fun inCatalog(value: String) = observed.any { it.contains("catalogDelta") && it.contains(machine) && it.contains(value) }
                true.takeIf {
                    inCatalog(agent) && inCatalog(project) &&
                        observed.any { it.contains("onlineMachineIds") && it.contains(machine) }
                }
            }
            val sid = id()
            val turn = id()
            val text = "[MARK:$marker] [SCRIPTED:REPLY:$marker]"
            val create = RuntimeCommand.CreateSession(CreateRequest(
                sid, turn, "$machine:local:$project", machine, agent, text, null, false, null, null, null,
            ))
            var created = session(create)
            // Retry only explicit pre-write rejections, keeping the original session ID.
            for (attempt in 1..2) {
                if (created.optString("state") != "rejected" ||
                    created.optString("reason") !in setOf("metadata_not_ready", "machine_not_ready")) break
                refreshCatalog()
                created = session(create)
            }
            check(created.optString("state") == "created") { "Create failed: ${created.optString("reason")}" }
            session(RuntimeCommand.WatchSession(sid))
            val sent = session(RuntimeCommand.SendText(SendTextRequest(
                sid, turn, text, machine, "custom", "scripted-acp", agentConfigId = agent,
            )))
            check(sent.optString("state") in setOf("queued", "accepted", "uploaded"))
            await("remote assistant reply") { raw ->
                if (!raw.contains(sid)) return@await null
                val payload = JSONObject(raw).optJSONObject("payload") ?: return@await null
                if (payload.optString("sessionId") != sid || !payload.has("session")) return@await null
                val entries = JSONObject(payload.getString("session")).getJSONArray("entries")
                (0 until entries.length()).map(entries::getJSONObject).firstOrNull {
                    it.optString("role") == "assistant" && it.optJSONArray("items")?.toString()?.contains(marker) == true
                }
            }
            val record = command("session", "get", sid)
            check(record.getJSONObject("meta").getString("historyBackend") == "roost")
            File(root, "result").writeText("$ws:$sid")
        } finally {
            client.stop()
        }
    }
}
