package app.lody.android.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.lody.android.R
import app.lody.android.LodyApplication
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.cloud.CloudMachineDisplayInfo
import app.lody.android.cloud.CloudMachineDisplayState
import app.lody.android.cloud.CloudMachineFormatting
import app.lody.android.cloud.CloudMachinesRepository
import app.lody.android.chat.pageHeaderFade
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LodySettingsSwitch
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem as DropdownMenuItem
import app.lody.android.designsystem.LodyElevations
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodyMenuIcon
import app.lody.android.designsystem.LodyMenuIcons
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodyRoundGlassButton
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyBackdropSource
import app.lody.android.designsystem.lodyFloatingCapsule
import app.lody.android.designsystem.lodyFloatingSurface
import app.lody.android.designsystem.lodyGlassPress
import app.lody.android.designsystem.rememberLodyBackdrop
import app.lody.android.designsystem.rememberLodyGlassPress
import app.lody.android.navigation.BackGestureContent
import app.lody.android.navigation.pushTransition
import app.lody.android.navigation.rememberBackGesture
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.launch

private sealed interface MachineRoute {
    val depth: Int

    data object List : MachineRoute { override val depth = 0 }
    data class Detail(val machineId: String) : MachineRoute { override val depth = 1 }
    data class Rename(val machineId: String) : MachineRoute { override val depth = 2 }
    data class Folders(val machineId: String) : MachineRoute { override val depth = 2 }
    data class Agents(val machineId: String) : MachineRoute { override val depth = 2 }
}

private sealed interface PingState {
    data object Idle : PingState
    data object Pinging : PingState
    data class Done(val outcome: MachinePingOutcome) : PingState
}

/**
 * Settings › Machines: a headerless two-group list (mine, then teammates'/workspace cloud machines),
 * a hero-led detail with only the rows the user can act on (including Cloud Compute wake/sleep),
 * and Rename / Folders / Agents. All floating chrome uses `LodyGlass` over a live screen backdrop.
 */
