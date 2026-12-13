package app.lody.android.catalog

import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import app.lody.android.auth.*
import app.lody.android.runtime.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CatalogStoreTest {
 private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
 private val account = Account("account", "Fixture", listOf(Workspace("w", "Work"), Workspace("other", "Other")))
 private val scope = RuntimeScope("account", "w")
 private val saved = SavedCatalog(CatalogSnapshot(99, listOf(CatalogProject("p", "m", "项目 🌙", "/fixture")), listOf(CatalogSession("s", "m", "p", "hello", "idle", false, true, "2026")), listOf("m")), 1234)
 @Test fun schedulesSurviveRestartAndArePrunedByWorkspaceAccountAndLogout() = runBlocking {
  val store = AtomicCatalogStore(context, "schedules-test")
  val value = ScheduleJson.list(org.json.JSONObject("""{"items":[{"scheduleId":"s","title":"Nightly","ownerId":"account","isOwner":true,"machineId":"m","machineSupported":true,"enabled":true,"rule":{"kind":"daily","hour":9,"minute":0},"state":{"group":"running","kind":"runsAt","at":123},"projectName":"Repo"}],"deviceTimeZone":"UTC","machineTimeZones":{"m":"Asia/Tokyo"},"ownedMachineIds":["m"]}"""))
  try {
   store.clear(); store.saveAccount(account); store.writeSchedules(scope, value)
   val reopened = AtomicCatalogStore(context, "schedules-test")
   assertEquals(value, reopened.readSchedules(scope))
   assertNull(reopened.readSchedules(RuntimeScope("account", "other")))
   assertNull(reopened.readSchedules(RuntimeScope("another", "w")))
   reopened.saveAccount(account.copy(workspaces = emptyList())); reopened.saveAccount(account)
   assertNull(reopened.readSchedules(scope))
   reopened.writeSchedules(scope, value); reopened.clear(); reopened.saveAccount(account)
   assertNull(reopened.readSchedules(scope))
   reopened.writeSchedules(scope, value)
   reopened.saveAccount(account.copy(id = "another")); reopened.saveAccount(account)
   assertNull(reopened.readSchedules(scope))
  } finally { store.clear() }
 }
 @Test fun membersPersistAcrossRestartAndArePrunedOnLostAccessOrLogout() = runBlocking {
  val store = AtomicCatalogStore(context, "members-test")
  val members = listOf(WorkspaceMember("other", "Alice", "https://example.com/avatar.png"))
  try {
   store.clear(); store.saveAccount(account); store.writeMembers(scope, members)
   val reopened = AtomicCatalogStore(context, "members-test")
   assertEquals(members, reopened.readMembers(scope))
   assertNull(reopened.readMembers(RuntimeScope("another", "w")))
   assertNull(reopened.readMembers(RuntimeScope("account", "other")))
   reopened.saveAccount(account.copy(workspaces = emptyList()))
   reopened.saveAccount(account)
   assertNull(reopened.readMembers(scope))
   reopened.writeMembers(scope, members); reopened.clear()
   assertNull(store.readMembers(scope))
  } finally { store.clear() }
 }
 @Test fun branchesRestoreSelectionAcrossInstancesWithoutCrossingWorkspace() = runBlocking {
  val store = AtomicCatalogStore(context, "branches-test")
  val page = app.lody.android.create.BranchPage(listOf("main", "feature"), "main")
  try {
   store.clear(); store.saveAccount(account)
   store.selectBranch(scope, "Owner/Repo", "feature") // A tap can race the first disk write.
   store.writeBranches(scope, "Owner/Repo", page)
   val reopened = AtomicCatalogStore(context, "branches-test")
   assertEquals("feature", reopened.readBranches(scope, "Owner/Repo")!!.selected)
   assertEquals(page, reopened.readBranches(scope, "Owner/Repo")!!.page)
   assertNull(reopened.readBranches(RuntimeScope("account", "other"), "Owner/Repo"))
   assertNull(reopened.readBranches(scope, "Other/Repo"))
   reopened.saveAccount(account.copy(workspaces = listOf(Workspace("other", "Other"))))
   reopened.saveAccount(account)
   assertNull(reopened.readBranches(scope, "Owner/Repo"))
   reopened.writeBranches(scope, "Owner/Repo", page); reopened.clear()
   assertNull(store.readBranches(scope, "Owner/Repo"))
  } finally { store.clear() }
 }
 @Test fun creationOptionsPersistAcrossInstancesAndRespectScopeAndLogout() = runBlocking {
  val store = AtomicCatalogStore(context, "options-test")
  val agent = CreationAgent("provider", "Assistant", "m", "acp", "codex")
  val capability = CreationCapability("m", "acp", "codex", listOf(CreationChoice("model", "Model")), listOf(CreationChoice("auto", "Auto")), mapOf("model" to listOf("high")), "provider")
  val options = CreationOptions(listOf(agent), listOf(capability))
  try {
   store.clear(); store.saveAccount(account); store.writeOptions(scope, null, options)
   val reopened = AtomicCatalogStore(context, "options-test")
   assertEquals(options, reopened.readOptions(scope, null))
   assertNull(reopened.readOptions(scope, "project"))
   assertNull(reopened.readOptions(RuntimeScope("account", "other"), null))
   assertNull(reopened.readOptions(RuntimeScope("other-account", "w"), null))
   reopened.saveAccount(account.copy(workspaces = listOf(Workspace("other", "Other"))))
   reopened.saveAccount(account)
   assertNull(reopened.readOptions(scope, null))
   reopened.writeOptions(scope, null, options)
   reopened.clear()
   assertNull(store.readOptions(scope, null))
  } finally { store.clear() }
 }
 @Test fun agentRolesPersistAcrossInstancesRejectEncryptedAndRespectLogout() = runBlocking {
  val store = AtomicCatalogStore(context, "roles-test")
  val roles = listOf(AgentRole("r1", "Reviewer", "🧪", 2, listOf(AgentRoleTarget("m", "provider", "configured", RoleRunConfig("model", "auto", mapOf("reasoning_effort" to "high"))))))
  try {
   store.clear(); store.saveAccount(account); store.writeRoles(scope, roles)
   val reopened = AtomicCatalogStore(context, "roles-test")
   assertEquals(roles, reopened.readRoles(scope))
   assertNull(reopened.readRoles(RuntimeScope("account", "other")))
   assertNull(reopened.readRoles(RuntimeScope("other-account", "w")))
   reopened.saveAccount(account.copy(workspaces = listOf(Workspace("w", "Encrypted", contentMode = WorkspaceContentMode.E2EE))))
   assertNull(reopened.readRoles(scope))
   reopened.saveAccount(account.copy(workspaces = listOf(Workspace("other", "Other"))))
   reopened.saveAccount(account)
   assertNull(reopened.readRoles(scope))
   reopened.writeRoles(scope, roles)
   reopened.clear()
   assertNull(store.readRoles(scope))
  } finally { store.clear() }
 }
 @Test fun atomicSnapshotRestoresContextAndIsolatesScopeAcrossInstances() = runBlocking {
  val store = AtomicCatalogStore(context, "cache-test")
  try {
   store.clear(); store.saveAccount(account); store.select(scope); store.write(scope, saved)
   val reopened = AtomicCatalogStore(context, "cache-test")
   assertEquals(AccountContext(account, "w"), reopened.readContext())
   assertEquals(saved, reopened.read(scope))
   assertNull(reopened.read(RuntimeScope("other-account", "w")))
   assertNull(reopened.read(RuntimeScope("account", "other")))
   // Revisions belong to a runtime generation: a new bootstrap may restart at 1.
   reopened.write(scope, saved.copy(snapshot = saved.snapshot.copy(revision = 1)))
   assertEquals(1L, reopened.read(scope)!!.snapshot.revision)
   reopened.saveAccount(account.copy(workspaces = listOf(Workspace("other", "Other"))))
   assertNull(reopened.read(scope)); assertNull(reopened.readContext()!!.workspaceId)
   reopened.clear(); assertNull(store.readContext()); assertNull(store.read(scope))
  } finally { store.clear() }
 }
 @Test fun largeCatalogRestoresAndChangesOnlyInsertedRowsInOneTransaction() = runBlocking {
  val store = AtomicCatalogStore(context, "catalog-rows")
  try {
   store.clear(); store.saveAccount(account)
   val title = "x".repeat(2048)
   val sessions = List(4500) { saved.snapshot.sessions.single().copy(id = "s$it", title = title) }
   val full = saved.copy(snapshot = saved.snapshot.copy(sessions = sessions))
   store.write(scope, full)
   val file = File(context.noBackupFilesDir, "catalog-rows" + app.lody.android.BackendEnvironment.storageSuffix)
    .listFiles()!!.single { it.extension == "sqlite" }
   assertTrue(file.length() > 8L * 1024 * 1024)
   val cold = AtomicCatalogStore(context, "catalog-rows")
   assertEquals(full, cold.read(scope))
   fun sql(statement: String) = SQLiteDatabase.openOrCreateDatabase(file, null).use { it.execSQL(statement) }
   sql("""CREATE TRIGGER preserve_copy BEFORE INSERT ON catalog WHEN NEW.value LIKE '%"id":"s1"%'
          BEGIN SELECT RAISE(ABORT, 'copy rewritten'); END""")
   sql("CREATE TRIGGER reject_index BEFORE INSERT ON catalog WHEN NEW.id = 0 BEGIN SELECT RAISE(ABORT, 'disk full'); END")
   val next = saved.copy(snapshot = saved.snapshot.copy(revision = 101, sessions = listOf(sessions[1], sessions[0].copy(title = "changed"))))
   assertTrue(runCatching { store.write(scope, next) }.isFailure)
   assertEquals(full, cold.read(scope))
   sql("DROP TRIGGER reject_index")
   store.write(scope, next)
   assertEquals(next, cold.read(scope))
   store.saveAccount(account.copy(workspaces = emptyList()))
   assertFalse(file.exists())
  } finally { store.clear() }
 }
 @Test fun corruptCacheIsDiscardedWithoutLosingAccount() = runBlocking {
  val store = AtomicCatalogStore(context, "cache-corrupt")
  try {
   store.clear();store.saveAccount(account);store.write(scope,saved)
   val file = File(context.noBackupFilesDir, "cache-corrupt" + app.lody.android.BackendEnvironment.storageSuffix)
    .listFiles()!!.single { it.extension == "sqlite" }
   file.writeText("invalid database")
   assertNull(store.read(scope));assertEquals(account,store.readContext()!!.account)
   store.write(scope,saved)
   assertEquals(saved,store.read(scope))
  } finally {store.clear()}
 }
}
