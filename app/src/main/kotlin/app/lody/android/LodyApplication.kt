package app.lody.android

import android.app.Application
import android.os.Build
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import app.lody.android.diagnostics.Diagnostics
import app.lody.android.diagnostics.DiagnosticsLiveSnapshot
import app.lody.android.auth.AccountController
import app.lody.android.auth.BrowserAuthStore
import app.lody.android.auth.CloudAuthHttp
import app.lody.android.auth.KeystoreCredentialStore
import app.lody.android.auth.OkHttpAuthTransport
import app.lody.android.auth.StreamsGrantCache
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceMemberStore
import app.lody.android.auth.WorkspaceMembers
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.catalog.AtomicCatalogStore
import app.lody.android.catalog.CatalogRepository
import app.lody.android.chat.ModeAwareSessionFileReader
import app.lody.android.chat.SessionAttachmentUploads
import app.lody.android.chat.SessionFileHttp
import app.lody.android.cloud.NetworkAvailability
import app.lody.android.e2ee.AndroidKeystoreKekCustody
import app.lody.android.e2ee.AndroidPasskeyBridge
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.ForegroundActivityTracker
import app.lody.android.runtime.BillingProvider
import app.lody.android.runtime.CloudRuntime
import app.lody.android.runtime.ConnectionTrace
import app.lody.android.runtime.GrantProvider
import app.lody.android.runtime.MachineTokenProvider
import app.lody.android.runtime.ReadOnlyCloudRuntime
import app.lody.android.runtime.RuntimeErrorCategory
import app.lody.android.runtime.RuntimeException
import app.lody.android.runtime.RuntimeFault
import app.lody.android.runtime.RuntimeLifecycle
import app.lody.android.runtime.RuntimeOwner
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.RuntimeCommand
import app.lody.android.runtime.ShortLivedGrant
import app.lody.android.runtime.WebViewRuntime
import app.lody.android.runtime.rust.RustCloudRuntime
import app.lody.android.runtime.rust.RustRuntimePreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

open class LodyApplication : Application(), coil3.SingletonImageLoader.Factory {
    @Volatile private var initializedImageLoader: coil3.ImageLoader? = null