@Composable
internal fun MachinesScreen(
    service: MachinesService?,
    scope: RuntimeScope?,
    workspace: Workspace?,
    cache: SettingsSnapshotStore?,
    onBack: () -> Unit,
) {
    val encrypted = workspace?.contentMode == WorkspaceContentMode.E2EE
    val allowCloud = workspace?.contentMode == WorkspaceContentMode.PLAINTEXT
    val tasks = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var snapshot by remember(scope, encrypted) { mutableStateOf<MachinesSnapshot?>(null) }
    var live by remember(scope, encrypted) { mutableStateOf(false) }
    var loading by remember(scope, encrypted) { mutableStateOf(true) }
    var failed by remember(scope, encrypted) { mutableStateOf(false) }
    var pulling by remember(scope, encrypted) { mutableStateOf(false) }
    var query by remember(scope, encrypted) { mutableStateOf("") }
    var route by remember(scope, encrypted) { mutableStateOf<MachineRoute>(MachineRoute.List) }
    var renameDirty by remember(scope, encrypted) { mutableStateOf(false) }
    var requestVersion by remember(scope, encrypted) { mutableIntStateOf(0) }
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val cloudRepo = remember(appContext) { runCatching { (appContext as? LodyApplication)?.cloudMachines }.getOrNull() }
    val cloudInfoMap by remember(cloudRepo, scope?.workspaceId, allowCloud) {
        val wsId = scope?.workspaceId
        if (allowCloud && cloudRepo != null && !wsId.isNullOrEmpty()) {
            cloudRepo.observeDisplayInfo(wsId)
        } else {
            kotlinx.coroutines.flow.emptyFlow()
        }
    }.collectAsState(initial = emptyMap())

    val resolved = remember(snapshot, cloudInfoMap, allowCloud) {
        snapshot?.let { MachinesProjection.resolve(it, cloudInfoMap, allowCloud = allowCloud) }.orEmpty()
    }

    fun refresh(userInitiated: Boolean = false) {
        if (service == null || scope == null) {
            loading = false
            pulling = false
            failed = true
            return
        }
        val version = ++requestVersion
        loading = true
        pulling = userInitiated
        tasks.launch {
            try {
                val loaded = service.load(scope, encrypted)
                if (requestVersion != version) return@launch
                snapshot = loaded
                live = true
                failed = false
                cache?.writeSettings(scope, "machines", MachinesSnapshotJson.encode(loaded))
                if (allowCloud && cloudRepo != null) {
                    if (loaded.presenceLive) {
                        cloudRepo.updateRealOnlineMachineIds(
                            scope.workspaceId,
                            loaded.machines.filter { it.online }.mapTo(linkedSetOf()) { it.id },
                        )
                    }
                    tasks.launch {
                        try {
                            cloudRepo.refresh(scope, force = userInitiated)
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                        }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (requestVersion != version) return@launch
                failed = true
            } finally {
                if (requestVersion == version) {
                    loading = false
                    pulling = false
                }
            }
        }
    }

    /** Applies a confirmed write locally so the UI does not wait for the follow-up read. */
    fun patch(transform: (MachinesSnapshot) -> MachinesSnapshot) {
        snapshot = snapshot?.let(transform)
    }

    LaunchedEffect(service, scope, encrypted) {
        if (service == null || scope == null) {
            loading = false
            failed = true
            return@LaunchedEffect
        }
        val cached = cache?.readSettings(scope, "machines")?.let(MachinesSnapshotJson::decode)
        if (cached != null && cached.userId == scope.accountId && cached.workspaceId == scope.workspaceId &&
            cached.encrypted == encrypted && snapshot == null
        ) {
            snapshot = cached
        }
        refresh(userInitiated = false)
    }

    fun parentOf(current: MachineRoute): MachineRoute? = when (current) {
        MachineRoute.List -> null
        is MachineRoute.Detail -> MachineRoute.List
        is MachineRoute.Rename -> MachineRoute.Detail(current.machineId)
        is MachineRoute.Folders -> MachineRoute.Detail(current.machineId)
        is MachineRoute.Agents -> MachineRoute.Detail(current.machineId)
    }

    // Unsaved Rename edits keep the page: its own handler asks before discarding.
    val backGesture = rememberBackGesture(
        enabled = route != MachineRoute.List && !(route is MachineRoute.Rename && renameDirty),
        pages = { parentOf(route)?.let { route to it } },
        onBack = { parentOf(route)?.let { route = it } },
    )

    val pageColor = LodyTheme.colors.bgBase
    Box(Modifier.fillMaxSize().background(pageColor)) {
        BackGestureContent(
            route,
            backGesture,
            isRoot = { it == MachineRoute.List },
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { pushTransition(popping = targetState.depth < initialState.depth) },
            label = "machines-navigation",
        ) { current ->
            val machine = (current as? MachineRoute.Detail)?.machineId
                ?: (current as? MachineRoute.Rename)?.machineId
                ?: (current as? MachineRoute.Folders)?.machineId
                ?: (current as? MachineRoute.Agents)?.machineId
            val target = machine?.let { id -> resolved.firstOrNull { it.id == id } }
            val snap = snapshot
            if (current != MachineRoute.List && (target == null || snap == null || service == null || scope == null)) {
                LaunchedEffect(current) { if (route == current) route = MachineRoute.List }
                Box(Modifier.fillMaxSize().background(pageColor))
                return@BackGestureContent
            }
            when (current) {
                MachineRoute.List -> MachinesListPage(
                    hasSnapshot = snapshot != null,
                    resolved = resolved,
                    live = live,
                    loading = loading,
                    failed = failed,
                    pulling = pulling,
                    query = query,
                    onQueryChange = { query = it },
                    onRefresh = { refresh(userInitiated = it) },
                    onOpenMachine = { route = MachineRoute.Detail(it) },
                    pingLatency = { id -> scope?.let { MachinePingLatencies.get(it, id) } },
                    onBack = onBack,
                )

                is MachineRoute.Detail -> MachineDetailPage(
                    machine = target!!,
                    snapshot = snap!!,
                    live = live,
                    service = service!!,
                    scope = scope!!,
                    cloudRepo = cloudRepo,
                    snackbar = snackbar,
                    onBack = { route = MachineRoute.List },
                    onRename = { route = MachineRoute.Rename(target.id) },
                    onOpenFolders = { route = MachineRoute.Folders(target.id) },
                    onOpenAgents = { route = MachineRoute.Agents(target.id) },
                    onShared = { shared ->
                        patch { s ->
                            val others = s.overlay.visibility.filterNot { it.machineId == target.id }
                            val record = MachineVisibilityRecord(target.id, target.ownerUserId, shared, System.currentTimeMillis().toDouble())
                            s.copy(overlay = s.overlay.copy(visibility = others + record))
                        }
                        refresh()
                    },
                    onRemoved = {
                        patch { s -> s.copy(machines = s.machines.filterNot { it.id == target.id }) }
                        route = MachineRoute.List
                        refresh()
                    },
                )

                is MachineRoute.Rename -> MachineRenamePage(
                    machine = target!!,
                    service = service!!,
                    scope = scope!!,
                    snackbar = snackbar,
                    onDirtyChange = { renameDirty = it },
                    onClose = { route = MachineRoute.Detail(target.id) },
                    onSaved = { name ->
                        patch { s -> s.copy(machines = s.machines.map { if (it.id == target.id) it.copy(name = name) else it }) }
                        renameDirty = false
                        route = MachineRoute.Detail(target.id)
                        refresh()
                    },
                )

                is MachineRoute.Folders -> MachineFoldersPage(target!!, onBack = { route = MachineRoute.Detail(target.id) })
                is MachineRoute.Agents -> MachineAgentsPage(target!!, onBack = { route = MachineRoute.Detail(target.id) })
            }
        }
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides pageColor) {
            SnackbarHost(
                hostState = snackbar,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = LodySpacing.lg),
            ) { data ->
                Box(
                    Modifier
                        .padding(horizontal = LodyLayout.screenPaddingX)
                        .lodyFloatingCapsule(elevation = LodyElevations.md, fillAlpha = LodyOpacity.glassControlFill)
                        .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                ) {
                    Text(
                        data.visuals.message,
                        style = LodyTheme.typography.footnote,
                        color = LodyTheme.colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

// region Glass page scaffold

private val FloatingTopBarHeight = LodySize.controlLg + LodySpacing.sm * 2
private val FloatingSearchHeight = LodySize.controlMd + LodySpacing.md

/**
 * Full-screen page with a live [rememberLodyBackdrop] source under floating glass chrome.
 * All glass controls live in [header] (outside `.lodyBackdropSource`) so they sample the
 * scrolling content cleanly on API 33+ and fall back gracefully on older devices.
 */
@Composable
private fun MachineGlassPage(
    extraTopSpace: Dp = 0.dp,
    header: @Composable () -> Unit,
    content: @Composable (PaddingValues) -> Unit,
) {
    val pageColor = LodyTheme.colors.bgBase
    val backdrop = rememberLodyBackdrop(pageColor)
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val contentPadding = PaddingValues(
        top = statusTop + FloatingTopBarHeight + extraTopSpace,
        bottom = navBottom + LodySpacing.xxl,
    )
    CompositionLocalProvider(LocalLodyBackdrop provides backdrop, LocalLodyGlassPage provides pageColor) {
        Box(Modifier.fillMaxSize().background(pageColor)) {
            Box(Modifier.fillMaxSize().lodyBackdropSource(backdrop)) {
                content(contentPadding)
            }
            Box(Modifier.align(Alignment.TopStart).fillMaxWidth()) {
                header()
            }
        }
    }
}

@Composable
private fun MachinesGlassTopBar(
    title: String?,
    onBack: () -> Unit,
    backIcon: ImageVector = LodyIcons.Back,
    backDescription: String = stringResource(R.string.settings_agent_back),
    backTag: String = "machines-back",
    backEnabled: Boolean = true,
    fadeBackground: Boolean = !title.isNullOrEmpty(),
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (fadeBackground) Modifier.pageHeaderFade() else Modifier)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
            .padding(horizontal = LodySpacing.sm, vertical = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        LodyRoundGlassButton(
            icon = backIcon,
            contentDescription = backDescription,
            onClick = onBack,
            enabled = backEnabled,
            visualSize = LodySize.controlMd,
            fillAlpha = LodyOpacity.glassControlFill,
            modifier = Modifier.testTag(backTag),
        )
        if (!title.isNullOrEmpty()) {
            Text(
                title,
                Modifier.weight(1f).padding(start = LodySpacing.xs).semantics { heading() },
                style = LodyTheme.typography.headline,
                color = LodyTheme.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        trailing?.invoke()
    }
}

@Composable
private fun GlassPillButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    prominent: Boolean = false,
    enabled: Boolean = true,
) {
    val colors = LodyTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val glassPress = rememberLodyGlassPress(interaction, enabled = enabled)
    val ink = when {
        !enabled -> colors.textDisabled
        destructive -> colors.dangerDefault
        prominent -> colors.accentDefault
        else -> colors.textPrimary
    }
    Box(
        modifier = modifier
            .heightIn(min = LodySize.controlMd)
            .lodyGlassPress(glassPress)
            .lodyFloatingCapsule(
                elevation = LodyElevations.sm,
                fillAlpha = LodyOpacity.glassControlFill,
                pressAmount = { glassPress.press },
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = LodyTheme.typography.bodyEmphasis, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// endregion

// region List

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MachinesListPage(
    hasSnapshot: Boolean,
    resolved: List<ResolvedMachine>,
    live: Boolean,
    loading: Boolean,
    failed: Boolean,
    pulling: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onRefresh: (Boolean) -> Unit,
    onOpenMachine: (String) -> Unit,
    pingLatency: (String) -> Int?,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val groups = remember(resolved) { MachinesProjection.groups(resolved) }
    val showSearch = hasSnapshot && groups.count > MachinesProjection.SEARCH_THRESHOLD
    val visible = remember(groups, query, showSearch) {
        if (showSearch) MachinesProjection.search(groups, query) else groups
    }

    MachineGlassPage(
        extraTopSpace = if (showSearch) FloatingSearchHeight else 0.dp,
        header = {
            Column(Modifier.fillMaxWidth().pageHeaderFade()) {
                MachinesGlassTopBar(
                    title = stringResource(R.string.machines_title),
                    onBack = onBack,
                    fadeBackground = false,
                )
                if (showSearch) {
                    MachineGlassSearchField(query = query, onChange = onQueryChange)
                }
            }
        },
    ) { contentPadding ->
        PullToRefreshBox(
            isRefreshing = pulling && loading,
            onRefresh = { onRefresh(true) },
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = contentPadding,
            ) {
                when {
                    !hasSnapshot && loading || hasSnapshot && resolved.isEmpty() && loading && !live -> item(key = "loading") {
                        Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                            LodyLoadingIndicator(Modifier.size(LodySize.controlMd).testTag("machines-loading"))
                        }
                    }

                    !hasSnapshot -> item(key = "unavailable") {
                        MachineStateView(
                            modifier = Modifier.fillParentMaxSize(),
                            icon = LodyIcons.WifiOff,
                            title = stringResource(R.string.machines_unavailable_title),
                            message = stringResource(R.string.machines_unavailable_message),
                            action = stringResource(R.string.machines_try_again) to { onRefresh(false) },
                        )
                    }

                    else -> {
                        if (failed && !loading) item(key = "refresh-failed") { RefreshFailedNotice(onRetry = { onRefresh(false) }) }
                        if (resolved.isEmpty()) {
                            item(key = "empty") {
                                MachineStateView(
                                    modifier = Modifier.fillParentMaxSize(),
                                    icon = LodyIcons.Desktop,
                                    title = stringResource(R.string.machines_empty_title),
                                    message = stringResource(R.string.machines_empty_message),
                                )
                            }
                        } else {
                            machineGroups(visible, pingLatency, onOpenMachine)
                            if (visible.count == 0) item(key = "no-results") {
                                Text(
                                    stringResource(R.string.machines_no_results),
                                    Modifier.fillMaxWidth().padding(vertical = LodySpacing.huge),
                                    style = LodyTheme.typography.body,
                                    color = colors.textSecondary,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Mine, then teammates', with only the section gap between them. */
private fun LazyListScope.machineGroups(groups: MachineGroups, pingLatency: (String) -> Int?, onOpen: (String) -> Unit) {
    listOf("mine" to groups.mine, "teammates" to groups.teammates).filter { it.second.isNotEmpty() }
        .forEachIndexed { index, (group, machines) ->
            item(key = "gap-$group") { Spacer(Modifier.height(if (index == 0) LodySpacing.xs else LodyLayout.sectionGap)) }
            items(machines, key = { "machine-${it.id}" }) { machine ->
                // The last Ping this session, while the machine is still online.
                MachineListRow(machine, latency = pingLatency(machine.id)?.takeIf { machine.isOnline }, onClick = { onOpen(machine.id) })
            }
        }
}

@Composable
private fun MachineListRow(machine: ResolvedMachine, latency: Int?, onClick: () -> Unit) {
    val colors = LodyTheme.colors
    val owner = if (machine.isOwn || machine.isCloud) null else machine.ownerDisplayName ?: stringResource(R.string.machines_owner_unknown)
    val cloudSubtitle = if (machine.isCloud) {
        machine.cloud?.let { info ->
            val stateLabel = if (info.displayState == CloudMachineDisplayState.PROVISIONING) {
                stringResource(CloudMachineFormatting.provisionStageLabelRes(info.provisionStage))
            } else {
                stringResource(CloudMachineFormatting.displayStateShortLabelRes(info.displayState))
            }
            "${stringResource(CloudMachineFormatting.shapeCompactLabelRes(info.shape))} · $stateLabel"
        } ?: stringResource(R.string.cloud_machines_badge_label)
    } else null
    val subtitle = cloudSubtitle ?: owner
    val presence = if (machine.isCloud && machine.cloud != null) {
        stringResource(CloudMachineFormatting.displayStateShortLabelRes(machine.cloud.displayState))
    } else presenceWord(machine.presence)
    val privateWord = stringResource(R.string.machines_private)
    val label = listOfNotNull(machine.displayName, subtitle, presence, privateWord.takeIf { machine.isPrivate }).joinToString(", ")
    Row(
        Modifier
            .padding(horizontal = LodySpacing.lg)
            .fillMaxWidth()
            .heightIn(min = if (subtitle == null) LodySize.controlLg else LodySize.listRowTwoLine)
            .testTag("machine:${machine.id}")
            .semantics(mergeDescendants = true) { contentDescription = label }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        MachineGlyph(machine)
        Column(Modifier.weight(1f)) {
            Text(
                machine.displayName,
                style = LodyTheme.typography.body,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = LodyTheme.typography.footnote,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (machine.isPrivate) {
            Icon(LodyIcons.Lock, null, Modifier.size(LodyIconSize.sm).testTag("machine-private"), tint = colors.textTertiary)
        }
        if (latency != null) {
            Text(
                stringResource(R.string.machines_ping_latency, latency),
                style = LodyTheme.typography.footnote,
                color = colors.textSecondary,
                maxLines = 1,
            )
        }
        Icon(LodyIcons.Forward, null, Modifier.size(LodyIconSize.sm), tint = colors.textTertiary)
    }
}

@Composable
private fun RefreshFailedNotice(onRetry: () -> Unit) {
    val colors = LodyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.sm)
            .lodyFloatingCapsule(fillAlpha = LodyOpacity.glassControlFill)
            .padding(start = LodySpacing.lg, end = LodySpacing.xs, top = LodySpacing.xs, bottom = LodySpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Icon(LodyIcons.Alert, null, Modifier.size(LodyIconSize.sm), tint = colors.warningDefault)
        Text(
            stringResource(R.string.machines_refresh_failed),
            Modifier.weight(1f),
            style = LodyTheme.typography.footnote,
            color = colors.textSecondary,
        )
        LodyRoundGlassButton(
            icon = LodyIcons.Refresh,
            contentDescription = stringResource(R.string.machines_try_again),
            onClick = onRetry,
            touchSize = LodySize.controlMd,
            visualSize = LodySize.controlSm,
            iconSize = LodyIconSize.sm,
            iconTint = colors.textSecondary,
            fillAlpha = LodyOpacity.glassControlFill,
            modifier = Modifier.testTag("machines-retry-inline"),
        )
    }
}

@Composable
private fun MachineGlassSearchField(query: String, onChange: (String) -> Unit) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Row(
        Modifier
            .padding(start = LodyLayout.screenPaddingX, end = LodyLayout.screenPaddingX, bottom = LodySpacing.md)
            .fillMaxWidth()
            .lodyFloatingCapsule(elevation = LodyElevations.sm, fillAlpha = LodyOpacity.glassControlFill)
            .heightIn(min = LodySize.controlMd)
            .padding(start = LodySpacing.md, end = LodySpacing.xs)
            .testTag("machines-search"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Icon(LodyIcons.Search, null, Modifier.size(LodyIconSize.sm), tint = colors.textSecondary)
        BasicTextField(
            value = query,
            onValueChange = onChange,
            singleLine = true,
            textStyle = type.body.copy(color = colors.textPrimary),
            cursorBrush = SolidColor(colors.accentDefault),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            modifier = Modifier.weight(1f),
            decorationBox = { inner ->
                if (query.isEmpty()) Text(stringResource(R.string.machines_search), style = type.body, color = colors.textPlaceholder)
                inner()
            },
        )
        if (query.isNotEmpty()) {
            LodyRoundGlassButton(
                icon = LodyIcons.Close,
                contentDescription = stringResource(R.string.home_search_clear),
                onClick = { onChange("") },
                touchSize = LodySize.controlSm,
                visualSize = 28.dp,
                iconSize = LodyIconSize.xs,
                iconTint = colors.textSecondary,
                fillAlpha = LodyOpacity.glassControlFill,
            )
        }
    }
}

// endregion

// region Detail

@Composable
private fun MachineDetailPage(
    machine: ResolvedMachine,
    snapshot: MachinesSnapshot,
    live: Boolean,
    service: MachinesService,
    scope: RuntimeScope,
    cloudRepo: CloudMachinesRepository?,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onRename: () -> Unit,
    onOpenFolders: () -> Unit,
    onOpenAgents: () -> Unit,
    onShared: (Boolean) -> Unit,
    onRemoved: () -> Unit,
) {
    val colors = LodyTheme.colors
    val resources = androidx.compose.ui.platform.LocalResources.current
    val tasks = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val permissions = MachinePermissions.resolve(machine, snapshot, live)
    val activeCloud = if (!snapshot.encrypted && machine.isCloud) machine.cloud else null
    var cloudBusy by remember(machine.id) { mutableStateOf(false) }
    val wakeFailedFallback = stringResource(R.string.cloud_machines_compute_wake_failed)
    val sleepFailedFallback = stringResource(R.string.cloud_machines_compute_sleep_failed)

    var menuOpen by remember { mutableStateOf(false) }
    var ping by remember(machine.id) { mutableStateOf<PingState>(PingState.Idle) }
    var revocable by remember(machine.id) { mutableIntStateOf(0) }
    var optimisticShare by remember(machine.id) { mutableStateOf<Boolean?>(null) }
    var shareBusy by remember(machine.id) { mutableStateOf(false) }
    var busy by remember(machine.id) { mutableStateOf(false) }
    var confirmRevoke by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }

    val copiedMsg = stringResource(R.string.machines_copied)
    val errors = machineErrorMessages()

    LaunchedEffect(machine.id, permissions.canRevoke) {
        revocable = if (permissions.canRevoke) {
            try { service.credentialCount(scope, machine.id) } catch (_: Exception) { 0 }
        } else 0
    }
    LaunchedEffect(permissions.canPing) { if (!permissions.canPing) ping = PingState.Idle }

    fun runPing() {
        if (ping == PingState.Pinging) return
        ping = PingState.Pinging
        tasks.launch {
            val outcome = machinePingOutcome { service.ping(scope, machine.id) }
            MachinePingLatencies.record(scope, machine.id, outcome)
            ping = PingState.Done(outcome)
        }
    }

    val showRevoke = permissions.canRevoke && revocable > 0
    val folders = machine.item.projects.size
    val agents = machine.item.agents.size

    MachineGlassPage(
        header = {
            MachinesGlassTopBar(
                title = null,
                onBack = onBack,
                backTag = "machine-detail-back",
                fadeBackground = false,
                trailing = {
                    Box {
                        LodyRoundGlassButton(
                            icon = LodyIcons.More,
                            contentDescription = stringResource(R.string.machines_more),
                            onClick = { menuOpen = true },
                            visualSize = LodySize.controlMd,
                            fillAlpha = LodyOpacity.glassControlFill,
                            modifier = Modifier.testTag("machine-more"),
                        )
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            if (permissions.canRename) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.machines_rename)) },
                                    leadingIcon = { LodyMenuIcon(LodyMenuIcons.Pencil) },
                                    onClick = { menuOpen = false; onRename() },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.machines_copy_id)) },
                                leadingIcon = { LodyMenuIcon(LodyMenuIcons.Docs) },
                                onClick = {
                                    menuOpen = false
                                    clipboard.setText(AnnotatedString(machine.id))
                                    tasks.launch { snackbar.showSnackbar(copiedMsg) }
                                },
                            )
                        }
                    }
                },
            )
        },
    ) { contentPadding ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            item(key = "hero") {
                MachineHero(machine, onClick = onRename.takeIf { permissions.canRename })
            }

            if (activeCloud != null) item(key = "cloud-compute") {
                val powerText = if (activeCloud.displayState == CloudMachineDisplayState.PROVISIONING) {
                    stringResource(CloudMachineFormatting.provisionStageLabelRes(activeCloud.provisionStage))
                } else {
                    stringResource(CloudMachineFormatting.displayStateLabelRes(activeCloud.displayState))
                }
                val specText = stringResource(CloudMachineFormatting.shapeLabelRes(activeCloud.shape))
                val regionText = CloudMachineFormatting.regionDisplayLabel(activeCloud.region)
                val sanitizedError = if (activeCloud.displayState == CloudMachineDisplayState.ERROR) {
                    activeCloud.sanitizedLastError(stringResource(R.string.cloud_machines_compute_error_fallback))
                } else null
                val wakingState = activeCloud.displayState == CloudMachineDisplayState.WAKING

                Column {
                    Text(
                        stringResource(R.string.cloud_machines_compute_title),
                        style = LodyTheme.typography.footnote,
                        color = colors.textTertiary,
                        modifier = Modifier
                            .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.xs)
                            .semantics { heading() },
                    )
                    SettingsGroup {
                        MachineLine(
                            title = stringResource(R.string.cloud_machines_compute_power_state_label),
                            icon = if (activeCloud.displayState == CloudMachineDisplayState.ASLEEP || activeCloud.displayState == CloudMachineDisplayState.STOPPING) {
                                LodyIcons.Moon
                            } else {
                                LodyIcons.Activity
                            },
                            subtitle = powerText,
                            tint = if (activeCloud.displayState == CloudMachineDisplayState.ERROR) colors.warningDefault else null,
                            chevron = false,
                        )
                        MachineLine(
                            title = stringResource(R.string.cloud_machines_compute_spec_label),
                            icon = LodyIcons.Cpu,
                            chevron = false,
                            trailing = {
                                Text(specText, style = LodyTheme.typography.body, color = colors.textSecondary)
                            },
                        )
                        if (regionText != null) {
                            MachineLine(
                                title = stringResource(R.string.cloud_machines_region_label),
                                icon = LodyIcons.Compass,
                                chevron = false,
                                trailing = {
                                    Text(regionText, style = LodyTheme.typography.body, color = colors.textSecondary)
                                },
                            )
                        }
                        if (sanitizedError != null) {
                            MachineLine(
                                title = stringResource(R.string.cloud_machines_power_state_error),
                                icon = LodyIcons.Alert,
                                tint = colors.warningDefault,
                                subtitle = sanitizedError,
                                chevron = false,
                            )
                        }
                        if (activeCloud.isWakeable || wakingState) {
                            val canWakeNow = activeCloud.isWakeable && !cloudBusy && !busy
                            MachineLine(
                                title = stringResource(
                                    if (wakingState) R.string.cloud_machines_waking_indicator else R.string.cloud_machines_compute_wake_action,
                                ),
                                icon = LodyIcons.Play,
                                tint = if (canWakeNow) colors.accentFg else colors.textTertiary,
                                enabled = canWakeNow,
                                chevron = false,
                                modifier = Modifier.testTag("machine-cloud-wake"),
                                onClick = {
                                    if (cloudRepo == null) return@MachineLine
                                    cloudBusy = true
                                    tasks.launch {
                                        try {
                                            cloudRepo.wakeManually(scope, machine.id)
                                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                            throw cancelled
                                        } catch (error: Throwable) {
                                            snackbar.showSnackbar(
                                                CloudMachineFormatting.mapOperationError(error, resources, wakeFailedFallback),
                                            )
                                        } finally {
                                            cloudBusy = false
                                        }
                                    }
                                },
                                trailing = {
                                    if (cloudBusy || wakingState) SmallSpinner()
                                },
                            )
                        }
                        if (live && activeCloud.displayState == CloudMachineDisplayState.AWAKE && snapshot.overlay.isWorkspaceAdmin) {
                            val canSleepNow = !cloudBusy && !busy
                            MachineLine(
                                title = stringResource(R.string.cloud_machines_compute_sleep_action),
                                icon = LodyIcons.Moon,
                                tint = if (canSleepNow) colors.textPrimary else colors.textTertiary,
                                enabled = canSleepNow,
                                chevron = false,
                                modifier = Modifier.testTag("machine-cloud-sleep"),
                                onClick = {
                                    if (cloudRepo == null) return@MachineLine
                                    cloudBusy = true
                                    tasks.launch {
                                        try {
                                            cloudRepo.sleepNow(scope, machine.id)
                                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                            throw cancelled
                                        } catch (error: Throwable) {
                                            snackbar.showSnackbar(
                                                CloudMachineFormatting.mapOperationError(error, resources, sleepFailedFallback),
                                            )
                                        } finally {
                                            cloudBusy = false
                                        }
                                    }
                                },
                                trailing = {
                                    if (cloudBusy) SmallSpinner()
                                },
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.cloud_machines_compute_auto_sleep_note),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.sm),
                    )
                }
            }

            if (permissions.canShare) item(key = "share") {
                SettingsGroup {
                    MachineSwitchLine(
                        title = stringResource(R.string.machines_share),
                        icon = LodyIcons.Users,
                        checked = optimisticShare ?: machine.sharedWithTeam,
                        enabled = !shareBusy,
                        modifier = Modifier.testTag("machine-share-switch"),
                        onCheckedChange = { next ->
                            shareBusy = true
                            optimisticShare = next
                            tasks.launch {
                                try {
                                    service.setShared(scope, machine.id, next)
                                    onShared(next)
                                } catch (error: Exception) {
                                    snackbar.showSnackbar(errors(error))
                                } finally {
                                    optimisticShare = null
                                    shareBusy = false
                                }
                            }
                        },
                    )
                }
            }

            if (folders > 0 || agents > 0) item(key = "resources") {
                SettingsGroup {
                    if (folders > 0) MachineLine(
                        title = stringResource(R.string.machines_folders),
                        icon = LodyIcons.Folder,
                        onClick = onOpenFolders,
                        trailing = { CountLabel(folders) },
                    )
                    if (agents > 0) MachineLine(
                        title = stringResource(R.string.machines_agents),
                        icon = LodyIcons.Sparkles,
                        onClick = onOpenAgents,
                        trailing = { CountLabel(agents) },
                    )
                }
            }

            if (permissions.canPing) item(key = "ping") {
                SettingsGroup {
                    MachineLine(
                        title = stringResource(R.string.machines_ping),
                        icon = LodyIcons.Activity,
                        modifier = Modifier.testTag("machine-ping"),
                        onClick = ::runPing,
                        chevron = false,
                        trailing = {
                            // Before this page pings, the last latency from this session shows.
                            val outcome = when (val state = ping) {
                                PingState.Idle -> MachinePingLatencies.get(scope, machine.id)?.let { MachinePingOutcome.Reached(it) }
                                PingState.Pinging -> null
                                is PingState.Done -> state.outcome
                            }
                            when {
                                ping == PingState.Pinging -> SmallSpinner()
                                outcome != null -> MachinePingText(outcome)
                            }
                        },
                    )
                }
            }

            if (showRevoke || permissions.canRemove) item(key = "destructive") {
                SettingsGroup {
                    if (showRevoke) MachineLine(
                        title = stringResource(R.string.machines_revoke),
                        icon = LodyIcons.Lock,
                        tint = colors.dangerDefault,
                        modifier = Modifier.testTag("machine-revoke"),
                        enabled = !busy,
                        chevron = false,
                        onClick = { confirmRevoke = true },
                    )
                    if (permissions.canRemove) MachineLine(
                        title = stringResource(R.string.machines_remove),
                        icon = LodyIcons.Trash,
                        tint = colors.dangerDefault,
                        modifier = Modifier.testTag("machine-remove"),
                        enabled = !busy,
                        chevron = false,
                        onClick = { confirmRemove = true },
                        trailing = { if (busy) SmallSpinner() },
                    )
                }
            }
        }
    }

    if (confirmRevoke) {
        GlassConfirmDialog(
            title = stringResource(R.string.machines_revoke_title),
            message = stringResource(R.string.machines_revoke_message, machine.displayName),
            dismissLabel = stringResource(R.string.settings_agent_cancel),
            confirmLabel = stringResource(R.string.machines_revoke_action),
            confirmTag = "machine-revoke-confirm",
            onDismiss = { confirmRevoke = false },
            onConfirm = {
                confirmRevoke = false
                busy = true
                tasks.launch {
                    try {
                        service.revokeCredentials(scope, machine.id)
                        revocable = 0
                    } catch (error: Exception) {
                        snackbar.showSnackbar(errors(error))
                    } finally {
                        busy = false
                    }
                }
            },
        )
    }

    if (confirmRemove) {
        GlassConfirmDialog(
            title = stringResource(R.string.machines_remove_title),
            message = stringResource(R.string.machines_remove_message, machine.displayName),
            dismissLabel = stringResource(R.string.settings_agent_cancel),
            confirmLabel = stringResource(R.string.machines_remove_action),
            confirmTag = "machine-remove-confirm",
            onDismiss = { confirmRemove = false },
            onConfirm = {
                confirmRemove = false
                busy = true
                tasks.launch {
                    try {
                        service.removeOffline(scope, machine.id, allowAdmin = !machine.isOwn && snapshot.overlay.isWorkspaceAdmin)
                        busy = false
                        onRemoved()
                    } catch (error: Exception) {
                        busy = false
                        snackbar.showSnackbar(errors(error))
                    }
                }
            },
        )
    }
}

/** Tile with the OS glyph and status dot, then the name and one secondary line; no card. */
@Composable
private fun MachineHero(machine: ResolvedMachine, onClick: (() -> Unit)?) {
    val colors = LodyTheme.colors
    val owner = if (machine.isOwn || machine.isCloud) null else machine.ownerDisplayName ?: stringResource(R.string.machines_owner_unknown)
    val cloudDetail = if (machine.isCloud) {
        machine.cloud?.let { info ->
            val stateLabel = if (info.displayState == CloudMachineDisplayState.PROVISIONING) {
                stringResource(CloudMachineFormatting.provisionStageLabelRes(info.provisionStage))
            } else {
                stringResource(CloudMachineFormatting.displayStateShortLabelRes(info.displayState))
            }
            listOfNotNull(
                stringResource(CloudMachineFormatting.shapeLabelRes(info.shape)),
                stateLabel,
                CloudMachineFormatting.regionDisplayLabel(info.region),
            ).joinToString(" · ")
        } ?: stringResource(R.string.cloud_machines_badge_label)
    } else null
    val secondary = cloudDetail ?: listOfNotNull(owner, machine.systemLine.takeIf { it.isNotBlank() }).joinToString(" · ")
    val presence = if (machine.isCloud && machine.cloud != null) {
        stringResource(CloudMachineFormatting.displayStateShortLabelRes(machine.cloud.displayState))
    } else presenceWord(machine.presence)
    val renameLabel = stringResource(R.string.machines_rename)
    Row(
        Modifier
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm)
            .fillMaxWidth()
            .clip(RoundedCornerShape(LodyRadius.lg))
            .testTag("machine-hero")
            .semantics(mergeDescendants = true) {
                heading()
                if (presence != null) stateDescription = presence
            }
            .then(if (onClick != null) Modifier.clickable(onClickLabel = renameLabel, role = Role.Button, onClick = onClick) else Modifier)
            .padding(LodySpacing.lg),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.lg),
    ) {
        Box(Modifier.size(LodySize.avatarXl)) {
            Box(
                Modifier.fillMaxSize().clip(RoundedCornerShape(LodyRadius.lg)).background(colors.fillSecondary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (machine.isCloud) LodyIcons.Cloud else machineGlyph(machine.osKind),
                    null,
                    Modifier.size(LodyIconSize.xl),
                    tint = colors.textSecondary,
                )
            }
            CloudAwareStatusDot(
                machine = machine,
                size = LodyIconSize.xs,
                ring = LodyStroke.focus,
                modifier = Modifier.align(Alignment.BottomEnd).offset(LodySpacing.xs, LodySpacing.xs),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs)) {
            Text(
                machine.displayName,
                style = LodyTheme.typography.title,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (secondary.isNotEmpty()) {
                Text(
                    secondary,
                    style = LodyTheme.typography.footnote,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Floating glass confirmation dialog sampling the screen's backdrop. */
@Composable
private fun GlassConfirmDialog(
    title: String,
    message: String? = null,
    dismissLabel: String,
    confirmLabel: String,
    dismissTag: String? = null,
    confirmTag: String,
    destructive: Boolean = true,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = LodyTheme.colors
    val shape = RoundedCornerShape(LodyRadius.xl)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides colors.bgBase) {
            Box(
                Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    )
                    .padding(horizontal = LodySpacing.xxl),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    Modifier
                        .widthIn(max = 340.dp)
                        .fillMaxWidth()
                        .lodyFloatingSurface(shape = shape, elevation = LodyElevations.lg, fillAlpha = LodyOpacity.glassControlFill)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
                        .padding(LodySpacing.xl),
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
                ) {
                    Text(title, style = LodyTheme.typography.headline, color = colors.textPrimary)
                    if (!message.isNullOrBlank()) {
                        Text(message, style = LodyTheme.typography.footnote, color = colors.textSecondary)
                    }
                    Spacer(Modifier.height(LodySpacing.xs))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        GlassPillButton(
                            label = dismissLabel,
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f).then(if (dismissTag != null) Modifier.testTag(dismissTag) else Modifier),
                        )
                        GlassPillButton(
                            label = confirmLabel,
                            onClick = onConfirm,
                            destructive = destructive,
                            modifier = Modifier.weight(1f).testTag(confirmTag),
                        )
                    }
                }
            }
        }
    }
}

// endregion

// region Rename, Folders, Agents

@Composable
private fun MachineRenamePage(
    machine: ResolvedMachine,
    service: MachinesService,
    scope: RuntimeScope,
    snackbar: SnackbarHostState,
    onDirtyChange: (Boolean) -> Unit,
    onClose: () -> Unit,
    onSaved: (String) -> Unit,
) {
    val colors = LodyTheme.colors
    val tasks = rememberCoroutineScope()
    val original = machine.displayName
    var draft by remember(machine.id) { mutableStateOf(TextFieldValue(original, TextRange(original.length))) }
    var saving by remember { mutableStateOf(false) }
    var discardConfirm by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val errors = machineErrorMessages()

    val trimmed = draft.text.trim()
    val dirty = draft.text != original
    val canSave = !saving && trimmed.isNotEmpty() && trimmed != original.trim()

    LaunchedEffect(dirty) { onDirtyChange(dirty) }
    DisposableEffect(Unit) { onDispose { onDirtyChange(false) } }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    fun attemptClose() {
        if (saving) return
        if (dirty) discardConfirm = true else onClose()
    }

    fun save() {
        if (!canSave) return
        saving = true
        tasks.launch {
            try {
                service.rename(scope, machine.id, machine.item.name, trimmed)
                onSaved(trimmed)
            } catch (error: Exception) {
                snackbar.showSnackbar(errors(error))
            } finally {
                saving = false
            }
        }
    }

    // Only open edits (or an in-flight save) hold the page; otherwise the back gesture pops it.
    BackHandler(enabled = dirty || saving) { attemptClose() }

    MachineGlassPage(
        header = {
            MachinesGlassTopBar(
                title = stringResource(R.string.machines_rename),
                onBack = ::attemptClose,
                backIcon = LodyIcons.Close,
                backDescription = stringResource(R.string.settings_agent_cancel),
                backTag = "machine-rename-cancel",
                backEnabled = !saving,
                trailing = {
                    if (saving) {
                        Box(Modifier.size(LodySize.controlLg), contentAlignment = Alignment.Center) {
                            Box(
                                Modifier
                                    .size(LodySize.controlMd)
                                    .lodyFloatingCapsule(fillAlpha = LodyOpacity.glassControlFill),
                                contentAlignment = Alignment.Center,
                            ) { SmallSpinner() }
                        }
                    } else {
                        LodyRoundGlassButton(
                            icon = LodyIcons.Check,
                            contentDescription = stringResource(R.string.settings_agent_save),
                            onClick = ::save,
                            enabled = canSave,
                            visualSize = LodySize.controlMd,
                            iconTint = colors.accentDefault,
                            fillAlpha = LodyOpacity.glassControlFill,
                            modifier = Modifier.testTag("machine-rename-save"),
                        )
                    }
                },
            )
        },
    ) { contentPadding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.sm),
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it.copy(text = it.text.replace("\n", " ").take(200)) },
                enabled = !saving,
                singleLine = true,
                textStyle = LodyTheme.typography.body,
                shape = RoundedCornerShape(LodyRadius.md),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("machine-rename-input"),
            )
        }
    }

    if (discardConfirm) {
        GlassConfirmDialog(
            title = stringResource(R.string.machines_discard_title),
            dismissLabel = stringResource(R.string.machines_keep_editing),
            confirmLabel = stringResource(R.string.machines_discard),
            dismissTag = "machine-keep-editing",
            confirmTag = "machine-discard",
            onDismiss = { discardConfirm = false },
            onConfirm = {
                discardConfirm = false
                onDirtyChange(false)
                onClose()
            },
        )
    }
}

