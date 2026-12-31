package app.lody.android.auth
import app.lody.android.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
@OptIn(ExperimentalCoroutinesApi::class)
class AccountControllerTest {
 @Test fun branchReadCannotPublishAcrossLogout()=runTest {
  val controller=AccountController(Api(),Store(Credential("saved")),backgroundScope)
  controller.restore().join()
  val late=CompletableDeferred<String>()
  val result=async { try { controller.withVerifiedAccount(RuntimeScope("user","workspace")) { late.await() } } catch(e:AuthFailure) { e.code } }
  runCurrent();controller.logout().join();late.complete("stale branches")
  assertEquals("account_changed",result.await())
 }
 @Test fun silentSubscriptionStillReconcilesEncryptedOnlyMembershipOnLoginAndResume()=runTest {
  var joined=true
  var unavailable=false
  var reads=0
  val api=CloudAuthHttp(WorkspaceModePins(), { "Fixture" }) { path,_,body ->
   when(path) {
    "/api/auth/sign-in/email" -> HttpReply(200,"""{"token":"fixture"}""")
    "/api/auth/get-session" -> HttpReply(200,"""{"user":{"id":"user","name":"Fixture"}}""")
    "/api/auth/organization/list" -> HttpReply(200,"""[{"id":"plain","name":"Plain"}]""")
    "/api/auth/convex/token" -> HttpReply(200,"""{"token":"jwt"}""")
    "/api/query" -> when(JSONObject(body!!).getString("path")) {
     "e2eeWorkspaces:describe" -> HttpReply(200,"""{"status":"success","value":{"workspaceId":"plain","admission":"legacy-unclassified"}}""")
     "e2eeMembers:workspaces" -> {
      reads++
      when {
       unavailable -> HttpReply(503,"")
       joined -> HttpReply(200,"""{"status":"success","value":[{"id":"secret","name":"Secret"}]}""")
       else -> HttpReply(200,"""{"status":"success","value":[]}""")
      }
     }
     else -> error("Unexpected query")
    }
    else -> error("Unexpected path: $path")
   }
  }
  val visible=MutableStateFlow(true)
  val cache=Context(null)
  val controller=AccountController(api,Store(),backgroundScope,cache)
  val missing=mutableListOf<String>()
  controller.onEncryptedMembershipMissing={ missing.add(it) }
  controller.watchWorkspaces(visible) { flow { awaitCancellation() } }
  fun checkDirectory(vararg ids:String) {
   val rows=controller.state.value.account!!.workspaces
   assertEquals(ids.toList(),rows.map { it.id })
   assertEquals(rows,cache.saved!!.account.workspaces)
   assertEquals(setOf("plain"),controller.authSnapshot()!!.plaintextWorkspaceIds)
  }
  fun resume() {
   visible.value=false;runCurrent()
   visible.value=true;runCurrent()
  }
  controller.login("member@example.org","fixture").join();runCurrent()
  checkDirectory("plain","secret")
  assertEquals(WorkspaceContentMode.E2EE,controller.state.value.account!!.workspaces.last().contentMode)
  advanceTimeBy(300000);runCurrent()
  // One login read plus the foreground reconciliation, never a timer-driven poll.
  assertEquals(2,reads)
  unavailable=true;resume()
  checkDirectory("plain","secret")
  assertTrue(missing.isEmpty())
  unavailable=false;joined=false;resume()
  checkDirectory("plain")
  assertEquals(listOf("secret"),missing)
  joined=true;resume()
  checkDirectory("plain","secret")
  joined=false
  controller.forgetWorkspace(RuntimeScope("user","secret")) {}
  resume()
  checkDirectory("plain")
  assertEquals(6,reads)
 }
 @Test fun foregroundMembershipRefreshReconcilesAndRetriesWithoutOverwritingLocalChanges()=runTest {
  var rows=listOf(Workspace("workspace","Renamed",contentMode=WorkspaceContentMode.PLAINTEXT),Workspace("new","Joined"))
  var reads=0
  var hold:CompletableDeferred<Unit>?=null
  val api=object:Api(){
   override suspend fun joinedWorkspaces(credential:Credential,previous:List<Workspace>):List<Workspace>{
    reads++
    if(reads==2) throw AuthFailure("network_unavailable")
    hold?.await()
    return rows
   }
  }
  val cache=Context()
  val controller=AccountController(api,Store(Credential("saved")),backgroundScope,cache)
  val visible=kotlinx.coroutines.flow.MutableStateFlow(false)
  val signals=MutableSharedFlow<Unit>()
  controller.watchWorkspaces(visible) { signals.onStart { emit(Unit) } }
  controller.restore().join();runCurrent()
  assertEquals(0,reads)
  visible.value=true;runCurrent()
  assertEquals(rows,cache.saved?.account?.workspaces)
  advanceTimeBy(300000);runCurrent()
  assertEquals(1,reads)
  signals.emit(Unit);runCurrent()
  assertEquals(rows,controller.state.value.account?.workspaces)
  hold=CompletableDeferred()
  advanceTimeBy(1000);runCurrent()
  controller.replaceWorkspaceMetadata(RuntimeScope("user","workspace"),name="Local")
  hold.complete(Unit);runCurrent()
  assertEquals("Local",controller.state.value.account?.workspaces?.first()?.name)
  rows=rows.map { it.copy(name="Remote",image="https://example.org/new.png") }
  advanceTimeBy(2000);runCurrent()
  assertEquals(rows,controller.state.value.account?.workspaces)
  visible.value=false;runCurrent()
  signals.emit(Unit);advanceTimeBy(30000);runCurrent()
  assertEquals(4,reads)
  rows=rows.drop(1)
  visible.value=true;runCurrent()
  assertEquals(rows,controller.state.value.account?.workspaces)
  assertTrue(controller.authSnapshot()!!.plaintextWorkspaceIds.isEmpty())
  controller.logout().join();advanceTimeBy(30000);runCurrent()
  assertEquals(5,reads)
 }
 @Test fun changesDuringForegroundReadAreReconciledAndBackgroundCancelsTheNextRead()=runTest {
  val initial=CompletableDeferred<Unit>()
  var reads=0
  var cancelled=false
  val api=object:Api(){
   override suspend fun joinedWorkspaces(credential:Credential,previous:List<Workspace>):List<Workspace>{
    return when(++reads) {
     1 -> { initial.await();previous }
     2 -> previous + Workspace("secret","Secret",contentMode=WorkspaceContentMode.E2EE)
     else -> try { awaitCancellation() } finally { cancelled=true }
    }
   }
  }
  val visible=MutableStateFlow(true)
  val signals=MutableSharedFlow<Unit>()
  val controller=AccountController(api,Store(Credential("saved")),backgroundScope)
  controller.watchWorkspaces(visible) { signals }
  controller.restore().join();runCurrent()
  assertEquals(1,reads)
  signals.emit(Unit);signals.emit(Unit);runCurrent()
  initial.complete(Unit);runCurrent()
  assertEquals(2,reads)
  assertEquals("secret",controller.state.value.account!!.workspaces.last().id)
  signals.emit(Unit);runCurrent()
  visible.value=false;runCurrent()
  assertTrue(cancelled)
  assertEquals(0,signals.subscriptionCount.value)
 }
 @Test fun anUnconfirmedEmptyWorkspaceListKeepsRetryingUntilItIsRead()=runTest {
  var available=false
  val api=object:Api(){
   override suspend fun account(credential:Credential)=Account("user","Name",emptyList(),workspacesConfirmed=false)
   override suspend fun joinedWorkspaces(credential:Credential,previous:List<Workspace>):List<Workspace> =
    if(available) emptyList() else throw AuthFailure("network_unavailable")
  }
  val controller=AccountController(api,Store(Credential("saved")),backgroundScope)
  controller.watchWorkspaces(MutableStateFlow(true)) { flow { awaitCancellation() } }
  controller.restore().join()
  advanceTimeBy(300000);runCurrent()
  assertFalse(controller.state.value.account!!.hasNoWorkspace)
  available=true
  advanceTimeBy(60001);runCurrent()
  assertTrue(controller.state.value.account!!.hasNoWorkspace)
 }
 @Test fun aFailedReadThatEmptiesTheListIsNotAConfirmation()=runTest {
  var available=false
  val api=object:Api(){
   override suspend fun joinedWorkspaces(credential:Credential,previous:List<Workspace>):List<Workspace> =
    if(available) emptyList() else throw AuthFailure("workspace_list_unconfirmed")
  }
  val controller=AccountController(api,Store(Credential("saved")),backgroundScope)
  controller.restore().join()
  assertTrue(controller.state.value.account!!.run { workspacesConfirmed && workspaces.isNotEmpty() })
  controller.watchWorkspaces(MutableStateFlow(true)) { flow { awaitCancellation() } }
  advanceTimeBy(300000);runCurrent()
  assertTrue(controller.state.value.account!!.workspaces.isEmpty())
  assertFalse(controller.state.value.account!!.hasNoWorkspace)
  available=true
  advanceTimeBy(60001);runCurrent()
  assertTrue(controller.state.value.account!!.hasNoWorkspace)
 }
 @Test fun missingNativeLibraryRefreshesOncePerForegroundSession()=runTest {
  var reads=0
  val api=object:Api(){
   override suspend fun joinedWorkspaces(credential:Credential,previous:List<Workspace>):List<Workspace>{
    reads++
    return previous
   }
  }
  val controller=AccountController(api,Store(Credential("saved")),backgroundScope)
  controller.restore().join()
  val visible=MutableStateFlow(true)
  controller.watchWorkspaces(visible) { flow { throw UnsatisfiedLinkError("convexmobile") } }
  advanceTimeBy(120000);runCurrent()
  assertEquals(1,reads)
  visible.value=false;runCurrent()
  visible.value=true;runCurrent()
  assertEquals(2,reads)
 }
 @Test fun reconnectsAfterLongOutageAndResetsDelayOnSuccessfulUpdate()=runTest {
  var connections=0
  var reads=0
  val api=object:Api(){
   override suspend fun joinedWorkspaces(credential:Credential,previous:List<Workspace>):List<Workspace>{
    reads++
    return previous
   }
  }
  val controller=AccountController(api,Store(Credential("saved")),backgroundScope)
  controller.restore().join()
  val visible=MutableStateFlow(true)
  controller.watchWorkspaces(visible) {
   flow {
    connections++
    if(connections>=8) emit(Unit)
    if(connections==9) awaitCancellation()
    throw AuthFailure("network_unavailable")
   }
  }
  advanceTimeBy(122999);runCurrent()
  assertEquals(1,reads)
  advanceTimeBy(1);runCurrent()
  assertEquals(8,connections)
  assertEquals(2,reads)
  advanceTimeBy(1000);runCurrent()
  assertEquals(9,connections)
  assertEquals(3,reads)
  visible.value=false;runCurrent()
  advanceTimeBy(120000);runCurrent()
  assertEquals(9,connections)
 }
 @Test fun accountChangeDiscardsLateMembershipList()=runTest {
  val late=CompletableDeferred<List<Workspace>>()
  val api=object:Api(){
   override suspend fun joinedWorkspaces(credential:Credential,previous:List<Workspace>)=
    withContext(NonCancellable){ late.await() }
  }
  val cache=Context()
  val controller=AccountController(api,Store(Credential("saved")),backgroundScope,cache)
  controller.restore().join()
  controller.watchWorkspaces(flowOf(true)) { flowOf(Unit) }
  runCurrent()
  controller.logout().join()
  late.complete(listOf(Workspace("stale","Stale")))
  runCurrent()
  assertNull(controller.state.value.account)
  assertNull(cache.saved)
 }
 private class Store(var saved:Credential?=null):CredentialStore {
  override suspend fun read()=saved
  override suspend fun write(credential:Credential){saved=credential}
  override suspend fun clear(){saved=null}
 }
 private open class Api:CloudAuthApi {
  override suspend fun email(email:String,password:String):Credential=Credential("fixture-secret")
  override suspend fun account(credential:Credential)=Account("user","Fixture",listOf(Workspace("workspace","Fixture", contentMode = WorkspaceContentMode.PLAINTEXT)))
  override suspend fun grant(credential:Credential,workspaceId:String)=ShortLivedGrant("short","https://streams.lody.ai",60)
  override suspend fun signOut(credential:Credential)=Unit
 }
 @Test fun loginPersistsOnlyAfterAccountValidationAndLogoutClearsLocalState()=runTest {
  val store=Store();var cleared=0
  val controller=AccountController(Api(),store,backgroundScope){cleared++}
  val login=controller.login("a@example.com","password");advanceTimeBy(1001);runCurrent();login.join()
  assertEquals("user",controller.state.value.account?.id);assertNotNull(store.saved)
  assertFalse(controller.state.value.toString().contains("fixture-secret"))
  controller.logout().join();assertNull(store.saved);assertNull(controller.state.value.account);assertTrue(cleared>0)
 }
 @Test fun cancellationCannotPublishOrPersistLateAuthorization()=runTest {
  val store=Store();val polled=CompletableDeferred<Unit>();val late=CompletableDeferred<Credential>()
  val api=object:Api(){override suspend fun email(email:String,password:String):Credential {
   polled.complete(Unit);return withContext(NonCancellable){late.await()}
  }}
  val controller=AccountController(api,store,backgroundScope)
  controller.login("a@example.com","password");advanceTimeBy(1001);runCurrent();polled.await()
  val cancellation=controller.cancel();runCurrent();late.complete(Credential("late"));cancellation.join()
  assertNull(store.saved);assertNull(controller.state.value.account);assertNull(controller.state.value.notice)
 }
 @Test fun successorAccountSurvivesLogoutWhenAnIntermediateOperationIsCancelled()=runTest {
  for (startIntermediate in listOf(true,false)) {
   val store=Store(Credential("old"));val cache=Context()
   val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
   var suspendTeardown=false
   val api=object:Api(){override suspend fun account(credential:Credential)=
    Account(if(credential.token=="old") "old-user" else "successor","Fixture",listOf(Workspace("workspace","Fixture", contentMode = WorkspaceContentMode.PLAINTEXT)))}
   val controller=AccountController(api,store,backgroundScope,cache){
    if(suspendTeardown){suspendTeardown=false;entered.complete(Unit);release.await()}
   }
   controller.restore().join()
   suspendTeardown=true
   val logout=controller.logout();runCurrent();entered.await()
   val intermediate=controller.cancel()
   if(startIntermediate) runCurrent()
   val successor=controller.login("successor@example.test", "fixture-password")
   // Let a broken successor overtake the suspended logout, including Device Flow polling.
   runCurrent();advanceTimeBy(1001);runCurrent()
   release.complete(Unit)
   logout.join();intermediate.join()
   advanceTimeBy(1001);runCurrent();successor.join()
   assertEquals("successor",controller.state.value.account?.id)
   assertTrue(controller.state.value.verified)
   assertFalse(controller.state.value.busy)
   assertEquals("fixture-secret",store.saved?.token)
   assertEquals("successor",cache.saved?.account?.id)
   assertEquals("fixture-secret",controller.withVerifiedIdentity("successor"){it.token})
  }
 }
 @Test fun revokedSavedCredentialRequiresFreshAuthorization()=runTest {
  val store=Store(Credential("expired"))
  val api=object:Api(){override suspend fun account(credential:Credential):Account=throw AuthFailure("auth_expired")}
  val controller=AccountController(api,store,backgroundScope)
  controller.restore().join();assertNull(store.saved);assertNull(controller.state.value.account)
  assertEquals("auth_expired",controller.state.value.failure)
 }
 @Test fun lateMemberResponseCannotCrossLogout()=runTest {
  val pending=CompletableDeferred<List<WorkspaceMember>>()
  val api=object:Api(){override suspend fun members(credential:Credential,workspaceId:String)=pending.await()}
  val controller=AccountController(api,Store(Credential("saved")),backgroundScope)
  controller.restore().join()
  val result=async {try{controller.members(RuntimeScope("user","workspace"));"leaked"}catch(e:AuthFailure){e.code}}
  runCurrent();controller.logout().join();pending.complete(listOf(WorkspaceMember("p","Person")))
  assertEquals("account_changed",result.await())
 }
 @Test fun grantCannotCrossLogoutOrWorkspaceBoundary()=runTest {
  val pending=CompletableDeferred<ShortLivedGrant>()
  val api=object:Api(){override suspend fun grant(credential:Credential,workspaceId:String)=pending.await()}
  val controller=AccountController(api,Store(Credential("saved")),backgroundScope)
  controller.restore().join()
  val result=async {try{controller.grant(RuntimeScope("user","workspace"));"leaked"}catch(e:AuthFailure){e.code}}
  runCurrent();controller.logout().join();pending.complete(ShortLivedGrant("late","https://streams.lody.ai",60))
  assertEquals("account_changed",result.await())
 }
 @Test fun grant401InvalidatesOnlyTheMatchingAccount()=runTest {
  val store=Store(Credential("revoked"));var disconnected=0
  val api=object:Api(){override suspend fun grant(credential:Credential,workspaceId:String):ShortLivedGrant=throw AuthFailure("auth_expired")}
  val controller=AccountController(api,store,backgroundScope){disconnected++}
  controller.restore().join()
  try {controller.grant(RuntimeScope("user","workspace"));fail()} catch(_:AuthFailure){}
  runCurrent()
  assertNull(store.saved);assertNull(controller.state.value.account)
  assertEquals("auth_expired",controller.state.value.failure);assertEquals(1,disconnected)
 }
 @Test fun staleGrant401CannotInvalidateANewerCredential()=runTest {
  val store=Store(Credential("old"));val pending=CompletableDeferred<ShortLivedGrant>()
  val api=object:Api(){override suspend fun grant(credential:Credential,workspaceId:String)=pending.await()}
  val controller=AccountController(api,store,backgroundScope);controller.restore().join()
  val old=async {try{controller.grant(RuntimeScope("user","workspace"))}catch(_:AuthFailure){}}
  runCurrent();controller.logout().join();store.saved=Credential("new");controller.restore().join()
  pending.completeExceptionally(AuthFailure("auth_expired"));old.await();runCurrent()
  assertEquals("new",store.saved?.token);assertNotNull(controller.state.value.account)
 }