    override fun newImageLoader(context: coil3.PlatformContext): coil3.ImageLoader =
        app.lody.android.images.createLodyImageLoader(
            context = context,
            account = account,
            workspaceModePins = if (::workspaceModePins.isInitialized) workspaceModePins else null,
            e2eeStore = if (::e2eeStore.isInitialized) e2eeStore else null,
            encryptedHttp = app.lody.android.e2ee.EncryptedAttachmentHttp(
                chunkCache = app.lody.android.chat.SessionVideoCache.encryptedChunkCache(this),
            ),
        ).also { initializedImageLoader = it }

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
    internal lateinit var workspaceModePins: WorkspaceModePins
    internal lateinit var cloudMachines: app.lody.android.cloud.CloudMachinesRepository
        private set
    internal lateinit var kekCustody: AndroidKeystoreKekCustody
        private set
    internal lateinit var passkeyBridge: AndroidPasskeyBridge
        private set
    internal lateinit var e2eeStore: E2eeSessionStore
        private set
    private val activityTracker = ForegroundActivityTracker()
    private var runtimeLifecycle: RuntimeLifecycle? = null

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
            inspectInput = { scope, command ->
                runtimeOwner.use(scope) { it.execute(command) as RuntimeResult.PendingInputRetried }
            },
        )
    }

    /** In-memory cache keeping active web and device previews alive across conversation switches; cleared on logout. */
    val previewCache by lazy { app.lody.android.chat.PreviewCache(applicationScope) }
    /** In-memory workspace prompt suggestions and per-session answered suppression; cleared on logout. */
    val promptSuggestions = app.lody.android.chat.PromptSuggestionsStore()
    lateinit var pullRequests: app.lody.android.chat.PullRequestWriter
    lateinit var mergeStates: app.lody.android.chat.PullRequestMergeReader
    lateinit var branches: app.lody.android.chat.PullRequestBranches
    lateinit var pullRequestDetails: app.lody.android.chat.PullRequestDetailsReader
    lateinit var attachments: app.lody.android.chat.AttachmentUploader
        private set
    lateinit var sessionFiles: app.lody.android.chat.SessionFileReader
        private set
    lateinit var members: WorkspaceMembers
        private set

    /** The Projects tab's "+": add a local folder or a GitHub repository. */
    lateinit var projectAdding: app.lody.android.home.ProjectAdding
        private set
    lateinit var notifications: app.lody.android.notifications.PushNotifications
        private set
    /** Notification subkeys of encrypted workspaces; empty until E2EE custody installs them. */
    val sealedNotificationKeys: app.lody.android.notifications.SealedNotificationKeys by lazy { app.lody.android.notifications.KeystoreSealedNotificationKeys(this) }
    internal lateinit var liveActivities: app.lody.android.notifications.ConversationLiveActivities
        private set
    lateinit var telemetry: app.lody.android.cloud.MobileTelemetry
        private set

    /** Pending external or in-app conversation link waiting for auth/workspace/catalog readiness. */
    val pendingSessionLinks = MutableStateFlow<app.lody.android.home.SessionAppLink?>(null)
    /** Pending system share (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`) waiting for auth and plaintext workspace readiness. */
    val pendingIncomingShare = MutableStateFlow<app.lody.android.home.IncomingShare?>(null)

    /** The Schedules tab's reads and owner writes through the shared runtime. */
    lateinit var schedules: app.lody.android.schedules.ScheduleService
        private set

    /** Today daily outline notes service (plaintext workspaces only). */
    lateinit var today: app.lody.android.today.TodayService
        private set
    private lateinit var todaySnapshots: app.lody.android.today.TodaySnapshotStore
    private var prepared: Pair<RuntimeScope, ShortLivedGrant>? = null
    private lateinit var memberCache: WorkspaceMemberStore
    private val machineRequestTokens by lazy { app.lody.android.cloud.MachineRequestTokens() }
    internal val convexCloud by lazy { app.lody.android.cloud.ConvexCloud() }
    internal val workspaceBilling by lazy { app.lody.android.cloud.WorkspaceBilling(convexCloud) }

    /**
     * Backend cutover (`D1`): uses [RustCloudRuntime] when native `liblody_mobile_uniffi` is
     * loaded and the Developer-mode Rust runtime switch is on, avoiding any startup offscreen
     * `NetworkRuntime.html` WebView. Otherwise, including builds without the `.so`, the WebView
     * runtime is used.
     */
    protected open fun useRustRuntime(): Boolean = RustRuntimePreferences.shouldUseRust(this)

    internal fun isEncryptedRuntimeAvailable(): Boolean = useRustRuntime()

    /**
     * The pinned Rust engine ignores the placement and would fork into an ordinary Tab; drop this
     * check when the pinned build carries `targetPlacement`.
     */
    internal fun createsSideChats(): Boolean = !useRustRuntime()

    protected open fun createRuntime(scope: RuntimeScope): CloudRuntime {
        if (useRustRuntime()) {
            return createRustRuntime(scope)
        }
        val ready = prepared?.takeIf { it.first == scope }
        if (ready != null) {
            prepared = null
            return ReadOnlyCloudRuntime(this, scope, ready.second, GrantProvider { key ->
                try { account.grant(key, allowCached = false) }
                catch (error: app.lody.android.auth.AuthFailure) {
                    throw RuntimeException(
                        RuntimeFault(error.code, if (error.code == "network_unavailable") RuntimeErrorCategory.NETWORK else RuntimeErrorCategory.AUTH),
                    )
                }
            }, MachineTokenProvider { key, operation, intent ->
                account.withVerifiedAccount(key) { credential -> machineRequestTokens.mint(credential, key, operation, intent) }
            }, BillingProvider { key ->
                account.withVerifiedAccount(key) { credential -> workspaceBilling.entitlement(credential, key.workspaceId) }
            }, workspaceReadOnly = { key ->
                // The cached member list's own role; a role change applies from the next runtime start.
                memberCache.readMembers(key)?.firstOrNull { it.id == key.accountId }?.readOnly == true
            })
        }
        return createOfflineRuntime(scope)
    }

    protected open fun createRustRuntime(scope: RuntimeScope): CloudRuntime = RustCloudRuntime(
        context = this,
        scope = scope,
        workspaceModePins = workspaceModePins,
        e2eeStore = e2eeStore,
        kekCustody = kekCustody,
        passkeyBridge = passkeyBridge,
        activityTracker = activityTracker,
        authTokenProvider = {
            account.authSnapshot()?.takeIf { it.accountId == scope.accountId }?.token
        },
        billing = BillingProvider { key ->
            account.withVerifiedWorkspace(key, requirePlaintext = false) { credential ->
                workspaceBilling.entitlement(credential, key.workspaceId)
            }
        },
        workspaceReadOnly = { key ->
            memberCache.readMembers(key)?.firstOrNull { it.id == key.accountId }?.readOnly == true
        },
        sealedNotificationKeys = sealedNotificationKeys,
    )

    // WebView runtime: used whenever the Rust runtime is not selected (switch off or no `.so`)
    // until 1.0 real-device Rust interoperability sign-off.
    protected open fun createOfflineRuntime(scope: RuntimeScope): CloudRuntime = WebViewRuntime(this, scope)

    protected open fun admitRuntime(scope: RuntimeScope) {
        if (useRustRuntime()) {
            account.requireRuntimeAllowed(scope)
        } else {
            account.requirePlaintext(scope)
        }
    }

    override fun onCreate() {
        super.onCreate()
        app.lody.android.runtime.rust.AndroidTls.attach(this)
        val backendName = if (useRustRuntime()) "rust" else "webview"
        Diagnostics.install(
            context = this,
            runtimeBackendProvider = { if (useRustRuntime()) "rust" else "webview" },
            snapshotProvider = { currentDiagnosticsSnapshot() },
        )
        Diagnostics.record(
            category = "app",
            event = "launch",
            fields = mapOf(
                "build" to BuildConfig.VERSION_CODE.toString(),
                "runtimeBackend" to backendName,
                "apiLevel" to Build.VERSION.SDK_INT.toString(),
            ),
        )
        registerActivityLifecycleCallbacks(activityTracker)
        workspaceModePins = WorkspaceModePins(
            java.io.File(noBackupFilesDir, "workspace-modes" + BackendEnvironment.storageSuffix + ".json"),
        )
        kekCustody = AndroidKeystoreKekCustody(this)
        passkeyBridge = AndroidPasskeyBridge()
        e2eeStore = E2eeSessionStore(workspaceModePins)

        runtimeOwner = RuntimeOwner(::createRuntime, Dispatchers.Main.immediate, ::admitRuntime)
        promptSuggestions.attach(runtimeOwner, applicationScope)
        val cache = AtomicCatalogStore(this)
        memberCache = cache
        settingsCache = cache
        val scheduleCache = app.lody.android.schedules.ScheduleDisplayCache(cache)
        val branches = app.lody.android.create.GitHubBranches()
        val projectVisibility by lazy { app.lody.android.home.LiveProjectVisibilityService(account) }
        creation = app.lody.android.create.CreateSessionRepository(
            runtimeOwner,
            cache,
            branchLoader = { scope, repo, page ->
                account.withVerifiedAccount(scope) { token -> branches.load(token, scope.workspaceId, repo, page) }
            },
            repositoryLoader = { scope ->
                account.withVerifiedAccount(scope) { token -> branches.repositories(token, scope.workspaceId) }
            },
            projectVisibilityLoader = { scope ->
                app.lody.android.create.CreateProjectVisibility.fromSnapshot(projectVisibility.list(scope))
            },
            cloudMachinesProvider = {
                if (::cloudMachines.isInitialized) cloudMachines else null
            },
        )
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
        pullRequestDetails = object : app.lody.android.chat.PullRequestDetailsReader {
            override suspend fun read(scope: RuntimeScope, repository: String, number: Int) =
                account.withVerifiedAccount(scope) { writes.details(it, scope.workspaceId, repository, number) }
            override suspend fun comments(scope: RuntimeScope, repository: String, number: Int) =
                account.withVerifiedAccount(scope) { writes.comments(it, scope.workspaceId, repository, number) }
        }
        val uploads = SessionAttachmentUploads(contentResolver)
        attachments = app.lody.android.chat.AttachmentUploader { scope, sessionId, items ->
            val mode = workspaceModePins.mode(scope.workspaceId)
            uploads.uploadForWorkspace(
                mode = mode,
                workspace = scope.workspaceId,
                session = sessionId,
                items = items,
                plaintextTokenProvider = {
                    account.withVerifiedAccount(scope) { credential -> credential.token }
                },
                e2eeReady = { e2eeStore.isReady(scope.workspaceId) },
                pins = workspaceModePins,
                attachmentTokenProvider = { forceRefresh ->
                    e2eeStore.resolveAttachmentToken(scope.workspaceId, forceRefresh = forceRefresh)
                },
            )
        }
        sessionFiles = ModeAwareSessionFileReader(
            context = this,
            workspaceMode = workspaceModePins::mode,
            pins = workspaceModePins,
            e2eeReady = { wsId -> e2eeStore.isReady(wsId) },
            attachmentTokenProvider = { wsId, forceRefresh ->
                e2eeStore.resolveAttachmentToken(wsId, forceRefresh = forceRefresh)
            },
            plaintextTokenProvider = { scope ->
                account.withVerifiedAccount(scope) { credential -> credential.token }
            },
            plaintextHttp = SessionFileHttp(),
            encryptedHttp = app.lody.android.e2ee.EncryptedAttachmentHttp(
                chunkCache = app.lody.android.chat.SessionVideoCache.encryptedChunkCache(this),
            ),
            authSnapshotProvider = { account.authSnapshot() },
        )
        val credentialStore = KeystoreCredentialStore(this)
        val authApi = CloudAuthHttp(workspaceModePins, { getString(R.string.auth_unnamed_account) }, OkHttpAuthTransport())
        account = AccountController(authApi, credentialStore, applicationScope, cache) { leavingSignedInAccount ->
            // D3=3A: lock E2EE runtime on logout / account switch / expired auth; NEVER delete KEK or WorkspaceModePins.
            try { e2eeStore.lockAll("account_changed") } catch (c: CancellationException) { throw c } catch (_: Exception) {}
            try { runtimeOwner.lockE2ee(null, "account_changed") } catch (c: CancellationException) { throw c } catch (_: Exception) {}
            // An invite opened while signed out must survive sign-in; leaving an account drops it.
            e2eeStore.clearAll(preservePendingInvite = !leavingSignedInAccount)
            if (::notifications.isInitialized) notifications.clear()
            sealedNotificationKeys.clear()
            if (::liveActivities.isInitialized) liveActivities.clear()
            if (::telemetry.isInitialized) telemetry.clear()
            pendingSessionLinks.value = null
            pendingIncomingShare.value = null
            app.lody.android.chat.ComposerDrafts.clear(this)
            SessionAttachmentUploads.clearImports(this)
            applicationScope.launch(Dispatchers.IO) { app.lody.android.chat.SessionFiles.clearCache(this@LodyApplication) }
            app.lody.android.images.LocalVideoDurationCache.clear()
            app.lody.android.chat.ChatShareImageExporter.clearCache(this)
            initializedImageLoader?.memoryCache?.clear()
            app.lody.android.home.AIUsageState.clearCache()
            sessionOutbox.clear()
            if (::cloudMachines.isInitialized) cloudMachines.reset()
            scheduleCache.invalidate()
            if (::todaySnapshots.isInitialized) applicationScope.launch { todaySnapshots.clear() }
            previewCache.clearAll()
            promptSuggestions.clear()
            prepared = null
            cloud.disconnect()
        }
        e2eeStore.onHardLockRequested = { workspaceId, reason ->
            initializedImageLoader?.memoryCache?.clear()
            app.lody.android.images.LocalVideoDurationCache.clear()
            applicationScope.launch(Dispatchers.IO) { app.lody.android.chat.SessionFiles.clearCache(this@LodyApplication) }
            runtimeOwner.lockE2ee(workspaceId, reason)
        }
        account.onEncryptedMembershipMissing = { id ->
            try {
                workspaceModePins.genesisHash(id)?.let { sealedNotificationKeys.remove(it) }
            } finally {
                initializedImageLoader?.memoryCache?.clear()
                app.lody.android.images.LocalVideoDurationCache.clear()
                applicationScope.launch(Dispatchers.IO) { app.lody.android.chat.SessionFiles.clearCache(this@LodyApplication) }
                e2eeStore.lockWorkspace(id, "membership_unconfirmed")
            }
        }
        account.onClearLocal = {
            applicationScope.launch(Dispatchers.IO) { app.lody.android.chat.SessionFiles.clearCache(this@LodyApplication) }
            try {
                app.lody.android.images.clearLodyImageCaches(this)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
            runCatching { android.webkit.WebStorage.getInstance().deleteAllData() }
        }
        account.onWorkspaceModeDegraded = {
            if (::cloudMachines.isInitialized) cloudMachines.handleWorkspaceModeChanged()
            if (::liveActivities.isInitialized) liveActivities.onWorkspaceModeDegraded()
            initializedImageLoader?.memoryCache?.clear()
            applicationScope.launch(Dispatchers.IO) { app.lody.android.chat.SessionFiles.clearCache(this@LodyApplication) }
            app.lody.android.images.clearLodyImageCaches(this)
        }
        app.lody.android.chat.ChatShareImageExporter.pruneStaleCache(this)
        account.browserStore = BrowserAuthStore(KeystoreCredentialStore(this, "browser-auth"))
        account.grantCache = StreamsGrantCache(KeystoreCredentialStore(this, "streams-grant"))
        members = app.lody.android.auth.WorkspaceMembers(cache, account::members)
        projectAdding = app.lody.android.home.LiveProjectAdding(
            runtimeOwner,
            account,
            app.lody.android.chat.GitHubHttpClient(),
            applicationScope,
            cloudMachinesProvider = { if (::cloudMachines.isInitialized) cloudMachines else null },
        )
        schedules = app.lody.android.schedules.RuntimeScheduleService(runtimeOwner, scheduleCache)
        todaySnapshots = app.lody.android.today.AtomicTodaySnapshotStore(this) { workspaceId ->
            workspaceModePins.allowsPlaintextOnlyFeature(workspaceId) &&
                account.state.value.account?.workspaces?.firstOrNull { it.id == workspaceId }?.contentMode == WorkspaceContentMode.PLAINTEXT
        }
        today = app.lody.android.today.RuntimeTodayService(runtimeOwner, account, todaySnapshots)
        cloud = CatalogRepository(
            account = account,
            owner = runtimeOwner,
            tasks = applicationScope,
            store = cache,
            allowEncryptedRuntime = { useRustRuntime() },
        ) { scope, grant -> prepared = scope to grant }
        val processState = ProcessLifecycleOwner.get().lifecycle.currentStateFlow
        account.watchWorkspaces(processState.map { it.isAtLeast(Lifecycle.State.STARTED) }, authApi::membershipChanges)
        cloudMachines = app.lody.android.cloud.CloudMachinesRepository(
            account = account,
            convex = convexCloud,
            workspaceModePins = workspaceModePins,
            scope = applicationScope,
        ).also { repo ->
            repo.start(runtimeOwner, cloud.state, ProcessLifecycleOwner.get())
            sessionOutbox.onExplicitMachineSend = repo::ensureAwakeForExplicitAction
        }
        // Keep the copies a restored pending turn still needs; only unreferenced ones expire.
        SessionAttachmentUploads.pruneStaleImports(this, sessionOutbox.referencedImports())
        notifications = app.lody.android.notifications.PushNotifications(this, account, applicationScope)
        liveActivities = app.lody.android.notifications.ConversationLiveActivities(
            storage = app.lody.android.notifications.SharedPrefsLiveActivityStorage(this),
            presenter = app.lody.android.notifications.SystemLiveActivityPresenter(this),
            isPreferenceEnabled = { app.lody.android.home.AppPreferences.liveActivitiesEnabled(this) },
            isDirectPushActive = { notifications.canDisplayDirect() },
            workspaceModePin = { id -> workspaceModePins.mode(id) },
            readStoredAccountContext = { cache.readContext() },
            readStoredCredential = { credentialStore.read() },
            authState = account.state,
            catalogState = cloud.state,
            scope = applicationScope,
        )
        notifications.onProviderConfirmed = { direct -> liveActivities.onConfirmedProviderChanged(direct) }
        liveActivities.startObserving()
        telemetry = app.lody.android.cloud.MobileTelemetry(this, account, applicationScope)
        val lifecycle = RuntimeLifecycle(
            owner = runtimeOwner,
            tasks = applicationScope,
            networks = NetworkAvailability(this).available,
        ) {
            ConnectionTrace.mark("network_validated")
            cloud.networkAvailable()
        }
        runtimeLifecycle = lifecycle
        ProcessLifecycleOwner.get().lifecycle.addObserver(notifications)
        ProcessLifecycleOwner.get().lifecycle.addObserver(liveActivities)
        ProcessLifecycleOwner.get().lifecycle.addObserver(telemetry)
        ProcessLifecycleOwner.get().lifecycle.addObserver(lifecycle)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Diagnostics.record("app", "trim_memory", mapOf("trimLevel" to level.toString()))
        runtimeLifecycle?.onTrimMemory(level)
    }

    private fun currentDiagnosticsSnapshot(): DiagnosticsLiveSnapshot {
        val catalog = if (::cloud.isInitialized) cloud.state.value else null
        val owned = if (::runtimeOwner.isInitialized) runtimeOwner.state.value else null
        val auth = if (::account.isInitialized) account.state.value else null
        val workspaceMode = catalog?.workspace?.contentMode?.name?.lowercase()
        return DiagnosticsLiveSnapshot(
            runtimeBackend = if (useRustRuntime()) "rust" else "webview",
            catalogPhase = catalog?.phase?.name?.lowercase() ?: "disconnected",
            catalogFailure = catalog?.failure,
            cached = catalog?.cached ?: false,
            streams = catalog?.streams ?: 0,
            sessions = catalog?.sessions ?: 0,
            projects = catalog?.projects ?: 0,
            syncedAt = catalog?.syncedAt,
            runtimePhase = owned?.status?.phase?.name?.lowercase(),
            runtimeGeneration = owned?.status?.generation ?: 0L,
            automaticRestarts = owned?.status?.automaticRestarts ?: 0,
            recoveryReason = owned?.status?.recoveryReason,
            runtimeFailure = owned?.status?.failure,
            runtimeActive = owned?.active ?: false,
            workspaceMode = workspaceMode,
            authVerified = auth?.verified ?: false,
        )
    }
}