@Composable
private fun MachineFoldersPage(machine: ResolvedMachine, onBack: () -> Unit) {
    MachineResourcePage(title = stringResource(R.string.machines_folders), onBack = onBack) {
        items(machine.item.projects, key = { it.id }) { project ->
            MachineLine(
                title = project.name.ifBlank { project.rootPath },
                icon = LodyIcons.Folder,
                subtitle = project.rootPath.takeIf { it.isNotBlank() },
                monoSubtitle = true,
                modifier = Modifier.padding(horizontal = LodySpacing.lg),
            )
        }
    }
}

@Composable
private fun MachineAgentsPage(machine: ResolvedMachine, onBack: () -> Unit) {
    val colors = LodyTheme.colors
    MachineResourcePage(title = stringResource(R.string.machines_agents), onBack = onBack) {
        items(machine.item.agents, key = { it.id }) { agent ->
            val known = AgentLogo.mark(agent.cliType, agent.agentType) is AgentLogo.Mark.Logo
            MachineLine(
                title = agent.name.ifBlank { agent.agentType ?: agent.id },
                icon = LodyIcons.Sparkles,
                modifier = Modifier.padding(horizontal = LodySpacing.lg),
                leading = if (known) {
                    { AgentMark(agent.cliType, agent.agentType, colors.textSecondary, Modifier.size(LodyIconSize.md)) }
                } else null,
            )
        }
    }
}

