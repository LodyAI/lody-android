package app.lody.android.home

import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem as DropdownMenuItem
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.LodyApplication
import app.lody.android.cloud.CloudMachineDisplayInfo
import app.lody.android.cloud.CloudMachineDisplayState
import app.lody.android.designsystem.*
import app.lody.android.navigation.BackGestureContent
import app.lody.android.navigation.handoffBackSwipeAtLeadingEdge
import app.lody.android.navigation.pushTransition
import app.lody.android.navigation.rememberBackGesture
import app.lody.android.runtime.*
import android.content.res.Resources
import android.text.format.DateUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private sealed interface AgentRoute {
    data object List : AgentRoute
    data object TypePicker : AgentRoute
    data object Editor : AgentRoute
    data object TitleGen : AgentRoute
    data object Prompt : AgentRoute
    data object EnvList : AgentRoute
    data class EnvEdit(val key: String?) : AgentRoute
}

@Composable
internal fun AgentSettingsScreen(
    home: ChatListUiState,
    service: AgentProviderService?,
    scope: RuntimeScope?,
    cache: SettingsSnapshotStore? = null,
    onBack: () -> Unit,
) {
    val state = remember(service, scope, cache) { if (service != null && scope != null) AgentSettingsState(service, scope, cache) else null }
    val context = androidx.compose.ui.platform.LocalContext.current
    val appContext = context.applicationContext
    val resources = androidx.compose.ui.platform.LocalResources.current
    val cloudRepo = remember(appContext) { runCatching { (appContext as? LodyApplication)?.cloudMachines }.getOrNull() }
    val cloudInfoMap by remember(cloudRepo, scope?.workspaceId) {
        val wsId = scope?.workspaceId
        if (cloudRepo != null && !wsId.isNullOrEmpty()) cloudRepo.observeDisplayInfo(wsId) else kotlinx.coroutines.flow.emptyFlow()
    }.collectAsState(initial = emptyMap())
    val readyCloudIds = remember(cloudInfoMap) {
        cloudInfoMap.values.filter { it.isReadyForNewChat }.mapTo(hashSetOf()) { it.machineId }
    }
    SideEffect { state?.readyCloudIds = readyCloudIds }
    val tasks = rememberCoroutineScope()
    // Refresh results show as LodyGlass toasts over every page of this stack.
    val snackbar = remember { SnackbarHostState() }
    val confirmed = app.lody.android.rememberConfirmedActions(snackbar)
    val editLabel = stringResource(R.string.settings_agent_edit)
    fun toast(text: String) { tasks.launch { snackbar.showSnackbar(text) } }
    var machineId by rememberSaveable(scope) { mutableStateOf<String?>(null) }
    val data = state?.snapshot
    // With nothing chosen, open the first machine the user manages (the runtime lists online first, then by name),
    // then keep it: another machine coming online re-sorts the list and must not swap the page or its editor.
    val machine = selectedProviderMachine(data?.machines.orEmpty(), machineId)
    LaunchedEffect(machine?.id) { if (machineId == null && machine != null) machineId = machine.id }

    var routeStack by remember(scope, machine?.id) { mutableStateOf<List<AgentRoute>>(listOf(AgentRoute.List)) }
    var activeDraft by remember(scope, machine?.id) { mutableStateOf<ProviderDraftState?>(null) }
    var deletion by remember(scope, machine?.id) { mutableStateOf<ProviderAction?>(null) }
    var deletionName by remember { mutableStateOf("") }
    var usageFor by remember(scope, machine?.id) { mutableStateOf<AgentProvider?>(null) }
    var showAuthSheet by remember(scope, machine?.id) { mutableStateOf(false) }
    /** A setup waiting for its account: signing in finishes adding the Agent. */
    var setupAuth by remember(scope, machine?.id) { mutableStateOf<ProviderSetup?>(null) }

    val currentHome by rememberUpdatedState(home)
    LaunchedEffect(state) {
        // The persisted list shows while the first read runs; it never grants editing.
        state?.restore()
        snapshotFlow { currentHome.sync }.collect {
            if (state != null) {
                var attempt = 0
                val delays = listOf(1000L, 2000L, 4000L)
                while (true) {
                    state.refresh()
                    if (state.error == null || attempt >= delays.size) break
                    delay(delays[attempt++])
                }
            }
        }
    }
    LaunchedEffect(state, service, scope) {
        if (state != null && service != null && scope != null) service.changes(scope).collect { state.refresh(it) }
    }
    // A machine coming online (or going offline) reopens or blocks its Agents without leaving the page.
    LaunchedEffect(state) {
        if (state == null) return@LaunchedEffect
        var previous: Set<String>? = currentHome.onlineMachineIds
        snapshotFlow { currentHome.onlineMachineIds }.collect { next ->
            if (machinePresenceChanged(previous, next)) state.refresh()
            previous = next
        }
    }
    LaunchedEffect(state, service, scope) {
        if (state != null && service != null && scope != null) {
            service.refreshProgress(scope).collect { progress ->
                state.onRefreshProgress(progress)
                activeDraft?.let { draft ->
                    if (draft.refreshingModels && draft.providerId == progress.id && draft.machine.id == progress.machineId) {
                        draft.refreshModelName = progress.modelName
                        draft.refreshIndex = progress.index
                        draft.refreshTotal = progress.total
                    }
                }
            }
        }
    }

    // Like desktop, the selected machine's quotas are read again when the page shows, when another machine
    // is chosen and when the app returns to the foreground. Failures stay silent; the sheet keeps manual refresh.
    var foregroundReads by remember { mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleResumeEffect(state) {
        foregroundReads++
        onPauseOrDispose { }
    }
    val currentReadyCloudIds by rememberUpdatedState(readyCloudIds)
    LaunchedEffect(state, machine?.id, foregroundReads) {
        val owner = state ?: return@LaunchedEffect
        val selectedId = machine?.id ?: return@LaunchedEffect
        val targets = snapshotFlow {
            quotaAutoRefreshTargets(owner.live, owner.snapshot?.machines?.find { it.id == selectedId }, owner.snapshot?.providers.orEmpty(), currentReadyCloudIds)
        }.first { it.isNotEmpty() }
        targets.forEach { provider -> launch { owner.refreshQuota(provider) } }
    }

    // Load provider detail with bounded auto-retry whenever editing an existing provider.
    LaunchedEffect(activeDraft?.providerId, activeDraft?.isNew, service, scope) {
        val draft = activeDraft ?: return@LaunchedEffect
        // A refused save opens again with what was entered; reading the Agent anew would replace it.
        if (draft.detail != null || draft.isNew || service == null || scope == null) return@LaunchedEffect
        val delays = listOf(1000L, 2000L, 4000L)
        var attempt = 0
        draft.detailLoading = true
        draft.detailFailed = false
        while (true) {
            try {
                val loaded = service.detail(scope, draft.machine.id, draft.providerId)
                draft.load(loaded)
                draft.detailLoading = false
                draft.detailFailed = false
                break
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (attempt < delays.size) {
                    delay(delays[attempt++])
                } else {
                    draft.detailLoading = false
                    draft.detailFailed = true
                    break
                }
            }
        }
    }

    val canManage = state?.canManage(machine, readyCloudIds) == true
    val canChange = state?.canChange(machine, readyCloudIds) == true
    val customProviderFallback = stringResource(R.string.settings_agent_custom_acp_provider)
    val availableCatalog = remember(data?.catalog, machine?.supportsSetup, customProviderFallback) {
        val supportsSetup = machine?.supportsSetup == true
        val raw = data?.catalog.orEmpty().filter {
            it.cliType != "custom" &&
                it.presetId == null &&
                !(it.cliType == "builtin" && it.agentType == "sorbet") &&
                (supportsSetup || it.cliType != "builtin" || it.agentType == "deepseek")
        }
        val customLabel = data?.catalog.orEmpty().find { it.cliType == "custom" }?.name ?: customProviderFallback
        raw + ProviderCatalogEntry("custom", customLabel, "custom", "custom")
    }

    fun push(route: AgentRoute) {
        routeStack = routeStack + route
    }

    fun pop() {
        if (routeStack.size <= 1) {
            onBack()
            return
        }
        val leaving = routeStack.last()
        val next = routeStack.dropLast(1)
        if (leaving == AgentRoute.Editor && next.none { it == AgentRoute.Editor }) {
            activeDraft?.clearSecrets()
            activeDraft = null
            showAuthSheet = false
        }
        routeStack = next
    }

    fun popToList(keepDraft: Boolean = false) {
        if (!keepDraft) activeDraft?.clearSecrets()
        activeDraft = null
        showAuthSheet = false
        routeStack = listOf(AgentRoute.List)
    }

    fun openEditor(base: AgentProvider?, selectedOption: ProviderCatalogEntry?) {
        val targetMachine = machine ?: return
        val resolved = selectedOption ?: base?.let { item ->
            availableCatalog.find { it.cliType == item.cliType && it.agentType == item.agentType && it.presetId == null }
                ?: ProviderCatalogEntry(item.agentType, item.name, item.cliType, item.agentType)
        } ?: availableCatalog.firstOrNull()
        val agentType = resolved?.agentType ?: base?.agentType.orEmpty()
        val sameAgentCount = countSameBuiltinProviders(data?.providers.orEmpty(), data?.setups.orEmpty(), targetMachine.id, agentType, base?.id)
        activeDraft = ProviderDraftState(targetMachine, base, resolved, data?.presets.orEmpty(), sameAgentCount)
        push(AgentRoute.Editor)
    }

    /** Shows a refresh's result as desktop does; returns the failure title for the editor's status line. */
    fun reportRefresh(provider: AgentProvider, outcome: ProviderRefreshOutcome, previousReadAt: Long?): String? {
        val message = providerRefreshMessage(outcome, previousReadAt)
        // An unnamed provider is named by its agent type, never left blank ("Refreshed ").
        val name = provider.name.ifBlank { provider.agentType }
        toast(providerRefreshToast(resources, name, message))
        return if (message.success) null else resources.getString(R.string.settings_agent_refresh_failed_title, name)
    }

    fun refreshProvider(provider: AgentProvider) {
        if (state == null) return
        if (scope != null) cloudRepo?.ensureAwakeForExplicitAction(scope, provider.machineId)
        val previousReadAt = provider.modelListReadAt
        tasks.launch {
            val (outcome, _) = state.refreshModels(provider) ?: return@launch
            reportRefresh(provider, outcome, previousReadAt)
        }
    }

    fun refreshDraftCapabilities(readModelOptions: Boolean) {
        val draft = activeDraft ?: return
        val base = draft.base ?: return
        val draftAllowed = draft.machine.online || draft.machine.id in readyCloudIds
        if (state == null || service == null || scope == null || draft.refreshingModels || draft.isNew || !draftAllowed) return
        if (state.isRefreshing(base)) return
        cloudRepo?.ensureAwakeForExplicitAction(scope, draft.machine.id)
        val previousReadAt = state.snapshot?.providers?.find { it.id == base.id && it.machineId == base.machineId }?.modelListReadAt
            ?: base.modelListReadAt
        tasks.launch {
            draft.refreshingModels = true
            draft.refreshModelName = ""
            draft.refreshIndex = 0
            draft.refreshTotal = 0
            draft.refreshError = null
            try {
                val (outcome, probe) = state.refreshModels(base, readModelOptions) ?: return@launch
                probe?.let { draft.updateCapabilities(it.capabilities, needsAuth = it.authRequired) }
                // Signing in has its own status on this page; after it, the quiet probe reports nothing.
                if (readModelOptions || outcome !is ProviderRefreshOutcome.Refreshed && outcome !is ProviderRefreshOutcome.SignIn) {
                    draft.refreshError = reportRefresh(base, outcome, previousReadAt).takeIf { outcome !is ProviderRefreshOutcome.SignIn }
                }
                // Refreshing writes no configuration. Re-reading the Agent would replace unsaved edits (name, shared
                // assets, …) with the machine's values, so it is skipped while there are any.
                if (!draft.hasChanges) {
                    runCatching { service.detail(scope, draft.machine.id, draft.providerId) }.getOrNull()?.let { draft.load(it) }
                }
            } finally {
                draft.refreshingModels = false
            }
        }
    }

    val currentRoute = routeStack.last()
    val previousRoute = routeStack.dropLast(1).lastOrNull()
    val canPopInternal = routeStack.size > 1
    val back = rememberBackGesture(
        enabled = canPopInternal,
        pages = { previousRoute?.let { currentRoute to it } },
        onBack = { pop() },
    )
    var lastDepth by remember { mutableIntStateOf(routeStack.size) }
    val popping = routeStack.size < lastDepth
    SideEffect { lastDepth = routeStack.size }

    Box(Modifier.fillMaxSize()) {
    BackGestureContent(
        route = currentRoute,
        gesture = back,
        isRoot = { it == AgentRoute.List },
        transitionSpec = { pushTransition(popping = popping) },
        label = "agent-settings-stack",
    ) { destination ->
        when (destination) {
            AgentRoute.List -> {
                AgentListScreen(
                    state = state,
                    home = home,
                    machine = machine,
                    cloudInfoMap = cloudInfoMap,
                    readyCloudIds = readyCloudIds,
                    canChange = canChange,
                    onBack = onBack,
                    onSelectMachine = { machineId = it },
                    onAdd = { push(AgentRoute.TypePicker) },
                    onEditProvider = { openEditor(it, null) },
                    onUsage = { usageFor = it },
                    onRefreshProvider = { p -> refreshProvider(p) },
                    onDeleteProvider = { p -> deletionName = p.name; deletion = ProviderAction.Delete(p) },
                    onRetrySetup = { s ->
                        if (scope != null) cloudRepo?.ensureAwakeForExplicitAction(scope, s.machineId)
                        tasks.launch { state?.perform(ProviderAction.RetrySetup(s)) }
                    },
                    onDeleteSetup = { s -> deletionName = s.name; deletion = ProviderAction.DeleteSetup(s) },
                    onSignInSetup = { s -> setupAuth = s },
                )
            }
            AgentRoute.TypePicker -> {
                ProviderTypePickerScreen(
                    options = availableCatalog,
                    onSelect = { chosen -> openEditor(null, chosen) },
                    onBack = { pop() },
                )
            }
            AgentRoute.Editor -> {
                val draft = activeDraft
                if (draft != null && state != null) {
                    val quotas = draft.base?.let { home.snapshot?.agentUsage?.get(draft.machine.id)?.forProvider(it) }.orEmpty()
                    val listed = draft.base?.let { b -> data?.providers?.find { it.id == b.id && it.machineId == b.machineId } }
                    ProviderEditorScreen(
                        draft = draft,
                        lastReadAt = listed?.capabilitiesReadAt ?: draft.base?.capabilitiesReadAt,
                        refreshInFlight = draft.base?.let { state.isRefreshing(it) } == true,
                        catalog = availableCatalog,
                        canManage = canManage,
                        canChange = canChange,
                        busy = state.busy,
                        error = state.error,
                        quotas = quotas,
                        canOperateOfflineCloud = draft.machine.id in readyCloudIds,
                        onBack = { pop() },
                        onSave = {
                            if (scope != null) cloudRepo?.ensureAwakeForExplicitAction(scope, draft.machine.id)
                            val save = ProviderAction.Save(draft.machine.id, draft.providerId, draft.base, draft.buildFields())
                            popToList(keepDraft = true)
                            confirmed.run(
                                failure = { resources.getString(providerErrorRes(state.error)) },
                                action = editLabel,
                                onAction = {
                                    if (routeStack.size == 1) {
                                        activeDraft = draft
                                        push(AgentRoute.Editor)
                                        // A refused write closes editing until the list is read again.
                                        tasks.launch { state.refresh() }
                                    }
                                },
                            ) {
                                if (!state.perform(save)) throw IllegalStateException("provider_write_failed")
                                draft.clearSecrets()
                            }
                        },
                        onDelete = {
                            draft.base?.let {
                                deletionName = it.name
                                deletion = ProviderAction.Delete(it)
                                popToList()
                            }
                        },
                        onRefreshModels = { refreshDraftCapabilities(readModelOptions = true) },
                        onOpenUsage = { draft.base?.let { usageFor = it } },
                        onOpenSignIn = {
                            if (scope != null) cloudRepo?.ensureAwakeForExplicitAction(scope, draft.machine.id)
                            showAuthSheet = true
                        },
                        onOpenTitleGen = { push(AgentRoute.TitleGen) },
                        onOpenPrompt = { push(AgentRoute.Prompt) },
                        onOpenEnvironment = { push(AgentRoute.EnvList) },
                    )
                }
            }
            AgentRoute.TitleGen -> {
                val draft = activeDraft
                if (draft != null) {
                    ProviderTitleGenScreen(draft = draft, editable = canChange && !draft.isReadOnly && !draft.detailLoading, onBack = { pop() })
                }
            }
            AgentRoute.Prompt -> {
                val draft = activeDraft
                if (draft != null) {
                    ProviderPromptScreen(draft = draft, editable = canChange && !draft.isReadOnly, onBack = { pop() })
                }
            }
            AgentRoute.EnvList -> {
                val draft = activeDraft
                if (draft != null) {
                    ProviderEnvListScreen(
                        draft = draft,
                        editable = canChange && !draft.isReadOnly && !draft.detailLoading,
                        onOpenVar = { key -> push(AgentRoute.EnvEdit(key)) },
                        onBack = { pop() },
                    )
                }
            }
            is AgentRoute.EnvEdit -> {
                val draft = activeDraft
                if (draft != null) {
                    ProviderEnvEditScreen(draft = draft, key = destination.key, onBack = { pop() })
                }
            }
        }
    }

    AgentSettingsToastHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    // Account Sign-in Sheet (when triggered from Level 2B)
    val authDraft = activeDraft
    val authDetail = authDraft?.detail
    if (showAuthSheet && authDraft != null && authDetail != null && service != null && scope != null) {
        val flow = rememberProviderAuth(service, scope, authDraft.machine.id, authDraft.providerId, authDetail, enabled = canManage && !authDraft.isReadOnly)
        LaunchedEffect(flow.state?.status) {
            if (flow.state?.status == "authenticated") {
                authDraft.authRequired = false
                refreshDraftCapabilities(readModelOptions = false)
            }
        }
        ProviderAuthenticationSheet(flow, authDetail, enabled = canManage && !authDraft.isReadOnly) {
            showAuthSheet = false
        }
    }

    // Sign-in for a setup waiting for its account (desktop `provider-setup-row.tsx`). The machine answers for the
    // pending Agent by its setup id; once signed in, its list is read again and the Agent appears.
    setupAuth?.let { setup ->
        var setupDetail by remember(setup.id) { mutableStateOf<ProviderDetail?>(null) }
        LaunchedEffect(setup.id, service, scope) {
            if (service == null || scope == null) { setupAuth = null; return@LaunchedEffect }
            setupDetail = try { service.detail(scope, setup.machineId, setup.id) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { toast(resources.getString(R.string.settings_agent_open_failed, setup.name)); setupAuth = null; null }
        }
        val loaded = setupDetail
        if (loaded != null && service != null && scope != null) {
            val flow = rememberProviderAuth(service, scope, setup.machineId, setup.id, loaded, enabled = canChange)
            LaunchedEffect(flow.state?.status) {
                if (flow.state?.status == "authenticated") {
                    setupAuth = null
                    state?.refresh(setup.machineId)
                }
            }
            ProviderAuthenticationSheet(flow, loaded, enabled = canChange) { setupAuth = null }
        }
    }

    // Usage / Quota Sheet
    usageFor?.let { provider ->
        val quotas = machine?.let { home.snapshot?.agentUsage?.get(it.id)?.forProvider(provider) }.orEmpty()
        var refreshable by remember(provider.id) { mutableStateOf(false) }
        val machineOperational = machine != null && (machine.online || machine.id in readyCloudIds)
        LaunchedEffect(provider.id, canManage, machineOperational) {
            refreshable = false
            if (service != null && scope != null && canManage && !provider.readOnly && machineOperational) refreshable = try {
                service.detail(scope, provider.machineId, provider.id).let { it.supportsRateLimitsRefresh && "rate-limits-refresh" !in it.unavailableActions }
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
        }
        ProviderQuotaSheet(
            provider.name,
            quotas,
            offline = machine?.online != true,
            refresh = if (refreshable && service != null && scope != null && canManage) suspend {
                cloudRepo?.ensureAwakeForExplicitAction(scope, provider.machineId)
                service.operation(scope, provider.machineId, provider.id, "rate-limits-refresh", provider.cliType, provider.agentType).success
            } else null,
            onDismiss = { usageFor = null },
        )
    }

    // Delete confirmation
    val pending = deletion
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { deletion = null },
            title = { Text(stringResource(R.string.settings_agent_delete_title, deletionName)) },
            text = { Text(stringResource(R.string.settings_agent_delete_hint)) },
            confirmButton = {
                TextButton(
                    enabled = canManage,
                    onClick = {
                        deletion = null
                        val machineId = when (pending) {
                            is ProviderAction.Delete -> pending.base.machineId
                            is ProviderAction.DeleteSetup -> pending.setup.machineId
                            else -> null
                        }
                        if (scope != null) {
                            cloudRepo?.ensureAwakeForExplicitAction(scope, machineId)
                        }
                        tasks.launch { state?.perform(pending) }
                    },
                ) {
                    Text(stringResource(R.string.settings_agent_delete), color = LodyTheme.colors.dangerDefault)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletion = null }) { Text(stringResource(R.string.settings_agent_cancel)) }
            },
        )
    }
}

@Composable
internal fun AgentListScreen(
    state: AgentSettingsState?,
    home: ChatListUiState,
    machine: ProviderMachine?,
    cloudInfoMap: Map<String, CloudMachineDisplayInfo>,
    readyCloudIds: Set<String>,
    canChange: Boolean,
    onBack: () -> Unit,
    onSelectMachine: (String) -> Unit,
    onAdd: () -> Unit,
    onEditProvider: (AgentProvider) -> Unit,
    onUsage: (AgentProvider) -> Unit,
    onRefreshProvider: (AgentProvider) -> Unit,
    onDeleteProvider: (AgentProvider) -> Unit,
    onRetrySetup: (ProviderSetup) -> Unit,
    onDeleteSetup: (ProviderSetup) -> Unit,
    onSignInSetup: (ProviderSetup) -> Unit = {},
) {
    val colors = LodyTheme.colors
    val data = state?.snapshot
    val machines = data?.machines.orEmpty()

    ProviderSubpageScaffold(
        title = stringResource(R.string.settings_agents),
        onBack = onBack,
        actions = {
            LodyRoundGlassButton(
                icon = LodyIcons.Plus,
                contentDescription = stringResource(R.string.settings_agent_add),
                onClick = onAdd,
                enabled = canChange,
                visualSize = LodySize.controlMd,
                fillAlpha = LodyOpacity.glassControlFill,
            )
        },
    ) { padding ->
        if (machine == null || machines.isEmpty()) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    top = padding.calculateTopPadding() + LodySpacing.xs,
                    bottom = padding.calculateBottomPadding() + LodySpacing.xxl,
                ),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
            ) {
                if (state?.error != null) {
                    item(key = "error") {
                        Text(providerError(state.error), Modifier.padding(horizontal = LodyLayout.screenPaddingX), style = LodyTheme.typography.footnote, color = colors.dangerDefault)
                    }
                }
                if (state?.authRequired == true) {
                    item(key = "auth-required") {
                        ProviderCardGroup {
                            ProviderNavRow(
                                title = stringResource(R.string.settings_agent_auth_required),
                                icon = LodyIcons.Key,
                                iconTint = colors.warningDefault,
                                showChevron = false,
                                onClick = null,
                            )
                        }
                    }
                }
                item(key = "no-machines") {
                    ProviderCardGroup {
                        ProviderNavRow(
                            title = stringResource(if (state?.busy == true) R.string.settings_agent_loading else R.string.settings_agent_no_machines),
                            icon = LodyIcons.Machine,
                            showChevron = false,
                            onClick = null,
                        )
                    }
                }
            }
        } else {
            val selectedIndex = machines.indexOfFirst { it.id == machine.id }.coerceAtLeast(0)
            val stripState = rememberLazyListState()
            val pagerState = rememberPagerState(initialPage = selectedIndex) { machines.size }
            val pagerScope = rememberCoroutineScope()
            var pendingTargetMachineId by remember { mutableStateOf<String?>(null) }
            var anchoringPage by remember { mutableStateOf(false) }
            val currentMachines by rememberUpdatedState(machines)
            val currentMachineId by rememberUpdatedState(machine.id)
            val currentPendingId by rememberUpdatedState(pendingTargetMachineId)
            val currentAnchoring by rememberUpdatedState(anchoringPage)

            LaunchedEffect(selectedIndex) {
                stripState.animateScrollToItem(selectedIndex)
            }
            LaunchedEffect(machines, machine.id) {
                val targetIndex = machines.indexOfFirst { it.id == machine.id }
                if (targetIndex < 0) {
                    pendingTargetMachineId = null
                    return@LaunchedEffect
                }
                if (pendingTargetMachineId != null) {
                    if (pendingTargetMachineId == machine.id && pagerState.currentPage == targetIndex && !pagerState.isScrollInProgress) {
                        pendingTargetMachineId = null
                    }
                    return@LaunchedEffect
                }
                if (pagerState.currentPage != targetIndex && !pagerState.isScrollInProgress) {
                    anchoringPage = true
                    try {
                        pagerState.scrollToPage(targetIndex)
                    } finally {
                        anchoringPage = false
                    }
                }
            }
            LaunchedEffect(pagerState) {
                snapshotFlow { pagerState.currentPage }
                    .drop(1)
                    .collect { page ->
                        if (currentAnchoring || currentPendingId != null) return@collect
                        val target = currentMachines.getOrNull(page) ?: return@collect
                        if (target.id != currentMachineId) {
                            onSelectMachine(target.id)
                        }
                    }
            }

            Column(Modifier.fillMaxSize()) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = padding.calculateTopPadding() + LodySpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
                ) {
                    if (state?.error != null) {
                        Text(providerError(state.error), Modifier.padding(horizontal = LodyLayout.screenPaddingX), style = LodyTheme.typography.footnote, color = colors.dangerDefault)
                    }
                    if (state?.authRequired == true) {
                        ProviderCardGroup {
                            ProviderNavRow(
                                title = stringResource(R.string.settings_agent_auth_required),
                                icon = LodyIcons.Key,
                                iconTint = colors.warningDefault,
                                showChevron = false,
                                onClick = null,
                            )
                        }
                    }
                    // Horizontal 1-tap Machine Pill Strip (icon + presence dot + name + lock, zero prose)
                    LazyRow(
                        state = stripState,
                        contentPadding = PaddingValues(horizontal = LodyLayout.screenPaddingX),
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        items(machines, key = { "chip-${it.id}" }) { item ->
                            MachineChip(
                                machine = item,
                                cloudInfo = cloudInfoMap[item.id],
                                selected = item.id == machine.id,
                                onClick = {
                                    val clickedIndex = machines.indexOfFirst { it.id == item.id }
                                    pendingTargetMachineId = item.id
                                    onSelectMachine(item.id)
                                    if (clickedIndex >= 0) {
                                        pagerScope.launch {
                                            try {
                                                pagerState.animateScrollToPage(clickedIndex)
                                            } finally {
                                                if (pendingTargetMachineId == item.id) pendingTargetMachineId = null
                                            }
                                        }
                                    }
                                },
                            )
                        }
                    }
                }

                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .handoffBackSwipeAtLeadingEdge(
                            canSwipeBack = {
                                pagerState.currentPage == 0 && pagerState.currentPageOffsetFraction <= 0f
                            },
                        ),
                    key = { index -> machines.getOrNull(index)?.id ?: "missing-$index" },
                    userScrollEnabled = machines.size > 1,
                    overscrollEffect = null,
                    beyondViewportPageCount = 1,
                ) { page ->
                    val pageMachine = machines.getOrNull(page) ?: return@HorizontalPager
                    val pageCloudInfo = cloudInfoMap[pageMachine.id]
                    val pageCanChange = state?.canChange(pageMachine, readyCloudIds) == true
                    val pageBlock = agentMachineBlock(pageMachine, readyCloudIds)
                    val pageProviders = data?.providers.orEmpty().filter {
                        it.machineId == pageMachine.id && !(it.cliType == "builtin" && it.agentType == "sorbet")
                    }
                    val pageSetups = data?.setups.orEmpty().filter {
                        it.machineId == pageMachine.id && it.agentType != "sorbet"
                    }
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            top = LodySpacing.lg,
                            bottom = padding.calculateBottomPadding() + LodySpacing.xxl,
                        ),
                        verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
                    ) {
                        if (pageCloudInfo != null && pageCloudInfo.displayState != CloudMachineDisplayState.AWAKE) {
                            item(key = "cloud-waking-hint") {
                                LodyFormNotice(
                                    lines = listOf(stringResource(R.string.cloud_machines_waking_agent_config_hint)),
                                    tone = LodyNoticeTone.Warning,
                                    modifier = Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                                )
                            }
                        }

                        // Providers Card (unreleased Lody Agent / sorbet hidden on mobile)
                        item(key = "providers-card") {
                            ProviderCardGroup(stringResource(R.string.settings_agent_providers)) {
                                // The machine keeps every launch field itself; say why this device may not change them.
                                pageBlock?.let { block ->
                                    ProviderNavRow(
                                        title = agentBlockMessage(block, pageMachine),
                                        icon = if (block == AgentMachineBlock.Offline) LodyIcons.WifiOff else LodyIcons.Lock,
                                        showChevron = false,
                                        onClick = null,
                                    )
                                    ProviderCardDivider()
                                }
                                if (pageProviders.isEmpty()) {
                                    ProviderNavRow(
                                        title = stringResource(R.string.settings_agent_empty),
                                        icon = if (pageMachine.readOnly) LodyIcons.Lock else if (pageMachine.id in cloudInfoMap) LodyIcons.Cloud else if (pageMachine.online) LodyIcons.Plus else LodyIcons.Machine,
                                        showChevron = pageCanChange,
                                        enabled = pageCanChange,
                                        onClick = if (pageCanChange) onAdd else null,
                                    )
                                } else {
                                    pageProviders.forEachIndexed { index, provider ->
                                        ProviderRow(
                                            provider = provider,
                                            // A blocked machine's providers are read-only: icon and name, nothing to open.
                                            blocked = pageBlock != null,
                                            quotas = if (pageBlock != null) emptyList() else home.snapshot?.agentUsage?.get(pageMachine.id)?.forProvider(provider).orEmpty(),
                                            subtitle = if (state?.isRefreshing(provider) == true) refreshLine(state.progressFor(provider)) else null,
                                            actions = state?.rowActions(pageMachine, provider, readyCloudIds) ?: ProviderRowActions(false, false, false, false, false),
                                            onEdit = { onEditProvider(provider) },
                                            onUsage = { onUsage(provider) },
                                            onRefresh = { onRefreshProvider(provider) },
                                            onDelete = { onDeleteProvider(provider) },
                                        )
                                        if (index < pageProviders.lastIndex) ProviderCardDivider(startInset = ProviderRowDividerStartInset)
                                    }
                                }
                            }
                        }

                        // Pending Setups Card; a blocked machine shows only its providers' names, as on iOS and desktop.
                        if (pageBlock == null && pageSetups.isNotEmpty()) {
                            item(key = "setups-card") {
                                ProviderCardGroup(stringResource(R.string.settings_agent_setups)) {
                                    pageSetups.forEachIndexed { index, setup ->
                                        SetupRow(
                                            setup = setup,
                                            canManage = pageCanChange,
                                            supportsSetup = pageMachine.supportsSetup,
                                            onRetry = { onRetrySetup(setup) },
                                            onDelete = { onDeleteSetup(setup) },
                                            // Desktop's setup row signs in right there: the Agent is not listed until it has.
                                            onSignIn = { onSignInSetup(setup) }.takeIf {
                                                setup.status == "awaiting-auth" && pageCanChange && pageMachine.supportsAuthentication
                                            },
                                        )
                                        if (index < pageSetups.lastIndex) ProviderCardDivider(startInset = ProviderRowDividerStartInset)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        // The row owns probe progress. Other reads and writes use the gap below the header
        // so the subsequent list reload cannot push the provider buttons down.
        if (state?.busy == true && state.refreshingKeys.isEmpty()) {
            LinearProgressIndicator(
                Modifier.fillMaxWidth().padding(top = padding.calculateTopPadding())
                    .padding(horizontal = LodyLayout.screenPaddingX).clip(RoundedCornerShape(LodyRadius.full)),
                color = colors.accentFg,
                trackColor = colors.fillTertiary,
            )
        }
    }
}

@Composable
private fun MachineChip(
    machine: ProviderMachine,
    cloudInfo: CloudMachineDisplayInfo? = null,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    val bg = if (selected) colors.accentSolid else colors.bgRaised
    val fg = if (selected) colors.textOnAccent else colors.textPrimary
    val subtleFg = if (selected) colors.textOnAccent.copy(alpha = 0.78f) else colors.iconSecondary
    val online = cloudInfo?.let { it.displayState == CloudMachineDisplayState.AWAKE } ?: machine.online
    Row(
        Modifier
            .height(36.dp)
            .clip(RoundedCornerShape(LodyRadius.full))
            .background(bg)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        PresenceDot(online)
        Icon(if (cloudInfo != null) LodyIcons.Cloud else machineIcon(machine), null, Modifier.size(14.dp), tint = subtleFg)
        Text(
            machine.name.ifBlank { machine.id },
            style = LodyTheme.typography.footnote.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (machine.readOnly && (machine.agentBlock ?: "not-owner") == "not-owner") {
            Icon(LodyIcons.Lock, null, Modifier.size(12.dp), tint = subtleFg)
        }
    }
}

@Composable
private fun SetupRow(
    setup: ProviderSetup,
    canManage: Boolean,
    supportsSetup: Boolean,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
    onSignIn: (() -> Unit)? = null,
) {
    val colors = LodyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Box(
            Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(LodyRadius.sm))
                .background(colors.fillTertiary),
            contentAlignment = Alignment.Center,
        ) {
            AgentMark("builtin", setup.agentType, colors.textSecondary, Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs)) {
            Text(setup.name, style = LodyTheme.typography.body, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = setupStatus(setup.status),
                style = LodyTheme.typography.caption,
                color = when (setup.status) {
                    "failed" -> colors.dangerDefault
                    "awaiting-auth" -> colors.warningDefault
                    else -> colors.accentFg
                },
            )
        }
        if (onSignIn != null) {
            IconButton(onClick = onSignIn) {
                Icon(LodyIcons.Key, stringResource(R.string.settings_agent_sign_in), Modifier.size(LodyIconSize.sm), tint = colors.accentFg)
            }
        }
        if (setup.canRetry) {
            IconButton(enabled = canManage && supportsSetup, onClick = onRetry) {
                Icon(LodyIcons.Refresh, stringResource(R.string.settings_agent_retry), Modifier.size(LodyIconSize.sm), tint = colors.accentFg)
            }
        }
        if (setup.canDelete) {
            IconButton(enabled = canManage, onClick = onDelete) {
                Icon(LodyIcons.Trash, stringResource(R.string.settings_agent_remove), Modifier.size(LodyIconSize.sm), tint = colors.dangerDefault)
            }
        }
    }
}

/** The first machine the user manages, else the first listed. */
internal fun defaultProviderMachine(machines: List<ProviderMachine>): ProviderMachine? =
    machines.firstOrNull { !it.readOnly } ?: machines.firstOrNull()

/** The chosen (or pinned default) machine while it is listed, else [defaultProviderMachine]. */
internal fun selectedProviderMachine(machines: List<ProviderMachine>, machineId: String?): ProviderMachine? =
    machines.find { it.id == machineId } ?: defaultProviderMachine(machines)

/**
 * Desktop `provider-row.tsx` meta line, joined with " · ": the review notice, the kind ("Custom" or
 * "ACP Provider"; none for a built-in) and, for plain Codex, Claude, Grok and MiniMax built-ins, the account.
 */
@Composable
internal fun providerRowFacts(provider: AgentProvider): String? {
    val review = if (provider.needsReview) stringResource(R.string.settings_agent_needs_review) else null
    val kind = when (provider.cliType) {
        "builtin" -> null
        "custom" -> stringResource(R.string.settings_agent_kind_custom)
        else -> stringResource(R.string.settings_agent_kind_registry)
    }
    val account = when (providerAccountFact(provider)) {
        ProviderAccountFact.CustomApi -> stringResource(R.string.settings_agent_codex_custom_api)
        ProviderAccountFact.Isolated -> stringResource(R.string.settings_agent_provider_isolated_account)
        ProviderAccountFact.IsolatedShared -> stringResource(R.string.settings_agent_provider_isolated_shared)
        ProviderAccountFact.MachineDefault -> stringResource(R.string.settings_agent_provider_machine_default)
        null -> null
    }
    return listOfNotNull(review, kind, account).joinToString(" · ").ifEmpty { null }
}

/** "Reading options for <model> (3/40)" while a refresh reads models; "Refreshing models and modes…" before the first. */
@Composable
internal fun refreshLine(progress: RuntimeEvent.ProviderRefreshProgress?): String =
    if (progress == null) stringResource(R.string.settings_agent_refreshing_models)
    else stringResource(R.string.settings_agent_reading_model_options, progress.modelName, progress.index, progress.total)

@Composable
internal fun PresenceDot(online: Boolean) {
    Box(Modifier.size(LodySize.dot).background(if (online) LodyTheme.colors.successDefault else LodyTheme.colors.textTertiary, CircleShape))
}

@Composable
private fun setupStatus(status: String): String = stringResource(when (status) {
    "queued" -> R.string.settings_agent_setup_queued
    "preparing-runtime" -> R.string.settings_agent_setup_preparing
    "verifying" -> R.string.settings_agent_setup_verifying
    "awaiting-auth" -> R.string.settings_agent_auth_required
    "failed" -> R.string.settings_agent_setup_failed
    else -> R.string.settings_agent_setup_pending
})

/** Why this device may not add, change or remove the machine's Agents ([agentMachineBlock]). */
@Composable
private fun agentBlockMessage(block: AgentMachineBlock, machine: ProviderMachine): String = when (block) {
    AgentMachineBlock.NotOwner -> stringResource(R.string.settings_agent_not_owner)
    AgentMachineBlock.Outdated -> stringResource(R.string.settings_agent_blocked_outdated)
    AgentMachineBlock.Offline -> stringResource(R.string.settings_agent_blocked_offline, machine.name.ifBlank { machine.id }, "lody daemon start")
    AgentMachineBlock.Encrypted -> stringResource(R.string.settings_agent_blocked_encrypted)
}

/** "Last read 5 minutes ago": the machine's last read of a provider's models and modes. */
internal fun relativeReadTime(at: Long, now: Long = System.currentTimeMillis()): String =
    DateUtils.getRelativeTimeSpanString(at, now, DateUtils.MINUTE_IN_MILLIS).toString()

/** The toast text for [ProviderRefreshMessage]: a title, then the reason and the cached list's age on their own lines. */
internal fun providerRefreshToast(resources: Resources, name: String, message: ProviderRefreshMessage): String =
    if (message.success) resources.getString(R.string.settings_agent_refresh_success, name)
    else listOfNotNull(
        resources.getString(R.string.settings_agent_refresh_failed_title, name),
        message.reason?.let(resources::getString),
        message.previousReadAt?.let { resources.getString(R.string.settings_agent_previous_model_list, relativeReadTime(it)) },
    ).joinToString("\n")

/** Glass toasts for this page, as Settings › Machines shows them. */
@Composable
private fun AgentSettingsToastHost(snackbar: SnackbarHostState, modifier: Modifier) {
    val pageColor = LodyTheme.colors.bgBase
    CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides pageColor) {
        SnackbarHost(hostState = snackbar, modifier = modifier.navigationBarsPadding().padding(bottom = LodySpacing.lg)) { data ->
            LodyGlassNotice(data)
        }
    }
}

@Composable
internal fun providerError(code: String?): String = stringResource(providerErrorRes(code))

internal fun providerErrorRes(code: String?): Int = when (code) {
    "provider_load_failed" -> R.string.settings_agent_load_failed
    "setting_conflict", "provider_conflict", "provider_not_found" -> R.string.settings_agent_conflict
    "setting_read_only", "provider_read_only", "provider_not_owner" -> R.string.settings_agent_read_only
    "machine_outdated" -> R.string.settings_agent_blocked_outdated
    "agent_config_channel_unavailable" -> R.string.settings_agent_blocked_encrypted
    "machine_unavailable" -> R.string.settings_agent_offline_write
    "invalid_provider_env" -> R.string.settings_agent_invalid_env
    "invalid_provider_credential" -> R.string.settings_agent_invalid_credential
    "invalid_provider_preset" -> R.string.settings_agent_invalid_preset
    "invalid_provider_endpoint" -> R.string.settings_agent_invalid_endpoint
    "provider_refresh_failed" -> R.string.settings_agent_refresh_failed
    "invalid_provider", "invalid_provider_command", "provider_not_supported", "provider_setup_unsupported",
    "provider_title_managed", "provider_identity_immutable" -> R.string.settings_agent_invalid_settings
    else -> R.string.settings_agent_write_unknown
}

private val ProviderRowIconSize = 36.dp
private val ProviderRowTextStartInset = ProviderRowIconSize + LodySpacing.md
private val ProviderRowDividerStartInset = LodySpacing.lg + ProviderRowTextStartInset

/** Compact trailing action inside a provider row that keeps a 40 dp tap target without Material's 48 dp horizontal bloat. */
@Composable
private fun ProviderRowActionButton(
    enabled: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.size(LodySize.controlMd).clip(CircleShape),
            content = content,
        )
    }
}

