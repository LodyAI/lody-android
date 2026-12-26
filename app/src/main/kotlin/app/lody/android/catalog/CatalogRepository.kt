package app.lody.android.catalog

import app.lody.android.auth.*
import app.lody.android.diagnostics.Diagnostics
import app.lody.android.diagnostics.DiagnosticsStore
import app.lody.android.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.channels.Channel

enum class ConnectionPhase { DISCONNECTED, CONNECTING, SYNCING, LIVE, PAUSED, UNAVAILABLE }
data class CatalogState(
 val workspace: Workspace? = null, val phase: ConnectionPhase = ConnectionPhase.DISCONNECTED,
 val snapshot: CatalogSnapshot? = null, val syncedAt: Long? = null, val cached: Boolean = false,
 val streams: Int = 0, val failure: String? = null, val cacheFailure: Boolean = false,
) {
 val projects get() = snapshot?.projects?.size ?: 0
 val sessions get() = snapshot?.sessions?.size ?: 0
 val revision get() = snapshot?.revision ?: 0
}
/** One owner of the selected display projection; storage and runtime are replaceable ports. */
class CatalogRepository(private val account: AccountController, private val owner: RuntimeOwner,
 private val tasks: CoroutineScope, private val store: CatalogStore,
 private val persistIntervalMs: Long = 15_000L,
 private val allowEncryptedRuntime: () -> Boolean = { false },
 private val prepare: (RuntimeScope, ShortLivedGrant) -> Unit) {
 private val mutable = MutableStateFlow(CatalogState())
 val state: StateFlow<CatalogState> = mutable.asStateFlow()
 private var selection: Job? = null
 private var selectionAccountId: String? = null
 private var subscription: Job? = null
 private var epoch = 0L
 init {
  tasks.launch {
   var wasVerified = false
   account.state.map { it.account to it.verified }.distinctUntilChanged().collectLatest { (user, verified) ->
    // A cached selection may already be visible when verification returns another
    // account. Even a shared workspace ID must not transfer that selection.
    if (mutable.value.workspace != null && (user == null || user.id != selectionAccountId)) disconnect()
    if (user != null) {
     val context = cached { store.readContext() }
     val selected = mutable.value.workspace?.id ?: context?.takeIf { it.account.id == user.id }?.workspaceId
     val workspace = user.workspaces.firstOrNull { it.id == selected }
     if (workspace != null) {
      val currentWorkspace = mutable.value.workspace
      val metadataOnly = currentWorkspace != null &&
       currentWorkspace.id == workspace.id &&
       currentWorkspace.contentMode == workspace.contentMode &&
       currentWorkspace.genesisHash == workspace.genesisHash &&
       (wasVerified || !verified)
      if (metadataOnly) {
       if (workspace != currentWorkspace) mutable.value = mutable.value.copy(workspace = workspace)
      } else if (workspace != currentWorkspace || (!wasVerified && verified)) {
       select(workspace)
      }
     }
     else if (mutable.value.workspace != null) disconnect()
    }
    wasVerified = verified
   }
  }
 }
 fun select(workspace: Workspace, allowCachedGrant: Boolean = true): Job {
  val accountId = account.state.value.account?.id
  selectionAccountId = accountId
  val previous = selection
  previous?.cancel()
  val identity = ++epoch
  Diagnostics.record(
   category = "catalog",
   event = "select",
   fields = mapOf(
    "workspace" to DiagnosticsStore.correlation(workspace.id),
    "contentMode" to workspace.contentMode.name.lowercase(),
    "allowCachedGrant" to allowCachedGrant.toString(),
   ),
  )
  mutable.value = CatalogState(workspace, ConnectionPhase.CONNECTING)
  return tasks.launch {
   previous?.join()
   subscription?.cancelAndJoin(); subscription = null
   if (identity != epoch) return@launch
   owner.clear()
   val user = account.state.value.account ?: return@launch
   if (user.id != accountId || user.workspaces.none { it.id == workspace.id }) return@launch
   val scope = RuntimeScope(user.id, workspace.id)
   cached { store.select(scope) }
   val resolvedMode = try {
    if (allowEncryptedRuntime()) account.requireRuntimeAllowed(scope)
    else {
     account.requirePlaintext(scope)
     WorkspaceContentMode.PLAINTEXT
    }
   } catch (error: AuthFailure) {
    Diagnostics.record(
     category = "catalog",
     event = "auth_blocked",
     fields = buildMap {
      put("workspace", DiagnosticsStore.correlation(workspace.id))
      DiagnosticsStore.normalizeCode(error.code)?.let { put("failureCode", it) }
     },
    )
    mutable.value = CatalogState(workspace, ConnectionPhase.UNAVAILABLE, failure = error.code)
    return@launch
   }
   val saved = if (resolvedMode == WorkspaceContentMode.PLAINTEXT) cached { store.read(scope) } else null
   ensureActive()
   if (identity != epoch) return@launch
   mutable.value = mutable.value.copy(snapshot = saved?.snapshot, syncedAt = saved?.syncedAt, cached = saved != null)
   if (!account.state.value.verified) {
    mutable.value = mutable.value.copy(phase = ConnectionPhase.DISCONNECTED)
    return@launch
   }
   try {
    if (resolvedMode == WorkspaceContentMode.PLAINTEXT) {
     if (!allowCachedGrant) account.clearCachedGrant()
     val grant = account.grant(scope, allowCached = allowCachedGrant)
     ensureActive()
     if (identity != epoch) return@launch
     app.lody.android.cloud.StreamAccess(scope.workspaceId, grant.gatewayBaseUrl, grant.shardHostSuffix)
     prepare(scope, grant)
    }
    observe(scope, identity, persistSnapshots = resolvedMode == WorkspaceContentMode.PLAINTEXT)
    owner.activate(scope)
   } catch (cancelled: CancellationException) { throw cancelled }
   catch (error: Exception) {
    val failureCode = (error as? AuthFailure)?.code
     ?: (error as? app.lody.android.runtime.RuntimeException)?.fault?.code
     ?: "connection_failed"
    Diagnostics.record(
     category = "catalog",
     event = "select_failed",
     fields = buildMap {
      put("workspace", DiagnosticsStore.correlation(workspace.id))
      DiagnosticsStore.normalizeCode(failureCode)?.let { put("failureCode", it) }
     },
    )
    if (identity == epoch) mutable.value = mutable.value.copy(phase = ConnectionPhase.UNAVAILABLE, failure = failureCode)
   }
  }.also { selection = it }
 }
 private fun observe(scope: RuntimeScope, identity: Long, persistSnapshots: Boolean = true) {
  subscription = tasks.launch(start = CoroutineStart.UNDISPATCHED) {
   val writes = Channel<SavedCatalog>(Channel.CONFLATED)
   var pendingWrite: SavedCatalog? = null
   var writeDelayJob: Job? = null
   var persistedOnce = false
   fun flushPendingWrite() {
    writeDelayJob?.cancel(); writeDelayJob = null
    val next = pendingWrite ?: return
    pendingWrite = null
    persistedOnce = true
    writes.trySend(next)
   }
   fun scheduleWrite(saved: SavedCatalog, immediate: Boolean) {
    pendingWrite = saved
    if (immediate || !persistedOnce || persistIntervalMs <= 0L) {
     flushPendingWrite()
     return
    }
    if (writeDelayJob?.isActive == true) return
    writeDelayJob = launch {
     delay(persistIntervalMs)
     flushPendingWrite()
    }
   }
   launch {
    try {
     for (saved in writes) {
      try { store.write(scope, saved); if (identity == epoch) mutable.value = mutable.value.copy(cacheFailure = false) }
      catch (cancelled: CancellationException) { throw cancelled }
      catch (_: Exception) { if (identity == epoch) mutable.value = mutable.value.copy(cacheFailure = true) }
     }
    } finally { writes.cancel() }
   }
   var pending: CatalogSnapshot? = null
   var pendingGeneration = -1L
   var generation = -1L
   var syncPhase = ConnectionPhase.SYNCING
   var confirmed: SavedCatalog? = null
   fun enterGeneration(current: Long) {
    if (generation == current) return
    generation = current
    pending = null
    pendingGeneration = -1L
    confirmed = null
    syncPhase = ConnectionPhase.SYNCING
    mutable.value = mutable.value.copy(failure = null)
   }
   fun projectedPhase(phase: RuntimePhase) = when (phase) {
    RuntimePhase.STARTING -> ConnectionPhase.CONNECTING
    RuntimePhase.READY -> syncPhase
    RuntimePhase.SUSPENDED -> ConnectionPhase.PAUSED
    RuntimePhase.FAILED -> ConnectionPhase.UNAVAILABLE
    RuntimePhase.STOPPED -> ConnectionPhase.DISCONNECTED
   }
   launch(start = CoroutineStart.UNDISPATCHED) {
    owner.events.collect { scoped ->
     if (identity != epoch || scoped.scope != scope || scoped.generation != owner.state.value.status.generation) return@collect
     enterGeneration(scoped.generation)
     when (val event = scoped.event) {
      is RuntimeEvent.CatalogUpdated -> {
       // Live layouts carry their server-clock instant; Home times Later and receipts against it.
       app.lody.android.runtime.StatusClock.observe(event.snapshot.statusView?.nowMs)
       pending = event.snapshot; pendingGeneration = scoped.generation
      }
      is RuntimeEvent.Synced -> {
       val snapshot = pending
       if (snapshot == null || snapshot.revision != event.revision || pendingGeneration != owner.state.value.status.generation) return@collect
       val unchanged = confirmed?.snapshot == snapshot
       val saved = confirmed?.takeIf { unchanged } ?: SavedCatalog(snapshot, System.currentTimeMillis())
       val wasLive = mutable.value.phase == ConnectionPhase.LIVE
       confirmed = saved
       syncPhase = ConnectionPhase.LIVE
       val nextPhase = projectedPhase(owner.state.value.status.phase)
       mutable.value = mutable.value.copy(snapshot = snapshot, syncedAt = saved.syncedAt, cached = false, phase = nextPhase, streams = event.streams, failure = null)
       if (!wasLive && nextPhase == ConnectionPhase.LIVE) {
        Diagnostics.record(
         category = "catalog",
         event = "synced",
         fields = mapOf(
          "workspace" to DiagnosticsStore.correlation(scope.workspaceId),
          "streams" to event.streams.toString(),
          "sessions" to snapshot.sessions.size.toString(),
          "projects" to snapshot.projects.size.toString(),
          "generation" to scoped.generation.toString(),
         ),
        )
       }
       if (persistSnapshots && (!unchanged || mutable.value.cacheFailure)) {
        scheduleWrite(saved, immediate = owner.state.value.status.phase == RuntimePhase.SUSPENDED)
       }
      }
      is RuntimeEvent.SyncFailed -> {
       flushPendingWrite()
       Diagnostics.record(
        category = "catalog",
        event = "sync_failed",
        fields = buildMap {
         put("workspace", DiagnosticsStore.correlation(scope.workspaceId))
         put("generation", scoped.generation.toString())
         DiagnosticsStore.normalizeCode(event.reason)?.let { put("syncCode", it) }
        },
       )
       if (event.reason == "grant_endpoint_changed") mutable.value.workspace?.let { select(it, allowCachedGrant = false) }
       else {
        syncPhase = ConnectionPhase.UNAVAILABLE
        mutable.value = mutable.value.copy(phase = projectedPhase(owner.state.value.status.phase),
         failure = mutable.value.failure?.takeIf { it == "catalog_limit" } ?: event.reason)
       }
      }
      is RuntimeEvent.SessionUpdated, is RuntimeEvent.SessionCached -> Unit
      is RuntimeEvent.PresenceUpdated -> Unit
      is RuntimeEvent.PromptSuggestionsUpdated -> Unit
      is RuntimeEvent.CreationChanged -> Unit
      is RuntimeEvent.McpCatalogChanged -> Unit
      is RuntimeEvent.TodayPageUpdated, is RuntimeEvent.TodayDatesChanged -> Unit
      is RuntimeEvent.ProviderProgress -> Unit
      is RuntimeEvent.ProviderRefreshProgress -> Unit
      is RuntimeEvent.ProvidersChanged -> Unit
      RuntimeEvent.RolesChanged -> Unit
      RuntimeEvent.GrantRequested -> Unit
      is RuntimeEvent.MachineTokenRequested -> Unit
     }
    }
   }
   launch {
    owner.state.map { Triple(it.scope, it.status.phase, it.status.generation) }.distinctUntilChanged().collect { (current, phase, currentGeneration) ->
     if (identity != epoch || current != scope) return@collect
     if (phase == RuntimePhase.SUSPENDED) flushPendingWrite()
     enterGeneration(currentGeneration)
     val nextPhase = projectedPhase(phase)
     val previousPhase = mutable.value.phase
     mutable.value = mutable.value.copy(phase = nextPhase)
     if (nextPhase != previousPhase) {
      Diagnostics.record(
       category = "catalog",
       event = "phase_changed",
       fields = mapOf(
        "workspace" to DiagnosticsStore.correlation(scope.workspaceId),
        "catalogPhase" to nextPhase.name.lowercase(),
        "runtimePhase" to phase.name.lowercase(),
        "generation" to currentGeneration.toString(),
        "cached" to mutable.value.cached.toString(),
       ),
      )
     }
    }
   }
  }
 }
 fun networkAvailable() {
  recoverConnection(requireUnavailablePhase = true)
 }
 /**
  * Re-selects the active workspace when its runtime lease is unusable (`FAILED` / `STOPPED` / absent)
  * or hit `catalog_limit`, so foreground conversation auto-reconnect can wake a `restart_limit` runtime.
  */
 fun recoverConnection(requireUnavailablePhase: Boolean = false) {
  val auth = account.state.value
  if (!auth.verified) {
   if (auth.account != null && !auth.busy) account.restore()
   return
  }
  if (requireUnavailablePhase && mutable.value.phase != ConnectionPhase.UNAVAILABLE) return
  mutable.value.workspace?.let { workspace ->
   if (workspace.contentMode == WorkspaceContentMode.E2EE && !allowEncryptedRuntime()) return
   val runtime = owner.state.value
   val usableLease = runtime.scope == RuntimeScope(auth.account?.id ?: return, workspace.id) &&
    runtime.status.phase in setOf(RuntimePhase.READY, RuntimePhase.STARTING, RuntimePhase.SUSPENDED)
   // catalog_limit ends the watcher even though the WebView remains READY.
   if (!usableLease || mutable.value.failure == "catalog_limit") {
    Diagnostics.record(
     category = "catalog",
     event = "recover_requested",
     fields = buildMap {
      put("workspace", DiagnosticsStore.correlation(workspace.id))
      put("source", if (requireUnavailablePhase) "network" else "foreground")
      put("catalogPhase", mutable.value.phase.name.lowercase())
      put("runtimePhase", runtime.status.phase.name.lowercase())
      DiagnosticsStore.normalizeCode(mutable.value.failure)?.let { put("failureCode", it) }
     },
    )
    if (workspace.contentMode == WorkspaceContentMode.UNKNOWN) account.refreshWorkspaceModes() else select(workspace)
   }
  }
 }
 suspend fun disconnect() {
  ++epoch
  selection?.cancelAndJoin(); selection = null
  subscription?.cancelAndJoin(); subscription = null
  owner.clear(); mutable.value = CatalogState()
 }
 private suspend fun <T> cached(block: suspend () -> T): T? = try { block() }
 catch (cancelled: CancellationException) { throw cancelled }
 catch (_: Exception) { mutable.value = mutable.value.copy(cacheFailure = true); null }
}