@Composable
private fun MachineResourcePage(title: String, onBack: () -> Unit, content: LazyListScope.() -> Unit) {
    MachineGlassPage(
        header = {
            MachinesGlassTopBar(title = title, onBack = onBack, backTag = "machine-resources-back")
        },
    ) { contentPadding ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = contentPadding,
            content = content,
        )
    }
}

// endregion

// region Shared pieces

/** A Settings row whose title and icon may be tinted (destructive rows) and whose subtitle may be monospaced. */
@Composable
private fun MachineLine(
    title: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    monoSubtitle: Boolean = false,
    tint: Color? = null,
    enabled: Boolean = true,
    chevron: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = LodyTheme.colors
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlLg)
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        if (leading != null) leading() else Icon(icon, null, Modifier.size(LodyIconSize.md), tint = tint ?: colors.textSecondary)
        Column(Modifier.weight(1f)) {
            Text(title, style = LodyTheme.typography.body, color = tint ?: colors.textPrimary)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = if (monoSubtitle) LodyTheme.typography.codeSmall else LodyTheme.typography.footnote,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.invoke()
        if (onClick != null && chevron) Icon(LodyIcons.Forward, null, Modifier.size(LodyIconSize.sm), tint = colors.textTertiary)
    }
}

@Composable
private fun MachineSwitchLine(
    title: String,
    icon: ImageVector,
    checked: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = LodyTheme.colors
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlLg)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Icon(icon, null, Modifier.size(LodyIconSize.md), tint = colors.textSecondary)
        Text(title, Modifier.weight(1f), style = LodyTheme.typography.body, color = colors.textPrimary)
        LodySettingsSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun CountLabel(count: Int) {
    Text("$count", style = LodyTheme.typography.body, color = LodyTheme.colors.textSecondary)
}

