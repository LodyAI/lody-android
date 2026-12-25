package app.lody.android.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.*
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.lody.android.diagnostics.Diagnostics
import app.lody.android.diagnostics.DiagnosticsStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.Executors

/** Owns an offscreen WebView; screens never own it or receive its reference. */
class WebViewCloudRuntime internal constructor(
    context: Context,
    private val document: String,
    private val access: app.lody.android.cloud.StreamAccess? = null,
) : RuntimeBackend {
    constructor(context: Context) : this(context, "DataRuntime.html")
    private val context = context.applicationContext
    internal val preferRoost: Boolean get() = RoostPreferences.enabled(context)
    private val handler = Handler(Looper.getMainLooper())
    // Serial off-main decoder so large session/catalog JSON envelopes and chunk reassembly never
    // stall UI frames while preserving exact FIFO bridge ordering.
    private val decoder = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "lody-runtime-decode").apply { isDaemon = true }
    }
    private val chunkLock = Any()
    @Volatile
    private var chunksGeneration = 0L
    private val health = RuntimeHealth()
    private var view: WebView? = null
    private var active = true
    private var started = false
    private var ready = false
    private var pingPending = false
    private var requestId = 0L
    private var activeSessionId: String? = null
    private var sessionLiveInGeneration = false
    private val sessionTerminationCounts = linkedMapOf<String, Int>()
    private val quarantinedSessions = linkedSetOf<String>()
    private val listeners = linkedSetOf<(RuntimeStatus) -> Unit>()
    private data class Pending(val deadline: Long, val control: Boolean, val complete: (Result<Any?>) -> Unit)
    private sealed interface DecodedMessage {
        data class HostReady(val capabilities: Set<String>) : DecodedMessage
        data object CapabilityMismatch : DecodedMessage
        data class Reply(val id: String, val error: String?, val value: Any?) : DecodedMessage
        data class BridgeError(val reason: String) : DecodedMessage
        data object Ready : DecodedMessage
        data class Diagnostic(
            val stage: String,
            val stream: String?,
            val code: String?,
            val errorFields: Map<String, String> = emptyMap(),
        ) : DecodedMessage
        data class SessionTrace(
            val sessionId: String?,
            val event: String?,
            val stage: String?,
            val status: String?,
            val code: String?,
            val ageMs: Double?,
            val attempts: Double?,
            val errorFields: Map<String, String> = emptyMap(),
        ) : DecodedMessage
        data class Event(val event: RuntimeEvent) : DecodedMessage
        data class Catalog(val result: CatalogDelta.Result) : DecodedMessage
        data object Invalid : DecodedMessage
    }
    private val chunks = ChunkAssembler()
    private var catalog = CatalogDelta()
    // Main thread only. A refresh object also fences its own asynchronous reply.
    private sealed interface CatalogWait {
        data object Deferred : CatalogWait
        sealed class Pending(var deadline: Long) : CatalogWait { abstract val revision: Long? }
        class Receiving(deadline: Long, override val revision: Long) : Pending(deadline)
        class Refreshing(deadline: Long) : Pending(deadline) { override var revision: Long? = null }
    }
    private var catalogWait: CatalogWait? = null
    private var catalogPausedAt: Long? = null
    private val eventListeners = linkedSetOf<(RuntimeEmission) -> Unit>()
    private val pending = linkedMapOf<String, Pending>()
    override var status = RuntimeStatus()
        private set
    private val origin = "https://lody.ai"
    private val url = "$origin/android-runtime/$document"
    private val loader = WebViewAssetLoader.Builder().setDomain("lody.ai")
        .addPathHandler("/android-runtime/", WebViewAssetLoader.PathHandler { path ->
            if (path != document) denied()
            else try {
                val html = this.context.assets.open("runtime/$document").bufferedReader().use { it.readText() }
                    .replace("__LODY_STREAM_ORIGIN__", access?.connectSources ?: "'none'")
                WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(html.toByteArray()))
            }
            catch (_: java.io.IOException) { denied() }
        }).build()
    private val tick = object : Runnable {
        override fun run() {
            if (!started || !active) return
            val tickGeneration = status.generation
            val now = SystemClock.elapsedRealtime()
            val expired = pending.filterValues { it.deadline <= now }.keys.toList()
            if (expired.isNotEmpty()) {
                Diagnostics.record(
                    category = "runtime",
                    event = "command_timeout",
                    fields = mapOf(
                        "runtimeBackend" to "webview",
                        "generation" to tickGeneration.toString(),
                        "count" to expired.size.toString(),
                    ),
                )
            }
            expired.forEach { id ->
                val call = pending.remove(id)
                cancelJavascript(id)
                call?.complete?.invoke(Result.failure(RuntimeFailure("command_timeout")))
            }
            if (synchronized(chunkLock) { chunks.expire(now) }) { recover("bridge_chunk_timeout"); return }
            if (!started || !active || tickGeneration != status.generation) return
            val wait = catalogWait as? CatalogWait.Pending
            if (wait != null && now >= wait.deadline) {
                catalogWait = null
                wait.revision?.let { revision ->
                    val projection = catalog
                    decoder.execute { projection.expire(revision) }
                }
                if (wait is CatalogWait.Refreshing) deliverEvent(RuntimeEvent.SyncFailed("catalog_refresh_timeout"))
                else requestCatalogBaseline()
            }
            if (health.timedOut(now)) {
                recover("watchdog_timeout")
                return
            }
            if (ready && !pingPending && health.needsPing(now)) {
                pingPending = true
                val generation = status.generation
                ping { result ->
                    if (generation != status.generation) return@ping
                    pingPending = false
                    if (result.getOrNull() == true) {
                        health.acknowledged(SystemClock.elapsedRealtime())
                        publish(status.copy(acknowledgements = status.acknowledgements + 1))
                    }
                }
            }
            val nextDelay = when {
                pending.isNotEmpty() -> 1_000L
                ready && !pingPending -> health.millisUntilPing(now).coerceIn(250L, 2_000L)
                else -> 2_000L
            }
            handler.postDelayed(this, nextDelay)
        }
    }
    private fun assertOwner() = check(Looper.myLooper() == Looper.getMainLooper()) { "Runtime requires its UI executor" }
    override fun observe(listener: (RuntimeStatus) -> Unit): AutoCloseable {
        assertOwner(); listeners.add(listener); listener(status)
        return AutoCloseable { assertOwner(); listeners.remove(listener) }
    }
    private fun publish(next: RuntimeStatus) {
        val previous = status
        status = next
        if (next.phase != previous.phase || next.failure != previous.failure || next.automaticRestarts != previous.automaticRestarts) {
            Diagnostics.record(
                category = "runtime",
                event = "phase_changed",
                fields = buildMap {
                    put("runtimeBackend", "webview")
                    put("runtimePhase", next.phase.name.lowercase())
                    put("generation", next.generation.toString())
                    put("restarts", next.automaticRestarts.toString())
                    DiagnosticsStore.normalizeCode(next.failure)?.let { put("failureCode", it) }
                    DiagnosticsStore.normalizeCode(next.recoveryReason)?.let { put("runtimeReason", it) }
                },
            )
        }
        listeners.toList().forEach { it(next) }
    }
    override fun start() {
        assertOwner()
        if (started) return
        started = true
        if (active) create() else publish(status.copy(phase = RuntimePhase.SUSPENDED))
    }
    // The feature guard below fails closed before creating/injecting the bridge.
    // Lint does not follow the early return through this try/catch.
    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    private fun create() {
        dispose("runtime_replaced")
        val generation = status.generation
        health.started(SystemClock.elapsedRealtime())
        publish(status.copy(phase = RuntimePhase.STARTING, failure = null, fault = null, capabilities = emptySet()))
        try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                fail("web_message_listener_unavailable"); return
            }
            val owned = WebView(context)
            view = owned
            owned.settings.apply {
                javaScriptEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                domStorageEnabled = true
                cacheMode = WebSettings.LOAD_NO_CACHE
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(owned, false)
            owned.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(webView: WebView, request: WebResourceRequest): WebResourceResponse? {
                    // No fallback to network, including subresources, redirects and missing assets.
                    if (request.url.toString() == url && request.method == "GET") {
                        return loader.shouldInterceptRequest(request.url) ?: denied()
                    }
                    if (!request.isForMainFrame && access?.allows(request.url.toString(), request.method) == true) return null
                    // With the Streams WebSocket build switch, the runtime probes `/ds/ws` before its gated socket.
                    if (!request.isForMainFrame && access?.allowsHealth(request.url.toString(), request.method, request.requestHeaders) == true) return null
                    if (!request.isForMainFrame && app.lody.android.BackendEnvironment.streamsWebSocket && access?.allowsWebSocketProbe(request.url.toString(), request.method, request.requestHeaders) == true) return null
                    // The network runtime's server time read for the Status view clock (CSP admits the worker origin).
                    if (!request.isForMainFrame && access != null && app.lody.android.cloud.ServerTimeAccess.allows(request.url.toString(), request.method, app.lody.android.BackendEnvironment.worker)) return null
                    return denied()
                }
                override fun shouldOverrideUrlLoading(webView: WebView, request: WebResourceRequest): Boolean {
                    if (view === owned && status.generation == generation) {
                        publish(status.copy(blockedNavigations = status.blockedNavigations + 1))
                    }
                    return true
                }
                override fun onReceivedError(webView: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame && view === owned && status.generation == generation) recover("document_load_failed")
                }
                override fun onReceivedHttpError(webView: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    if (request.isForMainFrame && view === owned && status.generation == generation) recover("document_http_error")
                }
                override fun onRenderProcessGone(webView: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (view === owned && status.generation == generation) recover("renderer_gone")
                    return true
                }
            }
            WebViewCompat.addWebMessageListener(owned, "LodyHost", setOf(origin)) { sender, message, sourceOrigin, isMainFrame, _ ->
                if (sender !== view || generation != status.generation || !isMainFrame || sourceOrigin.toString().trimEnd('/') != origin) return@addWebMessageListener
                val data = message.data ?: return@addWebMessageListener
                if (data.length > 192 * 1024) { recover("bridge_message_too_large"); return@addWebMessageListener }
                val receivedAt = SystemClock.elapsedRealtime()
                if (ready) health.acknowledged(receivedAt)
                val projection = catalog
                decoder.execute { decodeFrame(generation, data, receivedAt, projection) }
            }
            owned.loadUrl(url)
            handler.removeCallbacks(tick)
            handler.post(tick)
        } catch (_: Exception) { fail("webview_unavailable") }
    }
    private fun denied() = WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(byteArrayOf()))
    private fun decodeFrame(generation: Long, data: String, receivedAt: Long, projection: CatalogDelta) {
        if (generation != chunksGeneration) return
        val decoded = try {
            val frame = JSONObject(data)
            var length = data.length
            val message = if (frame.optString("type") == "bridgeChunk") {
                val text = synchronized(chunkLock) {
                    if (generation != chunksGeneration) return
                    chunks.add(frame.getString("id"), frame.getInt("index"), frame.getInt("total"), frame.getString("data"), receivedAt)
                } ?: return
                length = text.length
                JSONObject(text)
            } else frame
            when (message.optString("type")) {
                "catalogDelta", "synced" -> DecodedMessage.Catalog(projection.receive(message, length) ?: return)
                "catalog" -> DecodedMessage.Catalog(CatalogDelta.Result.Gap)
                else -> decodeMessage(message) ?: return
            }
        } catch (_: Exception) {
            DecodedMessage.Invalid
        }
        if (generation != chunksGeneration) return
        handler.post {
            if (generation != status.generation) return@post
            deliverDecoded(decoded)
        }
    }
    private fun decodeMessage(message: JSONObject): DecodedMessage? = when (message.optString("type")) {
        "hostReady" -> try {
            DecodedMessage.HostReady(RuntimeProtocol.capabilities(message))
        } catch (_: Exception) {
            DecodedMessage.CapabilityMismatch
        }
        "reply" -> DecodedMessage.Reply(
            id = message.optString("id"),
            error = if (message.has("error")) message.getString("error") else null,
            value = if (message.has("error")) null else message.opt("value"),
        )
        "bridgeError" -> DecodedMessage.BridgeError(when (message.optString("code")) {
            "message_too_large" -> "bridge_message_too_large"
            "duplicate_request" -> "bridge_duplicate_request"
            else -> "bridge_transport_error"
        })
        "ready" -> DecodedMessage.Ready
        "diagnostic" -> DecodedMessage.Diagnostic(
            stage = message.optString("stage"),
            stream = (message.opt("stream") as? String)?.ifBlank { null },
            code = (message.opt("code") as? String)?.ifBlank { null },
            errorFields = extractErrorFields(message),
        )
        "sessionTrace" -> DecodedMessage.SessionTrace(
            sessionId = (message.opt("sessionId") as? String)?.ifBlank { null },
            event = (message.opt("event") as? String)?.ifBlank { null },
            stage = (message.opt("stage") as? String)?.ifBlank { null },
            status = (message.opt("status") as? String)?.ifBlank { null },
            code = (message.opt("code") as? String)?.ifBlank { null },
            ageMs = (message.opt("ageMs") as? Number)?.toDouble(),
            attempts = (message.opt("attempts") as? Number)?.toDouble(),
            errorFields = extractErrorFields(message),
        )
        else -> RuntimeProtocol.event(message)?.let { DecodedMessage.Event(it) }
    }

    private fun requestCatalogBaseline() {
        if (!ready || catalogWait is CatalogWait.Refreshing) return
        if (catalogWait != CatalogWait.Deferred) deliverEvent(RuntimeEvent.SyncFailed("catalog_revision_gap"))
        if (!active) { catalogWait = CatalogWait.Deferred; return }
        val wait = CatalogWait.Refreshing(SystemClock.elapsedRealtime() + CommandDeadline.QUERY.milliseconds)
        catalogWait = wait
        request("requestCatalog", deadline = CommandDeadline.QUERY) { result ->
            if (catalogWait !== wait || result.isSuccess) return@request
            catalogWait = if (active) null else CatalogWait.Deferred
            if (active) deliverEvent(RuntimeEvent.SyncFailed("catalog_refresh_failed"))
        }
    }

    private fun deliverCatalog(result: CatalogDelta.Result) {
        when (result) {
            is CatalogDelta.Result.Started -> when (val wait = catalogWait) {
                is CatalogWait.Refreshing -> wait.revision = result.revision
                CatalogWait.Deferred -> Unit
                is CatalogWait.Receiving, null -> {
                    val deadline = (catalogPausedAt ?: SystemClock.elapsedRealtime()) + CommandDeadline.QUERY.milliseconds
                    catalogWait = CatalogWait.Receiving(deadline, result.revision)
                }
            }
            CatalogDelta.Result.Gap -> requestCatalogBaseline()
            CatalogDelta.Result.Limit -> deliverEvent(RuntimeEvent.SyncFailed("catalog_limit"))
            is CatalogDelta.Result.Committed -> {
                if (result.snapshot == null && catalogWait != null) return
                catalogWait = null
                result.snapshot?.let { deliverEvent(RuntimeEvent.CatalogUpdated(it)) }
                deliverEvent(result.synced)
            }
        }
    }

    private fun deliverEvent(event: RuntimeEvent) {
        if (event == RuntimeEvent.SyncFailed("catalog_limit")) catalogWait = null
        if (event is RuntimeEvent.Synced) ConnectionTrace.mark("synced")
        if (event is RuntimeEvent.Synced || event is RuntimeEvent.SyncFailed) health.endBootstrap("meta")
        if (event is RuntimeEvent.SessionUpdated && event.snapshot.id == activeSessionId && event.snapshot.status == "live" && !event.snapshot.overflow) {
            sessionLiveInGeneration = true
            sessionTerminationCounts.remove(event.snapshot.id)
        }
        if (!ready) return
        // Already posted catalog pairs survive suspension. Other events require an active consumer.
        if (!active && event !is RuntimeEvent.CatalogUpdated && event !is RuntimeEvent.Synced && event !is RuntimeEvent.SyncFailed) return
        eventListeners.toList().forEach { it(RuntimeEmission(status.generation, event)) }
    }

    private fun deliverDecoded(decoded: DecodedMessage) {
        if (decoded is DecodedMessage.Invalid) {
            recover("invalid_bridge_message")
            return
        }
        if (ready) health.acknowledged(SystemClock.elapsedRealtime())
        when (decoded) {
            is DecodedMessage.Catalog -> deliverCatalog(decoded.result)
            is DecodedMessage.HostReady -> {
                if (ready) { fail("duplicate_host_ready"); return }
                ready = true
                health.acknowledged(SystemClock.elapsedRealtime())
                val phase = if (active) RuntimePhase.READY else RuntimePhase.SUSPENDED
                publish(status.copy(phase = phase, capabilities = decoded.capabilities))
            }
            DecodedMessage.CapabilityMismatch -> fail("capability_protocol_mismatch")
            is DecodedMessage.Reply -> {
                val callback = pending.remove(decoded.id)?.complete ?: return
                if (decoded.error != null) callback(Result.failure(RuntimeFailure(decoded.error)))
                else callback(Result.success(decoded.value))
            }
            is DecodedMessage.BridgeError -> recover(decoded.reason)
            DecodedMessage.Ready -> Unit
            is DecodedMessage.Diagnostic -> {
                ConnectionTrace.diagnostic(
                    stage = decoded.stage,
                    stream = decoded.stream,
                    code = decoded.code,
                    extraFields = decoded.errorFields,
                )
                val streamKey = decoded.stream ?: "repo"
                when (decoded.stage) {
                    "repo_join", "bootstrap" -> health.beginBootstrap(streamKey, SystemClock.elapsedRealtime())
                    "repo_synced", "bootstrap_ok" -> {
                        // Keep meta's bootstrap grace until `synced` arrives: `applyCurrent()` scans
                        // and projects the full workspace catalog immediately after `repo_synced`.
                        if (streamKey != "meta") health.endBootstrap(streamKey)
                    }
                    "repo_room_error",
                    "repo_room_disconnected",
                    "repo_room_persistence_error",
                    "repo_storage_fallback",
                    "repo_storage_error",
                    -> health.endBootstrap(streamKey)
                    "repo_open_failed" -> health.clearBootstrap()
                }
            }
            is DecodedMessage.SessionTrace -> recordSessionTrace(decoded)
            is DecodedMessage.Event -> deliverEvent(decoded.event)
            DecodedMessage.Invalid -> Unit
        }
    }
    private fun extractErrorFields(message: JSONObject): Map<String, String> = buildMap {
        (message.opt("failureKind") as? String)?.ifBlank { null }?.let { put("failureKind", it) }
        (message.opt("errorSource") as? String)?.ifBlank { null }?.let { put("errorSource", it) }
        (message.opt("errorStage") as? String)?.ifBlank { null }?.let { put("errorStage", it) }
        (message.opt("errorOp") as? String)?.ifBlank { null }?.let { put("errorOp", it) }
        (message.opt("originalCode") as? String)?.ifBlank { null }?.let { put("originalCode", it) }
        (message.opt("httpStatus") as? Number)?.toInt()?.takeIf { it in 100..599 }?.let { put("httpStatus", it.toString()) }
        (message.opt("retryable") as? Boolean)?.let { put("retryable", it.toString()) }
        (message.opt("errorName") as? String)?.ifBlank { null }?.let { put("errorName", it) }
        (message.opt("errorDetail") as? String)?.ifBlank { null }?.let { put("errorDetail", it) }
    }

    private fun recordSessionTrace(trace: DecodedMessage.SessionTrace) {
        val sessionId = trace.sessionId ?: return
        val eventName = when (trace.event) {
            "retry" -> "read_retry"
            "slow" -> "read_slow"
            "stalled" -> "read_stalled"
            "status" -> "session_status"
            "resume" -> "session_resume"
            else -> return
        }
        val fields = buildMap {
            put("session", DiagnosticsStore.correlation(sessionId))
            trace.stage?.let { put("readStage", it) }
            trace.status?.let { put("syncStatus", it) }
            trace.code?.let { DiagnosticsStore.normalizeCode(it)?.let { safe -> put("syncCode", safe) } }
            trace.ageMs?.takeIf { it.isFinite() && kotlin.math.abs(it) < 1e12 }?.let { put("ageMs", it.toLong().toString()) }
            trace.attempts?.takeIf { it.isFinite() && kotlin.math.abs(it) < 1e12 }?.let { put("attempts", it.toLong().toString()) }
            putAll(trace.errorFields)
        }
        Diagnostics.record("session-sync", eventName, fields)
    }

    internal fun isSessionQuarantined(id: String): Boolean {
        assertOwner()
        return id in quarantinedSessions
    }

    internal fun noteWatchSession(id: String): Boolean {
        assertOwner()
        if (id in quarantinedSessions) {
            if (activeSessionId == id) {
                activeSessionId = null
                sessionLiveInGeneration = false
            }
            deliverEvent(RuntimeEvent.SessionUpdated(overflowSessionSnapshot(id)))
            return false
        }
        if (activeSessionId != id) {
            activeSessionId = id
            sessionLiveInGeneration = false
        }
        return true
    }

    internal fun noteCloseSession(id: String) {
        assertOwner()
        if (activeSessionId == id) {
            activeSessionId = null
            sessionLiveInGeneration = false
        }
    }

    internal fun observeEvents(listener: (RuntimeEmission) -> Unit): AutoCloseable {
        assertOwner(); eventListeners.add(listener)
        return AutoCloseable { assertOwner(); eventListeners.remove(listener) }
    }
    internal fun request(method: String, args: JSONArray = JSONArray(), deadline: CommandDeadline = CommandDeadline.CONTROL, completion: (Result<Any?>) -> Unit): AutoCloseable {
        assertOwner()
        val empty = AutoCloseable { }
        if (!ready || !active || !started) { completion(Result.failure(RuntimeFailure("runtime_not_ready"))); return empty }
        if (method !in status.capabilities) { completion(Result.failure(RuntimeFailure("unsupported_command"))); return empty }
        val owned = view ?: run { completion(Result.failure(RuntimeFailure("runtime_unavailable"))); return empty }
        val control = method == "ping" || method == "setActive"
        if (pending.size >= 32 || (!control && pending.values.count { !it.control } >= 30)) { completion(Result.failure(RuntimeFailure("too_many_commands"))); return empty }
        val id = "${status.generation}:${++requestId}"
        val request = JSONObject().put("id", id).put("method", method).put("args", args)
        val json = request.toString()
        if (json.length > 192 * 1024) { completion(Result.failure(RuntimeFailure("command_too_large"))); return empty }
        pending[id] = Pending(SystemClock.elapsedRealtime() + deadline.milliseconds, control, completion)
        owned.evaluateJavascript("globalThis.androidDispatch(JSON.parse(${JSONObject.quote(json)}))", null)
        return AutoCloseable {
            assertOwner()
            if (pending.remove(id) != null && view === owned) cancelJavascript(id)
        }
    }
    private fun cancelJavascript(id: String) {
        val command = JSONObject().put("id", id).put("method", "\$cancel").put("args", JSONArray().put(id))
        view?.evaluateJavascript("globalThis.androidDispatch(JSON.parse(${JSONObject.quote(command.toString())}))", null)
    }
    override fun ping(completion: (Result<Boolean>) -> Unit) {
        request("ping") { result -> completion(result.mapCatching { it as? Boolean ?: throw RuntimeFailure("invalid_ping_reply") }) }
    }
    override fun setActive(active: Boolean) {
        assertOwner()
        if (this.active == active) return
        if (!active) {
            if (ready) request("setActive", JSONArray().put(false)) {}
            this.active = false
            val now = SystemClock.elapsedRealtime()
            catalogPausedAt = now
            health.suspend(now)
            synchronized(chunkLock) { chunks.suspend(now) }
            handler.removeCallbacks(tick)
            cancelPending("runtime_suspended")
            view?.onPause()
            if (started) publish(status.copy(phase = RuntimePhase.SUSPENDED))
        } else {
            this.active = true
            val now = SystemClock.elapsedRealtime()
            catalogPausedAt?.let { start -> (catalogWait as? CatalogWait.Pending)?.let { it.deadline += now - start } }
            catalogPausedAt = null
            health.resume(now)
            synchronized(chunkLock) { chunks.resume(now) }
            if (!started) return
            if (view == null) { create(); return }
            view?.onResume()
            val phase = if (ready) RuntimePhase.READY else RuntimePhase.STARTING
            publish(status.copy(phase = phase))
            if (ready) request("setActive", JSONArray().put(true)) {}
            if (catalogWait == CatalogWait.Deferred) requestCatalogBaseline()
            handler.post(tick)
        }
    }
    private fun recover(reason: String) {
        if (!started) return
        ConnectionTrace.diagnostic(stage = "runtime_recover", code = reason)
        if (!active) { dispose("runtime_replaced"); return }
        if (reason == "renderer_gone" || reason == "bridge_message_too_large") {
            val suspectId = activeSessionId
            if (suspectId != null && !sessionLiveInGeneration) {
                val count = (sessionTerminationCounts[suspectId] ?: 0) + 1
                if (count >= MAX_CONSECUTIVE_SESSION_TERMINATIONS) {
                    sessionTerminationCounts.remove(suspectId)
                    quarantinedSessions.add(suspectId)
                    activeSessionId = null
                    health.resetRestarts()
                    Diagnostics.record(
                        category = "session-sync",
                        event = "session_quarantined",
                        fields = mapOf(
                            "session" to DiagnosticsStore.correlation(suspectId),
                            "syncCode" to reason,
                            "count" to count.toString(),
                        ),
                    )
                    deliverEvent(RuntimeEvent.SessionUpdated(overflowSessionSnapshot(suspectId)))
                } else {
                    sessionTerminationCounts[suspectId] = count
                }
            }
        }
        if (!health.allowRestart(SystemClock.elapsedRealtime())) { fail("restart_limit_$reason"); return }
        publish(status.copy(automaticRestarts = status.automaticRestarts + 1, recoveryReason = reason))
        create()
    }
    private fun fail(reason: String) {
        ConnectionTrace.diagnostic(stage = "runtime_failed", code = reason)
        dispose("runtime_failed")
        started = false
        publish(status.copy(phase = RuntimePhase.FAILED, failure = reason, fault = runtimeFault(reason)))
    }
    private fun cancelPending(reason: String) {
        pending.keys.toList().forEach(::cancelJavascript)
        val calls = pending.values.toList()
        pending.clear()
        pingPending = false
        calls.forEach { it.complete(Result.failure(RuntimeFailure(reason))) }
    }
    private fun dispose(reason: String) {
        handler.removeCallbacks(tick)
        ready = false
        sessionLiveInGeneration = false
        health.clearBootstrap()
        catalog = CatalogDelta()
        catalogWait = null
        catalogPausedAt = null
        val nextGeneration = status.generation + 1
        synchronized(chunkLock) {
            chunksGeneration = nextGeneration
            chunks.clear()
        }
        status = status.copy(generation = nextGeneration, capabilities = emptySet())
        val old = view
        view = null
        cancelPending(reason)
        old?.stopLoading()
        old?.destroy()
    }
    override fun stop() {
        assertOwner(); started = false
        activeSessionId = null
        sessionLiveInGeneration = false
        sessionTerminationCounts.clear()
        quarantinedSessions.clear()
        dispose("runtime_stopped")
        publish(status.copy(phase = RuntimePhase.STOPPED))
    }

    private companion object {
        const val MAX_CONSECUTIVE_SESSION_TERMINATIONS = 2

        fun overflowSessionSnapshot(id: String) = SessionSnapshot(
            id = id,
            status = "offline",
            messages = emptyList(),
            sendReady = false,
            controlReady = false,
            overflow = true,
        )
    }
}