/** Rounded brand mark, name, kind/progress, trailing refresh & disclosure chevron, with full-width quota strip below and long-press actions matching iOS. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ProviderRow(
    provider: AgentProvider,
    blocked: Boolean = false,
    quotas: List<UsageQuota>,
    subtitle: String?,
    actions: ProviderRowActions,
    onEdit: () -> Unit,
    onUsage: () -> Unit,
    onRefresh: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LodyTheme.colors
    val haptics = LocalHapticFeedback.current
    var menu by remember(provider.id) { mutableStateOf(false) }
    val meta = if (blocked) null else subtitle ?: providerRowFacts(provider)
    val refreshLabel = stringResource(R.string.settings_agent_refresh_models)
    val refreshDescription = provider.capabilitiesReadAt?.let { "$refreshLabel, ${stringResource(R.string.settings_agent_last_read, relativeReadTime(it))}" } ?: refreshLabel
    Box(Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .combinedClickable(
                    enabled = !blocked,
                    role = Role.Button,
                    onClick = onEdit,
                    onLongClick = if (actions.menuEnabled) {
                        {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            menu = true
                        }
                    } else {
                        null
                    },
                )
                .padding(start = LodySpacing.lg, end = LodySpacing.lg, top = LodySpacing.md, bottom = LodySpacing.md),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = LodySize.controlMd),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(ProviderRowIconSize)
                        .clip(RoundedCornerShape(LodyRadius.sm))
                        .background(colors.fillTertiary),
                    contentAlignment = Alignment.Center,
                ) {
                    AgentMark(provider.cliType, provider.agentType, colors.textPrimary, Modifier.size(20.dp))
                }
                Column(
                    Modifier
                        .weight(1f)
                        .padding(start = LodySpacing.md, end = LodySpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
                ) {
                    Text(provider.name, style = LodyTheme.typography.body, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!meta.isNullOrBlank()) {
                        Text(
                            meta,
                            style = LodyTheme.typography.footnote.copy(lineBreak = LineBreak.Heading),
                            color = colors.textSecondary,
                            maxLines = if (subtitle == null) 1 else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (actions.refreshVisible) {
                    // Quiet trailing Refresh button inside the chevron, matching iOS; while this provider
                    // refreshes the glyph turns into progress and the secondary line names the model being read.
                    ProviderRowActionButton(enabled = actions.refreshEnabled, onClick = onRefresh) {
                        if (actions.refreshing) {
                            CircularProgressIndicator(Modifier.size(LodyIconSize.sm), color = colors.iconSecondary, strokeWidth = 1.5.dp)
                        } else {
                            Icon(
                                LodyIcons.Refresh,
                                refreshDescription,
                                Modifier.size(LodyIconSize.sm),
                                tint = if (actions.refreshEnabled) colors.iconSecondary else colors.iconTertiary,
                            )
                        }
                    }
                }
                if (!blocked) Icon(LodyIcons.Forward, null, Modifier.padding(start = LodySpacing.xs).size(LodyIconSize.sm), tint = colors.iconTertiary)
            }
            // Quota takes the full-width line below the identity row (aligned with the provider name)
            // so neither the title nor the quota meters squeeze each other.
            if (!blocked && quotas.isNotEmpty()) {
                ProviderQuotaLine(
                    quotas = quotas,
                    onClick = onUsage,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = ProviderRowTextStartInset),
                )
            }
        }
        if (actions.menuVisible && !blocked) {
            Box(Modifier.align(Alignment.TopEnd).padding(end = LodySpacing.lg)) {
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.settings_agent_edit)) },
                        leadingIcon = { Icon(LodyIcons.Edit, null, Modifier.size(LodyIconSize.sm)) },
                        onClick = { menu = false; onEdit() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.settings_agent_delete), color = colors.dangerDefault) },
                        leadingIcon = { Icon(LodyIcons.Trash, null, Modifier.size(LodyIconSize.sm), tint = colors.dangerDefault) },
                        onClick = { menu = false; onDelete() },
                    )
                }
            }
        }
    }
}