 private class Context(var saved:AccountContext? = AccountContext(Account("user","Cached",listOf(Workspace("workspace","Work", contentMode = WorkspaceContentMode.PLAINTEXT))),"workspace")):AccountContextStore {
  override suspend fun readContext()=saved
  override suspend fun saveAccount(account:Account){saved=AccountContext(account,saved?.workspaceId)}
  override suspend fun clear(){saved=null}
 }
 @Test fun offlineRestoreShowsCachedContextButCannotAuthorizeAGrant()=runTest {
  val response=CompletableDeferred<Account>();val cache=Context()
  val controller=AccountController(object:Api(){override suspend fun account(credential:Credential)=response.await()},Store(Credential("saved")),backgroundScope,cache)
  val restoring=controller.restore();runCurrent()
  assertEquals("Cached",controller.state.value.account?.name)
  assertFalse(controller.state.value.verified)
  try{controller.grant(RuntimeScope("user","workspace"));fail("cached identity authorized a grant")}catch(_:AuthFailure){}
  response.completeExceptionally(AuthFailure("network_unavailable"));restoring.join()
  assertEquals("Cached",controller.state.value.account?.name);assertFalse(controller.state.value.verified)
  assertNotNull(cache.saved)
  controller.logout().join();assertNull(cache.saved);assertNull(controller.state.value.account)
 }
 @Test fun missingOrRevokedCredentialsClearDisplayContext()=runTest {
  val cache=Context();val controller=AccountController(Api(),Store(),backgroundScope,cache)
  controller.restore().join();assertNull(cache.saved)
  val revoked=Context();val c=AccountController(object:Api(){override suspend fun account(credential:Credential):Account=throw AuthFailure("auth_expired")},Store(Credential("revoked")),backgroundScope,revoked)
  c.restore().join();assertNull(revoked.saved);assertNull(c.state.value.account)
 }

