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
) : CloudRuntime {
    private val access = StreamAccess(scope.workspaceId, initialGrant.gatewayBaseUrl, initialGrant.shardHostSuffix)
    private val runtime = WebViewRuntime(scope, WebViewCloudRuntime(context, "NetworkRuntime.html", access))
    override val state = runtime.state
    private val mutableEvents = MutableSharedFlow<RuntimeEmission>()
    override val events: Flow<RuntimeEmission> = mutableEvents.asSharedFlow()
    private var lifetime: CoroutineScope? = null
    private var grantJob: Job? = null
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
                if (requested == RuntimeEvent.GrantRequested) refresh()
                else if (requested is RuntimeEvent.MachineTokenRequested) mint(requested, event.generation)
                else mutableEvents.emit(event)
            }
        }
        tasks.launch {
            state.map { it.phase to it.generation }.distinctUntilChanged().collect { (phase, _) ->
                grantJob?.cancel(); grantJob = null
                if (phase == RuntimePhase.READY) refresh()
            }
        }
        runtime.start()
    }
    private fun refresh() {
        if (!foreground || state.value.phase != RuntimePhase.READY || grantJob?.isActive == true) return
        val generation = state.value.generation
        grantJob = lifetime?.launch {
            var failures = 0
            while (isActive && foreground && state.value.generation == generation) {
                val began = System.nanoTime()
                try {
                    val grant = firstGrant?.also { firstGrant = null }?.takeIf { it.remainingSeconds() > 30 } ?: provider.request(scope)
                    ConnectionTrace.mark("grant_ok", (System.nanoTime() - began) / 1_000_000)
                    ensureActive()
                    if (state.value.generation != generation) return@launch
                    if (StreamAccess(scope.workspaceId, grant.gatewayBaseUrl).origin != access.origin) throw RuntimeException(RuntimeFault("grant_endpoint_changed", RuntimeErrorCategory.AUTH))
                    val payload = JSONObject().put("token", grant.token).put("gatewayBaseUrl", access.origin).put("expiresIn", grant.remainingSeconds().also { if (it <= 0) throw RuntimeException(RuntimeFault("grant_expired", RuntimeErrorCategory.AUTH)) })
                    access.shardHostSuffix?.let { payload.put("shardHostSuffix", it) }
                    runtime.call("grant", JSONArray().put(payload))
                    if (connectedGeneration != generation) {
                        val readOnly = try { workspaceReadOnly(scope) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
                        val connectArgs = JSONArray().put(scope.workspaceId).put(access.origin).put(scope.accountId).put(readOnly)
                        access.shardHostSuffix?.let { connectArgs.put(it) }
                        runtime.call("connect", connectArgs)
                        connectedGeneration = generation
                        warmEntitlement()
                    }
                    return@launch
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    ConnectionTrace.mark("grant_failed", (System.nanoTime() - began) / 1_000_000)
                    if (state.value.generation != generation || !foreground) return@launch
                    val reason = (error as? RuntimeException)?.fault?.code ?: "grant_unavailable"
                    if (connectedGeneration == generation) runCatching { runtime.call("grant", JSONArray().put(JSONObject.NULL)) }
                    mutableEvents.emit(RuntimeEmission(generation, RuntimeEvent.SyncFailed(reason)))
                    if (reason in setOf("auth_expired", "account_changed", "grant_endpoint_changed")) return@launch
                    // Retry belongs to native even before JS has a watch loop. Scope/lifecycle cancels it.
                    delay(minOf(30_000L, 2_000L shl minOf(failures++, 4)))
                }
            }
        }
    }
    /** Delivers the scoped proof or the native transport outcome to the current generation. */
    private fun mint(request: RuntimeEvent.MachineTokenRequested, generation: Long) {
        val tokens = machineRequestTokens
        lifetime?.launch {
            val intent = runCatching { JSONObject(request.intent) }.getOrNull()
            val value = if (tokens == null || intent == null || intent.optString("workspaceId") != scope.workspaceId) {
                null
            } else {
                val budget = if (request.operation == "historyToken") 10_000L else 55_000L
                val reply = withTimeoutOrNull(budget) {
                    try { Result.success(tokens.mint(scope, request.operation, intent)) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) { Result.failure(error) }
                }
                val cloudHistory = request.operation == "historyToken" && intent.opt("cloudHistory") == true
                val minted = if (reply == null && cloudHistory) {
                    JSONObject().put("failure", "transport")
                } else {
                    reply?.getOrNull()
                }
                when (minted) {
                    is String, is JSONObject -> JSONObject().put("value", minted)
                    is Int -> JSONObject().put("value", JSONObject().put("status", minted))
                    else -> null
                }
            }
            if (state.value.generation != generation) return@launch
            runCatching { runtime.call("machineTokenReply", JSONArray().put(request.requestId).put(value ?: JSONObject.NULL)) }
        }
    }
    override suspend fun setActive(active: Boolean) = withContext(Dispatchers.Main.immediate) {
        foreground = active
        if (!active) { grantJob?.cancel(); grantJob = null }
        runtime.setActive(active)
    }
    override suspend fun execute(command: RuntimeCommand): RuntimeResult = when (command) {
        // Writes the free-plan quotas gate carry the plan, read per write as on iOS.
        is RuntimeCommand.CreateAndSend -> runtime.execute(command.copy(billing = entitlement()))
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
        lifetime?.cancel(); lifetime = null; grantJob = null; firstGrant = null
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