/** "12 ms", "Ping failed" or "Ping timed out", as desktop words a Ping. */
@Composable
internal fun MachinePingText(outcome: MachinePingOutcome) {
    val colors = LodyTheme.colors
    when (outcome) {
        is MachinePingOutcome.Reached -> Text(
            stringResource(R.string.machines_ping_latency, outcome.ms),
            style = LodyTheme.typography.body,
            color = colors.successDefault,
        )
        MachinePingOutcome.Failed, MachinePingOutcome.TimedOut -> Text(
            stringResource(if (outcome == MachinePingOutcome.TimedOut) R.string.machines_ping_timeout else R.string.machines_ping_failed),
            style = LodyTheme.typography.body,
            color = colors.dangerDefault,
        )
    }
}

@Composable
private fun SmallSpinner() {
    LodyLoadingIndicator(Modifier.size(LodyIconSize.sm), color = LodyTheme.colors.textSecondary)
}

@Composable
private fun MachineGlyph(machine: ResolvedMachine) {
    Box(Modifier.size(LodyIconSize.md)) {
        Icon(
            if (machine.isCloud) LodyIcons.Cloud else machineGlyph(machine.osKind),
            null,
            Modifier.fillMaxSize(),
            tint = LodyTheme.colors.textSecondary,
        )
        CloudAwareStatusDot(
            machine = machine,
            size = LodySize.dot,
            ring = LodyStroke.strong,
            modifier = Modifier.align(Alignment.BottomEnd).offset(LodySpacing.xxs, LodySpacing.xxs),
        )
    }
}