 @Test fun restoreKeepsLocalStateOnlyWhileTheSavedCredentialStaysValid()=runTest {
  // A cold start is not an account change: drafts, the outbox and picked-picture copies belong to
  // the saved account and must survive the process restart.
  var teardowns=0
  val controller=AccountController(Api(),Store(Credential("saved")),backgroundScope){teardowns++}
  controller.restore().join()
  assertEquals("user",controller.state.value.account?.id);assertEquals(0,teardowns)

  // Without a saved credential the previous account's local state must not linger.
  AccountController(Api(),Store(),backgroundScope){teardowns++}.restore().join()
  assertEquals(1,teardowns)

  // A revoked credential tears the same local state down as an explicit account change.
  AccountController(object:Api(){override suspend fun account(credential:Credential):Account=throw AuthFailure("auth_expired")},Store(Credential("expired")),backgroundScope){teardowns++}.restore().join()
  assertEquals(2,teardowns)
 }
 @Test fun cancellingCredentialReadDoesNotDeleteCachedContext()=runTest {
  val cache=Context();val credentials=object:CredentialStore {
   override suspend fun read():Credential?=awaitCancellation()
   override suspend fun write(credential:Credential)=Unit
   override suspend fun clear()=Unit
  }
  val controller=AccountController(Api(),credentials,backgroundScope,cache)
  val restore=controller.restore();runCurrent();restore.cancelAndJoin()
  assertNotNull(cache.saved)
 }
 @Test fun revokedAccountIsHiddenEvenWhenCacheDeletionFails()=runTest {
  val cache=object:AccountContextStore {
   override suspend fun readContext()=AccountContext(Account("user","Cached",listOf(Workspace("workspace","Work", contentMode = WorkspaceContentMode.PLAINTEXT))))
   override suspend fun saveAccount(account:Account)=Unit
   override suspend fun clear():Unit=throw java.io.IOException("disk")
  }
  val controller=AccountController(object:Api(){override suspend fun account(credential:Credential):Account=throw AuthFailure("auth_expired")},Store(Credential("expired")),backgroundScope,cache)
  controller.restore().join();assertNull(controller.state.value.account)
 }

