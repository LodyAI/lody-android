package app.lody.android.home

import app.lody.android.auth.WorkspaceContentMode

import app.lody.android.BackendEnvironment
import app.lody.android.BuildConfig

import app.lody.android.auth.WorkspaceMember

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.delay
import app.lody.android.schedules.ScheduleEditorOverlay
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import app.lody.android.chat.TabBrowsing
import app.lody.android.runtime.StatusClock
import app.lody.android.chat.ChatRepository
import app.lody.android.chat.ChatScreen
import app.lody.android.create.CreateSessionScreen
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.StatusViewScope
import app.lody.android.runtime.rust.RustRuntimePreferences
import app.lody.android.runtime.rust.UniFfiMobileClientFactory
import app.lody.android.schedules.ScheduleEditorScreen
import app.lody.android.schedules.rememberSchedulesState
import app.lody.android.today.TodayE2eeLockScreen
import app.lody.android.today.TodayTabHost
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.lody.android.LodyApplication
import app.lody.android.R
import app.lody.android.auth.NativeSignInScreen
import app.lody.android.auth.AuthState
import app.lody.android.catalog.CatalogState
import app.lody.android.catalog.ConnectionPhase
import app.lody.android.designsystem.LodyTheme
import app.lody.android.firstrun.FirstRunCatalog
import app.lody.android.firstrun.FirstRunConnectFlow
import app.lody.android.firstrun.FirstRunConnectScreen
import app.lody.android.firstrun.FirstRunEmptyChats
import app.lody.android.firstrun.FirstRunSyncScreen
import app.lody.android.firstrun.FirstRunWorkspaceScreen
import app.lody.android.notifications.NotificationOfferHost
import app.lody.android.e2ee.E2eePendingInvite
import app.lody.android.e2ee.E2eeWorkspaceState
import app.lody.android.e2ee.E2eeWorkspaceStateKind
import app.lody.android.e2ee.gate.E2eeGateStateView
import app.lody.android.e2ee.join.E2eeCheckpointReplaceScreen
import app.lody.android.e2ee.join.E2eeInviteJoinScreen
import app.lody.android.e2ee.join.E2eeInviteLinks
import app.lody.android.e2ee.pairing.E2eePairingLinks
import app.lody.android.e2ee.pairing.E2eePairingRole
import app.lody.android.e2ee.pairing.E2eePairingScreen
import app.lody.android.today.TodayDateHelper
import app.lody.android.today.TodayDeepLink
import app.lody.android.today.TodayExternalTarget
import app.lody.android.today.appendSessionToLocalToday
import app.lody.android.prs.LivePullRequestsOverviewBackend
import app.lody.android.prs.PrCreateTarget
import app.lody.android.prs.PullRequestsOverviewScreen
import app.lody.android.prs.rememberPullRequestsOverviewState

/** Long enough to read that the computer connected before New Session replaces the page. */
private const val CONNECTED_NOTICE_MILLIS = 800L
/** How long a slow first sync may keep a new sign-in from Chats. */
private const val FIRST_SYNC_WAIT_MILLIS = 3_000L

/** Launcher: sign-in when there is no account, otherwise the Home chat list. Reads app-owned state only. */
class HomeActivity : ComponentActivity() {
    private var pushIntent by mutableStateOf<Intent?>(null)
    private val notificationPermission = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {
        (application as LodyApplication).notifications.refresh()
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        ingestIncomingLinkIntent(intent)
        ingestIncomingShareIntent(intent)
        pushIntent = intent
    }

    private fun ingestIncomingShareIntent(incoming: Intent?) {
        if (!IncomingShares.isShareIntent(incoming) || incoming == null) return
        val parsed = IncomingShares.parse(incoming)
        IncomingShares.clear(incoming)
        if (parsed != null) {
            (application as LodyApplication).pendingIncomingShare.value = parsed
        }
    }

    private fun ingestIncomingLinkIntent(incoming: Intent?) {
        if (incoming?.action != Intent.ACTION_VIEW) return
        val raw = incoming.dataString ?: return
        val e2eeStore = (application as LodyApplication).e2eeStore

        E2eeInviteLinks.parse(raw)?.let { invite ->
            // Never substitute the link's slug for a workspace id; resolve it against known workspaces only.
            val knownWorkspaces = (application as LodyApplication).account.state.value.account?.workspaces.orEmpty()
            // Keeps web's `#e2ee=` member offer and the full HTTPS link for the web handoff.
            e2eeStore.receivePendingInvite(invite.toPendingInvite(knownWorkspaces))
            incoming.data = null
            return
        }

        E2eePairingLinks.parseDeepLink(raw)?.let { pairing ->
            e2eeStore.receivePendingPairing(pairing.code)
            incoming.data = null
            return
        }

        val parsed = SessionAppLinks.parse(raw)
        if (parsed != null) {
            (application as LodyApplication).pendingSessionLinks.value = parsed
            incoming.data = null
        } else if (TodayDateHelper.parseDeepLink(raw) == null && SessionAppLinks.isWebFallbackCandidate(raw)) {
            incoming.data = null
            openInExternalBrowser(raw)
        }
    }

