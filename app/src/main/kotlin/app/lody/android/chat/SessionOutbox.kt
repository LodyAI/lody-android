package app.lody.android.chat

import android.content.Context
import app.lody.android.BackendEnvironment
import app.lody.android.catalog.CatalogState
import app.lody.android.catalog.ConnectionPhase
import app.lody.android.home.AppPreferences
import app.lody.android.runtime.*
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject

internal interface OutboxStorage {
    fun readAll(): Map<String, String>
    fun write(key: String, value: String)
    fun remove(key: String)
    fun clear()
}

private class SharedPreferencesOutboxStorage(
    context: Context,
    fileName: String,
) : OutboxStorage {
    private val appContext = context.applicationContext
    private val name = fileName
    private fun prefs() = appContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun readAll(): Map<String, String> = buildMap {
        for ((k, raw) in prefs().all) {
            if (raw is String) put(k, raw)
        }
    }

    override fun write(key: String, value: String) {
        prefs().edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs().edit().remove(key).apply()
    }

    override fun clear() {
        prefs().edit().clear().apply()
    }
}

class SessionOutbox internal constructor(
    private val storage: OutboxStorage,
    private val tasks: CoroutineScope,
    private val catalog: StateFlow<CatalogState>,
    private val turnQuota: suspend (RuntimeScope, String) -> String?,
    private val upload: suspend (RuntimeScope, String, List<PendingAttachment>) -> List<JSONObject>?,
    private val send: suspend (RuntimeScope, SendTextRequest) -> RuntimeResult.Sent,
    private val retryPending: (suspend (RuntimeScope, String, String) -> String)? = null,
    private val sleep: suspend (Long) -> Unit = { ms -> delay(ms) },
) {
    constructor(
        context: Context,
        tasks: CoroutineScope,
        catalog: StateFlow<CatalogState>,
        turnQuota: suspend (RuntimeScope, String) -> String?,
        upload: suspend (RuntimeScope, String, List<PendingAttachment>) -> List<JSONObject>?,
        send: suspend (RuntimeScope, SendTextRequest) -> RuntimeResult.Sent,
        retryPending: (suspend (RuntimeScope, String, String) -> String)? = null,
        sleep: suspend (Long) -> Unit = { ms -> delay(ms) },
    ) : this(
        storage = SharedPreferencesOutboxStorage(context, FILE + BackendEnvironment.storageSuffix),
        tasks = tasks,
        catalog = catalog,
        turnQuota = turnQuota,
        upload = upload,
        send = send,
        retryPending = retryPending,
        sleep = sleep,
    )
    data class Foreground(
        val live: Boolean = false,
        val busy: Boolean = false,
        val streaming: Boolean = false,
        val steerable: Boolean = false,
        val queuedBehavior: String = AppPreferences.QUEUE,
    )

    data class Record(
        val scope: RuntimeScope,
        val sessionId: String,
        val turnId: String,
        val text: String,
        val shownText: String,
        val shownReferences: List<MessageReference>,
        val quotes: List<MessageQuoteCard>,
        val files: List<PendingAttachment>,
        val previews: List<MessageAttachment>,
        val at: String,
        val machineId: String,
        val cliType: String,
        val agentType: String,
        val resume: String?,
        val modelId: String?,
        val modeId: String?,
        val effort: String?,
        val explicitChoice: Boolean,
        val role: RoleSend,
        val agentConfigId: String?,
        val configOptionValues: Map<String, Any>,
        val mcpServerIds: List<String>? = null,
        val persist: Boolean,
        val phase: String = "waiting",
        val reason: String? = null,
        val reasoningEffortConfigId: String? = null,
        val rpcAccepted: Boolean? = null,
    ) {
        val blocksInput: Boolean
            get() = phase == "waiting" || phase == "sending" || phase == "unknown" || phase == "uploaded"

        fun delivery(sessionLive: Boolean): Delivery = when (phase) {
            "waiting" -> if (sessionLive) Delivery.Sending else Delivery.Waiting
            "sending" -> Delivery.Sending
            "queued" -> Delivery.Queued
            "failed" -> Delivery.Failed
            "unknown", "uploaded" -> Delivery.Unknown
            "sent" -> if (rpcAccepted == true) Delivery.Seen else Delivery.Sent
            else -> Delivery.Sent
        }
    }

    data class Failure(
        val scope: RuntimeScope,
        val sessionId: String,
        val turnId: String,
        val reason: String?,
        val uploadFailed: Boolean,
        val record: Record,
    )

    private data class ReconcileState(val turnId: String, val count: Int, val waiting: Boolean)

    private val mutable = MutableStateFlow(loadInitial())
    val state: StateFlow<Map<String, Record>> = mutable.asStateFlow()
    private val failureEvents = MutableSharedFlow<Failure>(extraBufferCapacity = 8)
    val failures: SharedFlow<Failure> = failureEvents.asSharedFlow()

    private val foregrounds = mutableMapOf<String, Foreground>()
    private val inflight = mutableMapOf<String, Job>()
    private val reconcilingKeys = mutableSetOf<String>()
    private val reconcileStates = mutableMapOf<String, ReconcileState>()
    private val reconcileTimers = mutableMapOf<String, Job>()
    private var lastLiveWorkspace: String? = null
    private var scheduled = false

    init {
        tasks.launch {
            catalog.map { it.workspace?.id to it.phase }.distinctUntilChanged().collect { (workspaceId, phase) ->
                val nowLive = workspaceId?.takeIf { phase == ConnectionPhase.LIVE }
                if (nowLive != null && nowLive != lastLiveWorkspace) {
                    val prefix = "\u0000$nowLive\u0000"
                    for (k in reconcileStates.keys.toList()) {
                        if (k !in foregrounds && k.contains(prefix)) clearReconcileState(k)
                    }
                }
                lastLiveWorkspace = nowLive
                if (phase == ConnectionPhase.LIVE) schedule()
            }
        }
    }

    fun key(scope: RuntimeScope, sessionId: String) = "${scope.accountId}\u0000${scope.workspaceId}\u0000$sessionId"

    fun record(scope: RuntimeScope, sessionId: String): Record? = mutable.value[key(scope, sessionId)]

    fun setForeground(scope: RuntimeScope, sessionId: String, state: Foreground) {
        val k = key(scope, sessionId)
        val previous = foregrounds[k]
        if (previous == state) return
        if (state.live && previous?.live != true) clearReconcileState(k)
        foregrounds[k] = state
        schedule()
    }

    fun leaveForeground(scope: RuntimeScope, sessionId: String) {
        if (foregrounds.remove(key(scope, sessionId)) != null) schedule()
    }

    fun submit(record: Record) {
        val k = key(record.scope, record.sessionId)
        if (k in inflight) return
        val existing = mutable.value[k]
        if (existing != null && existing.blocksInput) return
        clearReconcileState(k)
        put(k, record.copy(phase = "waiting", reason = null))
        schedule()
    }

    fun retry(scope: RuntimeScope, sessionId: String, turnId: String) {
        val k = key(scope, sessionId)
        val existing = mutable.value[k] ?: return
        if (existing.turnId != turnId || existing.phase != "failed" || k in inflight) return
        clearReconcileState(k)
        put(k, existing.copy(phase = "waiting", reason = null))
        schedule()
    }

    fun forget(scope: RuntimeScope, sessionId: String, turnId: String) {
        val k = key(scope, sessionId)
        val existing = mutable.value[k] ?: return
        if (existing.turnId != turnId) return
        if (k in inflight && k !in reconcilingKeys) return
        if (k in reconcilingKeys) {
            reconcilingKeys.remove(k)
            inflight.remove(k)?.cancel()
        }
        clearReconcileState(k)
        if (existing.phase in setOf("unknown", "uploaded", "failed", "waiting", "queued", "sent")) remove(k)
    }

    fun reconcile(
        scope: RuntimeScope,
        sessionId: String,
        turnId: String,
        state: String,
        replacementId: () -> String = { UUID.randomUUID().toString() },
    ): Boolean {
        val k = key(scope, sessionId)
        val existing = mutable.value[k] ?: return false
        if (existing.turnId != turnId || (k in inflight && k !in reconcilingKeys)) return false
        if (existing.phase !in setOf("unknown", "uploaded")) return false
        if (k in reconcilingKeys) {
            reconcilingKeys.remove(k)
            inflight.remove(k)?.cancel()
        }
        clearReconcileState(k)
        val next = reconcileOutboxRecord(existing, state, replacementId)
        if (next == null) remove(k) else if (next != existing) put(k, next)
        return true
    }

    fun acknowledge(
        scope: RuntimeScope,
        sessionId: String,
        landedTurnIds: Set<String>,
        settledTurnIds: Set<String> = landedTurnIds,
    ) {
        val k = key(scope, sessionId)
        val existing = mutable.value[k] ?: return
        if ((k !in inflight || k in reconcilingKeys) && shouldAcknowledgeOutbox(existing, landedTurnIds, settledTurnIds)) {
            if (k in reconcilingKeys) {
                reconcilingKeys.remove(k)
                inflight.remove(k)?.cancel()
            }
            clearReconcileState(k)
            remove(k)
        }
    }

    fun clear() {
        inflight.values.forEach { it.cancel() }
        inflight.clear()
        reconcilingKeys.clear()
        reconcileTimers.values.forEach { it.cancel() }
        reconcileTimers.clear()
        reconcileStates.clear()
        foregrounds.clear()
        mutable.value = emptyMap()
        storage.clear()
    }

    private fun clearReconcileState(k: String) {
        reconcileTimers.remove(k)?.cancel()
        reconcileStates.remove(k)
    }

    private fun canReconcileNow(k: String, turnId: String): Boolean {
        val current = reconcileStates[k] ?: return true
        if (current.turnId != turnId) {
            clearReconcileState(k)
            return true
        }
        return !current.waiting && current.count < MAX_RECONCILE_ATTEMPTS
    }

    private fun put(k: String, record: Record) {
        mutable.value = mutable.value + (k to record)
        if (record.persist) storage.write(k, encode(record).toString()) else storage.remove(k)
    }

    private fun remove(k: String) {
        if (k !in mutable.value) return
        mutable.value = mutable.value - k
        storage.remove(k)
    }

    private fun schedule() {
        if (scheduled) return
        scheduled = true
        tasks.launch {
            scheduled = false
            runPending()
        }
    }

    private fun runPending() {
        val records = mutable.value
        for (k in reconcileStates.keys.toList()) {
            val current = records[k]
            if (current == null || current.phase !in setOf("unknown", "uploaded")) {
                clearReconcileState(k)
            }
        }
        val catalogState = catalog.value
        val activeWorkspace = catalogState.workspace?.id
        val catalogLive = catalogState.phase == ConnectionPhase.LIVE
        var backgroundActive = inflight.keys.count { it !in foregrounds }
        for ((k, record) in records) {
            if (k in inflight) continue
            val fg = foregrounds[k]
            if (retryPending != null && record.phase in setOf("unknown", "uploaded")) {
                val ready = if (fg != null) fg.live else (catalogLive && record.scope.workspaceId == activeWorkspace && backgroundActive < MAX_BACKGROUND_SENDS)
                if (ready && canReconcileNow(k, record.turnId)) {
                    if (fg == null) backgroundActive++
                    startReconcile(k, record)
                }
                continue
            }
            if (record.phase != "waiting") continue
            if (fg != null) {
                if (!fg.live) continue
                start(k, record, fg)
            } else if (catalogLive && record.scope.workspaceId == activeWorkspace && backgroundActive < MAX_BACKGROUND_SENDS) {
                backgroundActive++
                start(k, record, null)
            }
        }
    }

    private fun startReconcile(k: String, record: Record) {
        val reconciler = retryPending ?: return
        val turnId = record.turnId
        reconcileTimers.remove(k)?.cancel()
        val attempt = (reconcileStates[k]?.takeIf { it.turnId == turnId }?.count ?: 0) + 1
        reconcileStates[k] = ReconcileState(turnId, attempt, waiting = true)
        reconcilingKeys += k
        val job = tasks.launch {
            var resolved = false
            try {
                val outcome = try {
                    reconciler(record.scope, record.sessionId, turnId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    "pending"
                }
                val latest = mutable.value[k]
                if (latest == null || latest.turnId != turnId || latest.phase !in setOf("unknown", "uploaded")) {
                    resolved = true
                } else if (outcome != "pending") {
                    val next = reconcileOutboxRecord(latest, outcome)
                    if (next == null) remove(k) else if (next != latest) put(k, next)
                    resolved = true
                }
            } finally {
                reconcilingKeys.remove(k)
                inflight.remove(k)
                if (resolved) {
                    clearReconcileState(k)
                } else if (reconcileStates[k]?.turnId == turnId) {
                    if (attempt < MAX_RECONCILE_ATTEMPTS) {
                        val backoff = RECONCILE_BACKOFF_MS[minOf(attempt - 1, RECONCILE_BACKOFF_MS.lastIndex)]
                        reconcileTimers[k] = tasks.launch {
                            sleep(backoff)
                            if (reconcileStates[k]?.turnId == turnId) {
                                reconcileTimers.remove(k)
                                reconcileStates[k] = ReconcileState(turnId, attempt, waiting = false)
                                schedule()
                            }
                        }
                    } else {
                        reconcileStates[k] = ReconcileState(turnId, attempt, waiting = false)
                    }
                }
                schedule()
            }
        }
        inflight[k] = job
    }

    private fun start(k: String, record: Record, fg: Foreground?) {
        val sending = record.copy(phase = "sending", reason = null)
        put(k, sending)
        val job = tasks.launch {
            try {
                dispatch(k, sending, fg)
            } finally {
                inflight.remove(k)
                schedule()
            }
        }
        inflight[k] = job
    }

    private suspend fun dispatch(k: String, record: Record, fg: Foreground?) {
        val scope = record.scope
        val sessionId = record.sessionId
        if (record.files.isNotEmpty()) {
            val early = try { turnQuota(scope, sessionId) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            if (quotaFailure(early) != null) {
                val failed = record.copy(phase = "failed", reason = early)
                put(k, failed)
                failureEvents.tryEmit(Failure(scope, sessionId, record.turnId, early, uploadFailed = false, record = failed))
                return
            }
        }
        val blocks = if (record.files.isEmpty()) emptyList() else try { upload(scope, sessionId, record.files) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        if (blocks == null) {
            val failed = record.copy(phase = "failed", reason = "upload_failed")
            put(k, failed)
            failureEvents.tryEmit(Failure(scope, sessionId, record.turnId, "upload_failed", uploadFailed = true, record = failed))
            return
        }
        val latestFg = foregrounds[k] ?: fg
        val guide = latestFg != null && latestFg.streaming && latestFg.steerable && latestFg.queuedBehavior == AppPreferences.GUIDE
        val queue = latestFg != null && (latestFg.busy || latestFg.streaming) && !guide
        val request = SendTextRequest(
            sessionId = sessionId,
            turnId = record.turnId,
            text = record.text,
            machineId = record.machineId,
            cliType = record.cliType,
            agentType = record.agentType,
            resume = record.resume,
            queue = queue,
            modelId = record.modelId,
            modeId = if (record.explicitChoice) record.modeId else null,
            effort = record.effort,
            reasoningEffortConfigId = record.reasoningEffortConfigId,
            explicitChoice = record.explicitChoice,
            attachments = blocks,
            role = record.role,
            agentConfigId = record.agentConfigId,
            configOptionValues = record.configOptionValues,
            guide = guide,
            quotes = record.quotes,
            mcpServerIds = record.mcpServerIds,
        )
        var reason: String? = null
        var rpcAccepted: Boolean? = null
        val state = try {
            val sent = send(scope, request)
            reason = sent.reason
            rpcAccepted = sent.rpcAccepted
            sent.state
        } catch (cancelled: CancellationException) {
            if (mutable.value[k]?.turnId == record.turnId) put(k, record.copy(phase = "unknown"))
            throw cancelled
        } catch (_: Exception) {
            "unknown"
        }
        if (mutable.value[k]?.turnId != record.turnId) return
        if (state == "not_sent" && (reason == "session_not_ready" || reason == "metadata_not_ready")) {
            put(k, record.copy(phase = "waiting", reason = null, rpcAccepted = null))
            sleep(1_000L)
            return
        }
        if (state == "not_sent") {
            val failed = record.copy(phase = "failed", reason = reason, rpcAccepted = null)
            put(k, failed)
            failureEvents.tryEmit(Failure(scope, sessionId, record.turnId, reason, uploadFailed = false, record = failed))
            return
        }
        val nextPhase = when (state) {
            "queued" -> "queued"
            "uploaded" -> "uploaded"
            "unknown" -> "unknown"
            else -> "sent"
        }
        val nextRpcAccepted = if (state == "accepted") rpcAccepted != false else null
        put(k, record.copy(phase = nextPhase, reason = null, rpcAccepted = nextRpcAccepted))
    }

    private fun loadInitial(): Map<String, Record> {
        val stored = storage.readAll()
        if (stored.isEmpty()) return emptyMap()
        val result = mutableMapOf<String, Record>()
        for ((k, text) in stored) {
            val decoded = runCatching { decode(JSONObject(text)) }.getOrNull() ?: continue
            val restored = when {
                decoded.phase == "sending" -> decoded.copy(phase = "unknown")
                decoded.phase == "waiting" && decoded.previews.isNotEmpty() -> {
                    decoded.copy(phase = "failed", reason = "upload_failed")
                }
                else -> decoded
            }
            if (restored.phase != decoded.phase) storage.write(k, encode(restored).toString())
            result[k] = restored
        }
        return result
    }

    private fun encode(record: Record): JSONObject = JSONObject().apply {
        put("accountId", record.scope.accountId)
        put("workspaceId", record.scope.workspaceId)
        put("sessionId", record.sessionId)
        put("turnId", record.turnId)
        put("text", record.text)
        put("shownText", record.shownText)
        put("shownReferences", JSONArray(record.shownReferences.map { JSONObject().put("start", it.start).put("end", it.end) }))
        put("quotes", JSONArray(record.quotes.map { JSONObject().put("id", it.id).put("snapshot", it.snapshot).put("comment", it.comment) }))
        put("previews", JSONArray(record.previews.map { JSONObject().put("name", it.name).put("image", it.image) }))
        put("at", record.at)
        put("machineId", record.machineId)
        put("cliType", record.cliType)
        put("agentType", record.agentType)
        if (record.resume != null) put("resume", record.resume)
        if (record.modelId != null) put("modelId", record.modelId)
        if (record.modeId != null) put("modeId", record.modeId)
        if (record.effort != null) put("effort", record.effort)
        if (record.reasoningEffortConfigId != null) put("reasoningEffortConfigId", record.reasoningEffortConfigId)
        put("explicitChoice", record.explicitChoice)
        when (val r = record.role) {
            RoleSend.Inherit -> put("roleKind", "inherit")
            RoleSend.None -> put("roleKind", "none")
            is RoleSend.Role -> { put("roleKind", "role"); put("roleId", r.id) }
        }
        if (record.agentConfigId != null) put("agentConfigId", record.agentConfigId)
        val options = JSONObject()
        for ((optKey, optValue) in record.configOptionValues) {
            if (optValue is Boolean || optValue is String) options.put(optKey, optValue)
        }
        put("configOptionValues", options)
        record.mcpServerIds?.let { put("mcpServerIds", JSONArray(it)) }
        put("phase", record.phase)
        if (record.reason != null) put("reason", record.reason)
        if (record.rpcAccepted != null) put("rpcAccepted", record.rpcAccepted)
    }

    private fun decode(json: JSONObject): Record? {
        val accountId = json.optString("accountId").takeIf { it.isNotBlank() } ?: return null
        val workspaceId = json.optString("workspaceId").takeIf { it.isNotBlank() } ?: return null
        val sessionId = json.optString("sessionId").takeIf { it.isNotBlank() } ?: return null
        val turnId = json.optString("turnId").takeIf { it.isNotBlank() } ?: return null
        val machineId = json.optString("machineId").takeIf { it.isNotBlank() } ?: return null
        val cliType = json.optString("cliType").takeIf { it.isNotBlank() } ?: return null
        val agentType = json.optString("agentType").takeIf { it.isNotBlank() } ?: return null
        val refsArray = json.optJSONArray("shownReferences") ?: JSONArray()
        val refs = (0 until refsArray.length()).mapNotNull { index ->
            val item = refsArray.optJSONObject(index) ?: return@mapNotNull null
            MessageReference(item.optInt("start"), item.optInt("end"))
        }
        val quotesArray = json.optJSONArray("quotes") ?: JSONArray()
        val quotes = (0 until quotesArray.length()).mapNotNull { index ->
            val card = quotesArray.optJSONObject(index) ?: return@mapNotNull null
            val id = card.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val snapshot = card.optString("snapshot").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            MessageQuoteCard(id, snapshot, card.optString("comment"))
        }
        val previewsArray = json.optJSONArray("previews") ?: JSONArray()
        val previews = (0 until previewsArray.length()).mapNotNull { index ->
            val item = previewsArray.optJSONObject(index) ?: return@mapNotNull null
            val name = item.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            MessageAttachment(name, item.optBoolean("image"))
        }
        val role = when (json.optString("roleKind", "inherit")) {
            "none" -> RoleSend.None
            "role" -> json.optString("roleId").takeIf { it.isNotBlank() }?.let { RoleSend.Role(it) } ?: RoleSend.Inherit
            else -> RoleSend.Inherit
        }
        val optionsJson = json.optJSONObject("configOptionValues")
        val options = mutableMapOf<String, Any>()
        if (optionsJson != null) {
            val keys = optionsJson.keys()
            while (keys.hasNext()) {
                val optKey = keys.next()
                val v = optionsJson.opt(optKey)
                if (v is Boolean || v is String) options[optKey] = v
            }
        }
        val mcpServerIds = json.optJSONArray("mcpServerIds")?.let { arr ->
            (0 until arr.length()).mapNotNull { (arr.opt(it) as? String)?.takeIf { id -> id.isNotBlank() } }
        }
        val text = json.optString("text")
        return Record(
            scope = RuntimeScope(accountId, workspaceId),
            sessionId = sessionId,
            turnId = turnId,
            text = text,
            shownText = json.optString("shownText", text),
            shownReferences = refs,
            quotes = quotes,
            files = emptyList(),
            previews = previews,
            at = json.optString("at", Instant.now().toString()),
            machineId = machineId,
            cliType = cliType,
            agentType = agentType,
            resume = (json.opt("resume") as? String)?.takeIf { it.isNotBlank() },
            modelId = json.opt("modelId") as? String,
            modeId = json.opt("modeId") as? String,
            effort = json.opt("effort") as? String,
            explicitChoice = json.optBoolean("explicitChoice", false),
            role = role,
            agentConfigId = (json.opt("agentConfigId") as? String)?.takeIf { it.isNotBlank() },
            configOptionValues = options,
            mcpServerIds = mcpServerIds,
            persist = true,
            phase = json.optString("phase", "waiting"),
            reason = json.opt("reason") as? String,
            reasoningEffortConfigId = (json.opt("reasoningEffortConfigId") as? String)?.takeIf { it.isNotBlank() },
            rpcAccepted = if (json.has("rpcAccepted") && !json.isNull("rpcAccepted")) json.optBoolean("rpcAccepted") else null,
        )
    }

    companion object {
        private const val FILE = "session-outbox-v1"
        private const val MAX_BACKGROUND_SENDS = 8
        internal const val MAX_RECONCILE_ATTEMPTS = 3
        internal val RECONCILE_BACKOFF_MS = longArrayOf(1_000L, 2_000L)
    }
}

private val SettledUserStatuses = setOf(
    "seen", "processing", "handled", "failed", "canceled", "completed", "done",
    // Loro steer delivery_unknown turns own their visual state in the transcript.
    "delivery_unknown",
)

/**
 * Turns that the transcript authoritatively proves settled, picked up by the computer,
 * or replied to.
 */
internal fun settledTurnIds(messages: List<SessionMessage>): Set<String> {
    val settled = mutableSetOf<String>()
    var latestUserId: String? = null
    for (message in messages) {
        when (message.role) {
            "user" -> {
                latestUserId = message.id
                if (message.status in SettledUserStatuses) settled += message.id
            }
            "assistant" -> {
                if (latestUserId != null) settled += latestUserId
            }
        }
    }
    return settled
}

internal fun shouldAcknowledgeOutbox(
    record: SessionOutbox.Record,
    landedTurnIds: Set<String>,
    settledTurnIds: Set<String>,
): Boolean = when (record.phase) {
    "sent", "queued" -> record.turnId in landedTurnIds
    "unknown", "uploaded" -> record.turnId in settledTurnIds
    else -> false
}

/**
 * Apply an authoritative `retryPendingInput` outcome to an `unknown`/`uploaded` outbox record.
 * Returns null when the record should be removed (`settled`), or the next record state.
 */
internal fun reconcileOutboxRecord(
    record: SessionOutbox.Record,
    state: String,
    replacementId: () -> String = { UUID.randomUUID().toString() },
): SessionOutbox.Record? {
    if (record.phase !in setOf("unknown", "uploaded")) return record
    return when (state) {
        "settled" -> null
        "accepted" -> record.copy(phase = "sent", reason = null, rpcAccepted = false)
        "queued" -> record.copy(phase = "queued", reason = null, rpcAccepted = null)
        "not_saved" -> record.copy(phase = "failed", reason = "not_saved", rpcAccepted = null)
        "terminal" -> record.copy(turnId = replacementId(), phase = "failed", reason = "input_already_terminal", rpcAccepted = null)
        else -> record
    }
}