 @Test fun browserLoginRecoversPendingPkceAfterProcessRestartAndConsumesItOnce()=runTest {
  val encrypted=Store();val credentials=Store();val pending=BrowserAuthStore(encrypted)
  val first=AccountController(Api(),credentials,backgroundScope).also{it.browserStore=pending;it.now={1000}}
  first.browser(BrowserProvider.GitHub){}.join()
  val flow=pending.read()!!
  assertTrue(first.state.value.browserPending)
  val api=object:Api(){override suspend fun exchange(code:String,verifier:String):Credential {
   assertEquals(flow.verifier,verifier);return Credential("native")
  }}
  val recovered=AccountController(api,credentials,backgroundScope).also{it.browserStore=BrowserAuthStore(encrypted);it.now={2000}}
  recovered.restore().join();assertTrue(recovered.state.value.browserPending)
  val url="lody://auth/mobile-callback?state=${flow.state}&code=${"c".repeat(43)}"
  recovered.browserCallback(url).join()
  assertEquals("user",recovered.state.value.account?.id);assertTrue(recovered.state.value.verified)
  assertEquals("native",credentials.saved?.token);assertNull(pending.read())
  recovered.logout().join();recovered.browserCallback(url).join()
  assertNull(credentials.saved);assertNull(recovered.state.value.account)
 }
 @Test fun cancelledBrowserAttemptCannotReturnAfterRestart()=runTest {
  for(logout in listOf(false,true)) {
   val encrypted=Store();val pending=BrowserAuthStore(encrypted);val credentials=Store()
   val c=AccountController(Api(),credentials,backgroundScope).also{it.browserStore=pending;it.now={1000}}
   c.browser(BrowserProvider.Discord){}.join();val flow=pending.read()!!
   if(logout)c.logout().join() else c.cancel().join()
   val next=AccountController(Api(),credentials,backgroundScope).also{it.browserStore=BrowserAuthStore(encrypted);it.now={2000}}
   next.browserCallback("lody://auth/mobile-callback?state=${flow.state}&code=${"c".repeat(43)}").join()
   assertNull(next.state.value.account);assertNull(credentials.saved);assertNull(pending.read())
  }
 }
 @Test fun staleOrMalformedCallbackDoesNotCancelTheCurrentEmailLogin()=runTest {
  val response=CompletableDeferred<Credential>();val credentials=Store()
  val c=AccountController(object:Api(){override suspend fun email(email:String,password:String)=response.await()},credentials,backgroundScope)
  val login=c.login("a@example.com","password");runCurrent()
  c.browserCallback("lody://auth/mobile-callback?token=secret").join()
  val stale=c.browserCallback("lody://auth/mobile-callback?state=${"s".repeat(43)}&code=${"c".repeat(43)}")
  runCurrent();assertTrue(login.isActive)
  response.complete(Credential("new"));login.join();stale.join()
  assertEquals("new",credentials.saved?.token);assertTrue(c.state.value.verified)
 }
 @Test fun mismatchedAndExpiredBrowserCallbacksCannotAuthorize()=runTest {
  val pending=BrowserAuthStore(Store());val credentials=Store()
  val c=AccountController(Api(),credentials,backgroundScope).also{it.browserStore=pending;it.now={1000}}
  c.browser(BrowserProvider.Apple){}.join();val flow=pending.read()!!
  c.browserCallback("lody://auth/mobile-callback?state=${"x".repeat(43)}&code=${"c".repeat(43)}").join()
  assertNotNull(pending.read());assertTrue(c.state.value.browserPending)
  c.now={601000}
  c.browserCallback("lody://auth/mobile-callback?state=${flow.state}&code=${"c".repeat(43)}").join()
  assertNull(pending.read());assertNull(credentials.saved);assertEquals("auth_expired",c.state.value.failure)
 }
 @Test fun logoutFencesAnUncooperativeBrowserExchange()=runTest {
  val pending=BrowserAuthStore(Store());val credentials=Store();val response=CompletableDeferred<Credential>();val entered=CompletableDeferred<Unit>()
  val c=AccountController(object:Api(){override suspend fun exchange(code:String,verifier:String):Credential {
   entered.complete(Unit);return withContext(NonCancellable){response.await()}
  }},credentials,backgroundScope).also{it.browserStore=pending;it.now={1000}}
  c.browser(BrowserProvider.GitHub){}.join();val flow=pending.read()!!
  val callback=c.browserCallback("lody://auth/mobile-callback?state=${flow.state}&code=${"c".repeat(43)}")
  entered.await();val logout=c.logout();runCurrent();response.complete(Credential("late"));logout.join();callback.join()
  assertNull(credentials.saved);assertNull(pending.read());assertNull(c.state.value.account)
 }
 @Test fun registrationWithoutSessionNeverPersistsOrVerifiesAnAccount()=runTest {
  val credentials=Store();val c=AccountController(object:Api(){override suspend fun register(name:String,email:String,password:String):Credential?=null},credentials,backgroundScope)
  c.register("Name","a@example.com","password").join()
  assertNull(credentials.saved);assertNull(c.state.value.account);assertFalse(c.state.value.verified);assertEquals("verify_email",c.state.value.notice)
 }

