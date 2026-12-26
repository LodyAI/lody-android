package app.lody.android.catalog
import app.lody.android.auth.*
import app.lody.android.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogRepositoryTest {
 private var user=Account("u","User",listOf(Workspace("w","Work", contentMode = WorkspaceContentMode.PLAINTEXT),Workspace("x","Other", contentMode = WorkspaceContentMode.PLAINTEXT)))
 private val key=RuntimeScope("u","w")
 private val snapshot=CatalogSnapshot(50,listOf(CatalogProject("p","m","Cached project","/fixture")),emptyList(),listOf("m"))
 private class Store(var context:AccountContext?, val values:MutableMap<RuntimeScope,SavedCatalog> = mutableMapOf()):CatalogStore {
  var failWrite=false
  var blockedWrite:CompletableDeferred<Unit>?=null
  override suspend fun readContext()=context
  override suspend fun saveAccount(account:Account){
   val selected=context?.takeIf { it.account.id==account.id }?.workspaceId
   context=AccountContext(account,selected?.takeIf { id -> account.workspaces.any { it.id==id } })
  }
  override suspend fun select(scope:RuntimeScope){context=context?.copy(workspaceId=scope.workspaceId)}
  override suspend fun read(scope:RuntimeScope)=values[scope]
  override suspend fun write(scope:RuntimeScope,catalog:SavedCatalog){if(failWrite)error("disk full");blockedWrite?.await();values[scope]=catalog}
  override suspend fun clear(){context=null;values.clear()}
 }
 private class Runtime(override val scope:RuntimeScope):CloudRuntime {
  val status=MutableStateFlow(RuntimeStatus());override val state:StateFlow<RuntimeStatus> =status
  val source=MutableSharedFlow<RuntimeEmission>(extraBufferCapacity=64);override val events:Flow<RuntimeEmission> =source
  override suspend fun start(){status.value=RuntimeStatus(RuntimePhase.READY,1)}
  override suspend fun stop(){status.value=RuntimeStatus(RuntimePhase.STOPPED,2)}
  override suspend fun setActive(active:Boolean)=Unit
  override suspend fun execute(command:RuntimeCommand)=RuntimeResult.Pong(true)
 }
 private fun account(tasks:CoroutineScope,store:Store,verification:Deferred<Unit>?=null,grant: suspend ()->ShortLivedGrant):AccountController {
  val api=object:CloudAuthApi {
   override suspend fun account(credential:Credential):Account { verification?.await();return user }
   override suspend fun grant(credential:Credential,workspaceId:String)=grant()
   override suspend fun signOut(credential:Credential)=Unit
  }
  val credentials=object:CredentialStore {
   override suspend fun read()=Credential("fixture")
   override suspend fun write(credential:Credential)=Unit
   override suspend fun clear()=Unit
  }
  return AccountController(api,credentials,tasks,store)
 }
 @Test fun restoredEncryptedSelectionStartsOnlyAfterVerificationAndExitsOnRemoval()=runTest {
  val secret=Workspace("secret","Secret",contentMode=WorkspaceContentMode.E2EE)
  user=user.copy(workspaces=user.workspaces+secret)
  val store=Store(AccountContext(user,secret.id))
  val verification=CompletableDeferred<Unit>()
  val account=account(backgroundScope,store,verification){error("unexpected plaintext grant")}
  val owner=RuntimeOwner({Runtime(it)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,store,allowEncryptedRuntime={true}){_,_->}
  val restore=account.restore();runCurrent()
  assertEquals(secret,repo.state.value.workspace)
  assertNull(owner.state.value.scope)
  verification.complete(Unit);restore.join();runCurrent()
  assertEquals(RuntimeScope(user.id,secret.id),owner.state.value.scope)
  user=user.copy(workspaces=user.workspaces-secret)
  account.watchWorkspaces(flowOf(true)){emptyFlow()};runCurrent()
  assertNull(repo.state.value.workspace)
  assertNull(owner.state.value.scope)
  assertNull(store.context?.workspaceId)
 }

 @Test fun sharedWorkspaceSelectionDoesNotFollowCachedAccountIntoAnotherAccount()=runTest {
  val store=Store(AccountContext(user,"x"))
  val verification=CompletableDeferred<Unit>()
  val account=account(backgroundScope,store,verification){ShortLivedGrant("short","https://streams.example.org",60)}
  val owner=RuntimeOwner({Runtime(it)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,store){_,_->}
  val restore=account.restore();runCurrent()
  assertEquals("x",repo.state.value.workspace?.id)
  user=user.copy(id="other")
  verification.complete(Unit);restore.join();runCurrent()
  assertNull(repo.state.value.workspace)
  assertNull(store.context?.workspaceId)
  assertNull(owner.state.value.scope)
 }

 @Test fun cachedSelectionAppearsBeforeGrantAndOnlySyncedSnapshotsReplaceIt()=runTest {
  val store=Store(AccountContext(user,"w"),mutableMapOf(key to SavedCatalog(snapshot,123)))
  val grant=CompletableDeferred<ShortLivedGrant>();val account=account(backgroundScope,store){grant.await()}
  val runtimes=mutableListOf<Runtime>();val owner=RuntimeOwner({Runtime(it).also(runtimes::add)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,store){_,_->}
  account.restore().join();runCurrent()
  assertEquals("Work",repo.state.value.workspace?.name);assertEquals(1,repo.state.value.projects)
  assertTrue(repo.state.value.cached);assertNotEquals(ConnectionPhase.LIVE,repo.state.value.phase)
  grant.complete(ShortLivedGrant("short","https://streams.example.org",60));runCurrent()
  val fresh=snapshot.copy(revision=1,projects=emptyList())
  runtimes.last().source.emit(RuntimeEvent.CatalogUpdated(fresh));runCurrent()
  assertEquals(50L,store.values[key]!!.snapshot.revision)
  runtimes.last().source.emit(RuntimeEvent.Synced(1,1));runCurrent()
  assertEquals(ConnectionPhase.LIVE,repo.state.value.phase);assertFalse(repo.state.value.cached)
  assertEquals(1L,store.values[key]!!.snapshot.revision);assertEquals(0,repo.state.value.projects)
  repo.disconnect()
 }
 @Test fun cacheWriteFailureDoesNotHideLiveDataAndOldWorkspaceEventsAreRejected()=runTest {
  val store=Store(AccountContext(user));val account=account(backgroundScope,store){ShortLivedGrant("short","https://streams.example.org",60)}
  account.restore().join()
  val runtimes=mutableListOf<Runtime>();val owner=RuntimeOwner({Runtime(it).also(runtimes::add)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,store){_,_->};runCurrent()
  repo.select(user.workspaces[0]).join();runCurrent();val old=runtimes.last()
  store.failWrite=true
  old.source.emit(RuntimeEvent.CatalogUpdated(snapshot));old.source.emit(RuntimeEvent.Synced(50,1));runCurrent()
  assertEquals(ConnectionPhase.LIVE,repo.state.value.phase);assertTrue(repo.state.value.cacheFailure)
  store.failWrite=false
  old.source.emit(RuntimeEvent.Synced(50,1));runCurrent()
  old.source.emit(RuntimeEvent.CatalogUpdated(snapshot.copy(revision=51)));old.source.emit(RuntimeEvent.Synced(51,1));runCurrent()
  assertNull(store.values[key])
  advanceTimeBy(15_000);runCurrent()
  assertEquals(51L,store.values[key]?.snapshot?.revision);assertFalse(repo.state.value.cacheFailure)
  repo.select(user.workspaces[1]).join();runCurrent()
  old.source.emit(RuntimeEvent.CatalogUpdated(snapshot));old.source.emit(RuntimeEvent.Synced(50,1));runCurrent()
  assertEquals("Other",repo.state.value.workspace?.name);assertEquals(0,repo.state.value.projects)
  repo.disconnect();assertNull(repo.state.value.snapshot)
 }
 @Test fun validatedNetworkRecoveryReplacesFailedReadLeaseButNotHealthyLease()=runTest {
  val store=Store(AccountContext(user));val account=account(backgroundScope,store){ShortLivedGrant("short","https://streams.example.org",60)}
  account.restore().join()
  val runtimes=mutableListOf<Runtime>();val owner=RuntimeOwner({Runtime(it).also(runtimes::add)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,store){_,_->};runCurrent()
  repo.select(user.workspaces[0]).join();runCurrent();val old=runtimes.last()
  old.source.emit(RuntimeEvent.CatalogUpdated(snapshot));old.source.emit(RuntimeEvent.Synced(50,1));runCurrent()
  repo.networkAvailable();runCurrent();assertEquals(1,runtimes.size)
  old.source.emit(RuntimeEvent.SyncFailed("network_unavailable"));runCurrent()
  repo.networkAvailable();runCurrent()
  assertEquals(1,runtimes.size);assertEquals("network_unavailable",repo.state.value.failure)
  old.status.value=RuntimeStatus(RuntimePhase.FAILED,1);runCurrent()
  repo.networkAvailable();runCurrent()
  assertEquals(2,runtimes.size);assertEquals(RuntimePhase.STOPPED,old.state.value.phase)
  assertEquals(1,repo.state.value.projects);assertTrue(repo.state.value.cached)
  repo.disconnect()
 }

 @Test fun networkHintsPreserveRecoveringLeaseAndReplaceUnavailableLeaseWithoutOwner()=runTest {
  val store=Store(AccountContext(user));val account=account(backgroundScope,store){ShortLivedGrant("short","https://streams.example.org",60)}
  account.restore().join()
  val runtimes=mutableListOf<Runtime>();val owner=RuntimeOwner({Runtime(it).also(runtimes::add)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,store){_,_->};runCurrent()
  repo.select(user.workspaces[0]).join();runCurrent();val runtime=runtimes.last()
  for (phase in listOf(RuntimePhase.STARTING,RuntimePhase.SUSPENDED,RuntimePhase.READY)) {
   runtime.status.value=RuntimeStatus(phase,1);runCurrent()
   runtime.source.emit(RuntimeEvent.SyncFailed("grant_unavailable"));runCurrent()
   repo.networkAvailable();runCurrent()
   assertEquals(1,runtimes.size);assertEquals(key,owner.state.value.scope)
   assertEquals(phase,owner.state.value.status.phase)
  }
  owner.clear();runCurrent()
  assertEquals(ConnectionPhase.UNAVAILABLE,repo.state.value.phase)
  repo.networkAvailable();runCurrent()
  assertEquals(2,runtimes.size);assertEquals(key,owner.state.value.scope)
  repo.disconnect()
 }

 @Test fun networkHintRestartsTerminalCatalogWatcherAndRequiresNewLeaseSyncPair()=runTest {
  val store=Store(AccountContext(user));val account=account(backgroundScope,store){ShortLivedGrant("short","https://streams.example.org",60)}
  account.restore().join()
  val runtimes=mutableListOf<Runtime>();val owner=RuntimeOwner({Runtime(it).also(runtimes::add)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,store){_,_->};runCurrent()
  repo.select(user.workspaces[0]).join();runCurrent();val old=runtimes.last()
  old.source.emit(RuntimeEvent.CatalogUpdated(snapshot));old.source.emit(RuntimeEvent.Synced(50,1));runCurrent()
  val saved=store.values[key]
  old.source.emit(RuntimeEvent.SyncFailed("catalog_limit"));runCurrent()
  old.status.value=RuntimeStatus(RuntimePhase.SUSPENDED,1);runCurrent()
  old.source.emit(RuntimeEvent.SyncFailed("network_or_auth"));runCurrent()
  assertEquals(ConnectionPhase.PAUSED,repo.state.value.phase)
  assertEquals("catalog_limit",repo.state.value.failure)
  old.status.value=RuntimeStatus(RuntimePhase.READY,1);runCurrent()
  assertEquals("catalog_limit",repo.state.value.failure)
  assertEquals(RuntimePhase.READY,owner.state.value.status.phase)
  assertEquals(ConnectionPhase.UNAVAILABLE,repo.state.value.phase)
  repo.networkAvailable();runCurrent()
  assertEquals(2,runtimes.size);assertEquals(RuntimePhase.STOPPED,old.state.value.phase)
  val replacement=runtimes.last()
  assertEquals(ConnectionPhase.SYNCING,repo.state.value.phase)
  assertEquals(snapshot,repo.state.value.snapshot);assertTrue(repo.state.value.cached)
  // Both runtime instances use generation 1; only the replacement's own pair counts.
  old.source.emit(RuntimeEvent.CatalogUpdated(snapshot.copy(projects=emptyList())))
  old.source.emit(RuntimeEvent.Synced(50,1))
  replacement.source.emit(RuntimeEvent.Synced(50,1));runCurrent()
  assertEquals(ConnectionPhase.SYNCING,repo.state.value.phase)
  assertTrue(repo.state.value.cached);assertSame(saved,store.values[key])
  val fresh=snapshot.copy(projects=emptyList())
  replacement.source.emit(RuntimeEvent.CatalogUpdated(fresh));runCurrent()
  assertEquals(snapshot,repo.state.value.snapshot)
  replacement.source.emit(RuntimeEvent.Synced(50,1));runCurrent()
  assertEquals(ConnectionPhase.LIVE,repo.state.value.phase);assertFalse(repo.state.value.cached)
  assertEquals(fresh,repo.state.value.snapshot);assertEquals(fresh,store.values[key]!!.snapshot)
  repo.disconnect()
 }

 @Test fun bufferedOldGenerationCannotBecomeLiveWhileCacheWriteSuspends()=runTest {
  val store=Store(AccountContext(user));val account=account(backgroundScope,store){ShortLivedGrant("short","https://streams.example.org",60)}
  account.restore().join()
  val runtimes=mutableListOf<Runtime>();val owner=RuntimeOwner({Runtime(it).also(runtimes::add)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,store){_,_->};runCurrent()
  repo.select(user.workspaces[0]).join();runCurrent();val runtime=runtimes.last()
  val blocked=CompletableDeferred<Unit>();store.blockedWrite=blocked
  runtime.source.emit(RuntimeEvent.CatalogUpdated(snapshot));runtime.source.emit(RuntimeEvent.Synced(50,1));runCurrent()
  runtime.source.emit(RuntimeEvent.CatalogUpdated(snapshot.copy(revision=51)));runtime.source.emit(RuntimeEvent.Synced(51,1))
  runtime.status.value=RuntimeStatus(RuntimePhase.READY,2);runCurrent()
  blocked.complete(Unit);runCurrent()
  assertNotEquals(ConnectionPhase.LIVE,repo.state.value.phase)
  assertEquals(50L,store.values[key]!!.snapshot.revision)
  repo.disconnect()
 }

 @Test fun slowDiskCannotDelayLiveCatalogOrConnectionFailureEvents()=runTest {
  val store=Store(AccountContext(user));val account=account(backgroundScope,store){ShortLivedGrant("short","https://streams.example.org",60)}
  account.restore().join()
  val runtimes=mutableListOf<Runtime>();val owner=RuntimeOwner({Runtime(it).also(runtimes::add)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,store){_,_->};runCurrent()
  repo.select(user.workspaces[0]).join();runCurrent();val runtime=runtimes.last()
  val blocked=CompletableDeferred<Unit>();store.blockedWrite=blocked
  runtime.source.emit(RuntimeEvent.CatalogUpdated(snapshot));runtime.source.emit(RuntimeEvent.Synced(50,1));runCurrent()
  runtime.source.emit(RuntimeEvent.CatalogUpdated(snapshot.copy(revision=51)));runtime.source.emit(RuntimeEvent.Synced(51,1));runCurrent()
  assertEquals(51L,repo.state.value.revision)
  runtime.source.emit(RuntimeEvent.SyncFailed("network_unavailable"));runCurrent()
  assertEquals(ConnectionPhase.UNAVAILABLE,repo.state.value.phase)
  blocked.complete(Unit);runCurrent();assertEquals(51L,store.values[key]!!.snapshot.revision)
  repo.disconnect()
 }

 @Test fun encryptedAndUnknownSelectionRetirePlaintextRuntimeAndNeverExposeCachedContent()=runTest {
  user = user.copy(workspaces = user.workspaces + listOf(Workspace("secret", "Secret", contentMode = WorkspaceContentMode.E2EE), Workspace("unknown", "Unknown")))
  val store=Store(AccountContext(user))
  val account=account(backgroundScope,store){ShortLivedGrant("short","https://streams.example.org",60)}
  account.restore().join()
  val owner=RuntimeOwner({Runtime(it)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,store){_,_->}
  repo.select(user.workspaces.first()).join();runCurrent()
  assertEquals(key,owner.state.value.scope)
  for(workspace in user.workspaces.takeLast(2)) {
   store.values[RuntimeScope("u",workspace.id)] = SavedCatalog(snapshot,123)
   repo.select(workspace).join();runCurrent()
   assertNull(owner.state.value.scope)
   assertNull(repo.state.value.snapshot)
   assertEquals(ConnectionPhase.UNAVAILABLE,repo.state.value.phase)
   assertEquals(if(workspace.contentMode == WorkspaceContentMode.E2EE) "workspace_e2ee_unsupported" else "workspace_mode_unconfirmed",repo.state.value.failure)
  }
  repo.disconnect()
 }

 @Test fun modeRetryKeepsAccountConnectionAndNewSelectionAcrossOfflineFailure()=runTest {
  var rows=listOf(Workspace("w","Work",contentMode=WorkspaceContentMode.PLAINTEXT),Workspace("target","Target"))
  var offline=false
  val refreshEntered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
  val api=object:CloudAuthApi {
   override suspend fun account(credential:Credential)=Account("u","User",rows)
   override suspend fun workspaceModes(credential:Credential, workspaces:List<Workspace>):List<Workspace> {
    if(offline) throw java.io.IOException("offline")
    refreshEntered.complete(Unit);release.await()
    rows=rows.map {it.copy(contentMode=WorkspaceContentMode.PLAINTEXT)}
    return rows
   }
   override suspend fun grant(credential:Credential,workspaceId:String)=ShortLivedGrant("short","https://streams.example.org",60)
   override suspend fun signOut(credential:Credential)=Unit
  }
  val credentials=object:CredentialStore {
   override suspend fun read()=Credential("fixture")
   override suspend fun write(credential:Credential)=Unit
   override suspend fun clear()=error("A retry must never clear credentials")
  }
  val store=Store(AccountContext(Account("u","User",rows)))
  val account=AccountController(api,credentials,backgroundScope,store)
  account.restore().join()
  val owner=RuntimeOwner({Runtime(it)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,store){_,_->}
  repo.select(rows.first()).join();runCurrent()
  val generation=owner.state.value.status.generation
  offline=true
  account.refreshWorkspaceModes().join();runCurrent()
  assertTrue(account.state.value.verified);assertFalse(account.state.value.busy)
  assertEquals(key,owner.state.value.scope);assertEquals(generation,owner.state.value.status.generation)
  repo.select(rows.last()).join();runCurrent()
  assertEquals("target",store.context?.workspaceId)
  offline=false
  val retry=account.refreshWorkspaceModes();refreshEntered.await()
  assertEquals("target",repo.state.value.workspace?.id);assertTrue(account.state.value.verified)
  release.complete(Unit);retry.join();runCurrent()
  assertEquals("target",repo.state.value.workspace?.id)
  assertEquals(RuntimeScope("u","target"),owner.state.value.scope)
  assertEquals("target",store.context?.workspaceId)
  repo.disconnect()
 }

 @Test fun confirmedCatalogSurvivesResumeAndHeartbeatWithoutRewritingCache()=runTest {
  val store=Store(AccountContext(user));val account=account(backgroundScope,store){ShortLivedGrant("short","https://streams.example.org",60)}
  account.restore().join()
  val runtimes=mutableListOf<Runtime>();val owner=RuntimeOwner({Runtime(it).also(runtimes::add)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,store){_,_->};runCurrent()
  repo.select(user.workspaces[0]).join();runCurrent();val runtime=runtimes.last()
  runtime.source.emit(RuntimeEvent.CatalogUpdated(snapshot));runtime.source.emit(RuntimeEvent.Synced(50,1));runCurrent()
  val saved=store.values[key]
  runtime.status.value=RuntimeStatus(RuntimePhase.SUSPENDED,1);runCurrent()
  assertEquals(ConnectionPhase.PAUSED,repo.state.value.phase)
  runtime.source.emit(RuntimeEvent.Synced(50,2));runCurrent()
  assertEquals(ConnectionPhase.PAUSED,repo.state.value.phase)
  assertEquals(2,repo.state.value.streams)
  // A redundant heartbeat must not turn an already saved catalog into a disk failure.
  store.failWrite=true
  runtime.status.value=RuntimeStatus(RuntimePhase.READY,1);runCurrent()
  runtime.source.emit(RuntimeEvent.Synced(50,2));runCurrent()
  assertEquals(ConnectionPhase.LIVE,repo.state.value.phase)
  assertNull(repo.state.value.failure);assertFalse(repo.state.value.cacheFailure)
  assertEquals(saved,store.values[key]);assertEquals(saved?.syncedAt,repo.state.value.syncedAt)
  repo.disconnect()
 }

 @Test fun syncFailureSurvivesSameGenerationResumeUntilMatchingSyncRecoversIt()=runTest {
  val store=Store(AccountContext(user));val account=account(backgroundScope,store){ShortLivedGrant("short","https://streams.example.org",60)}
  account.restore().join()
  val runtimes=mutableListOf<Runtime>();val owner=RuntimeOwner({Runtime(it).also(runtimes::add)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,store){_,_->};runCurrent()
  repo.select(user.workspaces[0]).join();runCurrent();val runtime=runtimes.last()
  runtime.source.emit(RuntimeEvent.CatalogUpdated(snapshot));runtime.source.emit(RuntimeEvent.Synced(50,1));runCurrent()
  runtime.source.emit(RuntimeEvent.SyncFailed("network_unavailable"));runCurrent()
  runtime.status.value=RuntimeStatus(RuntimePhase.SUSPENDED,1);runCurrent()
  runtime.source.emit(RuntimeEvent.SyncFailed("network_unavailable"));runCurrent()
  assertEquals(ConnectionPhase.PAUSED,repo.state.value.phase)
  runtime.status.value=RuntimeStatus(RuntimePhase.READY,1);runCurrent()
  assertEquals(ConnectionPhase.UNAVAILABLE,repo.state.value.phase)
  assertEquals("network_unavailable",repo.state.value.failure)
  runtime.source.emit(RuntimeEvent.Synced(51,1));runCurrent()
  assertEquals(ConnectionPhase.UNAVAILABLE,repo.state.value.phase)
  runtime.source.emit(RuntimeEvent.Synced(50,1));runCurrent()
  assertEquals(ConnectionPhase.LIVE,repo.state.value.phase);assertNull(repo.state.value.failure)
  repo.disconnect()
 }

 @Test fun replacementGenerationRequiresItsOwnMatchingCatalogEvenWithRepeatedRevision()=runTest {
  val store=Store(AccountContext(user));val account=account(backgroundScope,store){ShortLivedGrant("short","https://streams.example.org",60)}
  account.restore().join()
  val runtimes=mutableListOf<Runtime>();val owner=RuntimeOwner({Runtime(it).also(runtimes::add)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,store){_,_->};runCurrent()
  repo.select(user.workspaces[0]).join();runCurrent();val runtime=runtimes.last()
  runtime.source.emit(RuntimeEvent.CatalogUpdated(snapshot));runtime.source.emit(RuntimeEvent.Synced(50,1));runCurrent()
  val saved=store.values[key]
  runtime.status.value=RuntimeStatus(RuntimePhase.READY,2);runCurrent()
  assertEquals(ConnectionPhase.SYNCING,repo.state.value.phase)
  runtime.source.emit(RuntimeEmission(2,RuntimeEvent.Synced(50,1)));runCurrent()
  runtime.source.emit(RuntimeEmission(1,RuntimeEvent.CatalogUpdated(snapshot)));runCurrent()
  runtime.source.emit(RuntimeEmission(2,RuntimeEvent.Synced(50,1)));runCurrent()
  assertEquals(ConnectionPhase.SYNCING,repo.state.value.phase);assertSame(saved,store.values[key])
  runtime.source.emit(RuntimeEmission(2,RuntimeEvent.CatalogUpdated(snapshot.copy(projects=emptyList()))));runCurrent()
  runtime.source.emit(RuntimeEmission(2,RuntimeEvent.Synced(51,1)));runCurrent()
  assertEquals(ConnectionPhase.SYNCING,repo.state.value.phase)
  runtime.status.value=RuntimeStatus(RuntimePhase.SUSPENDED,2);runCurrent()
  runtime.source.emit(RuntimeEmission(2,RuntimeEvent.Synced(50,1)));runCurrent()
  assertEquals(ConnectionPhase.PAUSED,repo.state.value.phase);assertEquals(0,repo.state.value.projects)
  assertEquals(0,store.values[key]!!.snapshot.projects.size)
  runtime.status.value=RuntimeStatus(RuntimePhase.READY,2);runCurrent()
  assertEquals(ConnectionPhase.LIVE,repo.state.value.phase)
  repo.disconnect()
 }

 @Test fun coldStartUsesCachedGrantAndEndpointChangeClearsCacheAndFetchesFresh()=runTest {
  val store=Store(AccountContext(user,"w"),mutableMapOf(key to SavedCatalog(snapshot,123)))
  val encryptedGrant=object:CredentialStore {
   var saved:Credential?=null
   override suspend fun read()=saved
   override suspend fun write(credential:Credential){saved=credential}
   override suspend fun clear(){saved=null}
  }
  val nowNs=1_000_000_000L
  val grantCache=StreamsGrantCache(encryptedGrant,site="https://backend.lody.ai",nowMillis={1_000_000L},nowNanos={nowNs})
  // Pre-seed encrypted grant cache as if a previous app launch saved a valid grant.
  grantCache.save(key,"fixture",ShortLivedGrant("cached-tok","https://old-gateway.example.org",600,receivedAtNanos=nowNs))

  var grantRequests=0
  val account=account(backgroundScope,store){
   grantRequests++
   ShortLivedGrant("fresh-tok-$grantRequests","https://new-gateway.example.org",600,receivedAtNanos=nowNs)
  }.also{it.grantCache=grantCache}

  val preparedGrants=mutableListOf<ShortLivedGrant>()
  val runtimes=mutableListOf<Runtime>()
  val owner=RuntimeOwner({Runtime(it).also(runtimes::add)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,store){_,g->preparedGrants.add(g)}

  // Cold start activates runtime immediately using the cached grant with zero /api/loro-streams/token RTT.
  account.restore().join();runCurrent()
  assertEquals(0,grantRequests)
  assertEquals(1,runtimes.size)
  assertEquals("cached-tok",preparedGrants.single().token)
  assertEquals("https://old-gateway.example.org",preparedGrants.single().gatewayBaseUrl)

  // When runtime reports grant_endpoint_changed, CatalogRepository clears the cached grant and fetches fresh.
  runtimes.last().source.emit(RuntimeEvent.SyncFailed("grant_endpoint_changed"));runCurrent()
  assertEquals(1,grantRequests)
  assertEquals(2,runtimes.size)
  assertEquals("fresh-tok-1",preparedGrants.last().token)
  assertEquals("https://new-gateway.example.org",preparedGrants.last().gatewayBaseUrl)
  repo.disconnect()
 }

 @Test fun recoverConnectionWakesUnusableAndCatalogLimitLeasesPreservesHealthyAndSkipsE2ee()=runTest {
  val e2ee=Workspace("secret","Secret",contentMode=WorkspaceContentMode.E2EE)
  user=user.copy(workspaces=user.workspaces+e2ee)
  val store=Store(AccountContext(user))
  val account=account(backgroundScope,store){ShortLivedGrant("short","https://streams.example.org",60)}
  account.restore().join()
  val runtimes=mutableListOf<Runtime>()
  val owner=RuntimeOwner({Runtime(it).also(runtimes::add)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,store){_,_->};runCurrent()

  // Healthy READY / STARTING / SUSPENDED leases are preserved.
  repo.select(user.workspaces[0]).join();runCurrent()
  val first=runtimes.last()
  for (phase in listOf(RuntimePhase.READY,RuntimePhase.STARTING,RuntimePhase.SUSPENDED)) {
   first.status.value=RuntimeStatus(phase,1);runCurrent()
   repo.recoverConnection();runCurrent()
   assertEquals("phase=$phase must keep lease",1,runtimes.size)
  }

  // STOPPED lease wakes even when CatalogRepository phase is DISCONNECTED (not UNAVAILABLE).
  first.status.value=RuntimeStatus(RuntimePhase.STOPPED,1);runCurrent()
  assertEquals(ConnectionPhase.DISCONNECTED,repo.state.value.phase)
  repo.recoverConnection();runCurrent()
  assertEquals(2,runtimes.size)

  // FAILED lease wakes.
  val second=runtimes.last()
  second.status.value=RuntimeStatus(RuntimePhase.FAILED,1);runCurrent()
  repo.recoverConnection();runCurrent()
  assertEquals(3,runtimes.size)

  // Terminal catalog_limit wakes even while runtime stays READY.
  val third=runtimes.last()
  third.source.emit(RuntimeEvent.SyncFailed("catalog_limit"));runCurrent()
  assertEquals(RuntimePhase.READY,owner.state.value.status.phase)
  repo.recoverConnection();runCurrent()
  assertEquals(4,runtimes.size)

  // Blocked E2EE workspace has no lease, and recoverConnection must never re-select it.
  repo.select(e2ee).join();runCurrent()
  assertNull(owner.state.value.scope)
  assertEquals("workspace_e2ee_unsupported",repo.state.value.failure)
  repo.recoverConnection();runCurrent()
  assertEquals(4,runtimes.size)
  assertNull(owner.state.value.scope)
  assertEquals("workspace_e2ee_unsupported",repo.state.value.failure)
  repo.disconnect()
 }

 @Test fun foregroundCacheWritesThrottleBurstsAndFlushOnSuspendOrInterval()=runTest {
  var writeCount=0
  val backing=Store(AccountContext(user))
  val countingStore=object:CatalogStore by backing {
   override suspend fun write(scope:RuntimeScope,catalog:SavedCatalog) {
    writeCount++
    backing.write(scope,catalog)
   }
  }
  val account=account(backgroundScope,backing){ShortLivedGrant("short","https://streams.example.org",60)}
  account.restore().join()
  val runtimes=mutableListOf<Runtime>()
  val owner=RuntimeOwner({Runtime(it).also(runtimes::add)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,countingStore,persistIntervalMs=15_000L){_,_->};runCurrent()
  repo.select(user.workspaces[0]).join();runCurrent()
  val runtime=runtimes.last()

  // First confirmed sync persists immediately.
  runtime.source.emit(RuntimeEvent.CatalogUpdated(snapshot));runtime.source.emit(RuntimeEvent.Synced(50,1));runCurrent()
  assertEquals(1,writeCount);assertEquals(50L,backing.values[key]!!.snapshot.revision)

  // Rapid burst of updates coalesces without immediate extra disk writes.
  for (rev in 51L..55L) {
   runtime.source.emit(RuntimeEvent.CatalogUpdated(snapshot.copy(revision=rev,projects=listOf(CatalogProject("p$rev","m","P$rev","/p$rev")))))
   runtime.source.emit(RuntimeEvent.Synced(rev,1));runCurrent()
  }
  assertEquals(1,writeCount)
  assertEquals(55L,repo.state.value.revision)

  // Advancing past persistIntervalMs flushes only the latest revision once.
  advanceTimeBy(15_000L);runCurrent()
  assertEquals(2,writeCount);assertEquals(55L,backing.values[key]!!.snapshot.revision)

  // Entering SUSPENDED flushes any pending foreground update immediately without waiting 15s.
  runtime.source.emit(RuntimeEvent.CatalogUpdated(snapshot.copy(revision=56,projects=emptyList())))
  runtime.source.emit(RuntimeEvent.Synced(56,1));runCurrent()
  assertEquals(2,writeCount)
  runtime.status.value=RuntimeStatus(RuntimePhase.SUSPENDED,1);runCurrent()
  assertEquals(3,writeCount);assertEquals(56L,backing.values[key]!!.snapshot.revision)
  repo.disconnect()
 }

 @Test fun metadataOnlyWorkspaceUpdateDoesNotRestartRuntime()=runTest {
  val store=Store(AccountContext(user,"w"))
  val account=account(backgroundScope,store){ShortLivedGrant("short","https://streams.example.org",60)}
  account.restore().join()
  val runtimes=mutableListOf<Runtime>()
  val owner=RuntimeOwner({Runtime(it).also(runtimes::add)},StandardTestDispatcher(testScheduler))
  val repo=CatalogRepository(account,owner,backgroundScope,store){_,_->};runCurrent()
  assertEquals(1,runtimes.size)
  assertEquals("Work",repo.state.value.workspace?.name)

  account.replaceWorkspaceMetadata(key,name="Work Renamed",image="https://cdn.lody.ai/logo.jpg")
  runCurrent()
  assertEquals("Work Renamed",repo.state.value.workspace?.name)
  assertEquals("https://cdn.lody.ai/logo.jpg",repo.state.value.workspace?.image)
  assertEquals("Metadata-only edits must not restart the runtime",1,runtimes.size)
  repo.disconnect()
 }

 @Test fun encryptedSelectionPreservesRustNativeUnavailableFaultCode()=runTest {
  val secretWorkspace=Workspace("secret","Secret",contentMode=WorkspaceContentMode.E2EE)
  user=user.copy(workspaces=user.workspaces+secretWorkspace)
  val store=Store(AccountContext(user))
  val account=account(backgroundScope,store){ShortLivedGrant("short","https://streams.example.org",60)}
  account.restore().join()
  val owner=RuntimeOwner(
   { scope ->
    if (scope.workspaceId == "secret") {
     throw RuntimeException(RuntimeFault("rust_native_unavailable", RuntimeErrorCategory.UNSUPPORTED))
    }
    Runtime(scope)
   },
   StandardTestDispatcher(testScheduler),
  )
  val repo=CatalogRepository(account,owner,backgroundScope,store,allowEncryptedRuntime={ true }){_,_->}
  repo.select(secretWorkspace).join();runCurrent()
  assertEquals(ConnectionPhase.UNAVAILABLE,repo.state.value.phase)
  assertEquals("rust_native_unavailable",repo.state.value.failure)
  repo.disconnect()
 }

 private suspend fun MutableSharedFlow<RuntimeEmission>.emit(event: RuntimeEvent) { emit(RuntimeEmission(1, event)) }

}