    private fun openInExternalBrowser(url: String) {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
        val openedCustomTab = runCatching {
            CustomTabsIntent.Builder().build().launchUrl(this, uri)
            true
        }.getOrDefault(false)
        if (openedCustomTab) return
        // Avoid re-entering Lody's verified App Link filter by selecting a non-self browser package.
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://lody.ai"))
        val browserPackage = packageManager.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY)
            .firstOrNull { it.activityInfo?.packageName != null && it.activityInfo.packageName != packageName }
            ?.activityInfo?.packageName
        if (browserPackage != null) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(browserPackage)) }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Some systems (ColorOS) send no back progress until the window attributes are set once more.
        window.attributes = window.attributes
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            ingestIncomingLinkIntent(intent)
            ingestIncomingShareIntent(intent)
        }
        pushIntent = intent
        val app = application as LodyApplication
        app.account.restoreIfUninitialized()
        setContent {
            LodyTheme {
                val account by app.account.state.collectAsState()
                val remoteCatalog by app.cloud.state.collectAsState()
                val outbox by app.sessionOutbox.state.collectAsState()
                val activeScope = account.account?.id?.let { userId -> remoteCatalog.workspace?.id?.let { RuntimeScope(userId, it) } }
                var members by remember(activeScope) { mutableStateOf(emptyMap<String, WorkspaceMember>()) }
                LaunchedEffect(activeScope) {
                    activeScope?.let { scope -> app.members.observe(scope).collect { members = it } }
                }
                val browsing = remember {
                    val prefs = getSharedPreferences("tab-browsing-v1" + BackendEnvironment.storageSuffix, MODE_PRIVATE)
                    TabBrowsing({ prefs.getString(it, null) }) { key, value -> prefs.edit().putString(key, value).apply() }
                }
                val browsingRevision by browsing.revision.collectAsState()
                var resumed by remember { mutableStateOf(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) }
                DisposableEffect(Unit) {
                    val observer = androidx.lifecycle.LifecycleEventObserver { _, _ ->
                        resumed = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
                    }
                    lifecycle.addObserver(observer)
                    onDispose { lifecycle.removeObserver(observer) }
                }
                // Once the catalog carries a created session, stop projecting its optimistic row:
                // otherwise a deleted session would reappear from the persisted outbox record.
                val catalogSessionIds = remember(remoteCatalog.snapshot) {
                    remoteCatalog.snapshot?.sessions?.mapTo(mutableSetOf()) { it.id }
                }
                LaunchedEffect(activeScope, catalogSessionIds) {
                    val scope = activeScope ?: return@LaunchedEffect
                    if (catalogSessionIds != null) app.sessionOutbox.cataloged(scope, catalogSessionIds)
                }
                val pending = outbox.values.filter { it.scope == activeScope && !it.cataloged }.mapNotNull { it.optimisticSession }
                val catalog = remember(remoteCatalog, pending, activeScope, browsingRevision) {
                    remoteCatalog.copy(snapshot = remoteCatalog.snapshot?.let { snapshot ->
                        val rows = snapshot.sessions + pending.filter { local -> snapshot.sessions.none { it.id == local.id } }
                        snapshot.copy(sessions = rows.map { session -> activeScope?.let { browsing.viewed(it, session) } ?: session })
                    })
                }
                val user = account.account
                val pushClick by app.notifications.click.collectAsState()
                var pushClickRouting by remember { mutableStateOf<Pair<Any, PushClickWorkspaceRouting.Progress>?>(null) }
                val pendingSessionLink by app.pendingSessionLinks.collectAsState()
                val e2eeStates by app.e2eeStore.states.collectAsState()
                val pendingInvite by app.e2eeStore.pendingInvite.collectAsState()
                val pendingPairing by app.e2eeStore.pendingPairing.collectAsState()
                val pendingIncomingShare by app.pendingIncomingShare.collectAsState()
                val activityScope = rememberCoroutineScope()
                val routeSnackbar = remember { SnackbarHostState() }
                val editLabel = stringResource(R.string.settings_agent_edit)
                var pendingTodayDeepLink by remember { mutableStateOf<TodayDeepLink?>(null) }
                var externalTodayTarget by remember { mutableStateOf<TodayExternalTarget?>(null) }
                // Held strictly in-memory (`remember`, never `rememberSaveable`) so `#s=` and pairing codes never touch SavedStateHandle.
                var activeE2eeFlow by remember(user?.id) { mutableStateOf<E2eeFlowDestination?>(null) }
                LaunchedEffect(pendingInvite, account.verified, user?.id) {
                    if (!account.verified || user == null) return@LaunchedEffect
                    if (pendingInvite == null) return@LaunchedEffect
                    val invite = app.e2eeStore.consumePendingInvite() ?: return@LaunchedEffect
                    activeE2eeFlow = E2eeFlowDestination.InviteJoin(
                        invite = invite,
                        workspaceLabel = null,
                        inviterHint = null,
                    )
                }
                LaunchedEffect(pendingPairing, account.verified, user?.id, catalog.workspace?.id) {
                    if (!account.verified || user == null) return@LaunchedEffect
                    if (pendingPairing == null) return@LaunchedEffect
                    val pairing = app.e2eeStore.consumePendingPairing() ?: return@LaunchedEffect
                    val targetWsId = catalog.workspace?.id
                        ?: user.workspaces.firstOrNull { it.contentMode == WorkspaceContentMode.E2EE }?.id
                        ?: user.workspaces.firstOrNull()?.id.orEmpty()
                    activeE2eeFlow = E2eeFlowDestination.Pairing(
                        workspaceId = targetWsId,
                        role = E2eePairingRole.Approver,
                        prefilledCode = pairing.code,
                    )
                }
                fun showIncomingShareFailure(failure: IncomingShareFailure) {
                    val message = when (failure) {
                        IncomingShareFailure.NO_WORKSPACE -> getString(R.string.home_no_workspaces)
                        IncomingShareFailure.ENCRYPTED_WORKSPACE -> getString(R.string.workspace_e2ee_unsupported)
                        IncomingShareFailure.WORKSPACE_UNCONFIRMED -> getString(R.string.workspace_mode_unconfirmed)
                        IncomingShareFailure.READ_ONLY_WORKSPACE -> getString(R.string.share_read_only_workspace)
                        IncomingShareFailure.UNREADABLE -> getString(R.string.chat_attach_unreadable)
                    }
                    activityScope.launch {
                        routeSnackbar.currentSnackbarData?.dismiss()
                        routeSnackbar.showSnackbar(message = message, duration = SnackbarDuration.Long)
                    }
                }
                fun showSessionRouteFailure(failure: SessionRouteFailure, fallbackUrl: String?) {
                    val message = when (failure) {
                        SessionRouteFailure.ENCRYPTED_WORKSPACE -> getString(R.string.workspace_e2ee_unsupported)
                        SessionRouteFailure.NO_WORKSPACE -> getString(R.string.session_link_no_workspace)
                        SessionRouteFailure.SESSION_MISSING -> getString(R.string.session_link_unavailable)
                    }
                    val actionLabel = if (fallbackUrl != null) getString(R.string.preview_open_browser) else null
                    activityScope.launch {
                        routeSnackbar.currentSnackbarData?.dismiss()
                        val result = routeSnackbar.showSnackbar(
                            message = message,
                            actionLabel = actionLabel,
                            duration = if (actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short,
                        )
                        if (result == SnackbarResult.ActionPerformed && fallbackUrl != null) {
                            openInExternalBrowser(fallbackUrl)
                        }
                    }
                }
                LaunchedEffect(account.verified, pushIntent) {
                    if (account.verified) {
                        pushIntent?.let { incoming ->
                            incoming.dataString?.let { TodayDateHelper.parseDeepLink(it) }?.let { link ->
                                pendingTodayDeepLink = link
                                incoming.data = null
                            }
                            app.notifications.acceptClick(incoming.getStringExtra("route"), incoming.getStringExtra("recipientUserId"))
                            incoming.removeExtra("route"); incoming.removeExtra("recipientUserId")
                        }
                        pushIntent = null
                    }
                }
                var selectedId by rememberSaveable(user?.id, catalog.workspace?.id) { mutableStateOf<String?>(null) }
                var selectedTitle by rememberSaveable(user?.id, catalog.workspace?.id) { mutableStateOf("") }
                var homeTab by rememberSaveable(user?.id, catalog.workspace?.id) { mutableStateOf(HomeTab.Chats) }
                var prCreateSeed by remember(user?.id, catalog.workspace?.id) { mutableStateOf<Pair<PrCreateTarget, String>?>(null) }
                var compactSettingsPage by rememberSaveable(user?.id, catalog.workspace?.id) { mutableStateOf(SettingsPage.Root) }
                var activeModal by rememberSaveable(user?.id, catalog.workspace?.id, stateSaver = RegularModal.NullableSaver) {
                    mutableStateOf<RegularModal?>(null)
                }
                var sharedDraft by remember(user?.id, catalog.workspace?.id) { mutableStateOf<IncomingShare?>(null) }
                val connectFlow = remember {
                    val prefs = getSharedPreferences("first-run-v1" + BackendEnvironment.storageSuffix, MODE_PRIVATE)
                    FirstRunConnectFlow({ prefs.getBoolean("later/$it", false) }) { prefs.edit().putBoolean("later/$it", true).apply() }
                }
                // Naming stays up from the tap until the new workspace is selected, so Chats never shows in between.
                var creatingFirstWorkspace by remember(user?.id) { mutableStateOf(false) }
                var firstWorkspaceId by remember(user?.id) { mutableStateOf<String?>(null) }
                LaunchedEffect(firstWorkspaceId, catalog.workspace) {
                    val selected = catalog.workspace
                    if (user == null || firstWorkspaceId == null || selected == null) return@LaunchedEffect
                    if (selected.id == firstWorkspaceId && selected.contentMode == WorkspaceContentMode.PLAINTEXT) connectFlow.created("${user.id}/${selected.id}")
                    firstWorkspaceId = null
                    creatingFirstWorkspace = false
                }
                // Only a new sign-in starts verified without a list; a relaunch shows the cached account first.
                var awaitingFirstSync by remember(user?.id) { mutableStateOf(account.verified && catalog.snapshot == null) }
                LaunchedEffect(user?.id) {
                    delay(FIRST_SYNC_WAIT_MILLIS)
                    awaitingFirstSync = false
                }
                // The computer that just finished first run, for the New Session page it opens.
                var firstMachineId by rememberSaveable(user?.id, catalog.workspace?.id) { mutableStateOf<String?>(null) }
                LaunchedEffect(activeModal) { if (activeModal != RegularModal.CreateSession) firstMachineId = null }
                NotificationOfferHost(
                    sends = app.sessionOutbox.userSends,
                    uncovered = resumed && activeModal == null && activeE2eeFlow == null && !connectFlow.pageOpen,
                    onRequest = { notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS) },
                )
                val windowMetrics = rememberLodyWindowMetrics(this@HomeActivity)
                val layout = windowMetrics.layout
                val regularLayout = layout as? LodyHomeLayout.Regular
                val inspectorController = remember { LodyInspectorController() }
                val activeInspectorController = inspectorController.takeIf {
                    layout.showsInspectorColumn && selectedId != null
                }
                var wideSidebarShown by rememberSaveable { mutableStateOf(true) }
                var overlaySidebarOpen by remember { mutableStateOf(false) }
                var todayPinned by remember { mutableStateOf(TodayPinnedPreferences.loadPinned(this@HomeActivity)) }
                var todayPinnedWidthDp by remember { mutableFloatStateOf(TodayPinnedPreferences.loadWidthDp(this@HomeActivity)) }

                val columnPlan = regularLayout?.let {
                    RegularColumnPlan.resolve(
                        layout = it,
                        windowWidthDp = windowMetrics.widthDp,
                        panelOpen = inspectorController.panelOpen,
                        wideSidebarShown = wideSidebarShown,
                        overlaySidebarOpen = overlaySidebarOpen,
                    )
                }
                val pinnedTodayState = if (columnPlan != null) {
                    PinnedTodayLayout.resolve(
                        layout = layout,
                        detailWidthDp = columnPlan.detailWidthDp,
                        panelOpen = inspectorController.panelOpen,
                        pinned = todayPinned,
                        preferredWidthDp = todayPinnedWidthDp,
                    )
                } else {
                    PinnedTodayState.Unavailable
                }
                val todayShowingPinnedColumn = pinnedTodayState is PinnedTodayState.Shown

                // Computes synchronously whether closing the Inspector restores a fitting pinned
                // Today column, so Today jumps keep the active conversation open whenever pinned
                // Today fits (and never leave the user on an empty placeholder when it cannot).
                fun wouldShowPinnedTodayAfterClosingInspector(): Boolean {
                    val reg = regularLayout ?: return false
                    if (!todayPinned) return false
                    val planWithoutInspector = RegularColumnPlan.resolve(
                        layout = reg,
                        windowWidthDp = windowMetrics.widthDp,
                        panelOpen = false,
                        wideSidebarShown = wideSidebarShown,
                        overlaySidebarOpen = false,
                    )
                    return PinnedTodayLayout.resolve(
                        layout = reg,
                        detailWidthDp = planWithoutInspector.detailWidthDp,
                        panelOpen = false,
                        pinned = true,
                        preferredWidthDp = todayPinnedWidthDp,
                    ) is PinnedTodayState.Shown
                }

                var previousLayout by remember { mutableStateOf(layout) }
                LaunchedEffect(layout) {
                    val prev = previousLayout
                    previousLayout = layout
                    overlaySidebarOpen = false
                    if (layout is LodyHomeLayout.Regular && prev !is LodyHomeLayout.Regular) {
                        if (homeTab == HomeTab.Settings) {
                            homeTab = HomeTab.Chats
                            activeModal = RegularModal.Settings(compactSettingsPage)
                            compactSettingsPage = SettingsPage.Root
                        }
                        if (selectedId != null && homeTab != HomeTab.Bots) {
                            homeTab = HomeTab.Chats
                        } else if (homeTab == HomeTab.Today) {
                            val nextPlan = RegularColumnPlan.resolve(
                                layout = layout,
                                windowWidthDp = windowMetrics.widthDp,
                                panelOpen = inspectorController.panelOpen,
                                wideSidebarShown = wideSidebarShown,
                                overlaySidebarOpen = false,
                            )
                            val nextPinned = PinnedTodayLayout.resolve(
                                layout = layout,
                                detailWidthDp = nextPlan.detailWidthDp,
                                panelOpen = inspectorController.panelOpen,
                                pinned = todayPinned,
                                preferredWidthDp = todayPinnedWidthDp,
                            )
                            if (nextPinned is PinnedTodayState.Shown) {
                                homeTab = HomeTab.Chats
                            }
                        }
                    } else if (layout !is LodyHomeLayout.Regular && prev is LodyHomeLayout.Regular) {
                        when (val modal = activeModal) {
                            is RegularModal.Settings -> {
                                activeModal = null
                                homeTab = HomeTab.Settings
                                compactSettingsPage = modal.page
                            }
                            is RegularModal.ScheduleEditor -> activeModal = null
                            RegularModal.CreateSession, RegularModal.CreateWorkspace, null -> Unit
                        }
                    }
                }
                LaunchedEffect(todayShowingPinnedColumn, homeTab) {
                    if (todayShowingPinnedColumn && homeTab == HomeTab.Today) {
                        homeTab = HomeTab.Chats
                    }
                }
                LaunchedEffect(activeScope) {
                    inspectorController.closeAll()
                    overlaySidebarOpen = false
                    prCreateSeed = null
                }
                fun openConversation(id: String, title: String = "", fromBots: Boolean = false) {
                    if (selectedId != id) inspectorController.closeAll()
                    selectedId = id
                    selectedTitle = title
                    sharedDraft = null
                    prCreateSeed = null
                    activeModal = null
                    overlaySidebarOpen = false
                    if (layout.isRegular) {
                        val snap = catalog.snapshot
                        val session = snap?.sessions?.firstOrNull { it.id == id }
                        val rootId = session?.parentSessionId?.takeIf { it.isNotBlank() } ?: id
                        val hasBots = snap != null && !HomeBotsModel.build(snap, user?.id).isEmpty
                        val isBotSurface = fromBots ||
                            session?.isBot == true ||
                            snap?.bots?.any { !it.isArchived && it.activeSessionId == rootId } == true ||
                            HomeBotsModel.resolveBotHostedSessions(snap, user?.id).containsKey(rootId)
                        homeTab = if (isBotSurface && hasBots) HomeTab.Bots else HomeTab.Chats
                    }
                }
                fun toggleTodayPin() {
                    val next = !todayPinned
                    todayPinned = next
                    TodayPinnedPreferences.storePinned(this@HomeActivity, next)
                    if (next && columnPlan != null) {
                        val nextState = PinnedTodayLayout.resolve(
                            layout = layout,
                            detailWidthDp = columnPlan.detailWidthDp,
                            panelOpen = inspectorController.panelOpen,
                            pinned = true,
                            preferredWidthDp = todayPinnedWidthDp,
                        )
                        if (nextState is PinnedTodayState.Shown && homeTab == HomeTab.Today) {
                            homeTab = HomeTab.Chats
                        }
                    }
                }
                // Local unsent Tab (Web draftTabs): kept in memory until the first message creates the session.
                var draftTab by remember(user?.id, catalog.workspace?.id) { mutableStateOf<CatalogSession?>(null) }
                fun openToday(target: TodayExternalTarget?, closingConversationId: String? = null) {
                    sharedDraft = null
                    prCreateSeed = null
                    activeModal = null
                    overlaySidebarOpen = false
                    val keepMainForPinnedToday = wouldShowPinnedTodayAfterClosingInspector()
                    inspectorController.closeAll()
                    if (!keepMainForPinnedToday) {
                        if (closingConversationId != null && draftTab?.id == closingConversationId) {
                            draftTab = null
                        }
                        selectedId = null
                        selectedTitle = ""
                        homeTab = HomeTab.Today
                    }
                    if (target != null) {
                        externalTodayTarget = target
                    }
                }
                LaunchedEffect(pendingTodayDeepLink, account.verified, catalog.workspace?.id, user) {
                    val link = pendingTodayDeepLink ?: return@LaunchedEffect
                    if (!account.verified) return@LaunchedEffect
                    val requestedWorkspace = link.workspaceId?.let { wid ->
                        user?.workspaces?.firstOrNull { it.id == wid }
                    }
                    if (link.workspaceId != null && requestedWorkspace == null) {
                        pendingTodayDeepLink = null
                        return@LaunchedEffect
                    }
                    val targetWorkspace = requestedWorkspace ?: catalog.workspace ?: user?.workspaces?.firstOrNull()
                    if (targetWorkspace != null && catalog.workspace?.id != targetWorkspace.id) {
                        app.cloud.select(targetWorkspace)
                        return@LaunchedEffect
                    }
                    openToday(
                        TodayExternalTarget(
                            ownerUserId = link.ownerUserId,
                            anchorDate = link.date,
                            focusNodeId = link.focusNodeId,
                            workspaceId = link.workspaceId,
                        ),
                    )
                    pendingTodayDeepLink = null
                }
                val pushE2eeRuntimeAvailable = app.isEncryptedRuntimeAvailable() &&
                    catalog.failure != UniFfiMobileClientFactory.RUST_NATIVE_UNAVAILABLE_CODE
                val pushWorkspaceE2eeState = pushClick?.let { target ->
                    user?.workspaces?.firstOrNull { it.id == target.workspaceId }
                }?.takeIf {
                    it.contentMode == WorkspaceContentMode.E2EE && pushE2eeRuntimeAvailable
                }?.let { ws ->
                    e2eeStates[ws.id] ?: E2eeWorkspaceState(ws.id, E2eeWorkspaceStateKind.LOCKED)
                }
                LaunchedEffect(
                    pushClick,
                    account.verified,
                    catalog.workspace?.id,
                    catalog.snapshot,
                    pushWorkspaceE2eeState?.kind,
                ) {
                    val target = pushClick ?: run { pushClickRouting = null; return@LaunchedEffect }
                    if (!account.verified) return@LaunchedEffect
                    val workspace = user?.workspaces?.firstOrNull { it.id == target.workspaceId } ?: return@LaunchedEffect
                    val previous = pushClickRouting?.takeIf { it.first == target }?.second
                    val step = PushClickWorkspaceRouting.step(workspace.id, catalog.workspace?.id, previous)
                    pushClickRouting = step.progress?.let { target to it }
                    when (step.action) {
                        PushClickWorkspaceRouting.Action.SELECT_TARGET -> { app.cloud.select(workspace); return@LaunchedEffect }
                        PushClickWorkspaceRouting.Action.WAIT -> return@LaunchedEffect
                        PushClickWorkspaceRouting.Action.ABANDON -> {
                            // The user switched workspaces themselves; never pull them back to the click's workspace.
                            app.notifications.consumeClick()
                            return@LaunchedEffect
                        }
                        PushClickWorkspaceRouting.Action.PROCEED -> Unit
                    }
                    if (workspace.contentMode == WorkspaceContentMode.E2EE &&
                        pushWorkspaceE2eeState?.kind?.allowsContent != true
                    ) {
                        // Keep push click pending until the encrypted workspace unlocks / becomes ready.
                        return@LaunchedEffect
                    }
                    if (catalog.snapshot?.sessions?.any { it.id == target.sessionId } == true) {
                        openConversation(target.sessionId)
                        app.notifications.consumeClick()
                    }
                }
                LaunchedEffect(pendingSessionLink, account.verified, user, catalog.workspace, catalog.phase, catalog.snapshot) {
                    val link = pendingSessionLink ?: return@LaunchedEffect
                    val signedInUser = user ?: return@LaunchedEffect
                    if (!account.verified) return@LaunchedEffect
                    val decision = SessionRouteResolver.resolve(
                        link = link,
                        context = SessionRouteResolver.Context(
                            ready = !account.busy,
                            workspaces = signedInUser.workspaces,
                            selectedWorkspaceId = catalog.workspace?.id,
                            loading = catalog.phase == ConnectionPhase.CONNECTING || catalog.phase == ConnectionPhase.SYNCING || catalog.snapshot == null,
                            connected = catalog.phase == ConnectionPhase.LIVE,
                            sessionIds = catalog.snapshot?.sessions?.mapTo(HashSet()) { it.id }.orEmpty(),
                        ),
                    )
                    when (decision) {
                        SessionRouteDecision.Wait -> Unit
                        is SessionRouteDecision.SwitchWorkspace -> {
                            app.cloud.select(decision.workspace)
                            if (decision.workspace.contentMode == WorkspaceContentMode.UNKNOWN) {
                                app.account.refreshWorkspaceModes()
                            }
                        }
                        is SessionRouteDecision.OpenSession -> {
                            openConversation(decision.sessionId)
                            app.pendingSessionLinks.value = null
                        }
                        is SessionRouteDecision.Discard -> {
                            app.pendingSessionLinks.value = null
                            showSessionRouteFailure(decision.failure, link.fallbackUrl)
                        }
                    }
                }
                LaunchedEffect(pendingSessionLink?.requestId, account.verified) {
                    val link = pendingSessionLink ?: return@LaunchedEffect
                    if (!account.verified) return@LaunchedEffect
                    delay(15_000L)
                    if (app.pendingSessionLinks.value?.requestId == link.requestId) {
                        app.pendingSessionLinks.value = null
                        showSessionRouteFailure(SessionRouteFailure.SESSION_MISSING, link.fallbackUrl)
                    }
                }
                var refreshedShareModeRequestId by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(pendingIncomingShare, account.verified, account.busy, user, catalog.workspace, members) {
                    val share = pendingIncomingShare ?: return@LaunchedEffect
                    val signedInUser = user ?: return@LaunchedEffect
                    if (!account.verified) return@LaunchedEffect
                    val liveWorkspace = catalog.workspace?.let { selected ->
                        signedInUser.workspaces.firstOrNull { it.id == selected.id } ?: selected
                    }
                    if (liveWorkspace?.contentMode == WorkspaceContentMode.UNKNOWN && !account.busy && refreshedShareModeRequestId != share.requestId) {
                        refreshedShareModeRequestId = share.requestId
                        app.account.refreshWorkspaceModes()
                    }
                    val decision = IncomingShareResolver.resolve(
                        share = share,
                        context = IncomingShareResolver.Context(
                            ready = !account.busy,
                            workspaces = signedInUser.workspaces,
                            selectedWorkspace = liveWorkspace,
                            readOnly = members[signedInUser.id]?.readOnly == true,
                        ),
                    )
                    when (decision) {
                        IncomingShareDecision.Wait -> Unit
                        is IncomingShareDecision.OpenCreate -> {
                            app.pendingIncomingShare.value = null
                            overlaySidebarOpen = false
                            activeE2eeFlow = null
                            if (!layout.isRegular && selectedId != null) {
                                inspectorController.closeAll()
                                if (draftTab?.id == selectedId) draftTab = null
                                selectedId = null
                                selectedTitle = ""
                            }
                            sharedDraft = share
                            activeModal = RegularModal.CreateSession
                        }
                        is IncomingShareDecision.Discard -> {
                            app.pendingIncomingShare.value = null
                            showIncomingShareFailure(decision.failure)
                        }
                    }
                }
                LaunchedEffect(pendingIncomingShare?.requestId, account.verified) {
                    val share = pendingIncomingShare ?: return@LaunchedEffect
                    if (!account.verified) return@LaunchedEffect
                    delay(15_000L)
                    if (app.pendingIncomingShare.value?.requestId == share.requestId) {
                        app.pendingIncomingShare.value = null
                        val selected = catalog.workspace?.let { ws ->
                            user?.workspaces?.firstOrNull { it.id == ws.id } ?: ws
                        }
                        val failure = when {
                            user?.workspaces.isNullOrEmpty() -> IncomingShareFailure.NO_WORKSPACE
                            selected?.contentMode == WorkspaceContentMode.E2EE -> IncomingShareFailure.ENCRYPTED_WORKSPACE
                            else -> IncomingShareFailure.WORKSPACE_UNCONFIRMED
                        }
                        showIncomingShareFailure(failure)
                    }
                }
                val repository = remember {
                    ChatRepository(
                        app.runtimeOwner,
                        app.pullRequests,
                        app.attachments,
                        app.mergeStates,
                        app.branches,
                        app.pullRequestDetails,
                        recoverConnection = { app.cloud.recoverConnection() },
                    )
                }
                LaunchedEffect(activeScope) {
                    val scope = activeScope ?: return@LaunchedEffect
                    app.runtimeOwner.events.collect { emission ->
                        val cached = emission.event as? app.lody.android.runtime.RuntimeEvent.SessionCached ?: return@collect
                        if (emission.scope == scope) {
                            repository.recordPreview(scope, cached.snapshot)
                        }
                    }
                }
                val selectedSession = catalog.snapshot?.sessions?.firstOrNull { it.id == selectedId }
                LaunchedEffect(selectedSession, activeScope, resumed) {
                    if (resumed && activeScope != null && selectedSession != null) {
                        browsing.visit(activeScope, selectedSession, catalog.snapshot?.sessions.orEmpty())
                    }
                }
                // Read receipts: an opened conversation in the foreground is marked read through the
                // runtime (`markSessionRead`), so its unread state, a woken one's included, clears everywhere.
                // Read from the remote catalog: local Tab watermarks are not receipts.
                // A Tab also owes its conversation the wake-up it showed. Sent only while the catalog is
                // live (the runtime can write), so a receipt that failed while connecting is sent again then.
                val receipts = remoteCatalog.snapshot?.let { ChatListModel.readReceipts(it, selectedId, StatusClock.now()) }.orEmpty()
                val live = remoteCatalog.phase == ConnectionPhase.LIVE
                LaunchedEffect(receipts, activeScope, resumed, live) {
                    val scope = activeScope ?: return@LaunchedEffect
                    if (!resumed || !live) return@LaunchedEffect
                    for (receipt in receipts) {
                        try { repository.markRead(scope, receipt.sessionId, receipt.lastReadAt, receipt.seenFailedUserMsgId) }
                        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (_: Exception) { /* Retried when the catalog is live again or the receipt changes. */ }
                    }
                }
                val statusView = remember(repository, activeScope) { activeScope?.let { scope -> RuntimeStatusViewService(repository, scope) } }
                val creator = app.creation
                val screens = rememberSaveableStateHolder()
                // The repository restores the cached workspace; a first sign-in picks the first one.
                LaunchedEffect(user, catalog.workspace) {
                    val first = user?.workspaces?.firstOrNull()
                    if (first != null && catalog.workspace == null && !account.busy) app.cloud.select(first)
                }
                val latestOpenPairDevice by rememberUpdatedState { role: E2eePairingRole ->
                    val target = catalog.workspace ?: user?.workspaces?.firstOrNull()
                    if (target != null) {
                        activeModal = null
                        overlaySidebarOpen = false
                        activeE2eeFlow = E2eeFlowDestination.Pairing(target.id, role)
                    }
                }
                val openPairDevice = remember { { role: E2eePairingRole -> latestOpenPairDevice(role) } }
                val settingsDeps = remember(creator, app.settingsCache) {
                    SettingsDependencies(
                        creation = creator,
                        agentProviders = RuntimeAgentProviderService(app.runtimeOwner),
                        roleSettings = RuntimeRoleSettingsService(app.runtimeOwner),
                        shortcutSettings = RuntimeShortcutSettingsService(app.runtimeOwner),
                        settingsCache = app.settingsCache,
                        githubSettings = LiveGitHubSettingsService(app.account),
                        workspace = LiveWorkspaceOrganizationService(
                            app.account,
                            app.workspaceBilling,
                            app.convexCloud,
                            select = { app.cloud.select(it) },
                        ),
                        machines = LiveMachinesService(app.runtimeOwner, app.account),
                        projectVisibility = LiveProjectVisibilityService(app.account),
                        projectSettings = RuntimeProjectSettingsService(app.runtimeOwner),
                        usage = LiveUsageService(app.account),
                        e2eeStore = app.e2eeStore,
                        e2eeExtendedGateway = app.e2eeStore.extendedGateway,
                        passkeyBridge = app.passkeyBridge,
                        accountController = app.account,
                        workspaceBilling = app.workspaceBilling,
                        onSelectWorkspace = { app.cloud.select(it) },
                        onPairDevice = openPairDevice,
                    )
                }
                val latestOpenCreateWorkspace by rememberUpdatedState {
                    overlaySidebarOpen = false
                    activeModal = RegularModal.CreateWorkspace
                }
                val openCreateWorkspace = remember { { latestOpenCreateWorkspace() } }
                val scheduleList = rememberSchedulesState(app.schedules, activeScope)
                val (optimisticHolds, effectiveSnapshot) = rememberHeldCatalogSnapshot(
                    userId = user?.id,
                    workspaceId = catalog.workspace?.id,
                    snapshot = catalog.snapshot,
                )
                val effectiveCatalog = if (effectiveSnapshot === catalog.snapshot) catalog else catalog.copy(snapshot = effectiveSnapshot)

                CompositionLocalProvider(
                    LocalLodyWindowMetrics provides windowMetrics,
                    LocalLodyInspector provides activeInspectorController,
                    LocalCreateWorkspace provides openCreateWorkspace,
                    LocalHomeOptimisticHolds provides optimisticHolds,
                ) {
                Box(Modifier.fillMaxSize()) {
                    if (user == null) {
                        NativeSignInScreen(account, app.account, this@HomeActivity)
                    } else if (account.verified && (user.hasNoWorkspace || creatingFirstWorkspace) && activeE2eeFlow == null && pendingInvite == null && pendingPairing == null) {
                        // An encrypted invite or pairing brings its own workspace, so it goes first.
                        FirstRunWorkspaceScreen(
                            email = user.email,
                            // The label shown for an account without a name is not one to build on.
                            accountName = user.name.takeUnless { it == stringResource(R.string.auth_unnamed_account) }.orEmpty(),
                            creating = creatingFirstWorkspace,
                            onCreate = {
                                creatingFirstWorkspace = true
                                try {
                                    val created = settingsDeps.workspace?.createWorkspace(user.id, it)
                                    // Only a workspace this account now lists gets selected.
                                    firstWorkspaceId = app.account.state.value.account?.workspaces?.firstOrNull { row -> row.id == created?.id }?.id
                                } catch (error: Exception) {
                                    // Signed out meanwhile: the next account must not hear about this one's workspace.
                                    if (app.account.state.value.account?.id != user.id) throw kotlinx.coroutines.CancellationException()
                                    throw error
                                } finally {
                                    if (firstWorkspaceId == null) creatingFirstWorkspace = false
                                }
                            },
                            onSignOut = { app.account.logout() },
                        )
                    } else {
                    val workspace = catalog.workspace
                    val e2eeRuntimeAvailable = app.isEncryptedRuntimeAvailable() &&
                        catalog.failure != UniFfiMobileClientFactory.RUST_NATIVE_UNAVAILABLE_CODE
                    val activeE2eeState = workspace?.takeIf {
                        it.contentMode == WorkspaceContentMode.E2EE && e2eeRuntimeAvailable
                    }?.let { ws ->
                        e2eeStates[ws.id] ?: E2eeWorkspaceState(ws.id, E2eeWorkspaceStateKind.LOCKED)
                    }
                    LaunchedEffect(workspace?.id, activeE2eeState?.kind) {
                        if (workspace?.contentMode == WorkspaceContentMode.E2EE &&
                            activeE2eeState != null &&
                            !activeE2eeState.kind.allowsContent &&
                            selectedId != null
                        ) {
                            inspectorController.closeAll()
                            selectedId = null
                        }
                    }
                    val onE2eeUnlockRecovery: () -> Unit = {
                        workspace?.let { ws ->
                            app.e2eeStore.requestUnlock(ws.id)
                            overlaySidebarOpen = false
                            activeE2eeFlow = null
                            if (regularLayout != null) {
                                activeModal = RegularModal.Settings(SettingsPage.RecoveryVault)
                            } else {
                                activeModal = null
                                selectedId = null
                                homeTab = HomeTab.Settings
                                compactSettingsPage = SettingsPage.RecoveryVault
                            }
                        }
                    }
                    val onE2eePairDevice: (E2eePairingRole) -> Unit = { role ->
                        workspace?.let { ws ->
                            activeModal = null
                            overlaySidebarOpen = false
                            activeE2eeFlow = E2eeFlowDestination.Pairing(ws.id, role)
                        }
                    }
                    val onE2eeReplaceCheckpoint: () -> Unit = {
                        workspace?.let { ws ->
                            activeModal = null
                            overlaySidebarOpen = false
                            activeE2eeFlow = E2eeFlowDestination.CheckpointReplace(ws.id, ws.name)
                        }
                    }
                    val onE2eeRetry: () -> Unit = {
                        workspace?.let { ws ->
                            if (ws.contentMode == WorkspaceContentMode.UNKNOWN) {
                                app.account.refreshWorkspaceModes()
                            } else {
                                app.cloud.select(ws)
                            }
                        }
                    }
                    val presence by app.runtimeOwner.presence.collectAsState()
                    val prBackend = remember(app) { LivePullRequestsOverviewBackend(app.account, app.runtimeOwner) }
                    val prOverviewState = rememberPullRequestsOverviewState(activeScope, prBackend)
                    val memberMap = members + listOfNotNull(user.let { it.id to (members[it.id] ?: WorkspaceMember(it.id, it.name, it.image)) }).toMap()
                    val catalogUiState = uiState(account, effectiveCatalog)
                    val homeUiState = catalogUiState.copy(
                        members = memberMap,
                        // On regular widths the list shows behind the connect page, which opens before a new workspace syncs.
                        placeholder = if (connectFlow.pageOpen && catalog.snapshot == null) stringResource(R.string.home_empty) else catalogUiState.placeholder,
                        onlineMachineIds = presence.onlineMachineIds.takeIf { presence.live },
                    )
                    // Live, not cached: an empty list that is still loading proves nothing.
                    val catalogSynced = catalog.phase == ConnectionPhase.LIVE && !catalog.cached && catalog.snapshot != null
                    val connectCatalog = FirstRunCatalog(
                        key = workspace?.takeIf { it.contentMode == WorkspaceContentMode.PLAINTEXT }?.let { "${user.id}/${it.id}" },
                        synced = catalogSynced,
                        hasMachines = catalog.snapshot?.machineIds?.isNotEmpty() == true,
                        hasChats = catalog.snapshot?.sessions?.isNotEmpty() == true,
                        onlineMachineId = catalog.snapshot?.machineIds?.firstOrNull { presence.live && it in presence.onlineMachineIds },
                        presenceKnown = presence.live,
                    )
                    // Nothing covers Chats, or the connect page standing in for it.
                    val homeUncovered = resumed && activeModal == null && activeE2eeFlow == null && selectedId == null &&
                        pendingIncomingShare == null && (layout.isRegular || homeTab == HomeTab.Chats)
                    val connectedMachineId = connectFlow.connectedMachineId
                    val connectedMachine = connectedMachineId?.let { catalog.snapshot?.machineNames?.get(it) ?: it }
                    val firstSyncSettled = catalogSynced || connectCatalog.hasMachines || connectCatalog.hasChats ||
                        catalog.phase == ConnectionPhase.UNAVAILABLE || catalog.phase == ConnectionPhase.PAUSED ||
                        (workspace != null && workspace.contentMode != WorkspaceContentMode.PLAINTEXT)
                    val showsFirstSync = awaitingFirstSync && !connectFlow.pageOpen
                    LaunchedEffect(connectCatalog, homeUncovered, connectFlow.pageOpen, firstSyncSettled) {
                        val announced = connectFlow.update(connectCatalog, homeUncovered)
                        // After the update, so the connect page replaces the wait without Chats in between.
                        if (firstSyncSettled) awaitingFirstSync = false
                        if (announced == null) return@LaunchedEffect
                        val name = catalog.snapshot?.machineNames?.get(announced) ?: announced
                        activityScope.launch { routeSnackbar.showSnackbar(getString(R.string.first_run_connect_connected, name)) }
                    }
                    LaunchedEffect(connectedMachineId, homeUncovered, connectFlow.pageOpen) {
                        if (!connectFlow.pageOpen || !homeUncovered || connectedMachineId == null) return@LaunchedEffect
                        delay(CONNECTED_NOTICE_MILLIS)
                        connectFlow.finish()
                        firstMachineId = connectedMachineId
                        activeModal = RegularModal.CreateSession
                    }
                    val renderConnect: @Composable () -> Unit = {
                        // Kept while the page slides away: a wait that ends in Chats must not turn into the connect page.
                        var opened by remember { mutableStateOf(connectFlow.pageOpen) }
                        if (connectFlow.pageOpen && !opened) opened = true
                        if (!opened) FirstRunSyncScreen()
                        else FirstRunConnectScreen(user.email, connectedMachine, playing = homeUncovered && connectFlow.pageOpen, onLater = connectFlow::later)
                    }
                    val firstRunGuide: (@Composable (PaddingValues) -> Unit)? = if (!connectFlow.showsGuide) null else { padding ->
                        FirstRunEmptyChats(onConnect = connectFlow::open, padding)
                    }
                    val readOnly = members[user.id]?.readOnly == true
                    val regularTodayStatusActions = rememberStatusActions(
                        statusView.takeUnless { readOnly },
                        routeSnackbar,
                        StatusViewScope.Mine,
                    ) { effectiveSnapshot?.sessions.orEmpty() }
                    val toggleSessionRead: ((String, Boolean) -> Unit)? = workspace?.let { selected ->
                        val toggleScope = RuntimeScope(user.id, selected.id)
                        val toggle: (String, Boolean) -> Unit = { sessionId, markAsRead ->
                            activityScope.launch {
                                try {
                                    if (markAsRead) {
                                        val target = remoteCatalog.snapshot?.sessions?.firstOrNull { it.id == sessionId }
                                        val seenFailed = target?.takeIf(ChatListModel::latestTurnFailed)?.lastFailedUserMsgId
                                        repository.markRead(toggleScope, sessionId, StatusClock.now(), seenFailed)
                                    } else repository.markUnread(toggleScope, sessionId)
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) { }
                            }
                        }
                        toggle
                    }
                    val onSelectWorkspaceAction: (app.lody.android.auth.Workspace) -> Unit = {
                        app.cloud.select(it)
                        if (it.contentMode == WorkspaceContentMode.UNKNOWN) app.account.refreshWorkspaceModes()
                    }
                    val onOpenChatRow: (ChatItem) -> Unit = { row ->
                        val session = catalog.snapshot?.sessions?.firstOrNull { it.id == row.id }
                        val resolved = if (activeScope != null && session != null) {
                            browsing.resolve(activeScope, session, catalog.snapshot?.sessions.orEmpty())
                        } else row.id
                        openConversation(resolved, if (resolved == row.id) row.title else "")
                    }
                    val sidebarSelectedSessionId = if (layout.isRegular && selectedId != null) {
                        val open = catalog.snapshot?.sessions?.firstOrNull { it.id == selectedId }
                        open?.parentSessionId?.takeIf { it.isNotBlank() } ?: selectedId
                    } else null

                    // Single movable conversation slot so folding/unfolding/rotating between
                    // Compact, Wide, and Book keeps the active ChatScreen, transcript scroll,
                    // draft, and open detail panel alive without remounting. All live host values
                    // and callbacks flow through a single rememberUpdatedState(ConversationHostEnv)
                    // so the remembered lambda never reads a stale frame-1 capture.
                    val latestConversationEnv by rememberUpdatedState(
                        workspace?.let { selectedWorkspace ->
                            ConversationHostEnv(
                                scope = RuntimeScope(user.id, selectedWorkspace.id),
                                workspace = selectedWorkspace,
                                user = user,
                                catalog = effectiveCatalog,
                                members = members,
                                statusView = statusView,
                                draftTab = draftTab,
                                selectedTitle = selectedTitle,
                                onOpenConversation = ::openConversation,
                                onClearSelection = { closingId ->
                                    inspectorController.closeAll()
                                    if (draftTab?.id == closingId) draftTab = null
                                    selectedId = null
                                },
                                onSelectTab = { currentId, nextTabId ->
                                    if (draftTab?.id == currentId) draftTab = null
                                    openConversation(nextTabId)
                                },
                                onNewTab = { draft ->
                                    inspectorController.closeAll()
                                    draftTab = draft
                                    selectedId = draft.id
                                    selectedTitle = draft.title
                                },
                                onUpdateDraftTab = { updated ->
                                    if (draftTab?.id == updated.id) draftTab = updated
                                },
                                onSubmitDraftTab = { chatScope, request ->
                                    draftTab = null
                                    app.sessionOutbox.submitCreation(chatScope, request)
                                    selectedTitle = request.optimisticTitle.take(200)
                                },
                                onOpenToday = { currentId, ownerUserId ->
                                    openToday(
                                        TodayExternalTarget(
                                            ownerUserId = ownerUserId,
                                            anchorDate = TodayDateHelper.localToday(),
                                        ),
                                        closingConversationId = currentId,
                                    )
                                },
                                onOpenTodayTarget = { currentId, target ->
                                    val availableIds = user.workspaces.mapTo(mutableSetOf()) { it.id }
                                    when (val route = resolveTodayExternalTargetRoute(target, catalog.workspace.id, availableIds)) {
                                        is TodayExternalTargetRoute.OpenInCurrent ->
                                            openToday(route.target, closingConversationId = currentId)
                                        is TodayExternalTargetRoute.SwitchWorkspace ->
                                            pendingTodayDeepLink = route.deepLink
                                        TodayExternalTargetRoute.Unavailable -> Unit
                                    }
                                },
                                onOpenSessionLink = { currentId, link ->
                                    if (draftTab?.id == currentId) draftTab = null
                                    app.pendingSessionLinks.value = link
                                },
                                e2eeState = activeE2eeState,
                                onE2eeUnlockRecovery = onE2eeUnlockRecovery,
                                onE2eePairDevice = onE2eePairDevice,
                                onE2eeReplaceCheckpoint = onE2eeReplaceCheckpoint,
                                onE2eeRetry = onE2eeRetry,
                            )
                        },
                    )
                    val conversationPane = remember(user.id, workspace?.id) {
                        movableContentOf<ConversationSlotArgs> { args ->
                            val env = latestConversationEnv ?: return@movableContentOf
                            val id = args.id
                            val gateState = env.e2eeState
                            if (gateState != null && !gateState.kind.allowsContent) {
                                Box(Modifier.fillMaxSize().background(LodyTheme.colors.bgBase)) {
                                    E2eeGateStateView(
                                        state = gateState,
                                        workspaceName = env.workspace.name,
                                        onUnlockWithRecovery = env.onE2eeUnlockRecovery,
                                        onPairDevice = { env.onE2eePairDevice(E2eePairingRole.Requester) },
                                        onReplaceCheckpoint = env.onE2eeReplaceCheckpoint,
                                        onRetry = env.onE2eeRetry,
                                    )
                                }
                                return@movableContentOf
                            }
                            val chatScope = env.scope
                            val activeDraft = env.draftTab?.takeIf { it.id == id }
                            key(id) {
                                // A proposal card's Open: that schedule's editor over the conversation, which stays composed underneath.
                                var openSchedule by rememberSaveable(id) { mutableStateOf<String?>(null) }
                                var scheduleClosed by remember(id) { mutableIntStateOf(0) }
                                val enteredUnread = remember(chatScope, id) {
                                    if (activeDraft != null) return@remember false
                                    val snapshot = env.catalog.snapshot ?: return@remember false
                                    val session = snapshot.sessions.firstOrNull { it.id == id } ?: return@remember false
                                    val effective = browsing.viewed(chatScope, session)
                                    val rowUnread = !effective.isAttachedConversation && !effective.isTabClosed && !effective.archived &&
                                        ChatListModel.layoutRow(snapshot, id)?.unread == true
                                    ChatListModel.isUnread(effective) || rowUnread
                                }
                                val activeLayout = LocalLodyWindowMetrics.current.layout
                                Box(Modifier.fillMaxSize()) {
                                    ChatScreen(
                                        repository, chatScope, id,
                                        chatContext(env.catalog, id, env.selectedTitle, env.user, activeDraft, env.members).copy(readOnly = env.members[env.user.id]?.readOnly == true),
                                        onBack = { env.onClearSelection(id) },
                                        onSelectTab = { env.onSelectTab(id, it) },
                                        persistDraft = env.workspace.contentMode == WorkspaceContentMode.PLAINTEXT,
                                        statusView = env.statusView,
                                        onOpenSchedule = { openSchedule = it },
                                        proposalRefresh = scheduleClosed,
                                        isDraftTab = activeDraft != null,
                                        enteredUnread = enteredUnread,
                                        onNewTab = env.onNewTab,
                                        onUpdateDraftTab = env.onUpdateDraftTab,
                                        onSubmitDraftTab = { env.onSubmitDraftTab(chatScope, it) },
                                        onAddToToday = if (env.workspace.contentMode == WorkspaceContentMode.PLAINTEXT && activeDraft == null) {
                                            { app.today.appendSessionToLocalToday(chatScope, id) }
                                        } else null,
                                        onOpenToday = { env.onOpenToday(id, env.user.id) },
                                        onOpenTodayTarget = { env.onOpenTodayTarget(id, it) },
                                        onOpenSessionLink = { env.onOpenSessionLink(id, it) },
                                        onOpenHostedSession = { targetId -> env.onOpenConversation(targetId, "") },
                                        leadingAction = args.leadingAction,
                                        horizontalInsetsSides = args.horizontalSides,
                                    )
                                    openSchedule?.let { editing ->
                                        val editorOverlay: @Composable () -> Unit = {
                                            ScheduleEditorOverlay(
                                                app.schedules, chatScope, editing, env.catalog.snapshot, creator,
                                                onClose = { openSchedule = null; scheduleClosed += 1 },
                                                onOpenSession = { openSchedule = null; scheduleClosed += 1; env.onOpenConversation(it, "") },
                                            )
                                        }
                                        if (activeLayout.isRegular) {
                                            RegularModalContainer(onDismiss = { openSchedule = null; scheduleClosed += 1 }, maxWidth = 720.dp) {
                                                editorOverlay()
                                            }
                                        } else {
                                            editorOverlay()
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Single movable Today pane shared between the pinned secondary column and the
                    // unpinned detail column, keeping scroll/outline state intact across pin toggles
                    // and handling E2EE / UNKNOWN / PLAINTEXT consistently.
                    val latestTodayEnv by rememberUpdatedState(
                        TodayHostEnv(
                            scope = activeScope,
                            workspace = workspace,
                            e2eeState = activeE2eeState,
                            e2eeRuntimeAvailable = e2eeRuntimeAvailable,
                            placeholder = homeUiState.placeholder,
                            snapshot = effectiveSnapshot,
                            members = memberMap,
                            statusActions = regularTodayStatusActions,
                            externalTarget = externalTodayTarget,
                            onConsumedExternalTarget = { externalTodayTarget = null },
                            onSelectWorkspace = onSelectWorkspaceAction,
                            onToggleSessionRead = { sid, markRead -> toggleSessionRead?.invoke(sid, markRead) },
                            onOpenSession = { sid -> openConversation(sid) },
                            onSubmitConvertedTask = { req ->
                                activeScope?.let { app.sessionOutbox.submitCreation(it, req) }
                            },
                            onE2eeUnlockRecovery = onE2eeUnlockRecovery,
                            onE2eePairDevice = onE2eePairDevice,
                            onE2eeReplaceCheckpoint = onE2eeReplaceCheckpoint,
                            onE2eeRetry = onE2eeRetry,
                        ),
                    )
                    val regularTodayPane = remember(user.id, workspace?.id) {
                        movableContentOf<TodaySlotArgs> { args ->
                            val env = latestTodayEnv
                            when (env.workspace?.contentMode) {
                                WorkspaceContentMode.E2EE -> if (env.e2eeRuntimeAvailable) {
                                    TodayE2eeLockScreen(
                                        e2eeState = env.e2eeState ?: E2eeWorkspaceState(env.workspace.id, E2eeWorkspaceStateKind.LOCKED),
                                        workspaceName = env.workspace.name,
                                        onUnlockWithRecovery = env.onE2eeUnlockRecovery,
                                        onPairDevice = { env.onE2eePairDevice(E2eePairingRole.Requester) },
                                        onReplaceCheckpoint = env.onE2eeReplaceCheckpoint,
                                        onRetry = env.onE2eeRetry,
                                    )
                                } else {
                                    WorkspaceUnavailablePlaceholder(
                                        placeholder = env.placeholder,
                                        workspace = env.workspace,
                                        onRetry = env.onSelectWorkspace,
                                    )
                                }
                                WorkspaceContentMode.PLAINTEXT -> env.scope?.let { scope ->
                                    TodayTabHost(
                                        scope = scope,
                                        service = app.today,
                                        snapshot = env.snapshot,
                                        members = env.members,
                                        creation = creator,
                                        statusActions = env.statusActions,
                                        onToggleSessionRead = env.onToggleSessionRead,
                                        onOpenSession = env.onOpenSession,
                                        onSubmitConvertedTask = env.onSubmitConvertedTask,
                                        externalTarget = env.externalTarget,
                                        onConsumedExternalTarget = env.onConsumedExternalTarget,
                                        sidebarToggle = args.sidebarToggle,
                                        pinAction = args.pinAction,
                                        topBarInsetsSides = args.topBarInsetsSides,
                                    )
                                }
                                else -> WorkspaceUnavailablePlaceholder(
                                    placeholder = env.placeholder,
                                    workspace = env.workspace,
                                    onRetry = env.onSelectWorkspace,
                                )
                            }
                        }
                    }

                    val renderCreateSession: @Composable (app.lody.android.auth.Workspace) -> Unit = { selectedWorkspace ->
                        val share = sharedDraft
                        val prSeed = prCreateSeed
                        val plaintext = selectedWorkspace.contentMode == WorkspaceContentMode.PLAINTEXT
                        key(share?.requestId, prSeed?.second) {
                            CreateSessionScreen(
                                catalog.snapshot,
                                creator,
                                RuntimeScope(user.id, selectedWorkspace.id),
                                onSubmit = { request ->
                                    sharedDraft = null
                                    prCreateSeed = null
                                    app.sessionOutbox.submitCreation(RuntimeScope(user.id, selectedWorkspace.id), request)
                                    openConversation(request.sessionId, request.optimisticTitle.take(200))
                                },
                                onSubmitAfterLeaving = { request ->
                                    app.sessionOutbox.submitCreation(RuntimeScope(user.id, selectedWorkspace.id), request)
                                },
                                onBack = {
                                    sharedDraft = null
                                    prCreateSeed = null
                                    activeModal = null
                                },
                                persistDraft = plaintext && share == null && prSeed == null,
                                initialPrompt = share?.prompt ?: prSeed?.second,
                                initialProjectId = prSeed?.first?.projectId?.takeUnless { !plaintext && it.startsWith("github:") },
                                initialMachineId = firstMachineId,
                                starterPrompts = catalogSynced && catalog.snapshot?.sessions?.isEmpty() == true,
                                initialShareUris = share?.uris.orEmpty(),
                                initialShareMimeType = share?.mimeType,
                                initialShareHasUnsafeUris = share?.droppedUnsafeUris == true,
                                shareSeedKey = share?.requestId,
                                allowPlaintextAttachmentCache = plaintext,
                                projectAdding = app.projectAdding,
                            )
                        }
                    }

                    val renderChatList: @Composable (HomeListHostMode) -> Unit = { hostMode ->
                        // One active list per scope: only Home in compact navigation, or a single
                        // inline / overlay sidebar chosen by RegularColumnPlan on larger screens.
                        screens.SaveableStateProvider("list/${user.id}/${workspace?.id}") {
                            ChatListScreen(
                                state = homeUiState,
                                onSelectWorkspace = onSelectWorkspaceAction,
                                onSignOut = { app.account.logout() },
                                onOpenChat = onOpenChatRow,
                                onNewChat = { overlaySidebarOpen = false; sharedDraft = null; prCreateSeed = null; activeModal = RegularModal.CreateSession },
                                schedules = app.schedules,
                                scheduleList = scheduleList,
                                settingsDeps = settingsDeps,
                                scope = workspace?.let { RuntimeScope(user.id, it.id) },
                                onOpenSession = { id -> openConversation(id) },
                                onOpenBot = { bot ->
                                    val sid = bot.sessionId
                                    if (!sid.isNullOrBlank()) {
                                        openConversation(sid, bot.name, fromBots = true)
                                    } else {
                                        activityScope.launch {
                                            routeSnackbar.showSnackbar(getString(R.string.home_bot_no_session_yet))
                                        }
                                    }
                                },
                                onOpenBotHostedSession = { _, hosted ->
                                    val session = catalog.snapshot?.sessions?.firstOrNull { it.id == hosted.id }
                                    val resolved = if (activeScope != null && session != null) {
                                        browsing.resolve(activeScope, session, catalog.snapshot?.sessions.orEmpty())
                                    } else hosted.id
                                    openConversation(resolved, if (resolved == hosted.id) hosted.title else "", fromBots = true)
                                },
                                statusView = statusView,
                                onDeleteArchive = { scope, id, ids ->
                                    val removed = repository.delete(scope, id, ids)
                                    app.sessionOutbox.dismiss(scope, removed.toSet())
                                    check(removed.toSet() == ids.toSet())
                                },
                                onMarkSessionRead = { readScope, id, lastReadAt ->
                                    repository.markRead(readScope, id, lastReadAt, null)
                                },
                                onSetArchived = workspace?.let { selected ->
                                    val write: suspend (String, Boolean) -> Unit = { id, archived -> repository.setArchived(RuntimeScope(user.id, selected.id), id, archived) }
                                    write
                                },
                                onRenameSession = workspace?.let { selected ->
                                    val write: suspend (String, String) -> Unit = { id, title -> repository.rename(RuntimeScope(user.id, selected.id), id, title) }
                                    write
                                },
                                onGenerateSessionTitle = workspace?.let { selected ->
                                    val generate: suspend (String) -> app.lody.android.runtime.GeneratedSessionTitleResult = { id -> repository.generateSessionTitle(RuntimeScope(user.id, selected.id), id) }
                                    generate
                                },
                                todayService = app.today,
                                onToggleSessionRead = toggleSessionRead,
                                onSubmitConvertedTask = workspace?.let { selected ->
                                    { request -> app.sessionOutbox.submitCreation(RuntimeScope(user.id, selected.id), request) }
                                },
                                onAddToToday = workspace?.takeIf { it.contentMode == WorkspaceContentMode.PLAINTEXT }?.let { selected ->
                                    val write: suspend (String) -> Unit = { sessionId ->
                                        app.today.appendSessionToLocalToday(RuntimeScope(user.id, selected.id), sessionId)
                                    }
                                    write
                                },
                                peekSession = workspace?.takeIf { it.contentMode == WorkspaceContentMode.PLAINTEXT }?.let { selected ->
                                    val peekScope = RuntimeScope(user.id, selected.id)
                                    val peek: (String) -> kotlinx.coroutines.flow.Flow<app.lody.android.runtime.SessionSnapshot?> = { sessionId ->
                                        repository.peek(peekScope, sessionId)
                                    }
                                    peek
                                },
                                externalTodayTarget = if (hostMode is HomeListHostMode.RegularSidebar) null else externalTodayTarget,
                                onConsumedExternalTodayTarget = { externalTodayTarget = null },
                                hostMode = hostMode,
                                e2eeWorkspaceState = activeE2eeState,
                                e2eeRuntimeAvailable = e2eeRuntimeAvailable,
                                onE2eeUnlockRecovery = onE2eeUnlockRecovery,
                                onE2eePairDevice = onE2eePairDevice,
                                onE2eeReplaceCheckpoint = onE2eeReplaceCheckpoint,
                                onE2eeRetry = onE2eeRetry,
                                pullRequestsContent = { bottomPadding ->
                                    PullRequestsOverviewScreen(
                                        state = prOverviewState,
                                        workspace = workspace,
                                        snapshot = effectiveSnapshot,
                                        onlineMachineIds = presence.onlineMachineIds.takeIf { presence.live }.orEmpty(),
                                        e2eeState = activeE2eeState,
                                        resumed = resumed,
                                        onBack = null,
                                        sidebarToggle = null,
                                        horizontalInsetsSides = WindowInsetsSides.Horizontal,
                                        onOpenSession = { sid -> openConversation(sid) },
                                        onStartConversation = { item, target ->
                                            sharedDraft = null
                                            prCreateSeed = target to item.url
                                            activeModal = RegularModal.CreateSession
                                        },
                                        onNotice = { msg -> activityScope.launch { routeSnackbar.showSnackbar(msg) } },
                                        onE2eeUnlockRecovery = onE2eeUnlockRecovery,
                                        onE2eePairDevice = onE2eePairDevice,
                                        onE2eeReplaceCheckpoint = onE2eeReplaceCheckpoint,
                                        onE2eeRetry = onE2eeRetry,
                                        bottomBarPadding = bottomPadding,
                                        embedInTab = true,
                                    )
                                },
                                firstRunGuide = firstRunGuide.takeIf { hostMode is HomeListHostMode.Compact },
                            )
                        }
                    }

                    var e2eeFlowBusy by remember(activeE2eeFlow) { mutableStateOf(false) }
                    val renderE2eeFlow: @Composable (E2eeFlowDestination, (Boolean) -> Unit) -> Unit = { flow, onBusyChange ->
                        when (flow) {
                            is E2eeFlowDestination.Pairing -> E2eePairingScreen(
                                store = app.e2eeStore,
                                workspaceId = flow.workspaceId,
                                workspaces = user.workspaces,
                                initialRole = flow.role,
                                initialPairingCode = flow.prefilledCode,
                                onBusyChange = onBusyChange,
                                onBack = { activeE2eeFlow = null },
                                onCompleted = { completedWsId ->
                                    activeE2eeFlow = null
                                    user.workspaces.firstOrNull { it.id == completedWsId }?.let { app.cloud.select(it) }
                                },
                            )
                            is E2eeFlowDestination.InviteJoin -> E2eeInviteJoinScreen(
                                store = app.e2eeStore,
                                invite = flow.invite,
                                workspaceLabel = flow.workspaceLabel,
                                inviterHint = flow.inviterHint,
                                onBusyChange = onBusyChange,
                                onClose = { activeE2eeFlow = null },
                                onOpenWorkspace = { joinedWsId ->
                                    activeE2eeFlow = null
                                    user.workspaces.firstOrNull { it.id == joinedWsId }?.let { app.cloud.select(it) }
                                        ?: app.account.restore()
                                },
                            )
                            is E2eeFlowDestination.CheckpointReplace -> E2eeCheckpointReplaceScreen(
                                store = app.e2eeStore,
                                workspaceId = flow.workspaceId,
                                workspaceName = flow.workspaceName,
                                onBusyChange = onBusyChange,
                                onBack = { activeE2eeFlow = null },
                                onStartPairing = {
                                    activeE2eeFlow = E2eeFlowDestination.Pairing(
                                        workspaceId = flow.workspaceId,
                                        role = E2eePairingRole.Requester,
                                    )
                                },
                                onOpenRecovery = {
                                    activeE2eeFlow = null
                                    onE2eeUnlockRecovery()
                                },
                            )
                        }
                    }

                    if (regularLayout != null && columnPlan != null) {
                        val detailSidebarToggle: SidebarToggleAction? = columnPlan.toggleMode?.let { toggleMode ->
                            SidebarToggleAction(
                                sidebarShown = columnPlan.sidebarCurrentlyShown,
                                onToggle = {
                                    when (toggleMode) {
                                        SidebarToggleMode.Inline -> wideSidebarShown = !wideSidebarShown
                                        SidebarToggleMode.Overlay -> overlaySidebarOpen = !overlaySidebarOpen
                                    }
                                },
                            )
                        }
                        val mainSidebarToggle = if (todayShowingPinnedColumn) null else detailSidebarToggle
                        val pinnedTodaySidebarToggle = if (todayShowingPinnedColumn) detailSidebarToggle else null
                        val hasStartNeighbour = columnPlan.inlineSidebar || todayShowingPinnedColumn
                        val hasEndNeighbour = columnPlan.inlineInspector
                        val mainHorizontalSides = when {
                            !hasStartNeighbour && !hasEndNeighbour -> WindowInsetsSides.Horizontal
                            !hasStartNeighbour -> WindowInsetsSides.Start
                            !hasEndNeighbour -> WindowInsetsSides.End
                            else -> WindowInsetsSides.Horizontal
                        }
                        val sidebarDestination = when {
                            homeTab == HomeTab.Bots -> RegularDetailDestination.Bots
                            selectedId != null -> RegularDetailDestination.Chats
                            homeTab == HomeTab.Today && !todayShowingPinnedColumn -> RegularDetailDestination.Today
                            homeTab == HomeTab.PullRequests -> RegularDetailDestination.PullRequests
                            homeTab == HomeTab.Schedules -> RegularDetailDestination.Schedules
                            else -> RegularDetailDestination.Chats
                        }
                        val sidebarHostMode = HomeListHostMode.RegularSidebar(
                            selectedSessionId = sidebarSelectedSessionId,
                            activeDestination = sidebarDestination,
                            onSelectDestination = { dest ->
                                overlaySidebarOpen = false
                                when (dest) {
                                    RegularDetailDestination.Bots -> {
                                        if (homeTab != HomeTab.Bots) homeTab = HomeTab.Bots
                                    }
                                    RegularDetailDestination.Chats -> {
                                        if (homeTab != HomeTab.Chats) homeTab = HomeTab.Chats
                                    }
                                    RegularDetailDestination.Today -> openToday(
                                        TodayExternalTarget(
                                            ownerUserId = user.id,
                                            anchorDate = TodayDateHelper.localToday(),
                                        ).takeIf { wouldShowPinnedTodayAfterClosingInspector() },
                                    )
                                    RegularDetailDestination.PullRequests -> {
                                        inspectorController.closeAll()
                                        selectedId = null
                                        selectedTitle = ""
                                        homeTab = HomeTab.PullRequests
                                    }
                                    RegularDetailDestination.Schedules -> {
                                        inspectorController.closeAll()
                                        selectedId = null
                                        selectedTitle = ""
                                        homeTab = HomeTab.Schedules
                                    }
                                }
                            },
                            onOpenSettings = {
                                overlaySidebarOpen = false
                                activeModal = RegularModal.Settings()
                            },
                            onNewSchedule = {
                                overlaySidebarOpen = false
                                activeModal = RegularModal.ScheduleEditor(ScheduleEditorTarget.New)
                            },
                        )

                        AdaptiveSplitLayout(
                            metrics = windowMetrics,
                            plan = columnPlan,
                            activeInspector = inspectorController.activePanel,
                            onDismissOverlaySidebar = { overlaySidebarOpen = false },
                            sidebar = { renderChatList(sidebarHostMode) },
                            detail = {
                                PinnedTodaySplitHost(
                                    state = pinnedTodayState,
                                    onWidthChange = { todayPinnedWidthDp = it },
                                    onWidthCommit = {
                                        todayPinnedWidthDp = PinnedTodayLayout.clampStoredWidth(it)
                                        TodayPinnedPreferences.storeWidthDp(this@HomeActivity, todayPinnedWidthDp)
                                    },
                                    todayContent = {
                                        regularTodayPane(
                                            TodaySlotArgs(
                                                sidebarToggle = pinnedTodaySidebarToggle,
                                                pinAction = TodayPinAction(isPinned = true, onToggle = ::toggleTodayPin),
                                                topBarInsetsSides = if (columnPlan.inlineSidebar) WindowInsetsSides.Top else WindowInsetsSides.Top + WindowInsetsSides.Start,
                                            ),
                                        )
                                    },
                                    mainContent = {
                                        val openId = selectedId
                                        when {
                                            openId != null && workspace != null -> conversationPane(
                                                ConversationSlotArgs(
                                                    id = openId,
                                                    leadingAction = mainSidebarToggle?.let { ChatLeadingAction.SidebarToggle(it) } ?: ChatLeadingAction.None,
                                                    horizontalSides = mainHorizontalSides,
                                                ),
                                            )
                                            homeTab == HomeTab.PullRequests -> PullRequestsOverviewScreen(
                                                state = prOverviewState,
                                                workspace = workspace,
                                                snapshot = effectiveSnapshot,
                                                onlineMachineIds = presence.onlineMachineIds.takeIf { presence.live }.orEmpty(),
                                                e2eeState = activeE2eeState,
                                                resumed = resumed,
                                                onBack = null,
                                                sidebarToggle = mainSidebarToggle,
                                                horizontalInsetsSides = mainHorizontalSides,
                                                onOpenSession = { sid -> openConversation(sid) },
                                                onStartConversation = { item, target ->
                                                    sharedDraft = null
                                                    prCreateSeed = target to item.url
                                                    activeModal = RegularModal.CreateSession
                                                },
                                                onNotice = { msg -> activityScope.launch { routeSnackbar.showSnackbar(msg) } },
                                                onE2eeUnlockRecovery = onE2eeUnlockRecovery,
                                                onE2eePairDevice = onE2eePairDevice,
                                                onE2eeReplaceCheckpoint = onE2eeReplaceCheckpoint,
                                                onE2eeRetry = onE2eeRetry,
                                            )
                                            homeTab == HomeTab.Today && !todayShowingPinnedColumn && workspace != null -> regularTodayPane(
                                                TodaySlotArgs(
                                                    sidebarToggle = mainSidebarToggle,
                                                    pinAction = if (pinnedTodayState is PinnedTodayState.AvailableUnpinned) {
                                                        TodayPinAction(isPinned = false, onToggle = ::toggleTodayPin)
                                                    } else null,
                                                    topBarInsetsSides = WindowInsetsSides.Top + mainHorizontalSides,
                                                ),
                                            )
                                            homeTab == HomeTab.Schedules -> SchedulesDetailPane(
                                                state = homeUiState,
                                                scheduleList = scheduleList,
                                                sidebarToggle = mainSidebarToggle,
                                                horizontalInsetsSides = mainHorizontalSides,
                                                onSelectWorkspace = onSelectWorkspaceAction,
                                                onOpenScheduleEditor = { activeModal = RegularModal.ScheduleEditor(it) },
                                                onOpenSession = { sid -> openConversation(sid) },
                                                e2eeWorkspaceState = activeE2eeState,
                                                e2eeRuntimeAvailable = e2eeRuntimeAvailable,
                                                onE2eeUnlockRecovery = onE2eeUnlockRecovery,
                                                onE2eePairDevice = onE2eePairDevice,
                                                onE2eeReplaceCheckpoint = onE2eeReplaceCheckpoint,
                                                onE2eeRetry = onE2eeRetry,
                                            )
                                            else -> DetailPlaceholder(
                                                sidebarToggle = mainSidebarToggle,
                                                insetsSides = WindowInsetsSides.Top + mainHorizontalSides,
                                                guide = firstRunGuide,
                                            )
                                        }
                                    },
                                )
                            },
                        )

                        when (val modal = activeModal) {
                            RegularModal.CreateSession -> if (workspace != null) {
                                RegularModalContainer(onDismiss = { sharedDraft = null; activeModal = null }, maxWidth = 600.dp) {
                                    renderCreateSession(workspace)
                                }
                            }
                            RegularModal.CreateWorkspace -> RegularModalContainer(onDismiss = { activeModal = null }, maxWidth = 600.dp) {
                                CreateWorkspaceScreen(
                                    userId = user.id,
                                    service = settingsDeps.workspace,
                                    onBack = { activeModal = null },
                                )
                            }
                            is RegularModal.Settings -> SettingsModalHost(
                                page = modal.page,
                                onPageChange = { activeModal = RegularModal.Settings(it) },
                                state = homeUiState,
                                deps = settingsDeps,
                                scope = activeScope,
                                onSignOut = { app.account.logout() },
                                onDismiss = { activeModal = null },
                            )
                            is RegularModal.ScheduleEditor -> if (scheduleList != null) {
                                RegularModalContainer(onDismiss = { activeModal = null }, maxWidth = 720.dp) {
                                    ScheduleEditorScreen(
                                        state = scheduleList,
                                        scheduleId = modal.target.scheduleIdOrNull,
                                        snapshot = effectiveSnapshot,
                                        creation = creator,
                                        onClose = { activeModal = null },
                                        onNotice = { msg -> activityScope.launch { routeSnackbar.showSnackbar(msg) } },
                                        onSaveFailed = { msg ->
                                            activityScope.launch {
                                                val answer = routeSnackbar.showSnackbar(msg, editLabel, duration = SnackbarDuration.Long)
                                                if (answer == SnackbarResult.ActionPerformed) activeModal = modal
                                            }
                                        },
                                        onOpenSession = { sid -> activeModal = null; openConversation(sid) },
                                    )
                                }
                            }
                            null -> if (showsFirstSync && activeE2eeFlow == null && selectedId == null) {
                                FirstRunSyncScreen()
                            } else if (connectFlow.pageOpen && activeE2eeFlow == null) {
                                RegularModalContainer(onDismiss = {}, maxWidth = 540.dp, dismissible = false) { renderConnect() }
                            }
                        }
                        activeE2eeFlow?.let { flow ->
                            RegularModalContainer(
                                onDismiss = { if (!e2eeFlowBusy) activeE2eeFlow = null },
                                maxWidth = 600.dp,
                                dismissible = !e2eeFlowBusy,
                                secure = true,
                            ) {
                                renderE2eeFlow(flow) { busy -> e2eeFlowBusy = busy }
                            }
                        }
                    } else {
                        // An arriving invite/pairing flow outranks an open chat (see CompactSessionRoute).
                        val route = CompactSessionRoute.route(
                            selectedId = selectedId,
                            e2eeFlowOpen = activeE2eeFlow != null,
                            creatingSession = activeModal is RegularModal.CreateSession,
                            creatingWorkspace = activeModal is RegularModal.CreateWorkspace,
                            connecting = connectFlow.pageOpen || showsFirstSync,
                        )
                        CompactSessionNavigation(
                            userId = user.id,
                            workspace = workspace,
                            route = route,
                            selectedId = selectedId,
                            e2eeFlowBusy = e2eeFlowBusy,
                            onBack = {
                                val open = selectedId
                                if (activeE2eeFlow != null) {
                                    if (!e2eeFlowBusy) activeE2eeFlow = null
                                } else if (open != null) {
                                    if (draftTab?.id == open) draftTab = null
                                    selectedId = null
                                } else {
                                    sharedDraft = null
                                    prCreateSeed = null
                                    activeModal = null
                                }
                            },
                            conversation = { id ->
                                conversationPane(
                                    ConversationSlotArgs(
                                        id = id,
                                        leadingAction = ChatLeadingAction.Back,
                                        horizontalSides = WindowInsetsSides.Horizontal,
                                    ),
                                )
                            },
                            e2eeFlow = {
                                activeE2eeFlow?.let { renderE2eeFlow(it) { busy -> e2eeFlowBusy = busy } }
                            },
                            createSession = renderCreateSession,
                            createWorkspace = {
                                CreateWorkspaceScreen(
                                    userId = user.id,
                                    service = settingsDeps.workspace,
                                    onBack = { activeModal = null },
                                )
                            },
                            connecting = connectFlow.pageOpen || showsFirstSync,
                            connect = renderConnect,
                            home = {
                                renderChatList(
                                    HomeListHostMode.Compact(
                                        activeTab = homeTab,
                                        onSelectTab = { homeTab = it },
                                        settingsPage = compactSettingsPage,
                                        onSettingsPageChange = { compactSettingsPage = it },
                                    ),
                                )
                            },
                        )
                    }
                    }
                    SnackbarHost(
                        hostState = routeSnackbar,
                        modifier = Modifier.align(Alignment.BottomCenter).safeDrawingPadding(),
                    )
                }
                }
            }
        }
    }
}

/**
 * Reduces account verification and catalog sync state to Home's top-bar status pill, matching iOS
 * `InboxController.syncState`: syncing while restoring or catching up, connecting when offline or
 * paused, and live only once verified and synchronized (or when no sync runs for the workspace).
 */
internal fun homeSyncState(auth: AuthState, catalog: CatalogState): HomeSyncState {
    val workspace = catalog.workspace
    if (workspace != null && workspace.contentMode != WorkspaceContentMode.PLAINTEXT) return HomeSyncState.Live
    if (!auth.verified) return if (auth.busy) HomeSyncState.Syncing else HomeSyncState.Connecting
    return when (catalog.phase) {
        ConnectionPhase.CONNECTING, ConnectionPhase.SYNCING -> HomeSyncState.Syncing
        ConnectionPhase.UNAVAILABLE, ConnectionPhase.PAUSED -> HomeSyncState.Connecting
        ConnectionPhase.DISCONNECTED -> if (workspace != null) HomeSyncState.Syncing else HomeSyncState.Live
        ConnectionPhase.LIVE -> HomeSyncState.Live
    }
}

@Composable
private fun uiState(auth: AuthState, catalog: CatalogState): ChatListUiState {
    val user = auth.account
    val workspace = catalog.workspace
    val snapshot = catalog.snapshot
    // Only actionable connection state reaches the sync pill; a live list shows none.
    val sync = homeSyncState(auth, catalog)
    val placeholder = when {
        workspace?.contentMode == app.lody.android.auth.WorkspaceContentMode.E2EE -> {
            val context = androidx.compose.ui.platform.LocalContext.current
            val showMissingNative = !UniFfiMobileClientFactory.isNativeLibraryAvailable() &&
                (BuildConfig.DEBUG ||
                    RustRuntimePreferences.isExposureGateOpen(context) ||
                    catalog.failure == UniFfiMobileClientFactory.RUST_NATIVE_UNAVAILABLE_CODE)
            stringResource(
                if (showMissingNative) R.string.workspace_e2ee_native_unavailable
                else R.string.workspace_e2ee_unsupported,
            )
        }
        workspace?.contentMode == app.lody.android.auth.WorkspaceContentMode.UNKNOWN -> stringResource(R.string.workspace_mode_unconfirmed)
        snapshot == null && catalog.phase in setOf(ConnectionPhase.UNAVAILABLE, ConnectionPhase.PAUSED) -> stringResource(R.string.home_offline)
        snapshot == null && user?.hasNoWorkspace == true -> stringResource(R.string.home_no_workspaces)
        snapshot == null -> stringResource(R.string.home_loading)
        else -> stringResource(R.string.home_empty)
    }
    val activeWorkspace = user?.workspaces?.firstOrNull { it.id == workspace?.id } ?: workspace
    val name = activeWorkspace?.name ?: stringResource(R.string.app_name)
    return ChatListUiState(
        workspaceName = name,
        initial = name.take(1).uppercase(),
        // The selected workspace's name and logo come from the account's live list so edits reflect immediately.
        workspaceImage = activeWorkspace?.image,
        accountImage = user?.image,
        sync = sync,
        accountName = user?.name.orEmpty(),
        accountEmail = user?.email.orEmpty(),
        snapshot = snapshot,
        userId = user?.id,
        placeholder = placeholder,
        workspaces = user?.workspaces.orEmpty(),
        workspaceId = workspace?.id,
    )
}

/** The conversation's header and sending context from the catalog (title, project · branch). */
private fun chatContext(
    catalog: CatalogState,
    id: String,
    title: String,
    user: app.lody.android.auth.Account,
    draftTab: CatalogSession? = null,
    members: Map<String, WorkspaceMember> = emptyMap(),
): app.lody.android.chat.ChatContext {
    val snapshot = catalog.snapshot
    val session = snapshot?.sessions?.firstOrNull { it.id == id } ?: draftTab
    val allSessions = if (draftTab != null && snapshot?.sessions?.none { it.id == draftTab.id } == true) snapshot.sessions + draftTab else snapshot?.sessions.orEmpty()
    val project = snapshot?.projects?.firstOrNull { it.id == session?.projectId && !it.id.endsWith(":unassigned") }
    val subtitle = listOfNotNull(project?.name, session?.branchName).joinToString(" · ")
    val repository = project?.repoFullName ?: session?.projectId?.removePrefix("github:")?.takeIf { session.projectId.startsWith("github:") }
    fun toChatBotContext(resolved: ResolvedBotSession): app.lody.android.chat.ChatBotContext {
        val ownerName = resolved.ownerId?.let { uid ->
            members[uid]?.name?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() }
                ?: members[uid]?.name?.takeIf { it.isNotBlank() }
        }
        return app.lody.android.chat.ChatBotContext(
            botId = resolved.botId,
            name = resolved.name,
            description = resolved.description,
            avatarDataUrl = resolved.avatarDataUrl,
            isPrimary = resolved.isPrimary,
            isShared = resolved.isShared,
            isOwner = resolved.isOwner,
            ownerName = ownerName,
            sessionId = resolved.sessionId,
        )
    }
    val resolvedBot = HomeBotsModel.resolveBotForSession(snapshot, id, user.id)?.let(::toChatBotContext)
    val resolvedHostBot = if (resolvedBot == null) {
        HomeBotsModel.resolveHostBotForSession(snapshot, id, user.id)?.let(::toChatBotContext)
    } else null
    val hostedForBot = if (resolvedBot?.botId != null) {
        val section = HomeBotsModel.build(snapshot, user.id)
        val allBotRows = listOfNotNull(section.primary) + section.myBots + section.teamBots
        allBotRows.firstOrNull { it.botId == resolvedBot.botId }?.hostedSessions.orEmpty()
    } else emptyList()
    return app.lody.android.chat.ChatContext(
        resolvedBot?.name ?: session?.title?.ifBlank { null } ?: title, subtitle, session, user,
        relatedSessions = snapshot?.sessions.orEmpty(),
        closedTabs = session?.let { app.lody.android.chat.DirectoryTabs.closed(it, allSessions) }.orEmpty(),
        tabs = session?.let { app.lody.android.chat.DirectoryTabs.sessions(it, allSessions) }.orEmpty(),
        repository = repository.orEmpty(),
        repositories = (listOfNotNull(repository?.takeIf { it.isNotEmpty() }) + project?.repositories.orEmpty()).distinctBy { it.lowercase() },
        machineName = session?.let { snapshot?.machineNames?.get(it.machineId) }.orEmpty(),
        machineSimulator = session?.let { snapshot?.machineSimulators?.get(it.machineId) },
        machineEmulator = session?.let { snapshot?.machineEmulators?.get(it.machineId) } == "available",
        machineCapabilities = session?.let { snapshot?.machineCapabilities?.get(it.machineId) }.orEmpty(),
        machineKind = snapshot?.let { app.lody.android.create.CreateSessionModel.machineKind(it, session?.machineId) }
            ?: app.lody.android.create.CreateSessionModel.MachineKind.Laptop,
        agentConfigName = session?.agentConfigId?.let { config ->
            snapshot?.agentUsage?.get(session.machineId)?.configs?.firstOrNull { it.id == config }?.name?.ifBlank { null }
        },
        quotaRecoverySupported = app.lody.android.chat.AutomationPresentation.isQuotaRecoverySupported(
            session = session,
            agentUsage = snapshot?.agentUsage.orEmpty(),
        ),
        statusRow = snapshot?.let { ChatListModel.layoutRow(it, id) },
        parents = snapshot?.statusView?.parents.orEmpty(),
        pinPlaces = ChatListModel.pinPlaces(snapshot?.statusView?.team),
        follows = ChatListModel.following(snapshot?.statusView?.team),
        bot = resolvedBot,
        hostBot = resolvedHostBot,
        botHostedSessions = hostedForBot,
    )
}

/** Live host snapshot and callbacks read inside the movable conversation slot via `rememberUpdatedState`. */
@Stable
private class ConversationHostEnv(
    val scope: RuntimeScope,
    val workspace: app.lody.android.auth.Workspace,
    val user: app.lody.android.auth.Account,
    val catalog: CatalogState,
    val members: Map<String, WorkspaceMember>,
    val statusView: StatusViewService?,
    val draftTab: CatalogSession?,
    val selectedTitle: String,
    val onOpenConversation: (String, String) -> Unit,
    val onClearSelection: (String) -> Unit,
    val onSelectTab: (String, String) -> Unit,
    val onNewTab: (CatalogSession) -> Unit,
    val onUpdateDraftTab: (CatalogSession) -> Unit,
    val onSubmitDraftTab: (RuntimeScope, app.lody.android.runtime.CreateRequest) -> Unit,
    val onOpenToday: (String, String) -> Unit,
    val onOpenTodayTarget: (String, TodayExternalTarget) -> Unit,
    val onOpenSessionLink: (String, SessionAppLink) -> Unit,
    val e2eeState: E2eeWorkspaceState?,
    val onE2eeUnlockRecovery: () -> Unit,
    val onE2eePairDevice: (E2eePairingRole) -> Unit,
    val onE2eeReplaceCheckpoint: () -> Unit,
    val onE2eeRetry: () -> Unit,
)

/** Minimal slot-specific parameters for the single movable conversation host. */
@Immutable
private data class ConversationSlotArgs(
    val id: String,
    val leadingAction: ChatLeadingAction,
    val horizontalSides: WindowInsetsSides,
)

/** Live host state read inside the movable Today pane via `rememberUpdatedState`. */
@Stable
private class TodayHostEnv(
    val scope: RuntimeScope?,
    val workspace: app.lody.android.auth.Workspace?,
    val e2eeState: E2eeWorkspaceState?,
    val e2eeRuntimeAvailable: Boolean,
    val placeholder: String,
    val snapshot: app.lody.android.runtime.CatalogSnapshot?,
    val members: Map<String, WorkspaceMember>,
    val statusActions: StatusActions?,
    val externalTarget: TodayExternalTarget?,
    val onConsumedExternalTarget: () -> Unit,
    val onSelectWorkspace: (app.lody.android.auth.Workspace) -> Unit,
    val onToggleSessionRead: (String, Boolean) -> Unit,
    val onOpenSession: (String) -> Unit,
    val onSubmitConvertedTask: (app.lody.android.runtime.CreateRequest) -> Unit,
    val onE2eeUnlockRecovery: () -> Unit,
    val onE2eePairDevice: (E2eePairingRole) -> Unit,
    val onE2eeReplaceCheckpoint: () -> Unit,
    val onE2eeRetry: () -> Unit,
)

private sealed interface E2eeFlowDestination {
    data class Pairing(
        val workspaceId: String,
        val role: E2eePairingRole,
        val prefilledCode: String? = null,
    ) : E2eeFlowDestination

    data class InviteJoin(
        val invite: E2eePendingInvite,
        val workspaceLabel: String?,
        val inviterHint: String?,
    ) : E2eeFlowDestination

    data class CheckpointReplace(
        val workspaceId: String,
        val workspaceName: String?,
    ) : E2eeFlowDestination
}

/** Minimal slot-specific parameters for the movable Today host shared between pinned and unpinned slots. */
@Immutable
private data class TodaySlotArgs(
    val sidebarToggle: SidebarToggleAction?,
    val pinAction: TodayPinAction?,
    val topBarInsetsSides: WindowInsetsSides,
)

/** Status view writes through the selected workspace's runtime lease. */
private class RuntimeStatusViewService(private val repository: ChatRepository, private val scope: RuntimeScope) : StatusViewService {
    override suspend fun run(command: app.lody.android.runtime.StatusViewCommand, list: app.lody.android.runtime.StatusViewScope?) = repository.statusView(scope, command, list)
    override suspend fun presets() = repository.snoozePresets(scope)
}

internal sealed interface TodayExternalTargetRoute {
    data class OpenInCurrent(val target: TodayExternalTarget) : TodayExternalTargetRoute
    data class SwitchWorkspace(val deepLink: TodayDeepLink) : TodayExternalTargetRoute
    data object Unavailable : TodayExternalTargetRoute
}

/**
 * Decides how [HomeActivity] routes a [TodayExternalTarget]: same-workspace targets open directly;
 * cross-workspace targets validate availability and reuse [TodayDeepLink] workspace switching;
 * unknown workspaces are ignored rather than opening Today in the current workspace.
 */
internal fun resolveTodayExternalTargetRoute(
    target: TodayExternalTarget,
    currentWorkspaceId: String?,
    availableWorkspaceIds: Set<String>,
): TodayExternalTargetRoute {
    val requestedWorkspaceId = target.workspaceId?.trim()?.takeIf { it.isNotEmpty() }
    if (requestedWorkspaceId == null || requestedWorkspaceId == currentWorkspaceId) {
        return TodayExternalTargetRoute.OpenInCurrent(target)
    }
    if (requestedWorkspaceId !in availableWorkspaceIds) {
        return TodayExternalTargetRoute.Unavailable
    }
    val ownerUserId = target.ownerUserId?.takeIf { it.isNotBlank() } ?: return TodayExternalTargetRoute.Unavailable
    val anchorDate = target.anchorDate?.takeIf { it.isNotBlank() } ?: return TodayExternalTargetRoute.Unavailable
    return TodayExternalTargetRoute.SwitchWorkspace(
        TodayDeepLink(
            workspaceId = requestedWorkspaceId,
            ownerUserId = ownerUserId,
            date = anchorDate,
            focusNodeId = target.focusNodeId,
        ),
    )
}