 @Test fun replacingBrowserLoginRejectsOldStateWithoutConsumingNewAttempt()=runTest {
  val pending=BrowserAuthStore(Store());val credentials=Store()
  val c=AccountController(object:Api(){override suspend fun exchange(code:String,verifier:String)=Credential("new")},credentials,backgroundScope).also{it.browserStore=pending;it.now={1000}}
  c.browser(BrowserProvider.GitHub){}.join();val old=pending.read()!!
  c.browser(BrowserProvider.Discord){}.join();val fresh=pending.read()!!
  c.browserCallback("lody://auth/mobile-callback?state=${old.state}&code=${"c".repeat(43)}").join()
  assertEquals(fresh.state,pending.read()?.state);assertNull(credentials.saved)
  c.browserCallback("lody://auth/mobile-callback?state=${fresh.state}&code=${"c".repeat(43)}").join()
  assertEquals("new",credentials.saved?.token);assertNull(pending.read())
 }
 @Test fun cancelledGoogleSheetCannotExchangeALateSdkToken()=runTest {
  val response=CompletableDeferred<String>();val entered=CompletableDeferred<Unit>();val credentials=Store()
  val c=AccountController(object:Api(){override suspend fun google(idToken:String,nonce:String):Credential {
   fail("cancelled SDK result reached backend exchange");return Credential("invalid")
  }},credentials,backgroundScope)
  c.google{entered.complete(Unit);withContext(NonCancellable){response.await()}}
  entered.await();val cancel=c.cancel();runCurrent();response.complete("late-id-token");cancel.join()
  assertNull(credentials.saved);assertNull(c.state.value.account)
 }
 @Test fun onClearLocalSkipsNormalRestoreAndRunsOnLogoutAndRevocation()=runTest {
  var wiped=0
  val controller=AccountController(Api(),Store(Credential("saved")),backgroundScope).also{it.onClearLocal={wiped++}}
  controller.restore().join()
  assertEquals(0,wiped)
  controller.logout().join()
  assertEquals(1,wiped)
  var revokedWiped=0
  val revoked=AccountController(object:Api(){override suspend fun account(credential:Credential):Account=throw AuthFailure("auth_expired")},Store(Credential("expired")),backgroundScope).also{it.onClearLocal={revokedWiped++}}
  revoked.restore().join()
  assertEquals(1,revokedWiped)
 }