@Composable
private fun CloudAwareStatusDot(
    machine: ResolvedMachine,
    size: Dp,
    ring: Dp,
    modifier: Modifier = Modifier,
) {
    val cloudState = machine.cloud?.displayState
    if (cloudState == null) {
        StatusDot(machine.presence, size = size, ring = ring, modifier = modifier)
        return
    }
    val fill = when (cloudState) {
        CloudMachineDisplayState.AWAKE -> LodyTheme.colors.successDefault
        CloudMachineDisplayState.WAKING,
        CloudMachineDisplayState.UPDATING_SPEC,
        CloudMachineDisplayState.PROVISIONING -> LodyTheme.colors.accentDefault
        CloudMachineDisplayState.ERROR -> LodyTheme.colors.warningDefault
        CloudMachineDisplayState.ASLEEP,
        CloudMachineDisplayState.STOPPING -> LodyTheme.colors.iconTertiary
    }
    Box(
        modifier
            .size(size + ring * 2)
            .background(LodyTheme.colors.bgBase, CircleShape)
            .padding(ring)
            .background(fill, CircleShape),
    )
}

/** Green online, grey offline, nothing when presence is unknown; ringed in the page colour so it reads on the glyph. */
@Composable
private fun StatusDot(presence: MachinePresence, size: Dp, ring: Dp, modifier: Modifier = Modifier) {
    val fill = when (presence) {
        MachinePresence.ONLINE -> LodyTheme.colors.successDefault
        MachinePresence.OFFLINE -> LodyTheme.colors.iconTertiary
        MachinePresence.UNKNOWN -> return
    }
    Box(
        modifier
            .size(size + ring * 2)
            .background(LodyTheme.colors.bgBase, CircleShape)
            .padding(ring)
            .background(fill, CircleShape),
    )
}

