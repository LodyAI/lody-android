package app.lody.android.runtime

import android.content.Context
import app.lody.android.cloud.StreamAccess
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject

/** Owns cloud startup and grant refresh for exactly one scope and backend generation. */
internal class ReadOnlyCloudRuntime(
    context: Context,
    override val scope: RuntimeScope,
    initialGrant: ShortLivedGrant,
    private val provider: GrantProvider,
    private val machineRequestTokens: MachineTokenProvider? = null,
    private val billing: BillingProvider? = null,
    /** The member's workspace is read-only (a viewer role): the runtime then offers no Status view writes. */
    private val workspaceReadOnly: suspend (RuntimeScope) -> Boolean = { false },
    /** Native key custody and cloud access for end-to-end encrypted workspaces; null refuses every E2EE host call. */
    private val e2eeHost: app.lody.android.e2ee.E2eeHostService? = null,
) : CloudRuntime {
    private val access = StreamAccess(scope.workspaceId, initialGrant.gatewayBaseUrl, initialGrant.shardHostSuffix)
    private val runtime = WebViewRuntime(scope, WebViewCloudRuntime(context, "NetworkRuntime.html", access))
    override val state = runtime.state
    private val mutableEvents = MutableSharedFlow<RuntimeEmission>()
    override val events: Flow<RuntimeEmission> = mutableEvents.asSharedFlow()
    private var lifetime: CoroutineScope? = null
    private var connectJob: Job? = null
    private var grantJob: Job? = null
    private var grantPending = false
    private var grantRequested = false
    private var connectedGeneration = -1L
    private var firstGrant: ShortLivedGrant? = initialGrant
    private var foreground = true
    override suspend fun start() = withContext(Dispatchers.Main.immediate) {
        if (lifetime != null) return@withContext
        val tasks = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        lifetime = tasks
        tasks.launch(start = CoroutineStart.UNDISPATCHED) {
            runtime.events.collect { event ->
                if (event.generation != state.value.generation) return@collect
                val requested = event.event
                if (requested == RuntimeEvent.GrantRequested) requestGrant()
                else if (requested is RuntimeEvent.MachineTokenRequested) mint(requested, event.generation)
                else if (requested is RuntimeEvent.E2eeHostRequested) answerE2eeHost(requested, event.generation)
                else mutableEvents.emit(event)
            }
        }
        tasks.launch {
            state.map { it.phase to it.generation }.distinctUntilChanged().collect { (phase, generation) ->
                grantJob?.cancel(); grantJob = null
                grantPending = false
                grantRequested = false
                if (connectedGeneration != generation) {
                    connectJob?.cancel(); connectJob = null
                }
                if (phase == RuntimePhase.READY) {
                    // Start grant delivery and workspace connect independently so a JS `grant`
                    // request emitted inside `connect` is never dropped behind `connectJob`.
                    refresh(fromRequest = false)
                    if (connectedGeneration != generation) connect(generation)
                }
            }
        }
        runtime.start()
    }
    private fun requestGrant() {
        grantPending = true
        grantRequested = true
        refresh(fromRequest = true)
    }
    private fun connect(generation: Long) {
        if (!foreground || state.value.phase != RuntimePhase.READY || state.value.generation != generation || connectedGeneration == generation || connectJob?.isActive == true) return
        connectJob = lifetime?.launch {
            var failures = 0
            while (isActive && foreground && state.value.generation == generation && connectedGeneration != generation) {
                val began = System.nanoTime()
                try {
                    val readOnly = try { workspaceReadOnly(scope) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
                    ensureActive()
                    if (state.value.generation != generation || !foreground) return@launch
                    val connectArgs = JSONArray().put(scope.workspaceId).put(access.origin).put(scope.accountId).put(readOnly)
                    access.shardHostSuffix?.let { connectArgs.put(it) }
                    runtime.call("connect", connectArgs)
                    connectedGeneration = generation
                    ConnectionTrace.mark("connect_ok", (System.nanoTime() - began) / 1_000_000)
                    warmEntitlement()
                    return@launch
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    ConnectionTrace.mark("connect_failed", (System.nanoTime() - began) / 1_000_000)
                    if (state.value.generation != generation || !foreground) return@launch
                    if ((error as? RuntimeException)?.fault?.code == "runtime_command_failed:already_connected") {
                        connectedGeneration = generation
                        warmEntitlement()
                        return@launch
                    }
                    delay(minOf(15_000L, 1_000L shl minOf(failures++, 4)))
                }
            }
        }
    }
    private fun refresh(fromRequest: Boolean) {
        if (fromRequest) {
            grantPending = true
            grantRequested = true
        }
        if (!foreground || state.value.phase != RuntimePhase.READY || grantJob?.isActive == true) return
        val generation = state.value.generation
        grantJob = lifetime?.launch {
            var failures = 0
            while (isActive && foreground && state.value.generation == generation) {
                val began = System.nanoTime()
                val servingRequest = grantRequested
                try {
                    val grant = firstGrant?.also { firstGrant = null }?.takeIf { it.remainingSeconds() > 30 } ?: provider.request(scope)
                    ConnectionTrace.mark("grant_ok", (System.nanoTime() - began) / 1_000_000)
                    ensureActive()
                    if (state.value.generation != generation) return@launch
                    if (grantChangesTopology(access, grant)) throw RuntimeException(RuntimeFault("grant_endpoint_changed", RuntimeErrorCategory.AUTH))
                    val payload = JSONObject().put("token", grant.token).put("gatewayBaseUrl", access.origin).put("expiresIn", grant.remainingSeconds().also { if (it <= 0) throw RuntimeException(RuntimeFault("grant_expired", RuntimeErrorCategory.AUTH)) })
                    access.shardHostSuffix?.let { payload.put("shardHostSuffix", it) }
                    grantPending = false
                    grantRequested = false
                    runtime.call("grant", JSONArray().put(payload))
                    failures = 0
                    if (!grantPending) return@launch
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    ConnectionTrace.mark("grant_failed", (System.nanoTime() - began) / 1_000_000)
                    if (state.value.generation != generation || !foreground) return@launch
                    val reason = (error as? RuntimeException)?.fault?.code ?: "grant_unavailable"
                    val terminal = reason in setOf("auth_expired", "account_changed", "grant_endpoint_changed")
                    val reportFailure = terminal || servingRequest || grantRequested || connectedGeneration != generation
                    if (reportFailure) {
                        if (connectedGeneration == generation) runCatching { runtime.call("grant", JSONArray().put(JSONObject.NULL)) }
                        mutableEvents.emit(RuntimeEmission(generation, RuntimeEvent.SyncFailed(reason)))
                    }
                    if (terminal) return@launch
                    // Retry belongs to native even before JS has a watch loop. Scope/lifecycle cancels it.
                    delay(minOf(30_000L, 2_000L shl minOf(failures++, 4)))
                }
            }
        }
    }
    /** Delivers the scoped preview proof to the current generation. */
    private fun mint(request: RuntimeEvent.MachineTokenRequested, generation: Long) {
        val tokens = machineRequestTokens
        lifetime?.launch {
            val intent = runCatching { JSONObject(request.intent) }.getOrNull()
            val value = if (tokens == null || request.operation != "previewToken" || intent == null || intent.optString("workspaceId") != scope.workspaceId) {
                null
            } else {
                val reply = withTimeoutOrNull(55_000L) {
                    try { Result.success(tokens.mint(scope, request.operation, intent)) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) { Result.failure(error) }
                }
                when (val minted = reply?.getOrNull()) {
                    is String -> JSONObject().put("value", minted)
                    is Int -> JSONObject().put("value", JSONObject().put("status", minted))
                    else -> null
                }
            }
            if (state.value.generation != generation) return@launch
            runCatching { runtime.call("machineTokenReply", JSONArray().put(request.requestId).put(value ?: JSONObject.NULL)) }
        }
    }
    /** Answers one E2EE host call for the current generation; a failure is reported once and never retried here. */
    private fun answerE2eeHost(request: RuntimeEvent.E2eeHostRequested, generation: Long) {
        val host = e2eeHost
        lifetime?.launch {
            val reply = try {
                host?.call(scope, request.method, JSONObject(request.params))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            if (state.value.generation != generation) return@launch
            try {
                if (reply == null) runtime.call("e2eeHostFail", JSONArray().put(request.requestId))
                else {
                    val parts = app.lody.android.e2ee.E2eeReplyParts.split(reply.toString())
                    parts.forEachIndexed { index, part ->
                        if (state.value.generation != generation) return@launch
                        runtime.call("e2eeHostReply", JSONArray().put(request.requestId).put(index).put(parts.size).put(part))
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { runCatching { runtime.call("e2eeHostFail", JSONArray().put(request.requestId)) } }
        }
    }
    override suspend fun setActive(active: Boolean) = withContext(Dispatchers.Main.immediate) {
        foreground = active
        if (!active) {
            grantJob?.cancel(); grantJob = null
            connectJob?.cancel(); connectJob = null
            grantPending = false; grantRequested = false
        }
        runtime.setActive(active)
    }
    override suspend fun execute(command: RuntimeCommand): RuntimeResult {
        if (command !is RuntimeCommand.Ping && command !is RuntimeCommand.InspectSchema && command !is RuntimeCommand.WorkspacePlan) {
            connectJob?.takeIf { it.isActive }?.join()
        }
        return when (command) {
            // Writes the free-plan quotas gate carry the plan, read per write as on iOS.
            is RuntimeCommand.CreateSession -> runtime.execute(command.copy(billing = entitlement()))
            is RuntimeCommand.SendText -> runtime.execute(command.copy(billing = entitlement()))
            is RuntimeCommand.MessageAction ->
                runtime.execute(if (command.kind == "edit" && command.payload.optString("action") == "send") command.copy(billing = entitlement()) else command)
            is RuntimeCommand.CreateTab -> runtime.execute(command.copy(billing = entitlement()))
            is RuntimeCommand.TurnQuota -> runtime.execute(command.copy(billing = entitlement()))
            is RuntimeCommand.GetCreationOptions -> {
                warmEntitlement()
                runtime.execute(command)
            }
            RuntimeCommand.WorkspacePlan -> RuntimeResult.Plan(entitlement()?.optString("effectivePlanTier")?.ifBlank { null })
            else -> runtime.execute(command)
        }
    }
    private val entitlementCache = billing?.let { provider ->
        EntitlementCache(fetch = { fetchEntitlement(provider) })
    }

    /** Pre-warms the short-lived entitlement cache so creation/send does not stall on cold HTTP. */
    private fun warmEntitlement() {
        if (!foreground) return
        val scopeTasks = lifetime ?: return
        entitlementCache?.warm(scopeTasks)
    }

    /** The plan projection, cached for a minute after a successful read; concurrent callers share one request. */
    private suspend fun entitlement(): JSONObject? = entitlementCache?.get(lifetime)

    private suspend fun fetchEntitlement(provider: BillingProvider): JSONObject? =
        withTimeoutOrNull(15_000) {
            try { provider.entitlement(scope) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        }

    override suspend fun stop() = withContext(Dispatchers.Main.immediate) {
        lifetime?.cancel(); lifetime = null; connectJob = null; grantJob = null; firstGrant = null
        grantPending = false; grantRequested = false
        entitlementCache?.clear()
        runtime.stop()
    }
}

/**
 * Short-lived cache with in-flight deduplication and background pre-warming for the
 * workspace billing projection. All state transitions serialize on [dispatcher].
 */
internal class EntitlementCache(
    private val fetch: suspend () -> JSONObject?,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val nowNanos: () -> Long = System::nanoTime,
    private val ttlNanos: Long = 60_000_000_000L,
) {
    private var cached: Pair<Long, JSONObject>? = null
    private var inflight: Deferred<JSONObject?>? = null

    fun warm(scope: CoroutineScope) {
        scope.launch(dispatcher) {
            if (fresh() != null || inflight?.isActive == true) return@launch
            startOrJoin(scope)
        }
    }

    suspend fun get(scope: CoroutineScope?): JSONObject? = withContext(dispatcher) {
        fresh()?.let { return@withContext it }
        startOrJoin(scope)?.let { JSONObject(it.toString()) }
    }

    fun clear() {
        inflight?.cancel()
        inflight = null
        cached = null
    }

    private fun fresh(): JSONObject? =
        cached?.let { (at, value) -> if (nowNanos() - at < ttlNanos) JSONObject(value.toString()) else null }

    private suspend fun startOrJoin(scope: CoroutineScope?): JSONObject? {
        inflight?.takeIf { it.isActive }?.let { return it.await() }
        if (scope == null) {
            return fetch()?.also { cached = nowNanos() to it }
        }
        val deferred = scope.async(dispatcher) {
            fetch()?.also { cached = nowNanos() to it }
        }
        inflight = deferred
        return try {
            deferred.await()
        } finally {
            if (inflight === deferred) inflight = null
        }
    }
}

/**
 * A refreshed grant must describe the same gateway and shard topology the running generation was
 * built for: [access] fixes the CSP and request allowlist at construction, and the runtime's grant
 * payload carries its shard suffix. A different gateway or suffix needs a fresh runtime, not a
 * silently stale allowlist, so the catalog reselects this workspace.
 */
internal fun grantChangesTopology(access: StreamAccess, grant: ShortLivedGrant): Boolean {
    val next = StreamAccess(access.workspaceId, grant.gatewayBaseUrl, grant.shardHostSuffix)
    return next.origin != access.origin || next.shardHostSuffix != access.shardHostSuffix
}