 @Test fun cachedGrantReusedOnColdStartClearedOnRefreshLogoutAndCredentialRotation()=runTest {
  val credStore=Store(Credential("auth-v1"))
  val encryptedGrant=Store()
  var nowMs=1_000_000L
  val nowNs=1_000_000_000L
  val grantCache=StreamsGrantCache(encryptedGrant,site="https://backend.lody.ai",nowMillis={nowMs},nowNanos={nowNs})
  var grantCalls=0
  var authTokenToReturn="auth-v2"
  val api=object:Api(){
   override suspend fun email(email:String,password:String)=Credential(authTokenToReturn)
   override suspend fun grant(credential:Credential,workspaceId:String):ShortLivedGrant {
    grantCalls++
    return ShortLivedGrant("grant-$grantCalls","https://streams.lody.ai",600,receivedAtNanos=nowNs)
   }
  }
  val controller=AccountController(api,credStore,backgroundScope).also{it.grantCache=grantCache}
  controller.restore().join()

  val scope=RuntimeScope("user","workspace")
  // First cold start misses cache, fetches grant-1, and persists it.
  val first=controller.grant(scope,allowCached=true)
  assertEquals("grant-1",first.token)
  assertEquals(1,grantCalls)
  assertNotNull(encryptedGrant.saved)

  // Second cold start (simulating process restart) hits persistent cache with zero network RTT.
  val restarted=AccountController(api,credStore,backgroundScope).also{it.grantCache=grantCache}
  restarted.restore().join()
  val cached=restarted.grant(scope,allowCached=true)
  assertEquals("grant-1",cached.token)
  assertEquals(1,grantCalls)

  // Explicit refresh (allowCached=false, e.g. RuntimeEvent.GrantRequested) clears cache and fetches fresh.
  val refreshed=restarted.grant(scope,allowCached=false)
  assertEquals("grant-2",refreshed.token)
  assertEquals(2,grantCalls)
  assertEquals("grant-2",restarted.grant(scope,allowCached=true).token)
  assertEquals(2,grantCalls)

  // Failed explicit refresh still clears the previously cached grant so rejected tokens never loop.
  val failingApi=object:Api(){
   override suspend fun grant(credential:Credential,workspaceId:String):ShortLivedGrant=throw AuthFailure("network_unavailable")
  }
  val failing=AccountController(failingApi,credStore,backgroundScope).also{it.grantCache=grantCache}
  failing.restore().join()
  try { failing.grant(scope,allowCached=false); fail() } catch(e:AuthFailure) { assertEquals("network_unavailable",e.code) }
  assertNull(encryptedGrant.saved)

  // Re-populate cache, then rotate credential via login -> old grant cache is cleared.
  assertEquals("grant-3",restarted.grant(scope,allowCached=true).token)
  assertNotNull(encryptedGrant.saved)
  val login=restarted.login("a@example.com","password");advanceTimeBy(1001);runCurrent();login.join()
  assertNull(encryptedGrant.saved)

  // Re-populate cache, then logout -> grant cache is cleared.
  assertEquals("grant-4",restarted.grant(scope,allowCached=true).token)
  assertNotNull(encryptedGrant.saved)
  restarted.logout().join()
  assertNull(encryptedGrant.saved)
 }

