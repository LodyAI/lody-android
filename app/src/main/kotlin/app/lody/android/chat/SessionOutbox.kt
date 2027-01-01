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

private val RevisionId = Regex("qr1:[0-9a-f]{64}")

internal interface OutboxStorage {
    fun readAll(): Map<String, String>
    fun write(key: String, value: String)
    /** A versioned send may reach the owner only after the exact request is durable. */
    suspend fun checkpoint(key: String, value: String): Boolean {
        write(key, value)
        return true
    }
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

    override suspend fun checkpoint(key: String, value: String): Boolean = withContext(Dispatchers.IO) {
        prefs().edit().putString(key, value).commit()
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
    private val create: (suspend (RuntimeScope, CreateRequest) -> CreationReceipt)? = null,
    private val sleep: suspend (Long) -> Unit = { ms -> delay(ms) },
    internal var onExplicitMachineSend: ((RuntimeScope, String) -> Unit)? = null,
    private val inspectInput: (suspend (RuntimeScope, RuntimeCommand.RetryPendingInput) -> RuntimeResult.PendingInputRetried)? = null,
) {
    constructor(
        context: Context,
        tasks: CoroutineScope,
        catalog: StateFlow<CatalogState>,
        turnQuota: suspend (RuntimeScope, String) -> String?,
        upload: suspend (RuntimeScope, String, List<PendingAttachment>) -> List<JSONObject>?,
        send: suspend (RuntimeScope, SendTextRequest) -> RuntimeResult.Sent,
        create: (suspend (RuntimeScope, CreateRequest) -> CreationReceipt)? = null,
        sleep: suspend (Long) -> Unit = { ms -> delay(ms) },
        onExplicitMachineSend: ((RuntimeScope, String) -> Unit)? = null,
        inspectInput: (suspend (RuntimeScope, RuntimeCommand.RetryPendingInput) -> RuntimeResult.PendingInputRetried)? = null,
    ) : this(
        storage = SharedPreferencesOutboxStorage(context, FILE + BackendEnvironment.storageSuffix),
        tasks = tasks,
        catalog = catalog,
        turnQuota = turnQuota,
        upload = upload,
        send = send,
        create = create,
        sleep = sleep,
        onExplicitMachineSend = onExplicitMachineSend,
        inspectInput = inspectInput,
    )
    data class Foreground(
        val live: Boolean = false,
        val busy: Boolean = false,
        val streaming: Boolean = false,
        val steerable: Boolean = false,
        val queuedBehavior: String = AppPreferences.QUEUE,
        val activeTurnId: String? = null,
    ) {
        /** Sends directly into the live turn when streaming, steerable, and Guide is chosen. */
        val sendsAsGuide: Boolean
            get() = streaming && steerable && queuedBehavior == AppPreferences.GUIDE

        /** Sends into the queue whenever the session is busy/streaming and not guiding. */
        val sendsAsQueue: Boolean
            get() = (busy || streaming) && !sendsAsGuide

        /** A new send freezes this route before attachment preparation. */
        val guideTarget: String?
            get() = activeTurnId?.takeIf { sendsAsGuide && it.isNotBlank() }

        val enqueueAtSubmit: Boolean
            get() = sendsAsQueue || (sendsAsGuide && guideTarget == null)
    }

    /** The create write a record opens, kept until the runtime answers `created` (iOS `send.creation`). */
    data class Creation(
        val projectId: String?,
        val branch: String?,
        val worktree: Boolean,
        val parentSessionId: String?,
        /** The title Home shows until the server's session replaces the draft. */
        val title: String,
    )

    /** The local operation has its own key. Reusing the queued turn ID would let
     * an older version disappear together with a newly edited body. */
    data class QueueEdit(
        val inputId: String, val cid: String, val payload: String, val retained: List<String>,
    ) {
        fun matches(record: Record): Boolean {
            val request = runCatching { JSONObject(payload) }.getOrNull() ?: return false
            val ids = request.optJSONArray("retainedIds") ?: return false
            val quotes = request.optJSONArray("quotes") ?: return false
            if (quotes.length() != record.quotes.size || record.quotes.indices.any { i ->
                    val row = quotes.optJSONObject(i)
                    val card = record.quotes[i]
                    row == null || row.opt("id") != card.id || row.opt("text") != card.snapshot ||
                        row.opt("comment") != card.comment
                }) return false
            return cid.matches(RevisionId) && inputId.isNotBlank() && record.turnId != inputId &&
                request.opt("sessionId") == record.sessionId && request.opt("action") == "save" &&
                request.opt("itemId") == cid && request.opt("queueOperationId") == record.turnId &&
                request.opt("text") == record.text && ids.length() == retained.size &&
                retained.indices.all { i ->
                    val ref = runCatching { JSONObject(retained[i]) }.getOrNull()
                    ref != null && ids.opt(i) is String && ref.opt("editId") == ids.opt(i)
                }
        }

        // Only a complete transferable reference may leave the original queue.
        // Local and review references remain available for inspection.
        fun readyBlocks(record: Record, allowUpload: Boolean = false): List<JSONObject>? {
            if (!matches(record)) return null
            val pending = record.previews.size - retained.size - record.attachmentBlocks.size
            if (pending != 0 && !(allowUpload && pending > 0 && record.attachmentBlocks.isEmpty() &&
                pending == record.files.size)) return null
            val kept = retained.map { raw ->
                val block = JSONObject(raw)
                block.remove("editId")
                if (block.has("encryption")) block.put("transport", "r2")
                block
            }
            return (kept + record.attachmentBlocks).takeIf { blocks ->
                blocks.all { block ->
                    val type = block.optString("type")
                    type in setOf("image", "file") && block.optString("transport") != "local" &&
                        block.optString(if (type == "image") "imageId" else "fileId").isNotBlank() &&
                        block.optString("mimeType").isNotBlank() && block.optLong("sizeBytes") > 0
                }
            }
        }
    }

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
        /** Server attachment blocks the form uploaded before the session existed; kept across a
         * restart until the first turn is proven written. */
        val attachmentBlocks: List<JSONObject> = emptyList(),
        val at: String,
        val machineId: String,
        val cliType: String,
        val agentType: String,
        val resume: String?,
        val runConfig: TurnRunConfig = TurnRunConfig(),
        val role: RoleSend,
        val agentConfigId: String?,
        val mcpServerIds: List<String>? = null,
        val persist: Boolean,
        val switchAgent: Boolean = false,
        val phase: String = "waiting",
        val reason: String? = null,
        val rpcAccepted: Boolean? = null,
        /** The create write this record opens; null once the runtime answered `created` (iOS `send.creation`). */
        val creation: Creation? = null,
        /** The session Home projects: the draft's snapshot, replaced by the server's on `created` (iOS `session`). */
        val session: CatalogSession? = null,
        /** The created session's first-turn project MCP key, resolved from the draft (iOS `projectMcpKey`). */
        val projectMcpKey: String? = null,
        /** A guide handed to the running turn: it leaves no pending input, so `uploaded` is delivered. */
        val guide: Boolean = false,
        /** The catalog listed the session: Home must not project the optimistic row again. */
        val cataloged: Boolean = false,
        /** When the runtime answered `queued`; absent on records restored from older builds. */
        val queuedAt: String? = null,
        /** Epoch ms when the RPC accepted this send; absent on records restored from older builds. */
        val acceptedAtMs: Long? = null,
        val steerTarget: String? = null,
        /** Null is an old draft without a captured submit-time route. */
        val queuedAtSubmit: Boolean? = null,
        val ownedRequest: String? = null,
        val inputRevision: String? = null,
        val inputResult: String? = null,
        val source: QueueSource? = null,
        val edit: QueueEdit? = null,
        val plan: CodexPlanTarget? = null,
    ) {
        val versioned: Boolean
            get() = ownedRequest != null || inputRevision != null || source != null || edit != null

        val invalidOwner: Boolean
            get() = reason == "invalid_input_owner" ||
                (edit != null && (source != null || ownedRequest != null || !edit.matches(this))) ||
                (source != null &&
                (!source.cid.matches(RevisionId) || source.cid != "qr1:" + source.revision || inputRevision != source.cid ||
                    source.operationId.isBlank() || source.id.isBlank() || ownedRequest != null ||
                    (turnId != source.id && turnId != "queue-resend:" + source.id)))

        fun acceptsReceipt(state: String, revision: String?): Boolean {
            if (revision != null && (!revision.matches(RevisionId) || inputRevision != null && inputRevision != revision)) return false
            if (ownedRequest == null) return true
            if (queuedAtSubmit == true) return revision != null && (state == "queued" || state == "settled")
            return state != "queued" && !(guide && state == "accepted")
        }

        val needsReconcile: Boolean
            get() = edit == null && (phase == "unknown" || (phase == "uploaded" && (!guide || versioned || steerTarget != null)))

        // Only a targeted legacy guide can have a client-owned ordinary fallback.
        val checkingGuide: Boolean
            get() = needsReconcile && guide && !steerTarget.isNullOrBlank() &&
                !versioned && !pendingOffer && !invalidOwner

        val blocksInput: Boolean
            get() = phase == "storing" || phase == "creating" || phase == "waiting" ||
                phase == "sending" || (needsReconcile && !versioned && !pendingOffer && !checkingGuide)

        // An enqueue interrupted before its receipt may already belong to the
        // host. Until inspection resolves it, an ID or a reply alone proves nothing.
        val pendingOffer: Boolean
            get() = persist && queuedAtSubmit == true && !versioned && phase == "unknown"

        fun inspection(background: Boolean = false) = RuntimeCommand.RetryPendingInput(
            sessionId, turnId, ownedRequest = ownedRequest, ownedRevision = inputRevision.takeIf { ownedRequest != null },
            steerTarget = steerTarget, source = source,
            readOnly = source != null || invalidOwner || (ownedRequest != null && phase != "unknown") ||
                (ownedRequest == null && ((guide && !checkingGuide) || inputRevision != null)),
            background = background, pendingOffer = pendingOffer, repairDispatch = checkingGuide,
        )

        val localGuideDelivery: String?
            get() = when (inputResult) {
                "steer_waiting" -> "waiting"
                "steer_unknown" -> "unknown"
                "steer_rejected" -> "rejected"
                "steer_confirming" -> "confirming"
                else -> if (guide && phase == "uploaded") "confirming" else null
            }

        /** The optimistic Home row for a record that opens a session. */
        val optimisticSession: CatalogSession?
            get() = session

        fun delivery(sessionLive: Boolean): Delivery = when (phase) {
            "storing", "creating" -> Delivery.Sending
            "waiting" -> if (sessionLive) Delivery.Sending else Delivery.Waiting
            "sending", "moving", "editing" -> Delivery.Sending
            "queued" -> Delivery.Queued
            "failed" -> Delivery.Failed
            "unknown" -> Delivery.Unknown
            "uploaded" -> if (guide) Delivery.Sent else Delivery.Unknown
            "sent" -> when {
                inputResult == "delivery_unknown" || inputResult == "steer_unknown" -> Delivery.Unknown
                inputResult == "steer_applied" || inputResult == "settled" -> Delivery.Seen
                !versioned && rpcAccepted == true -> Delivery.Seen
                else -> Delivery.Sent
            }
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

    /** Emitted when [deliver] resolves the final guide/queue mode and dispatches a turn. */
    data class Dispatched(
        val scope: RuntimeScope,
        val sessionId: String,
        val turnId: String,
        val guide: Boolean,
        val queue: Boolean,
    ) {
        /** Matches iOS `LodyChatView`: non-queued dispatches (idle or guide) scroll to latest. */
        val scrollsToLatest: Boolean
            get() = !queue
    }

    private data class ReconcileState(val turnId: String, val count: Int, val waiting: Boolean)

    // Reuse the persisted slot for a bounded, display-only copy. It can never
    // appear in the worker's pending map, even after a process restart.
    private val recent = linkedMapOf<String, Record>()
    private val mutable = MutableStateFlow(loadInitial())
    val state: StateFlow<Map<String, Record>> = mutable.asStateFlow()
    private val failureEvents = MutableSharedFlow<Failure>(extraBufferCapacity = 8)
    val failures: SharedFlow<Failure> = failureEvents.asSharedFlow()
    private val dispatchEvents = MutableSharedFlow<Dispatched>(extraBufferCapacity = 8)
    val dispatches: SharedFlow<Dispatched> = dispatchEvents.asSharedFlow()
    private val userSendEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** The user sent a message, in a new or an existing conversation. Retries and restored records are not sends. */
    val userSends: SharedFlow<Unit> = userSendEvents.asSharedFlow()

    private val foregrounds = mutableMapOf<String, Foreground>()
    private val inflight = mutableMapOf<String, Job>()
    private val moving = mutableSetOf<String>()
    private var lifetime = 0L
    private val reconcilingKeys = mutableSetOf<String>()
    private val reconcileStates = mutableMapOf<String, ReconcileState>()
    private val reconcileTimers = mutableMapOf<String, Job>()
    private val creationRetryStates = mutableMapOf<String, ReconcileState>()
    private val creationRetryTimers = mutableMapOf<String, Job>()
    private var lastLiveWorkspace: String? = null
    private var scheduled = false

    init {
        tasks.launch {
            catalog.map { it.workspace?.id to it.phase }.distinctUntilChanged().collect { (workspaceId, phase) ->
                val nowLive = workspaceId?.takeIf { phase == ConnectionPhase.LIVE }
                if (nowLive != null && nowLive != lastLiveWorkspace) {
                    val prefix = "\u0000$nowLive\u0000"
                    for (k in reconcileStates.keys.toList()) {
                        val row = mutable.value[k] ?: continue
                        if (key(row.scope, row.sessionId) !in foregrounds && row.scope.workspaceId == nowLive) {
                            clearReconcileState(k)
                        }
                    }
                    for (k in creationRetryStates.keys.toList()) {
                        if (k.contains(prefix)) clearCreationRetryState(k)
                    }
                }
                lastLiveWorkspace = nowLive
                if (phase == ConnectionPhase.LIVE) schedule()
            }
        }
    }

    fun key(scope: RuntimeScope, sessionId: String) = "${scope.accountId}\u0000${scope.workspaceId}\u0000$sessionId"

    private fun Record.belongsTo(scope: RuntimeScope, sessionId: String) =
        this.scope == scope && this.sessionId == sessionId

    private fun recordKey(scope: RuntimeScope, sessionId: String, turnId: String) =
        mutable.value.entries.firstOrNull { it.value.belongsTo(scope, sessionId) && it.value.turnId == turnId }?.key

    fun record(scope: RuntimeScope, sessionId: String): Record? =
        mutable.value.values.lastOrNull { it.belongsTo(scope, sessionId) }

    fun setForeground(scope: RuntimeScope, sessionId: String, state: Foreground) {
        val k = key(scope, sessionId)
        val previous = foregrounds[k]
        if (previous == state) return
        if (state.live && previous?.live != true) {
            for ((id, row) in mutable.value) if (row.belongsTo(scope, sessionId)) clearReconcileState(id)
        }
        foregrounds[k] = state
        schedule()
    }

    fun leaveForeground(scope: RuntimeScope, sessionId: String) {
        if (foregrounds.remove(key(scope, sessionId)) != null) schedule()
    }

    fun submit(
        record: Record,
        draftStillEditable: () -> Boolean = { false },
        onStored: () -> Unit = {},
    ): Boolean {
        val base = key(record.scope, record.sessionId)
        val records = mutable.value.filterValues { it.belongsTo(record.scope, record.sessionId) }
        if (records.any { (k, previous) ->
            previous.turnId == record.turnId || record.plan?.matches(previous.plan) == true ||
                previous.blocksInput || (k in inflight && k !in reconcilingKeys)
        }) return false
        // Reserve the session-only slot for older writers, including after a rollback.
        val k = base + "\u0000" + record.turnId
        if (k in inflight || k in mutable.value) return false
        clearReconcileState(k)
        val fg = foregrounds[base]?.let { if (record.switchAgent) it.copy(steerable = false) else it }
        val frozen = if (record.queuedAtSubmit == null && fg != null && fg.activeTurnId != null) {
            record.copy(guide = fg.guideTarget != null, queuedAtSubmit = fg.enqueueAtSubmit,
                steerTarget = fg.guideTarget)
        } else record
        admit(k, frozen, draftStillEditable) {
            onStored()
            userSendEvents.tryEmit(Unit)
        }
        return true
    }

    // Publish synchronously. Only a confirmed write releases the composer
    // and makes the row eligible for upload, even if a reconnect races it.
    private fun admit(
        k: String,
        record: Record,
        draftStillEditable: () -> Boolean = { false },
        onStored: () -> Unit = {},
    ) {
        val waiting = record.copy(phase = "waiting", reason = null, acceptedAtMs = null)
        fun accepted() {
            mutable.value = mutable.value + (k to waiting)
            onStored()
            onExplicitMachineSend?.invoke(record.scope, record.machineId)
            schedule()
        }
        if (!record.persist) {
            accepted()
            return
        }
        val storing = waiting.copy(phase = "storing")
        mutable.value = mutable.value + (k to storing)
        tasks.launch(start = CoroutineStart.UNDISPATCHED) {
            val committed = persistIfCurrent(k, storing, waiting)
            if (mutable.value[k] !== storing) return@launch
            if (committed) {
                accepted()
            } else {
                val failed = waiting.copy(phase = "failed", reason = "storage_quota_exceeded")
                // A failed commit can have changed SharedPreferences in memory.
                // Keep one recoverable copy even if the user has since typed a new draft.
                if (draftStillEditable()) remove(k) else put(k, failed)
                failureEvents.tryEmit(Failure(failed.scope, failed.sessionId, failed.turnId, failed.reason,
                    uploadFailed = false, record = failed))
            }
        }
    }

    private suspend fun persistIfCurrent(k: String, expected: Record, row: Record, displayOnly: Boolean = false): Boolean {
        val generation = lifetime
        return withContext(NonCancellable) {
            if (mutable.value[k] !== expected) return@withContext false
            val saved = try {
                val value = if (displayOnly) displayCopy(row) else encode(row)
                storage.checkpoint(k, value.toString())
            } catch (_: Exception) { false }
            if (generation != lifetime || mutable.value[k] !== expected) {
                // A dismissal, replacement or logout during disk I/O wins.
                mutable.value[k]?.let { put(k, it) } ?: storage.remove(k)
                false
            } else {
                // SharedPreferences can publish to readers even when commit reports a disk failure.
                if (!saved && displayOnly) storage.write(k, encode(expected).toString())
                saved
            }
        }
    }

    /**
     * A new chat's first turn: the outbox creates the session, then sends this record's turn as an
     * ordinary write. Published and persisted before navigation, so leaving the form cannot cancel
     * it and a restart resumes it (iOS `createSession` + `sendSessionTurn`).
     */
    fun submitCreation(scope: RuntimeScope, request: CreateRequest) {
        val k = key(scope, request.sessionId) + "\u0000" + request.turnId
        if (k in inflight || k in mutable.value || mutable.value.values.any {
                it.belongsTo(scope, request.sessionId) && (it.turnId == request.turnId || it.blocksInput)
            }) return
        val at = Instant.now().toString()
        val record = Record(
            scope = scope,
            sessionId = request.sessionId,
            turnId = request.turnId,
            text = request.text,
            shownText = request.displayText?.takeIf { it.isNotEmpty() } ?: request.text,
            shownReferences = request.displayReferences,
            quotes = emptyList(),
            files = emptyList(),
            // The form's own previews keep picked pictures' local bytes for the first bubble;
            // otherwise fall back to the uploaded blocks' names.
            previews = request.previews.takeIf { it.isNotEmpty() } ?: request.attachments.mapNotNull { block ->
                val name = block.optString("fileName").ifBlank { block.optString("name") }
                name.takeIf { it.isNotBlank() }?.let { MessageAttachment(it, block.optString("type") == "image") }
            },
            attachmentBlocks = request.attachments,
            at = at,
            machineId = request.machineId,
            cliType = request.cliType.orEmpty(),
            agentType = request.agentType.orEmpty(),
            resume = null,
            runConfig = TurnRunConfig.fromCreation(request),
            role = request.agentRoleId?.let { RoleSend.Role(it) } ?: RoleSend.Inherit,
            agentConfigId = request.agentConfigId,
            mcpServerIds = request.mcpServerIds,
            persist = true,
            phase = "waiting",
            creation = Creation(
                projectId = request.projectId,
                branch = request.branch,
                worktree = request.worktree,
                parentSessionId = request.parentSessionId,
                title = request.optimisticTitle,
            ),
            // iOS `CreateDraftRecord`: the draft's own session snapshot, replaced by the server's
            // when the create write answers, so Home can show it before the catalog lists it.
            session = CatalogSession(
                request.sessionId,
                request.machineId,
                request.projectId?.takeIf { it.isNotBlank() } ?: "${request.machineId}:unassigned",
                request.optimisticTitle.take(200),
                "idle",
                false,
                false,
                at,
                parentSessionId = request.parentSessionId,
                cliType = request.cliType,
                agentType = request.agentType,
                agentConfigId = request.agentConfigId,
            ),
            projectMcpKey = firstTurnProjectMcpKey(request.projectId, request.parentSessionId),
        )
        clearReconcileState(k)
        clearCreationRetryState(k)
        put(k, record)
        onExplicitMachineSend?.invoke(scope, request.machineId)
        userSendEvents.tryEmit(Unit)
        // The chat is already on screen and the foreground epoch may be live; start at once.
        schedule()
    }

    /** The reader retried an uncertain creation: try the session write again, never silently. */
    fun retryCreation(scope: RuntimeScope, sessionId: String, turnId: String) {
        val k = recordKey(scope, sessionId, turnId) ?: return
        val existing = mutable.value[k] ?: return
        if (existing.turnId != turnId || existing.creation == null || k in inflight) return
        clearReconcileState(k)
        clearCreationRetryState(k)
        // The catalog already shows the session: it was created, so only its first turn is left.
        val listed = catalog.value.snapshot?.sessions?.firstOrNull { it.id == sessionId }
        put(k, if (listed != null) existing.copy(phase = "waiting", creation = null, session = listed, cataloged = true, reason = null, acceptedAtMs = null)
            else existing.copy(phase = "waiting", reason = null, acceptedAtMs = null))
        onExplicitMachineSend?.invoke(scope, existing.machineId)
        schedule()
    }

    /** The catalog listed these sessions: Home stops projecting their optimistic rows. */
    fun cataloged(scope: RuntimeScope, sessionIds: Set<String>) {
        if (sessionIds.isEmpty()) return
        val updates = mutable.value.filter { (k, record) ->
            record.scope == scope && record.sessionId in sessionIds && record.session != null && !record.cataloged
        }
        if (updates.isEmpty()) return
        for ((k, record) in updates) put(k, record.copy(cataloged = true))
        // The catalog now lists a session an uncertain creation may have written; let runPending
        // promote it to an ordinary first turn without waiting for an unrelated foreground event.
        schedule()
    }

    /** Deleted sessions: their records can never settle now, and Home must drop the row. */
    fun dismiss(scope: RuntimeScope, sessionIds: Set<String>) {
        if (sessionIds.isEmpty()) return
        forgetRecent { it.scope == scope && it.sessionId in sessionIds }
        // A deleted session cannot receive its pending turn, and keeping the record would retry a
        // dead session forever; drop it so Home and the transcript leave no ghost behind.
        for ((k, row) in mutable.value) {
            if (row.scope != scope || row.sessionId !in sessionIds) continue
            clearCreationRetryState(k)
            clearReconcileState(k)
            remove(k)
            inflight[k]?.cancel()
        }
    }

    fun forgetQueued(scope: RuntimeScope, sessionId: String, turnId: String, cid: String) {
        forgetRecent { it.belongsTo(scope, sessionId) && it.phase == "queued" && it.turnId == turnId && it.inputRevision == cid }
        for (current in mutable.value.values) {
            if (!current.belongsTo(scope, sessionId) || current.phase != "queued" ||
                (current.edit?.inputId ?: current.turnId) != turnId) continue
            if (current.inputRevision == cid || (!current.versioned && !cid.startsWith("qr1:"))) {
                forget(scope, sessionId, current.turnId)
            }
        }
    }

    /** Commit both the draft and any later uploads before changing the source row.
     * Never retry a save on restart, even if the queue still shows its old version. */
    suspend fun saveQueuedEdit(
        draft: Record,
        onStored: () -> Unit,
        save: suspend (JSONObject) -> RuntimeResult.QueueManaged,
    ): RuntimeResult.QueueManaged {
        val rejected = RuntimeResult.QueueManaged("rejected", "invalid_input_owner")
        val edit = draft.edit ?: return rejected
        if (!draft.persist || draft.invalidOwner || draft.inputRevision != null ||
            draft.phase != "editing" || draft.previews.size != draft.files.size + edit.retained.size ||
            draft.attachmentBlocks.isNotEmpty()) return rejected
        val k = key(draft.scope, draft.sessionId) + "\u0000" + draft.turnId
        if (k in mutable.value || k in inflight || !moving.add(k)) return rejected
        val generation = lifetime
        var current = draft
        fun active() = generation == lifetime && mutable.value[k] === current
        suspend fun checkpoint(row: Record): Boolean {
            if (!persistIfCurrent(k, current, row)) return false
            current = row
            mutable.value = mutable.value + (k to row)
            return true
        }
        mutable.value = mutable.value + (k to current)
        var stored = false
        var result = RuntimeResult.QueueManaged("unknown", "queue_unconfirmed")
        try {
            stored = checkpoint(draft)
            if (!stored) return RuntimeResult.QueueManaged("rejected", "storage_quota_exceeded")
            currentCoroutineContext().ensureActive()
            onStored()
            if (draft.files.isNotEmpty()) {
                val blocks = try { upload(draft.scope, draft.sessionId, draft.files) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                if (blocks == null || blocks.size != draft.files.size) {
                    result = RuntimeResult.QueueManaged("rejected", "upload_failed")
                    return result
                }
                if (!active() || !checkpoint(draft.copy(attachmentBlocks = blocks))) {
                    result = RuntimeResult.QueueManaged("rejected", "storage_quota_exceeded")
                    return result
                }
            }
            currentCoroutineContext().ensureActive()
            if (!active()) return rejected
            val request = JSONObject(edit.payload).put("attachmentBlocks", JSONArray(current.attachmentBlocks))
            val reply = save(request)
            if (reply.state != "ok" || reply.revisionId?.matches(RevisionId) == true) result = reply
            return result
        } finally {
            moving.remove(k)
            if (active()) {
                when {
                    !stored -> remove(k)
                    result.state == "ok" -> put(k, current.copy(phase = "queued", inputRevision = result.revisionId))
                    result.state in setOf("rejected", "gone") -> put(k, current.copy(phase = "failed",
                        reason = result.reason ?: "queue_edit_rejected"))
                    else -> put(k, current.copy(phase = "unknown", reason = "queue_unconfirmed"))
                }
            }
        }
    }

    /** Explicit recovery creates a distinct input. A stale UI action cannot replace another edit. */
    suspend fun sendEditAsNew(draft: Record): Boolean {
        val k = recordKey(draft.scope, draft.sessionId, draft.turnId) ?: return false
        val edit = draft.edit ?: return false
        val fg = foregrounds[key(draft.scope, draft.sessionId)] ?: Foreground()
        val route = if (draft.switchAgent) fg.copy(steerable = false) else fg
        fun active() = mutable.value[k] === draft && k !in inflight &&
            mutable.value.values.none { it.belongsTo(draft.scope, draft.sessionId) && it.blocksInput }
        if (!active() || draft.phase !in setOf("unknown", "failed") || draft.invalidOwner ||
            edit.readyBlocks(draft, allowUpload = true) == null || !moving.add(k)) return false
        try {
            val resolved = if (draft.attachmentBlocks.isEmpty() && draft.files.isNotEmpty()) {
                val uploaded = try { upload(draft.scope, draft.sessionId, draft.files) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                if (uploaded == null || uploaded.size != draft.files.size || !active()) return false
                draft.copy(attachmentBlocks = uploaded)
            } else draft
            val ready = edit.readyBlocks(resolved) ?: return false
            val next = resolved.copy(
                turnId = UUID.randomUUID().toString(), edit = null, phase = "waiting", reason = null,
                inputRevision = null, attachmentBlocks = ready, at = Instant.now().toString(),
                guide = route.guideTarget != null, queuedAtSubmit = route.enqueueAtSubmit, steerTarget = route.guideTarget,
            )
            return withContext(NonCancellable) {
                if (!persistIfCurrent(k, draft, next) || !active()) {
                    // A failed SharedPreferences commit can still change the in-memory value.
                    if (mutable.value[k] === draft) put(k, draft)
                    return@withContext false
                }
                mutable.value = mutable.value + (k to next)
                onExplicitMachineSend?.invoke(next.scope, next.machineId)
                schedule()
                true
            }
        } finally {
            moving.remove(k)
        }
    }

    /**
     * Freeze the visible queue row before leaving the screen or crossing the
     * bridge. A restart inspects this operation. It never issues the move again.
     */
    suspend fun moveQueuedInput(
        scope: RuntimeScope, sessionId: String, machineId: String, item: QueuedMessage,
        persist: Boolean, target: String? = null, interrupt: Boolean = false,
        move: suspend (QueueSource?) -> String,
    ): String {
        val revision = item.revision
        val owned = item.cid.startsWith("qr1:")
        if (owned && (!item.cid.matches(RevisionId) || item.cid != "qr1:$revision" ||
            item.userId != scope.accountId || !persist)) return "rejected"
        val source = revision?.let { QueueSource(item.id, item.cid, it, UUID.randomUUID().toString()) }
        if (!owned || source == null) return move(source)
        val destination = if (item.paused) "queue-resend:" + item.id else item.id
        val previousKey = recordKey(scope, sessionId, destination) ?: recordKey(scope, sessionId, item.id)
        val previous = previousKey?.let { mutable.value[it] }
        if (previous != null && (previous.phase != "queued" || previous.inputRevision != item.cid)) return "rejected"
        // The most recent edit may be stored under its operation ID. Reuse that
        // slot so a paused resend cannot leave the old queue preview behind.
        val k = previousKey ?: recent.entries.firstOrNull { (_, row) ->
            row.belongsTo(scope, sessionId) && row.phase == "queued" && row.turnId == item.id && row.inputRevision == item.cid
        }?.key ?: (key(scope, sessionId) + "\u0000" + item.id)
        if (mutable.value[k] !== previous || k in inflight || !moving.add(k)) return "rejected"
        val guide = target != null && !interrupt
        val record = Record(
            scope, sessionId, destination, item.editText, item.editText, emptyList(),
            item.quotes.map { MessageQuoteCard(it.id, it.text, it.comment) }, emptyList(),
            item.attachments.map { MessageAttachment(it.displayName, it.type == "image") },
            attachmentBlocks = item.attachments.map { att ->
                att.savedReference?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() } ?: JSONObject().put("type", att.type)
                    .put("imageId", att.imageId).put("fileId", att.fileId).put("storageSessionId", att.storageSessionId)
            },
            at = item.timestamp ?: Instant.now().toString(), machineId = machineId,
            cliType = "", agentType = "", resume = null, role = RoleSend.Inherit, agentConfigId = null,
            persist = true, phase = "moving", guide = guide, steerTarget = target,
            inputRevision = item.cid, source = source,
        )
        val generation = lifetime
        var outcome = "rejected"
        // Publish before yielding. Dismissing even a previously unseen row
        // during disk I/O must cancel the handoff, including on restart.
        mutable.value = mutable.value + (k to record)
        try {
            if (!persistIfCurrent(k, record, record)) return "rejected"
            currentCoroutineContext().ensureActive()
            outcome = "unknown"
            outcome = move(source)
            return outcome
        } finally {
            moving.remove(k)
            if (generation == lifetime && mutable.value[k] === record) {
                when (outcome) {
                    "rejected", "not_applied" -> previous?.let { put(k, it) } ?: remove(k)
                    "applied" -> put(k, record.copy(phase = "sent", inputResult = "steer_applied"))
                    "ok", "waiting" -> put(k, record.copy(phase = "sent",
                        inputResult = if (guide) "steer_waiting" else "accepted"))
                    else -> put(k, record.copy(phase = "unknown"))
                }
                schedule()
            }
        }
    }

    fun retry(scope: RuntimeScope, sessionId: String, turnId: String) {
        val k = recordKey(scope, sessionId, turnId) ?: return
        val existing = mutable.value[k] ?: return
        if (existing.turnId != turnId || existing.phase != "failed" || k in inflight || existing.source != null || existing.edit != null ||
            existing.invalidOwner || (existing.inputRevision != null && existing.ownedRequest == null)) return
        clearReconcileState(k)
        clearCreationRetryState(k)
        admit(k, existing)
    }

    fun forget(scope: RuntimeScope, sessionId: String, turnId: String) {
        forgetRecent { it.belongsTo(scope, sessionId) && it.turnId == turnId }
        val k = recordKey(scope, sessionId, turnId) ?: return
        val existing = mutable.value[k] ?: return
        if (existing.turnId != turnId) return
        if (k in inflight && k !in reconcilingKeys) return
        if (k in reconcilingKeys) {
            reconcilingKeys.remove(k)
            inflight.remove(k)?.cancel()
        }
        clearReconcileState(k)
        clearCreationRetryState(k)
        if (existing.phase in setOf("unknown", "uploaded", "failed", "waiting", "queued", "sent")) remove(k)
    }

    fun reconcile(
        scope: RuntimeScope,
        sessionId: String,
        turnId: String,
        state: String,
        revisionId: String? = null,
        replacementId: () -> String = { UUID.randomUUID().toString() },
    ): Boolean {
        val k = recordKey(scope, sessionId, turnId) ?: return false
        val existing = mutable.value[k] ?: return false
        if (existing.turnId != turnId || (k in inflight && k !in reconcilingKeys)) return false
        if (!existing.needsReconcile) return false
        val next = reconcileOutboxRecord(existing, state, revisionId, replacementId)
        if (next == existing) return false
        if (k in reconcilingKeys) {
            reconcilingKeys.remove(k)
            inflight.remove(k)?.cancel()
        }
        clearReconcileState(k)
        if (next == null) remove(k) else put(k, next)
        return true
    }

    internal fun recentInputs(scope: RuntimeScope, sessionId: String): List<Record> =
        recent.filter { (k, row) -> k !in mutable.value && row.belongsTo(scope, sessionId) }.values.sortedBy { it.at }

    private fun forgetRecent(matches: (Record) -> Boolean) {
        for (k in recent.filterValues(matches).keys) {
            recent.remove(k)
            if (k !in mutable.value) storage.remove(k)
        }
    }

    private suspend fun handOff(k: String, row: Record, queued: Boolean) {
        if (!moving.add(k)) return
        try {
            val copy = row.copy(
                turnId = row.edit?.inputId ?: row.turnId, phase = if (queued) "queued" else "sent",
                inputResult = if (queued) null else "settled", ownedRequest = null,
                attachmentBlocks = row.edit?.readyBlocks(row) ?: row.attachmentBlocks,
                files = emptyList(), edit = null, session = null, creation = null,
            )
            if (!persistIfCurrent(k, row, copy, displayOnly = true)) return
            forgetRecent { it.belongsTo(row.scope, row.sessionId) && it.turnId == copy.turnId }
            recent[k] = copy
            mutable.value = mutable.value - k
            if (recent.size > MAX_RECENT_INPUTS) {
                val oldest = recent.minBy { it.value.at }.value
                forgetRecent { it === oldest }
            }
        } finally {
            moving.remove(k)
        }
    }

    suspend fun acknowledge(
        scope: RuntimeScope,
        sessionId: String,
        landedTurnIds: Set<String>,
        settledTurnIds: Set<String> = landedTurnIds,
        transcriptLoaded: Boolean = false,
        visible: SessionInputLandings = SessionInputLandings(),
    ) {
        for ((k, existing) in mutable.value) {
            if (mutable.value[k] !== existing || !existing.belongsTo(scope, sessionId) || existing.invalidOwner ||
                (k in inflight && k !in reconcilingKeys)) continue
            val landing = if (existing.versioned || existing.pendingOffer) visible.match(existing) else null
            val written = if (existing.versioned || existing.pendingOffer) {
                landing == SessionInputLandings.Match.Queue || landing == SessionInputLandings.Match.Settled
            } else {
                // Old builds have no revision. Their original bounded-window
                // policy never authorizes removal of a versioned input.
                val created = existing.creation == null && existing.session != null
                val queuedSettlesByLoad = existing.phase == "queued" &&
                    (created || queuedOutlivedLiveSnapshot(existing))
                shouldAcknowledgeOutbox(existing, landedTurnIds, settledTurnIds) ||
                    (transcriptLoaded && (existing.phase == "sent" || queuedSettlesByLoad))
            }
            if (!written) continue
            if (k in reconcilingKeys) {
                reconcilingKeys.remove(k)
                inflight.remove(k)?.cancel()
            }
            clearReconcileState(k)
            if (landing != null && existing.persist) handOff(k, existing, landing == SessionInputLandings.Match.Queue)
            else remove(k)
        }
    }

    fun clear() {
        lifetime++
        inflight.values.forEach { it.cancel() }
        inflight.clear()
        reconcilingKeys.clear()
        reconcileTimers.values.forEach { it.cancel() }
        reconcileTimers.clear()
        reconcileStates.clear()
        creationRetryTimers.values.forEach { it.cancel() }
        creationRetryTimers.clear()
        creationRetryStates.clear()
        foregrounds.clear()
        recent.clear()
        mutable.value = emptyMap()
        storage.clear()
    }

    /**
     * Absolute cache-copy paths the persisted records still reference, so the startup prune keeps
     * the bytes a pending turn needs for Retry.
     */
    fun referencedImports(): Set<String> = buildSet {
        for (raw in storage.readAll().values) {
            val record = runCatching { decode(JSONObject(raw)) }.getOrNull() ?: continue
            record.files.forEach { file ->
                if (file.uri.scheme == "file") file.uri.path?.let(::add)
            }
            record.previews.forEach { preview ->
                preview.localUri?.let { rawUri ->
                    runCatching { android.net.Uri.parse(rawUri) }.getOrNull()
                        ?.takeIf { it.scheme == "file" }?.path?.let(::add)
                }
            }
        }
    }

    private fun clearReconcileState(k: String) {
        reconcileTimers.remove(k)?.cancel()
        reconcileStates.remove(k)
    }

    private fun clearCreationRetryState(k: String) {
        creationRetryTimers.remove(k)?.cancel()
        creationRetryStates.remove(k)
    }

    private fun isWaitingCreationRetry(k: String, turnId: String): Boolean {
        val current = creationRetryStates[k] ?: return false
        if (current.turnId != turnId) {
            clearCreationRetryState(k)
            return false
        }
        return current.waiting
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
        recent.remove(k)
        // The queue grace starts when the runtime answers `queued`, not when the user submitted:
        // a record can wait for readiness or a free slot long before it is actually queued.
        val stored = if (record.phase == "queued" && record.queuedAt == null) {
            record.copy(queuedAt = Instant.now().toString())
        } else {
            record
        }
        mutable.value = mutable.value + (k to stored)
        if (stored.persist) storage.write(k, encode(stored).toString()) else storage.remove(k)
    }

    private fun remove(k: String) {
        if (k !in mutable.value) return
        mutable.value = mutable.value - k
        // A rejected queue move restores the preview, never a dispatchable request.
        recent[k]?.let { storage.write(k, displayCopy(it).toString()) } ?: storage.remove(k)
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
        val catalogState = catalog.value
        val activeWorkspace = catalogState.workspace?.id
        val catalogLive = catalogState.phase == ConnectionPhase.LIVE
        val catalogSessions = catalogState.snapshot?.sessions?.associateBy { it.id }.orEmpty()
        // An uncertain creation whose session the catalog now lists was written after all: it
        // adopts the catalog's session and becomes an ordinary first turn, which upstream
        // deduplicates by the same turn id.
        for ((k, record) in mutable.value) {
            val listed = catalogSessions[record.sessionId]
            if (record.creation != null && record.phase == "unknown" &&
                record.scope.workspaceId == activeWorkspace && listed != null) {
                put(k, record.copy(phase = "waiting", creation = null, session = listed, cataloged = true))
            }
        }
        val records = mutable.value
        for (k in reconcileStates.keys.toList()) {
            val current = records[k]
            if (current == null || !current.needsReconcile) {
                clearReconcileState(k)
            }
        }
        for (k in creationRetryStates.keys.toList()) {
            val current = records[k]
            if (current == null || current.creation == null) {
                clearCreationRetryState(k)
            }
        }
        var backgroundActive = inflight.keys.count { id ->
            mutable.value[id]?.let { key(it.scope, it.sessionId) } !in foregrounds
        }
        for ((k, record) in records) {
            if (k in inflight) continue
            val fg = foregrounds[key(record.scope, record.sessionId)]
            if (inspectInput != null && record.needsReconcile && record.creation == null) {
                val ready = if (fg != null) fg.live else (catalogLive && record.scope.workspaceId == activeWorkspace && backgroundActive < MAX_BACKGROUND_SENDS)
                if (ready && canReconcileNow(k, record.turnId)) {
                    if (fg == null) backgroundActive++
                    startReconcile(k, record)
                }
                continue
            }
            if (record.phase != "waiting") continue
            if (record.creation != null && isWaitingCreationRetry(k, record.turnId)) continue
            if (fg != null) {
                // A creation write needs no live transcript stream, and a draft Tab defers
                // observation; otherwise its first turn would wait until the page is left.
                if (!fg.live && record.creation == null) continue
                start(k, record, fg)
            } else if (catalogLive && record.scope.workspaceId == activeWorkspace && backgroundActive < MAX_BACKGROUND_SENDS) {
                backgroundActive++
                start(k, record, null)
            }
        }
    }

    private fun startReconcile(k: String, record: Record) {
        val turnId = record.turnId
        reconcileTimers.remove(k)?.cancel()
        val attempt = (reconcileStates[k]?.takeIf { it.turnId == turnId }?.count ?: 0) + 1
        reconcileStates[k] = ReconcileState(turnId, attempt, waiting = true)
        reconcilingKeys += k
        val job = tasks.launch {
            var resolved = false
            try {
                val outcome = try {
                    checkNotNull(inspectInput)(record.scope, record.inspection(background = true))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    RuntimeResult.PendingInputRetried("pending")
                }
                val latest = mutable.value[k]
                if (latest == null || latest.turnId != turnId || !latest.needsReconcile) {
                    resolved = true
                } else if (outcome.state != "pending") {
                    val next = reconcileOutboxRecord(latest, outcome.state, revisionId = outcome.revisionId)
                    if (next == null) remove(k) else if (next != latest) put(k, next)
                    // An unknown outcome or mismatched receipt proves nothing.
                    // Count it against the same backoff budget as "pending".
                    resolved = next?.needsReconcile != true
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
        if (job.isActive) inflight[k] = job
    }

    private fun start(k: String, record: Record, fg: Foreground?) {
        // A record whose session does not exist yet is `creating`, not `sending` (iOS `marked`).
        val sending = record.copy(phase = if (record.creation != null) "creating" else "sending", reason = null)
        put(k, sending)
        val job = tasks.launch {
            try {
                dispatch(k, sending, fg)
            } finally {
                inflight.remove(k)
                schedule()
            }
        }
        if (job.isActive) inflight[k] = job
    }

    private fun Record.prepared(raw: String? = ownedRequest, revision: String? = inputRevision): Record? {
        if (raw == null || revision?.matches(RevisionId) != true) return null
        val envelope = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val command = envelope.optJSONObject("command") ?: return null
        val action = command.opt("action")
        if (envelope.opt("workspaceId") != scope.workspaceId || envelope.opt("sessionId") != sessionId ||
            envelope.opt("userId") != scope.accountId || envelope.opt("machineId") != machineId ||
            envelope.opt("operationId") != "$action:$turnId" || command.opt("inputId") != turnId ||
            command.optJSONObject("body")?.optJSONObject("acpSessionConfig") == null ||
            guide != (steerTarget != null) || command.opt("expectedTurnId") != steerTarget) return null
        val enqueue = when (action) {
            "dispatch" -> if (command.optString("historyBackend") in setOf("loro", "roost") && queuedAtSubmit != true) false else return null
            "enqueue" -> if (!guide && !command.has("historyBackend")) true else return null
            else -> return null
        }
        // The runtime can observe a busy Session after submission. Once bound,
        // neither a restart nor a fresh busy hint can change the chosen route.
        if (ownedRequest != null) return takeIf { enqueue == (queuedAtSubmit == true) }
        return copy(ownedRequest = raw, inputRevision = revision, queuedAtSubmit = enqueue)
    }

    private suspend fun dispatch(k: String, record: Record, fg: Foreground?) {
        val scope = record.scope
        val sessionId = record.sessionId
        if (record.source != null || record.edit != null || record.invalidOwner ||
            (record.versioned && record.prepared() == null)) {
            put(k, record.copy(phase = "failed", reason = "invalid_input_owner"))
            return
        }
        val creation = record.creation
        if (creation != null) {
            val creator = create
            if (creator == null) {
                val failed = record.copy(phase = "failed", reason = "creation_unavailable")
                put(k, failed)
                failureEvents.tryEmit(Failure(scope, sessionId, record.turnId, "creation_unavailable", uploadFailed = false, record = failed))
                return
            }
            val receipt = try {
                creator(scope, record.createRequest(creation))
            } catch (cancelled: CancellationException) {
                if (mutable.value[k]?.turnId == record.turnId) put(k, record.copy(phase = "unknown"))
                throw cancelled
            } catch (_: Exception) {
                CreationReceipt(sessionId, "unknown")
            }
            if (mutable.value[k]?.turnId != record.turnId) return
            when (receipt.state) {
                "created" -> {
                    clearCreationRetryState(k)
                    // The session exists (iOS `dropCreation`): the runtime's session replaces the
                    // draft snapshot and this record is now an ordinary first turn.
                    val sending = record.copy(
                        phase = "sending", reason = null,
                        creation = null,
                        session = receipt.session ?: record.session,
                    )
                    put(k, sending)
                    dispatch(k, sending, fg)
                    return
                }
                "rejected" -> {
                    if (receipt.reason in RETRYABLE_CREATION_REASONS) {
                        val attempt = (creationRetryStates[k]?.takeIf { it.turnId == record.turnId }?.count ?: 0) + 1
                        if (attempt <= MAX_CREATION_RETRIES) {
                            creationRetryTimers.remove(k)?.cancel()
                            creationRetryStates[k] = ReconcileState(record.turnId, attempt, waiting = true)
                            put(k, record.copy(phase = "waiting", reason = null))
                            val backoff = CREATION_RETRY_BACKOFF_MS[minOf(attempt - 1, CREATION_RETRY_BACKOFF_MS.lastIndex)]
                            val timer = tasks.launch {
                                sleep(backoff)
                                if (creationRetryStates[k]?.turnId == record.turnId) {
                                    creationRetryTimers.remove(k)
                                    creationRetryStates[k] = ReconcileState(record.turnId, attempt, waiting = false)
                                    schedule()
                                }
                            }
                            if (timer.isActive) creationRetryTimers[k] = timer
                            return
                        }
                    }
                    clearCreationRetryState(k)
                    val failed = record.copy(phase = "failed", reason = receipt.reason)
                    put(k, failed)
                    failureEvents.tryEmit(Failure(scope, sessionId, record.turnId, receipt.reason, uploadFailed = false, record = failed))
                    return
                }
                else -> {
                    clearCreationRetryState(k)
                    // The write may or may not have happened; never replay it automatically.
                    put(k, record.copy(phase = "unknown"))
                    return
                }
            }
        }
        // A send persisted before files were stored (or whose files no longer decode) must not retry
        // into a text-only turn. Keep the original record if any picker grant was lost.
        // A creation's first turn already uploaded its blocks, so it carries no files by design.
        if (record.attachmentBlocks.isEmpty() &&
            record.previews.isNotEmpty() && record.files.size < record.previews.size
        ) {
            val failed = record.copy(phase = "failed", reason = "upload_failed")
            put(k, failed)
            failureEvents.tryEmit(Failure(scope, sessionId, record.turnId, "upload_failed", uploadFailed = true, record = failed))
            return
        }
        if (record.files.isNotEmpty() && record.attachmentBlocks.isEmpty()) {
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
        val blocks = if (record.files.isEmpty() || record.attachmentBlocks.isNotEmpty()) emptyList() else try { upload(scope, sessionId, record.files) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        if (blocks == null || (record.attachmentBlocks.isEmpty() && blocks.size != record.files.size) ||
            (record.attachmentBlocks.isNotEmpty() && record.previews.isNotEmpty() &&
                record.attachmentBlocks.size != record.previews.size)) {
            val failed = record.copy(phase = "failed", reason = "upload_failed")
            put(k, failed)
            failureEvents.tryEmit(Failure(scope, sessionId, record.turnId, "upload_failed", uploadFailed = true, record = failed))
            return
        }
        if (mutable.value[k]?.turnId != record.turnId) return
        val latestFg = (foregrounds[key(scope, sessionId)] ?: fg)?.let { if (record.switchAgent) it.copy(steerable = false) else it }
        val guide = if (record.queuedAtSubmit != null) record.guide else latestFg?.sendsAsGuide == true
        val queue = record.queuedAtSubmit ?: (latestFg?.sendsAsQueue == true)
        // A waiting turn may outlive the original wake request (offline, restart or slow upload).
        // The cloud coordinator coalesces overlapping wakes independently of message delivery.
        onExplicitMachineSend?.invoke(scope, record.machineId)
        dispatchEvents.tryEmit(Dispatched(scope, sessionId, record.turnId, guide = guide, queue = queue))
        val request = SendTextRequest(
            sessionId = sessionId,
            turnId = record.turnId,
            text = record.text,
            machineId = record.machineId,
            cliType = record.cliType,
            agentType = record.agentType,
            resume = record.resume,
            queue = queue,
            runConfig = record.runConfig,
            attachments = record.attachmentBlocks.ifEmpty { blocks },
            role = record.role,
            agentConfigId = record.agentConfigId,
            switchAgent = record.switchAgent,
            guide = guide,
            quotes = record.quotes,
            mcpServerIds = record.mcpServerIds,
            // The created session's first turn resolves the project's default MCP servers.
            projectMcpKey = record.projectMcpKey,
            steerTarget = record.steerTarget,
            ownedRequest = record.ownedRequest,
            ownedRevision = record.inputRevision.takeIf { record.ownedRequest != null },
        )
        var current = record.copy(guide = guide, queuedAtSubmit = queue, attachmentBlocks = request.attachments)
        val result = try {
            // A legacy writer can publish on its first call. Keep uploaded
            // references durable there too. An existing command is already frozen.
            val initial = if (queue && current.ownedRequest == null && current.persist && !persistIfCurrent(k, record, current)) {
                RuntimeResult.Sent("not_sent", "storage_quota_exceeded")
            } else {
                currentCoroutineContext().ensureActive()
                if (mutable.value[k] !== record) return
                send(scope, request)
            }
            if (mutable.value[k] !== record) return
            if (initial.state != "prepared") initial else {
                val prepared = current.prepared(initial.ownedRequest, initial.revisionId)
                if (prepared == null || !current.persist || current.ownedRequest != null) {
                    RuntimeResult.Sent("not_sent", "input_owner_changed")
                } else {
                    val stored = persistIfCurrent(k, record, prepared)
                    if (mutable.value[k] !== record) return
                    current = prepared
                    if (!stored) RuntimeResult.Sent("not_sent", "storage_quota_exceeded")
                    else {
                        mutable.value = mutable.value + (k to current)
                        currentCoroutineContext().ensureActive()
                        send(scope, request.copy(queue = current.queuedAtSubmit == true, ownedRequest = current.ownedRequest, ownedRevision = current.inputRevision))
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            if (mutable.value[k]?.turnId == record.turnId) put(k, current.copy(phase = "unknown"))
            throw cancelled
        } catch (_: Exception) {
            RuntimeResult.Sent("unknown")
        }
        if (mutable.value[k]?.turnId != record.turnId) return
        val state = result.state
        val reason = result.reason
        if (!current.versioned && state == "not_sent" && (reason == "session_not_ready" || reason == "metadata_not_ready")) {
            put(k, current.copy(phase = "waiting", reason = null, rpcAccepted = null, acceptedAtMs = null))
            sleep(1_000L)
            return
        }
        if (state == "not_sent") {
            val failed = current.copy(phase = "failed", reason = reason, rpcAccepted = null, acceptedAtMs = null)
            put(k, failed)
            failureEvents.tryEmit(Failure(scope, sessionId, record.turnId, reason, uploadFailed = false, record = failed))
            return
        }
        val nextPhase = if (!current.acceptsReceipt(state, result.revisionId)) "unknown" else when (state) {
            "queued" -> "queued"
            "uploaded" -> "uploaded"
            "accepted" -> "sent"
            else -> "unknown"
        }
        val nextRpcAccepted = if (nextPhase == "sent") result.rpcAccepted != false else null
        val nextAcceptedAtMs = if (nextPhase == "sent" && nextRpcAccepted == true) System.currentTimeMillis() else null
        put(
            k,
            current.copy(
                phase = nextPhase,
                reason = null,
                rpcAccepted = nextRpcAccepted,
                guide = guide,
                inputRevision = current.inputRevision ?: result.revisionId?.takeIf { nextPhase == "queued" },
                inputResult = if (current.versioned && result.awaitingGuide) "steer_confirming" else null,
                acceptedAtMs = nextAcceptedAtMs,
            ),
        )
    }

    /**
     * Whether a queued record has outlived the live queue snapshot. If so, a transcript that
     * loaded without its turn is authoritative: another device may have dispatched it and moved
     * the window past the turn while this device was offline. The grace covers the gap between
     * the runtime answering `queued` and its queued snapshot, when the local echo is the only
     * copy. A record restored without [Record.queuedAt] predates this device's process.
     */
    private fun queuedOutlivedLiveSnapshot(record: Record): Boolean {
        val queuedAt = record.queuedAt ?: return true
        val parsed = runCatching { Instant.parse(queuedAt) }.getOrNull() ?: return false
        return parsed.isBefore(Instant.now().minusMillis(QUEUED_SETTLE_GRACE_MS))
    }

    /** The runtime command that opens this record's session; the first turn follows separately. */
    private fun Record.createRequest(creation: Creation) = CreateRequest(
        sessionId = sessionId,
        turnId = turnId,
        projectId = creation.projectId,
        machineId = machineId,
        agentConfigId = agentConfigId.orEmpty(),
        text = text,
        branch = creation.branch,
        worktree = creation.worktree,
        modelId = runConfig.model.valueOrNull,
        modeId = runConfig.modeId,
        effort = runConfig.effort.valueOrNull,
        agentRoleId = (role as? RoleSend.Role)?.id,
        configOptionValues = runConfig.configOptionValues,
        attachments = attachmentBlocks,
        displayText = shownText.takeIf { it.isNotEmpty() },
        displayReferences = shownReferences,
        parentSessionId = creation.parentSessionId,
        mcpServerIds = mcpServerIds,
        title = creation.title.takeIf { it.isNotBlank() },
        cliType = cliType,
        agentType = agentType,
        reasoningEffortConfigId = runConfig.reasoningEffortConfigId,
    )

    /** The first turn's project MCP default key (iOS `projectMcpKey`); a Tab or group has none. */
    private fun firstTurnProjectMcpKey(projectId: String?, parentSessionId: String?): String? {
        if (parentSessionId != null) return null
        val project = projectId?.takeIf { it.isNotBlank() } ?: return null
        if (project.startsWith("group:")) return null
        return if (project.startsWith("github:")) "github:" + project.removePrefix("github:").trim().lowercase() else project
    }

    private fun loadInitial(): Map<String, Record> {
        val stored = storage.readAll()
        if (stored.isEmpty()) return emptyMap()
        val result = mutableMapOf<String, Record>()
        for ((k, text) in stored) {
            val json = runCatching { JSONObject(text) }.getOrNull() ?: continue
            val display = json.optJSONObject("landed")
            val decoded = runCatching { if (display == null) decode(json) else decodeBody(display) }.getOrNull() ?: continue
            val base = key(decoded.scope, decoded.sessionId)
            if (k != base && !k.startsWith(base + "\u0000")) continue
            if (display != null) {
                if (decoded.phase in setOf("sent", "queued") && decoded.inputRevision?.matches(RevisionId) == true) recent[k] = decoded
                continue
            }
            val restored = when {
                decoded.invalidOwner ||
                    (decoded.ownedRequest != null && decoded.prepared() == null) ||
                    (decoded.inputRevision != null && !decoded.inputRevision.matches(RevisionId)) ||
                    (decoded.inputRevision != null && decoded.source == null && decoded.ownedRequest == null &&
                        decoded.phase !in setOf("queued", "sent")) ->
                    decoded.copy(phase = "failed", reason = "invalid_input_owner")
                decoded.edit != null && decoded.phase == "editing" ->
                    decoded.copy(phase = "unknown", reason = "queue_unconfirmed")
                // A creation or send interrupted by process death may or may not have happened.
                decoded.phase in setOf("sending", "creating", "moving") -> decoded.copy(phase = "unknown")
                decoded.creation == null && decoded.phase == "waiting" && decoded.previews.isNotEmpty() -> {
                    decoded.copy(phase = "failed", reason = "upload_failed")
                }
                else -> decoded
            }
            if (restored != decoded && !restored.invalidOwner) storage.write(k, encode(restored).toString())
            result[k] = restored
        }
        return result.entries.sortedBy { it.value.at }.associate { it.key to it.value }
    }

    // The v1 reader ignores extra fields and rewrites interrupted sends
    // during restore. Only a nested envelope prevents it losing the original
    // target or operation and treating a bound attempt as an ordinary draft.
    private val Record.binding: String?
        get() = when {
            invalidOwner -> "invalid"
            edit != null -> "edit"
            source != null -> "queue"
            ownedRequest != null -> if (queuedAtSubmit == true) "enqueue" else "dispatch"
            inputRevision != null -> "revision"
            steerTarget != null -> "steer"
            queuedAtSubmit == true && phase in setOf("waiting", "sending", "unknown", "failed") -> "offer"
            else -> null
        }

    private fun displayCopy(row: Record) = JSONObject().put("landed", encodeBody(row))

    private fun encode(record: Record): JSONObject {
        val body = encodeBody(record)
        val binding = record.binding ?: return body
        return JSONObject().put("version", 2).put("binding", binding).put("input", body)
    }

    private fun encodeBody(record: Record): JSONObject = JSONObject().apply {
        put("accountId", record.scope.accountId)
        put("workspaceId", record.scope.workspaceId)
        put("sessionId", record.sessionId)
        put("turnId", record.turnId)
        put("text", record.text)
        put("shownText", record.shownText)
        put("shownReferences", JSONArray(record.shownReferences.map { JSONObject().put("start", it.start).put("end", it.end) }))
        put("quotes", JSONArray(record.quotes.map { JSONObject().put("id", it.id).put("snapshot", it.snapshot).put("comment", it.comment) }))
        put("previews", JSONArray(record.previews.map { preview ->
            JSONObject().put("name", preview.name).put("image", preview.image).apply {
                preview.localUri?.let { put("localUri", it) }
                preview.mimeType?.let { put("mimeType", it) }
            }
        }))
        // The picked attachments themselves, so a restored turn can still upload what its bubble shows.
        put("files", JSONArray(record.files.map { file ->
            JSONObject().put("id", file.id).put("uri", file.uri.toString()).put("name", file.name)
                .put("mime", file.mime).put("size", file.size).put("image", file.image)
        }))
        if (record.attachmentBlocks.isNotEmpty()) put("attachmentBlocks", JSONArray(record.attachmentBlocks))
        record.creation?.let { creation ->
            put("creation", JSONObject().apply {
                creation.projectId?.let { put("projectId", it) }
                creation.branch?.let { put("branch", it) }
                put("worktree", creation.worktree)
                creation.parentSessionId?.let { put("parentSessionId", it) }
                put("title", creation.title)
            })
        }
        record.session?.let { put("session", CatalogJson.putSession(it)) }
        record.projectMcpKey?.let { put("projectMcpKey", it) }
        if (record.cataloged) put("cataloged", true)
        record.queuedAt?.let { put("queuedAt", it) }
        record.acceptedAtMs?.let { put("acceptedAtMs", it) }
        put("at", record.at)
        put("machineId", record.machineId)
        put("cliType", record.cliType)
        put("agentType", record.agentType)
        if (record.switchAgent) put("switchAgent", true)
        if (record.resume != null) put("resume", record.resume)
        val rc = record.runConfig
        rc.model.valueOrNull?.let { put("modelId", it) }
        rc.modeId?.let { put("modeId", it) }
        rc.effort.valueOrNull?.let { put("effort", it) }
        rc.reasoningEffortConfigId?.let { put("reasoningEffortConfigId", it) }
        put("explicitChoice", rc.hasOverrides)
        if (rc.model is FieldUpdate.Clear) put("clearModel", true)
        if (rc.effort is FieldUpdate.Clear) put("clearEffort", true)
        when (val r = record.role) {
            RoleSend.Inherit -> put("roleKind", "inherit")
            RoleSend.None -> put("roleKind", "none")
            is RoleSend.Role -> { put("roleKind", "role"); put("roleId", r.id) }
        }
        if (record.agentConfigId != null) put("agentConfigId", record.agentConfigId)
        val options = JSONObject()
        for ((optKey, optValue) in rc.configOptionValues) {
            if (optValue is Boolean || optValue is String) options.put(optKey, optValue)
        }
        put("configOptionValues", options)
        record.mcpServerIds?.let { put("mcpServerIds", JSONArray(it)) }
        put("phase", record.phase)
        if (record.reason != null) put("reason", record.reason)
        if (record.rpcAccepted != null) put("rpcAccepted", record.rpcAccepted)
        if (record.guide) put("guide", true)
        put("steerTarget", record.steerTarget)
        put("queuedAtSubmit", record.queuedAtSubmit)
        record.plan?.let { plan ->
            put("plan", JSONObject().put("entryId", plan.entryId).put("itemId", plan.itemId).put("turnId", plan.turnId))
        }
        put("ownedRequest", record.ownedRequest)
        put("inputRevision", record.inputRevision)
        put("inputResult", record.inputResult)
        withQueueSource(record.source, includeId = true)
        record.edit?.let {
            put("edit", JSONObject().put("inputId", it.inputId).put("cid", it.cid)
                .put("payload", it.payload).put("retained", JSONArray(it.retained)))
        }
    }

    private fun decode(json: JSONObject): Record? {
        if (!json.has("version")) return decodeBody(json)
        if (json.opt("version") != 2) return null
        val record = decodeBody(json.optJSONObject("input") ?: return null) ?: return null
        if (record.binding == null || record.binding != json.opt("binding")) {
            return record.copy(phase = "failed", reason = "invalid_input_owner")
        }
        return record
    }

    private fun decodeBody(json: JSONObject): Record? {
        val accountId = json.optString("accountId").takeIf { it.isNotBlank() } ?: return null
        val workspaceId = json.optString("workspaceId").takeIf { it.isNotBlank() } ?: return null
        val sessionId = json.optString("sessionId").takeIf { it.isNotBlank() } ?: return null
        val turnId = json.optString("turnId").takeIf { it.isNotBlank() } ?: return null
        val machineId = json.optString("machineId").takeIf { it.isNotBlank() } ?: return null
        // Queue transfers never reconstruct a provider configuration. Their
        // only legal recovery command inspects the original source revision.
        val transfer = listOf("queueSourceId", "queueSourceCid", "queueSourceRevision", "queueOperationId").any(json::has)
        val cliType = json.optString("cliType").takeIf { it.isNotBlank() || transfer } ?: return null
        val agentType = json.optString("agentType").takeIf { it.isNotBlank() || transfer } ?: return null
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
            MessageAttachment(
                name,
                item.optBoolean("image"),
                localUri = (item.opt("localUri") as? String)?.takeIf { it.isNotBlank() },
                mimeType = (item.opt("mimeType") as? String)?.takeIf { it.isNotBlank() },
            )
        }
        val filesArray = json.optJSONArray("files") ?: JSONArray()
        val files = (0 until filesArray.length()).mapNotNull { index ->
            val item = filesArray.optJSONObject(index) ?: return@mapNotNull null
            val raw = (item.opt("uri") as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val uri = runCatching { android.net.Uri.parse(raw) }.getOrNull() ?: return@mapNotNull null
            if (uri.scheme !in setOf("file", "content")) return@mapNotNull null
            PendingAttachment(
                id = (item.opt("id") as? String)?.takeIf { it.isNotBlank() } ?: java.util.UUID.randomUUID().toString(),
                uri = uri,
                name = item.optString("name"),
                mime = item.optString("mime"),
                size = item.optLong("size", -1L),
                image = item.optBoolean("image"),
            )
        }
        val blocksArray = json.optJSONArray("attachmentBlocks") ?: JSONArray()
        val attachmentBlocks = (0 until blocksArray.length()).mapNotNull { blocksArray.optJSONObject(it) }
        val creation = json.optJSONObject("creation")?.let { saved ->
            Creation(
                projectId = saved.opt("projectId") as? String,
                branch = saved.opt("branch") as? String,
                worktree = saved.optBoolean("worktree", false),
                parentSessionId = saved.opt("parentSessionId") as? String,
                title = saved.optString("title"),
            )
        }
        val session = json.optJSONObject("session")?.let { saved ->
            val id = saved.optString("id").takeIf { it.isNotBlank() } ?: return@let null
            CatalogJson.session(
                CatalogSession(
                    id,
                    saved.optString("machineId"),
                    saved.optString("projectId"),
                    saved.optString("title"),
                    saved.optString("status", "idle"),
                    saved.optBoolean("archived"),
                    saved.optBoolean("pinned"),
                    saved.optString("createdAt"),
                ),
                saved,
            )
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
        val explicitChoice = json.optBoolean("explicitChoice", false)
        val rawModel = (json.opt("modelId") as? String)?.takeIf { it.isNotBlank() }
        val rawEffort = (json.opt("effort") as? String)?.takeIf { it.isNotBlank() }
        val rawMode = (json.opt("modeId") as? String)?.takeIf { it.isNotBlank() }
        val rawEffortConfigId = (json.opt("reasoningEffortConfigId") as? String)?.takeIf { it.isNotBlank() }
        val runConfig = if (!explicitChoice) {
            TurnRunConfig()
        } else {
            TurnRunConfig(
                model = when {
                    rawModel != null -> FieldUpdate.Set(rawModel)
                    json.optBoolean("clearModel", false) -> FieldUpdate.Clear
                    else -> FieldUpdate.Inherit
                },
                effort = when {
                    rawEffort != null -> FieldUpdate.Set(rawEffort)
                    json.optBoolean("clearEffort", false) -> FieldUpdate.Clear
                    else -> FieldUpdate.Inherit
                },
                modeId = rawMode,
                reasoningEffortConfigId = rawEffortConfigId,
                configOptionValues = options,
            )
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
            files = files,
            previews = previews,
            attachmentBlocks = attachmentBlocks,
            at = json.optString("at", Instant.now().toString()),
            machineId = machineId,
            cliType = cliType,
            agentType = agentType,
            switchAgent = json.optBoolean("switchAgent", false),
            resume = (json.opt("resume") as? String)?.takeIf { it.isNotBlank() },
            runConfig = runConfig,
            role = role,
            agentConfigId = (json.opt("agentConfigId") as? String)?.takeIf { it.isNotBlank() },
            mcpServerIds = mcpServerIds,
            persist = true,
            phase = json.optString("phase", "waiting"),
            reason = json.opt("reason") as? String,
            rpcAccepted = if (json.has("rpcAccepted") && !json.isNull("rpcAccepted")) json.optBoolean("rpcAccepted") else null,
            creation = creation,
            session = session,
            projectMcpKey = (json.opt("projectMcpKey") as? String)?.takeIf { it.isNotBlank() },
            guide = json.optBoolean("guide", false),
            steerTarget = json.opt("steerTarget") as? String,
            queuedAtSubmit = json.opt("queuedAtSubmit") as? Boolean,
            plan = json.optJSONObject("plan")?.let {
                CodexPlanTarget(it.getString("entryId"), it.getString("itemId"), it.optString("turnId"))
            },
            ownedRequest = if (json.has("ownedRequest")) json.opt("ownedRequest") as? String ?: "" else null,
            inputRevision = if (json.has("inputRevision")) json.opt("inputRevision") as? String ?: "" else null,
            inputResult = json.opt("inputResult") as? String,
            edit = json.optJSONObject("edit")?.let { edit ->
                val retained = edit.optJSONArray("retained") ?: JSONArray()
                QueueEdit(edit.optString("inputId"), edit.optString("cid"), edit.optString("payload"),
                    List(retained.length()) { retained.optString(it) })
            },
            source = if (transfer) QueueSource(
                json.opt("queueSourceId") as? String ?: "", json.opt("queueSourceCid") as? String ?: "",
                json.opt("queueSourceRevision") as? String ?: "", json.opt("queueOperationId") as? String ?: "",
            ) else null,
            cataloged = json.optBoolean("cataloged", false),
            queuedAt = (json.opt("queuedAt") as? String)?.takeIf { it.isNotBlank() },
            acceptedAtMs = if (json.has("acceptedAtMs") && !json.isNull("acceptedAtMs")) {
                json.optLong("acceptedAtMs", -1L).takeIf { it > 0L }
            } else {
                null
            },
        )
    }

    companion object {
        private const val FILE = "session-outbox-v1"
        private const val MAX_RECENT_INPUTS = 24
        private const val MAX_BACKGROUND_SENDS = 8
        internal const val MAX_RECONCILE_ATTEMPTS = 3
        internal val RECONCILE_BACKOFF_MS = longArrayOf(1_000L, 2_000L)
        internal const val MAX_CREATION_RETRIES = 3
        internal val CREATION_RETRY_BACKOFF_MS = longArrayOf(500L, 1_500L, 3_000L)
        internal const val QUEUED_SETTLE_GRACE_MS = 10_000L
        private val RETRYABLE_CREATION_REASONS = setOf("metadata_not_ready", "machine_not_ready", "connection_switched")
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
                val target = message.userTurnId?.takeIf { it.isNotBlank() } ?: latestUserId
                if (target != null) settled += target
            }
        }
    }
    return settled
}

/** An echo may coalesce before delivery finishes. Only a complete, settled
 * owner copy (or the exact accepted queue row) can take over recovery. */
class SessionInputLandings(
    messages: List<SessionMessage> = emptyList(),
    private val queued: List<QueuedMessage> = emptyList(),
) {
    private val users = messages.filter { it.role == "user" && it.inputRevision != null }.associateBy { it.id }

    internal enum class Match { Queue, InProgress, Settled }

    internal fun match(record: SessionOutbox.Record): Match? {
        val revision = record.inputRevision?.takeIf { it.matches(RevisionId) } ?: return null
        if (record.invalidOwner || record.phase !in setOf("queued", "sent", "uploaded", "unknown")) return null
        val inputId = record.edit?.inputId ?: record.turnId
        val blocks = if (record.edit == null) record.attachmentBlocks else record.edit.readyBlocks(record) ?: return null
        if (blocks.size != record.previews.size) return null
        fun matchesFile(i: Int, image: Boolean, id: String?, storage: String?): Boolean {
            val block = blocks[i]
            return !id.isNullOrBlank() && block.opt("type") == (if (image) "image" else "file") &&
                block.opt(if (image) "imageId" else "fileId") == id &&
                (block.opt("storageSessionId") ?: record.sessionId) == (storage ?: record.sessionId)
        }
        if (record.phase == "queued" && queued.any { item ->
            item.matchesQueueVersion(revision, inputId) && item.revision == revision.removePrefix("qr1:") &&
                item.userId == record.scope.accountId && item.editText == record.text &&
                item.quotes.map { MessageQuoteCard(it.id, it.text, it.comment) } == record.quotes &&
                item.attachments.size == blocks.size && item.attachments.withIndex().all { (i, a) ->
                    a.type in setOf("image", "file") &&
                        matchesFile(i, a.type == "image", if (a.type == "image") a.imageId else a.fileId, a.storageSessionId)
                }
        }) return Match.Queue
        val message = users[inputId] ?: return null
        val result = message.inputResult ?: return null
        if (message.inputRevision != revision || message.userId != record.scope.accountId ||
            message.author != null || message.attachments.size != blocks.size ||
            message.attachments.withIndex().any { (i, a) ->
                !matchesFile(i, a.image, a.turnImage?.id ?: a.file?.id, a.turnImage?.storageSessionId ?: a.file?.storageSessionId)
            }) return null
        val settled = result == "settled" && message.status in setOf("handled", "failed", "canceled") &&
            !record.needsReconcile
        if (message.inputTarget != record.steerTarget) {
            // A competing Steer may retire our Send only after it settles on this queue revision.
            val ordinaryWon = record.source != null && message.inputTarget == null &&
                result in setOf("accepted", "settled", "delivery_unknown")
            val steerWon = settled && record.steerTarget == null && !message.inputTarget.isNullOrBlank() &&
                (record.source != null || record.phase == "queued" || record.queuedAtSubmit == true)
            if (!ordinaryWon && !steerWon) return null
        }
        val (text, quotes) = MessageQuotes.compose(record.shownText, record.quotes)
        if (message.text != text || message.quotes != quotes || message.references != record.shownReferences) return null
        return if (settled) Match.Settled else Match.InProgress
    }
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
    revisionId: String? = null,
    replacementId: () -> String = { UUID.randomUUID().toString() },
): SessionOutbox.Record? {
    if (!record.needsReconcile || !record.acceptsReceipt(state, revisionId)) return record
    // The control reply can arrive before a delegated promotion has written its pointer.
    // A transcript load alone must not release the only record that can repair it.
    if (record.checkingGuide && revisionId == null) {
        when (state) {
            "steer_confirming" -> return record.copy(inputResult = state)
            "steer_unknown", "steer_rejected" -> return record.copy(phase = "unknown", inputResult = state)
        }
    }
    if (record.versioned || revisionId != null || record.steerTarget != null) {
        if (record.invalidOwner || (state == "not_saved" && record.versioned)) return record
        return when (state) {
            // A durable decision hands over recovery, not the visible body.
            "settled", "accepted", "steer_confirming", "steer_applied", "steer_waiting",
            "steer_unknown", "steer_rejected", "delivery_unknown" -> record.copy(
                phase = "sent", inputResult = state, reason = null, rpcAccepted = false,
                acceptedAtMs = null, inputRevision = record.inputRevision ?: revisionId,
            )
            "queued" -> record.copy(
                phase = "queued", inputRevision = revisionId ?: record.inputRevision, reason = null,
                turnId = record.source?.id ?: record.turnId, guide = false, steerTarget = null,
            )
            "not_saved" -> record.copy(phase = "failed", reason = "not_saved", rpcAccepted = null)
            else -> record
        }
    }
    return when (state) {
        "settled" -> null
        "accepted" -> record.copy(phase = "sent", reason = null, rpcAccepted = false, acceptedAtMs = null)
        "queued" -> record.copy(phase = "queued", reason = null, rpcAccepted = null, acceptedAtMs = null)
        "not_saved" -> record.copy(phase = "failed", reason = "not_saved", rpcAccepted = null, acceptedAtMs = null)
        "terminal" -> record.copy(turnId = replacementId(), phase = "failed", reason = "input_already_terminal", rpcAccepted = null, acceptedAtMs = null)
        else -> record
    }
}
