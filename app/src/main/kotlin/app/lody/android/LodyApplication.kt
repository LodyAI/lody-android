package app.lody.android

import android.app.Application
import androidx.lifecycle.ProcessLifecycleOwner
import app.lody.android.runtime.*
import app.lody.android.auth.*
import app.lody.android.catalog.CatalogRepository
import app.lody.android.catalog.AtomicCatalogStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import app.lody.android.cloud.NetworkAvailability

open class LodyApplication : Application() {
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** Last accepted settings-page reads (display only), per account/workspace; cleared on logout. */
    lateinit var settingsCache: app.lody.android.home.SettingsSnapshotStore
        private set
    lateinit var runtimeOwner: RuntimeOwner
        private set
    lateinit var account: AccountController
        private set
    lateinit var cloud: CatalogRepository
        private set
    lateinit var creation: app.lody.android.create.CreationService
    val sessionOutbox by lazy {
        app.lody.android.chat.SessionOutbox(
            this, applicationScope, cloud.state,
            turnQuota = { scope, sessionId ->
                runtimeOwner.use(scope) { (it.execute(RuntimeCommand.TurnQuota(sessionId)) as RuntimeResult.Sent).takeIf { sent -> sent.state == "not_sent" }?.reason }
            },
            upload = { scope, sessionId, items ->
                if (items.isEmpty()) emptyList() else attachments.upload(scope, sessionId, items)
            },
            send = { scope, request ->
                runtimeOwner.use(scope) { it.execute(RuntimeCommand.SendText(request)) as RuntimeResult.Sent }
            },
            create = { scope, request ->
                runtimeOwner.use(scope) { (it.execute(RuntimeCommand.CreateSession(request)) as RuntimeResult.Created).value }
            },
            retryPending = { scope, sessionId, inputId ->
                runtimeOwner.use(scope) {
                    (it.execute(RuntimeCommand.RetryPendingInput(sessionId, inputId)) as RuntimeResult.PendingInputRetried).state
                }
            },
        )
    }
    /** In-memory cache keeping active web and device previews alive across conversation switches; cleared on logout. */
    val previewCache by lazy { app.lody.android.chat.PreviewCache(applicationScope) }
    /** In-memory workspace prompt suggestions and per-session answered suppression; cleared on logout. */
    lateinit var promptSuggestions: app.lody.android.chat.PromptSuggestionsStore
        private set
    lateinit var pullRequests: app.lody.android.chat.PullRequestWriter
    lateinit var mergeStates: app.lody.android.chat.PullRequestMergeReader
    lateinit var branches: app.lody.android.chat.PullRequestBranches
    lateinit var pullRequestDetails: app.lody.android.chat.PullRequestDetailsReader
    lateinit var attachments: app.lody.android.chat.AttachmentUploader
        private set
    /** Reads agent images in conversations with the verified account. */
    lateinit var sessionImages: app.lody.android.chat.SessionImageReader
    lateinit var sessionFiles: app.lody.android.chat.SessionFileReader
        private set
    lateinit var members: WorkspaceMembers
        private set
    /** The Projects tab's "+": add a local folder or a GitHub repository. */
    lateinit var projectAdding: app.lody.android.home.ProjectAdding
        private set
    lateinit var notifications: app.lody.android.notifications.PushNotifications
        private set
    lateinit var telemetry: app.lody.android.cloud.MobileTelemetry
        private set
    /** Pending external or in-app conversation link waiting for auth/workspace/catalog readiness. */
    val pendingSessionLinks = MutableStateFlow<app.lody.android.home.SessionAppLink?>(null)
    /** The Schedules tab's reads and owner writes through the shared runtime. */
    lateinit var schedules: app.lody.android.schedules.ScheduleService
        private set
    /** Today daily outline notes service (plaintext workspaces only). */
    lateinit var today: app.lody.android.today.TodayService
        private set
    private lateinit var todaySnapshots: app.lody.android.today.TodaySnapshotStore
    private var prepared: Pair<RuntimeScope, ShortLivedGrant>? = null
    private lateinit var memberCache: app.lody.android.auth.WorkspaceMemberStore
    private val machineRequestTokens by lazy { app.lody.android.cloud.MachineRequestTokens() }
    private val workspaceBilling by lazy { app.lody.android.cloud.WorkspaceBilling() }
    protected open fun createRuntime(scope: RuntimeScope): CloudRuntime {
        val ready = prepared?.takeIf { it.first == scope }
        if (ready != null) {
            prepared = null
            return ReadOnlyCloudRuntime(this, scope, ready.second, GrantProvider { key ->
                try { account.grant(key, allowCached = false) }
                catch (error: AuthFailure) { throw app.lody.android.runtime.RuntimeException(RuntimeFault(error.code, if (error.code == "network_unavailable") RuntimeErrorCategory.NETWORK else RuntimeErrorCategory.AUTH)) }
            }, app.lody.android.runtime.MachineTokenProvider { key, operation, intent ->
                account.withVerifiedAccount(key) { credential -> machineRequestTokens.mint(credential, key, operation, intent) }
            }, app.lody.android.runtime.BillingProvider { key ->
                account.withVerifiedAccount(key) { credential -> workspaceBilling.entitlement(credential, key.workspaceId) }
            }, workspaceReadOnly = { key ->
                // The cached member list's own role; a role change applies from the next runtime start.
                memberCache.readMembers(key)?.firstOrNull { it.id == key.accountId }?.readOnly == true
            })
        }
        return createOfflineRuntime(scope)
    }
    protected open fun createOfflineRuntime(scope: RuntimeScope): CloudRuntime = WebViewRuntime(this, scope)
    protected open fun admitRuntime(scope: RuntimeScope) { account.requirePlaintext(scope) }
    override fun onCreate() {
        super.onCreate()
        app.lody.android.home.AvatarImages.initialize(this)
        runtimeOwner = RuntimeOwner(::createRuntime, Dispatchers.Main.immediate, ::admitRuntime)
        promptSuggestions = app.lody.android.chat.PromptSuggestionsStore(runtimeOwner, applicationScope)
        val cache = AtomicCatalogStore(this)
        memberCache = cache
        settingsCache = cache
        val scheduleCache = app.lody.android.schedules.ScheduleDisplayCache(cache)
        val branches = app.lody.android.create.GitHubBranches()
        creation = app.lody.android.create.CreateSessionRepository(runtimeOwner, cache) { scope, repo, page ->
            account.withVerifiedAccount(scope) { token -> branches.load(token, scope.workspaceId, repo, page) }
        }
        val writes = app.lody.android.chat.GitHubPullRequestWrites()
        pullRequests = app.lody.android.chat.PullRequestWriter { scope, repo, number, method ->
            account.withVerifiedAccount(scope) { credential ->
                if (method != null) writes.merge(credential, scope.workspaceId, repo, number, method)
                else writes.markReady(credential, scope.workspaceId, repo, number)
            }
        }
        mergeStates = app.lody.android.chat.PullRequestMergeReader { scope, repo, number ->
            account.withVerifiedAccount(scope) { credential -> writes.mergeState(credential, scope.workspaceId, repo, number) }
        }
        this.branches = object : app.lody.android.chat.PullRequestBranches {
            override suspend fun exists(scope: RuntimeScope, repository: String, number: Int) =
                account.withVerifiedAccount(scope) { credential -> writes.headBranchExists(credential, scope.workspaceId, repository, number) }
            override suspend fun delete(scope: RuntimeScope, repository: String, number: Int) =
                account.withVerifiedAccount(scope) { credential -> writes.deleteBranch(credential, scope.workspaceId, repository, number) }
        }
        pullRequestDetails = app.lody.android.chat.PullRequestDetailsReader { scope, repo, number ->
            account.withVerifiedAccount(scope) { credential -> writes.details(credential, scope.workspaceId, repo, number) }
        }
        val uploads = app.lody.android.chat.SessionAttachmentUploads(contentResolver)
        attachments = app.lody.android.chat.AttachmentUploader { scope, sessionId, items ->
            account.withVerifiedAccount(scope) { credential -> uploads.upload(credential.token, scope.workspaceId, sessionId, items) }
        }
        val imageReads = app.lody.android.chat.SessionImageHttp()
        sessionImages = app.lody.android.chat.SessionImageReader { scope, sessionId, image, width ->
            account.withVerifiedAccount(scope) { credential -> imageReads.read(credential.token, scope.workspaceId, image.storageSessionId ?: sessionId, image.id, width) }
        }
        val fileReads = app.lody.android.chat.SessionFileHttp()
        sessionFiles = app.lody.android.chat.SessionFileReader { scope, sessionId, file, directory ->
            account.withVerifiedAccount(scope) { credential -> fileReads.download(credential.token, scope.workspaceId, file.storageSessionId ?: sessionId, file, directory) }
        }
        account = AccountController(CloudAuthHttp(WorkspaceModePins(java.io.File(noBackupFilesDir, "workspace-modes" + BackendEnvironment.storageSuffix + ".json")), OkHttpAuthTransport()), KeystoreCredentialStore(this), applicationScope, cache) {
            if (::notifications.isInitialized) notifications.clear()
            if (::telemetry.isInitialized) telemetry.clear()
            pendingSessionLinks.value = null
            app.lody.android.chat.ComposerDrafts.clear(this)
            app.lody.android.chat.SessionAttachmentUploads.clearImports(this)
            app.lody.android.chat.ChatShareImageExporter.clearCache(this)
            app.lody.android.chat.LocalAttachmentImages.clear()
            sessionOutbox.clear()
            scheduleCache.invalidate()
            if (::todaySnapshots.isInitialized) applicationScope.launch { todaySnapshots.clear() }
            previewCache.clearAll()
            if (::promptSuggestions.isInitialized) promptSuggestions.clear()
            prepared = null
            cloud.disconnect()
        }
        account.onClearLocal = {
            runCatching { android.webkit.WebStorage.getInstance().deleteAllData() }
        }
        app.lody.android.chat.ChatShareImageExporter.pruneStaleCache(this)
        account.browserStore = BrowserAuthStore(KeystoreCredentialStore(this, "browser-auth"))
        account.grantCache = StreamsGrantCache(KeystoreCredentialStore(this, "streams-grant"))
        members = WorkspaceMembers(cache, account::members)
        projectAdding = app.lody.android.home.LiveProjectAdding(runtimeOwner, account, app.lody.android.chat.GitHubHttpClient())
        schedules = app.lody.android.schedules.RuntimeScheduleService(runtimeOwner, scheduleCache)
        todaySnapshots = app.lody.android.today.AtomicTodaySnapshotStore(this) { workspaceId ->
            account.state.value.account?.workspaces?.firstOrNull { it.id == workspaceId }?.contentMode == WorkspaceContentMode.PLAINTEXT
        }
        today = app.lody.android.today.RuntimeTodayService(runtimeOwner, account, todaySnapshots)
        cloud = CatalogRepository(account, runtimeOwner, applicationScope, cache) { scope, grant -> prepared = scope to grant }
        // Keep the copies a restored pending turn still needs; only unreferenced ones expire.
        app.lody.android.chat.SessionAttachmentUploads.pruneStaleImports(this, sessionOutbox.referencedImports())
        notifications = app.lody.android.notifications.PushNotifications(this, account, applicationScope)
        telemetry = app.lody.android.cloud.MobileTelemetry(this, account, applicationScope)
        ProcessLifecycleOwner.get().lifecycle.addObserver(notifications)
        ProcessLifecycleOwner.get().lifecycle.addObserver(telemetry)
        ProcessLifecycleOwner.get().lifecycle.addObserver(RuntimeLifecycle(runtimeOwner, applicationScope, NetworkAvailability(this).available) {
            ConnectionTrace.mark("network_validated")
            cloud.networkAvailable()
        })
    }
}