 @Test fun lateGrantResponseAfterLogoutNeverPersistsToCache()=runTest {
  val credStore=Store(Credential("auth-v1"))
  val encryptedGrant=Store()
  val grantCache=StreamsGrantCache(encryptedGrant,site="https://backend.lody.ai")
  val pending=CompletableDeferred<ShortLivedGrant>()
  val api=object:Api(){
   override suspend fun grant(credential:Credential,workspaceId:String)=pending.await()
  }
  val controller=AccountController(api,credStore,backgroundScope).also{it.grantCache=grantCache}
  controller.restore().join()

  val inflight=async { try { controller.grant(RuntimeScope("user","workspace"),allowCached=true); "leaked" } catch(e:AuthFailure) { e.code } }
  runCurrent()
  controller.logout().join()
  pending.complete(ShortLivedGrant("stale-grant","https://streams.lody.ai",600))
  assertEquals("account_changed",inflight.await())
  assertNull(encryptedGrant.saved)
 }

 @Test fun authSnapshotTracksAuthStatePlaintextModesAndDegradation()=runTest {
  val cachedAccount=Account(
   "user",
   "Cached",
   listOf(
    Workspace("ws-plain","Plain",contentMode=WorkspaceContentMode.PLAINTEXT),
    Workspace("ws-e2ee","Secret",contentMode=WorkspaceContentMode.E2EE),
   ),
  )
  val response=CompletableDeferred<Account>()
  var modeCalls=0
  val degraded=mutableListOf<Unit>()
  var localClears=0
  val api=object:Api(){
   override suspend fun account(credential:Credential)=response.await()
   override suspend fun workspaceModes(credential:Credential,workspaces:List<Workspace>):List<Workspace>{
    modeCalls++
    return listOf(
     Workspace("ws-plain","Plain",contentMode=WorkspaceContentMode.E2EE,genesisHash="g1"),
     Workspace("ws-e2ee","Secret",contentMode=WorkspaceContentMode.E2EE),
    )
   }
  }
  val controller=AccountController(api,Store(Credential("saved-token")),backgroundScope,Context(AccountContext(cachedAccount,"ws-plain")))
   .also{
    it.onWorkspaceModeDegraded={degraded.add(Unit)}
    it.onClearLocal={localClears++}
   }

  val restoring=controller.restore();runCurrent()
  // Offline cached account must never authorize authenticated image loads.
  assertNull(controller.authSnapshot())
  response.complete(cachedAccount);restoring.join()

  val session=controller.authSnapshot()
  assertNotNull(session)
  assertFalse(session.toString().contains("saved-token"))
  assertEquals("user",session!!.accountId)
  assertEquals("saved-token",session.token)
  assertEquals(setOf("ws-plain"),session.plaintextWorkspaceIds)
  // Same-account restore without workspace degradation retains disk cache.
  assertEquals(0,degraded.size)
  assertEquals(0,localClears)

  // Plaintext -> E2EE transition on mode refresh removes workspace and notifies degradation cleanup.
  controller.refreshWorkspaceModes().join()
  assertEquals(1,modeCalls)
  assertEquals(emptySet<String>(),controller.authSnapshot()?.plaintextWorkspaceIds)
  assertEquals(1,degraded.size)

  // Logout clears authSnapshot immediately.
  controller.logout().join()
  assertNull(controller.authSnapshot())
  assertTrue(localClears>0)
 }