private fun machineGlyph(kind: MachineOsKind): ImageVector = when (kind) {
    MachineOsKind.MAC -> LodyIcons.Machine
    MachineOsKind.WINDOWS -> LodyIcons.Desktop
    MachineOsKind.OTHER -> LodyIcons.Server
}

@Composable
private fun presenceWord(presence: MachinePresence): String? = when (presence) {
    MachinePresence.ONLINE -> stringResource(R.string.settings_agent_online)
    MachinePresence.OFFLINE -> stringResource(R.string.settings_agent_offline)
    MachinePresence.UNKNOWN -> null
}

/** Maps a failed write to its toast copy. */
@Composable
private fun machineErrorMessages(): (Throwable) -> String {
    val readOnly = stringResource(R.string.machines_error_read_only)
    val conflict = stringResource(R.string.machines_error_conflict)
    val online = stringResource(R.string.machines_error_online)
    val failed = stringResource(R.string.machines_error_failed)
    return { error ->
        when (machineFailureCode(error)) {
            "machine_read_only" -> readOnly
            "machine_conflict" -> conflict
            "machine_online" -> online
            else -> failed
        }
    }
}

@Composable
private fun MachineStateView(
    modifier: Modifier,
    icon: ImageVector,
    title: String,
    message: String,
    action: Pair<String, () -> Unit>? = null,
) {
    val colors = LodyTheme.colors
    Column(
        // Bottom padding lifts the group to the optical centre of the page.
        modifier.padding(start = LodySpacing.xxxl, end = LodySpacing.xxxl, bottom = LodySpacing.huge),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, Modifier.size(LodyIconSize.xl), tint = colors.textTertiary)
        Spacer(Modifier.height(LodySpacing.md))
        Text(title, style = LodyTheme.typography.headline, color = colors.textPrimary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(LodySpacing.xs))
        Text(message, style = LodyTheme.typography.footnote, color = colors.textSecondary, textAlign = TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(LodySpacing.lg))
            GlassPillButton(
                label = action.first,
                onClick = action.second,
                prominent = true,
                modifier = Modifier.testTag("machines-try-again"),
            )
        }
    }
}

// endregion