 @Test fun forgetWorkspaceAndMissingCredentialsClearAuthSnapshotAndTriggerDegradation()=runTest {
  val degraded=mutableListOf<Unit>()
  val api=object:Api(){
   override suspend fun account(credential:Credential)=Account(
    "user",
    "Fixture",
    listOf(
     Workspace("ws-a","A",contentMode=WorkspaceContentMode.PLAINTEXT),
     Workspace("ws-b","B",contentMode=WorkspaceContentMode.PLAINTEXT),
    ),
   )
  }
  val controller=AccountController(api,Store(Credential("tok")),backgroundScope).also{it.onWorkspaceModeDegraded={degraded.add(Unit)}}
  controller.restore().join()
  assertEquals(setOf("ws-a","ws-b"),controller.authSnapshot()?.plaintextWorkspaceIds)
  assertEquals(0,degraded.size)

  controller.forgetWorkspace(RuntimeScope("user","ws-a")){}
  assertEquals(setOf("ws-b"),controller.authSnapshot()?.plaintextWorkspaceIds)
  assertEquals(1,degraded.size)

  val missingStore=AccountController(api,Store(null),backgroundScope).also{it.onWorkspaceModeDegraded={degraded.add(Unit)}}
  missingStore.restore().join()
  assertNull(missingStore.authSnapshot())
  assertEquals(2,degraded.size)
 }

 @Test fun workspaceMutationsPreserveModesFenceAcrossLogoutAndFinishCleanupUnderCancellation()=runTest {
  val cache=Context(null)
  var fallbackChosen:Workspace?=Workspace("sentinel","Sentinel")
  val persistEntered=CompletableDeferred<Unit>()
  val releasePersist=CompletableDeferred<Unit>()
  var holdNextSave=false
  val suspendingCache=object:AccountContextStore {
   override suspend fun readContext()=cache.readContext()
   override suspend fun saveAccount(account:Account) {
    if (holdNextSave) { holdNextSave=false; persistEntered.complete(Unit); releasePersist.await() }
    cache.saveAccount(account)
   }
   override suspend fun clear()=cache.clear()
  }
  val api=object:Api(){
   override suspend fun account(credential:Credential)=Account(
    "user","Fixture",
    listOf(Workspace("ws-a","Alpha",contentMode=WorkspaceContentMode.E2EE,genesisHash="gen-1")),
   )
   override suspend fun workspaceModes(credential:Credential,workspaces:List<Workspace>)=
    workspaces.map { if (it.id=="ws-new") it.copy(contentMode=WorkspaceContentMode.PLAINTEXT) else it }
  }
  val controller=AccountController(api,Store(Credential("tok")),backgroundScope,suspendingCache)
  controller.restore().join()

  // adoptCreatedWorkspace classifies mode, persists account, and appends without touching existing modes.
  val adopted=controller.adoptCreatedWorkspace("user",Workspace("ws-new","Gamma"))
  assertEquals(WorkspaceContentMode.PLAINTEXT,adopted?.contentMode)
  assertEquals(listOf("ws-a","ws-new"),controller.state.value.account?.workspaces?.map { it.id })

  // replaceWorkspaceMetadata updates name/image while preserving contentMode and genesisHash.
  controller.replaceWorkspaceMetadata(RuntimeScope("user","ws-a"),name="Alpha Renamed",image="https://cdn.lody.ai/a.jpg")
  val updated=controller.state.value.account?.workspaces?.first { it.id=="ws-a" }
  assertEquals("Alpha Renamed",updated?.name)
  assertEquals("https://cdn.lody.ai/a.jpg",updated?.image)
  assertEquals(WorkspaceContentMode.E2EE,updated?.contentMode)
  assertEquals("gen-1",updated?.genesisHash)

  // forgetWorkspace runs persistence under NonCancellable even when the caller coroutine is cancelled.
  holdNextSave=true
  val forgetJob=launch { controller.forgetWorkspace(RuntimeScope("user","ws-a")) { fallbackChosen=it } }
  persistEntered.await()
  forgetJob.cancel()
  releasePersist.complete(Unit)
  forgetJob.join()
  assertEquals("ws-new",fallbackChosen?.id)
  assertEquals(listOf("ws-new"),controller.state.value.account?.workspaces?.map { it.id })
  assertEquals(listOf("ws-new"),cache.saved?.account?.workspaces?.map { it.id })

  // Forgetting the last workspace notifies fallback=null.
  controller.forgetWorkspace(RuntimeScope("user","ws-new")) { fallbackChosen=it }
  assertNull(fallbackChosen)
  assertTrue(controller.state.value.account?.workspaces.orEmpty().isEmpty())

  // After logout, adoptCreatedWorkspace is fenced and returns null.
  controller.logout().join()
  assertNull(controller.adoptCreatedWorkspace("user",Workspace("ws-stale","Stale")))
 }
 @Test fun teardownReportsWhetherASignedInAccountIsBeingLeft()=runTest {
  // Pending invites opened while signed out must survive sign-in: only leaving a signed-in
  // account (sign-out, account switch, revocation mid-session) reports `true`.
  val leaving=mutableListOf<Boolean>()
  AccountController(Api(),Store(),backgroundScope){leaving+=it}.restore().join()
  assertEquals(listOf(false),leaving)
  leaving.clear()
  val controller=AccountController(Api(),Store(),backgroundScope){leaving+=it}
  val login=controller.login("a@example.com","password");advanceTimeBy(1001);runCurrent();login.join()
  assertEquals("user",controller.state.value.account?.id)
  assertEquals(listOf(false),leaving)
  val switch=controller.login("b@example.com","password");advanceTimeBy(1001);runCurrent();switch.join()
  assertEquals(listOf(false,true),leaving)
  controller.logout().join()
  assertEquals(listOf(false,true,true),leaving)
 }
}
