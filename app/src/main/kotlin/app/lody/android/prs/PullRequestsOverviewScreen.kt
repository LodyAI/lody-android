package app.lody.android.prs

import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.LodyButton
import app.lody.android.designsystem.LodyDropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem
import app.lody.android.designsystem.LodyGlassFormSheet
import app.lody.android.designsystem.LodyGlassPageHeader
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodyPullRequestIcon
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodyRoundGlassButton
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyBackdropSource
import app.lody.android.designsystem.lodyFloatingCapsule
import app.lody.android.designsystem.rememberLodyBackdrop
import app.lody.android.e2ee.E2eeWorkspaceState
import app.lody.android.e2ee.E2eeWorkspaceStateKind
import app.lody.android.e2ee.gate.E2eeGateStateView
import app.lody.android.e2ee.pairing.E2eePairingRole
import app.lody.android.home.SidebarToggleAction
import app.lody.android.home.SidebarToggleButton
import app.lody.android.runtime.CatalogSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun PullRequestsOverviewScreen(
    state: PullRequestsOverviewState?,
    workspace: Workspace?,
    snapshot: CatalogSnapshot?,
    onlineMachineIds: Set<String>,
    e2eeState: E2eeWorkspaceState?,
    resumed: Boolean,
    onBack: (() -> Unit)?,
    sidebarToggle: SidebarToggleAction?,
    horizontalInsetsSides: WindowInsetsSides,
    onOpenSession: (String) -> Unit,
    onStartConversation: (PrOverviewItem, PrCreateTarget) -> Unit,
    onNotice: (String) -> Unit,
    onE2eeUnlockRecovery: () -> Unit,
    onE2eePairDevice: (E2eePairingRole) -> Unit,
    onE2eeReplaceCheckpoint: () -> Unit,
    onE2eeRetry: () -> Unit,
    bottomBarPadding: PaddingValues = PaddingValues(0.dp),
    embedInTab: Boolean = false,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val pageColor = colors.bgBase
    val ownBackdrop = if (embedInTab) null else rememberLodyBackdrop(pageColor)
    val effectiveBackdrop = ownBackdrop ?: LocalLodyBackdrop.current
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current

    val untitled = stringResource(R.string.schedules_untitled)
    val copiedLinkMsg = stringResource(R.string.prs_toast_copied_link)
    val copiedBranchMsg = stringResource(R.string.prs_toast_copied_branch)
    val archivedMsg = stringResource(R.string.prs_toast_archived)
    val archiveFailedMsg = stringResource(R.string.prs_toast_archive_failed)

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    var searching by remember { mutableStateOf(false) }
    var viewMenuOpen by remember { mutableStateOf(false) }
    var repoMenuOpen by remember { mutableStateOf(false) }
    var allSessionsSheetItem by remember { mutableStateOf<PrOverviewItem?>(null) }

    val mode = workspace?.contentMode ?: WorkspaceContentMode.UNKNOWN
    val e2eeUnlocked = mode == WorkspaceContentMode.E2EE && e2eeState?.kind == E2eeWorkspaceStateKind.READY
    val showE2eeGate = mode == WorkspaceContentMode.E2EE && !e2eeUnlocked

    val sessionItems = remember(snapshot, nowMs, untitled) {
        PullRequestsOverviewModel.buildSessionPullRequestIndex(snapshot, nowMs, untitled)
    }
    val mergedItems = remember(sessionItems, state?.remotePrs) {
        PullRequestsOverviewModel.mergeRemotePullRequests(sessionItems, state?.remotePrs.orEmpty())
    }
    val knownRepos = remember(snapshot, state?.hostedRepos, state?.discoveredGitLabRepos) {
        buildList {
            addAll(PullRequestsOverviewModel.knownRepos(snapshot))
            state?.hostedRepos.orEmpty().forEach { full ->
                add(PrOverviewKnownRepo(PrOverviewProvider.GitHub, PullRequestsOverviewModel.DEFAULT_GITHUB_BASE_URL, full))
            }
            addAll(state?.discoveredGitLabRepos.orEmpty())
        }
    }
    val repoOptions = remember(mergedItems, knownRepos) {
        PullRequestsOverviewModel.buildRepoOptions(mergedItems, knownRepos)
    }
    val filter = state?.filter ?: PrOverviewFilter()
    val effectiveRepoKey = if (filter.repoKey != "all" && repoOptions.none { it.repoKey == filter.repoKey }) "all" else filter.repoKey
    val effectiveFilter = if (effectiveRepoKey != filter.repoKey) filter.copy(repoKey = effectiveRepoKey) else filter
    val stateCounts = remember(mergedItems, effectiveRepoKey) {
        PullRequestsOverviewModel.stateCounts(mergedItems, effectiveRepoKey)
    }
    val filteredItems = remember(mergedItems, effectiveFilter) {
        PullRequestsOverviewModel.filterItems(mergedItems, effectiveFilter)
    }
    val groups = remember(filteredItems, state?.groupMode, state?.sortMode) {
        PullRequestsOverviewModel.groupAndSort(
            filteredItems,
            state?.groupMode ?: PrOverviewGroupMode.Repo,
            state?.sortMode ?: PrOverviewSortMode.Attention,
        )
    }

    val knownRepoSignature = remember(snapshot, sessionItems) {
        (PullRequestsOverviewModel.knownRepos(snapshot).map { it.repoKey } + sessionItems.map { it.repoKey })
            .toSortedSet()
            .joinToString(",")
    }

    LaunchedEffect(state, mode, e2eeUnlocked) {
        if (state != null && (mode == WorkspaceContentMode.UNKNOWN || (mode == WorkspaceContentMode.E2EE && !e2eeUnlocked))) {
            state.clearRemoteForRestrictedMode()
        }
    }

    LaunchedEffect(state, mode, e2eeUnlocked, effectiveFilter.state, effectiveFilter.repoKey, onlineMachineIds, knownRepoSignature, resumed) {
        if (!resumed || state == null || showE2eeGate) return@LaunchedEffect
        state.refreshRemote(
            mode = mode,
            e2eeUnlocked = e2eeUnlocked,
            snapshot = snapshot,
            onlineMachineIds = onlineMachineIds,
            sessionItems = sessionItems,
            force = false,
        )
    }

    val openBrowser: (PrOverviewItem) -> Unit = { item ->
        val safeUrl = PullRequestsOverviewModel.safeHttpUrl(item.url)
        if (safeUrl != null) {
            runCatching { uriHandler.openUri(safeUrl) }
        }
    }

    val triggerArchive: (PrOverviewItem) -> Unit = { item ->
        if (state != null) {
            scope.launch {
                val ok = state.archiveActiveSessions(item)
                onNotice(if (ok) archivedMsg else archiveFailedMsg)
            }
        }
    }

    CompositionLocalProvider(LocalLodyBackdrop provides effectiveBackdrop, LocalLodyGlassPage provides pageColor) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(pageColor)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(horizontalInsetsSides)),
        ) {
            // Floating / glass header outside the backdrop source subtree.
            if (searching) {
                PrSearchHeader(
                    query = filter.query,
                    onQueryChange = { q -> state?.let { it.filter = it.filter.copy(query = q) } },
                    onClose = {
                        searching = false
                        state?.let { it.filter = it.filter.copy(query = "") }
                    },
                    pageColor = pageColor,
                )
            } else if (onBack != null) {
                LodyGlassPageHeader(
                    title = stringResource(R.string.prs_title),
                    backLabel = stringResource(R.string.chat_back),
                    onBack = onBack,
                    pageColor = pageColor,
                    trailing = {
                        PrHeaderTrailingControls(
                            loading = state?.loadingRemote == true,
                            viewMenuOpen = viewMenuOpen,
                            groupMode = state?.groupMode ?: PrOverviewGroupMode.Repo,
                            sortMode = state?.sortMode ?: PrOverviewSortMode.Attention,
                            onSearch = { searching = true },
                            onToggleMenu = { viewMenuOpen = !viewMenuOpen },
                            onDismissMenu = { viewMenuOpen = false },
                            onSelectGroup = { modeChoice ->
                                state?.groupMode = modeChoice
                                viewMenuOpen = false
                            },
                            onSelectSort = { sortChoice ->
                                state?.sortMode = sortChoice
                                viewMenuOpen = false
                            },
                            onRefresh = {
                                if (state != null && !showE2eeGate) {
                                    scope.launch {
                                        state.refreshRemote(mode, e2eeUnlocked, snapshot, onlineMachineIds, sessionItems, force = true)
                                    }
                                }
                            },
                        )
                    },
                )
            } else {
                CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides pageColor) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(pageColor)
                            .statusBarsPadding()
                            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                    ) {
                        if (sidebarToggle != null) {
                            SidebarToggleButton(sidebarToggle)
                        }
                        Text(
                            text = stringResource(R.string.prs_title),
                            style = type.headline,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(start = if (sidebarToggle == null) LodySpacing.xs else 0.dp),
                        )
                        PrHeaderTrailingControls(
                            loading = state?.loadingRemote == true,
                            viewMenuOpen = viewMenuOpen,
                            groupMode = state?.groupMode ?: PrOverviewGroupMode.Repo,
                            sortMode = state?.sortMode ?: PrOverviewSortMode.Attention,
                            onSearch = { searching = true },
                            onToggleMenu = { viewMenuOpen = !viewMenuOpen },
                            onDismissMenu = { viewMenuOpen = false },
                            onSelectGroup = { modeChoice ->
                                state?.groupMode = modeChoice
                                viewMenuOpen = false
                            },
                            onSelectSort = { sortChoice ->
                                state?.sortMode = sortChoice
                                viewMenuOpen = false
                            },
                            onRefresh = {
                                if (state != null && !showE2eeGate) {
                                    scope.launch {
                                        state.refreshRemote(mode, e2eeUnlocked, snapshot, onlineMachineIds, sessionItems, force = true)
                                    }
                                }
                            },
                        )
                    }
                }
            }

            if (showE2eeGate && workspace != null) {
                Box(Modifier.fillMaxSize().background(pageColor)) {
                    E2eeGateStateView(
                        state = e2eeState ?: E2eeWorkspaceState(workspace.id, E2eeWorkspaceStateKind.LOCKED),
                        workspaceName = workspace.name,
                        onUnlockWithRecovery = onE2eeUnlockRecovery,
                        onPairDevice = { onE2eePairDevice(E2eePairingRole.Requester) },
                        onReplaceCheckpoint = onE2eeReplaceCheckpoint,
                        onRetry = onE2eeRetry,
                    )
                }
                return@Column
            }

            // Filter bar outside backdrop source.
            PrFilterStrip(
                filter = effectiveFilter,
                counts = stateCounts,
                repos = repoOptions,
                repoMenuOpen = repoMenuOpen,
                onToggleRepoMenu = { repoMenuOpen = !repoMenuOpen },
                onDismissRepoMenu = { repoMenuOpen = false },
                onSelectState = { next -> state?.let { it.filter = it.filter.copy(state = next) } },
                onToggleSettled = {
                    state?.let {
                        val next = if (it.filter.attention == PrOverviewAttentionFilter.SettledUnmerged) {
                            PrOverviewAttentionFilter.All
                        } else {
                            PrOverviewAttentionFilter.SettledUnmerged
                        }
                        it.filter = it.filter.copy(attention = next)
                    }
                },
                onToggleAttention = {
                    state?.let {
                        val next = if (it.filter.attention == PrOverviewAttentionFilter.NeedsAction) {
                            PrOverviewAttentionFilter.All
                        } else {
                            PrOverviewAttentionFilter.NeedsAction
                        }
                        it.filter = it.filter.copy(attention = next)
                    }
                },
                onToggleLinked = { state?.let { it.filter = it.filter.copy(linkedOnly = !it.filter.linkedOnly) } },
                onSelectRepo = { repoKey ->
                    state?.let { it.filter = it.filter.copy(repoKey = repoKey) }
                    repoMenuOpen = false
                },
            )

            // Non-blocking warning banner when remote refresh failed but Layer 1 / previous data exists.
            val softError = state?.remoteError
            if (softError != null && mergedItems.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.xs)
                        .clip(RoundedCornerShape(LodyRadius.md))
                        .background(colors.warningSubtle)
                        .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Icon(LodyIcons.Alert, contentDescription = null, tint = colors.warningOnSubtle, modifier = Modifier.size(LodyIconSize.sm))
                    Text(
                        text = stringResource(R.string.prs_error_partial_refresh),
                        style = type.footnote,
                        color = colors.warningOnSubtle,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(R.string.chat_retry),
                        style = type.label,
                        color = colors.warningOnSubtle,
                        modifier = Modifier
                            .clip(RoundedCornerShape(LodyRadius.sm))
                            .clickable {
                                if (state != null) {
                                    scope.launch {
                                        state.refreshRemote(mode, e2eeUnlocked, snapshot, onlineMachineIds, sessionItems, force = true)
                                    }
                                }
                            }
                            .padding(horizontal = LodySpacing.sm, vertical = LodySpacing.xs),
                    )
                }
            }

            // Scrolling content inside backdrop source.
            PullToRefreshBox(
                isRefreshing = state?.loadingRemote == true && mergedItems.isNotEmpty(),
                onRefresh = {
                    if (state != null) {
                        scope.launch {
                            state.refreshRemote(mode, e2eeUnlocked, snapshot, onlineMachineIds, sessionItems, force = true)
                        }
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(if (ownBackdrop != null) Modifier.lodyBackdropSource(ownBackdrop) else Modifier),
            ) {
                if (filteredItems.isEmpty()) {
                    PrEmptyState(
                        loading = mergedItems.isEmpty() && state?.loadingRemote == true,
                        error = if (mergedItems.isEmpty()) state?.remoteError else null,
                        hasItemsButFiltered = mergedItems.isNotEmpty(),
                        onRetry = {
                            if (state != null) {
                                scope.launch {
                                    state.refreshRemote(mode, e2eeUnlocked, snapshot, onlineMachineIds, sessionItems, force = true)
                                }
                            }
                        },
                        onResetFilters = {
                            searching = false
                            state?.filter = PrOverviewFilter(state = PrOverviewStateFilter.All)
                        },
                    )
                } else {
                    val flatMode = (state?.groupMode ?: PrOverviewGroupMode.Repo) == PrOverviewGroupMode.Flat
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (embedInTab) Modifier else Modifier.navigationBarsPadding()),
                        contentPadding = PaddingValues(bottom = LodySpacing.xxl + bottomBarPadding.calculateBottomPadding()),
                    ) {
                        for (group in groups) {
                            if (!flatMode) {
                                stickyHeader(key = "hdr:${group.repoKey}") {
                                    PrRepoGroupHeader(group = group, pageColor = pageColor)
                                }
                            }
                            items(group.items, key = { it.key }) { item ->
                                PrOverviewRow(
                                    item = item,
                                    showRepoName = flatMode,
                                    nowMs = nowMs,
                                    archiving = item.key in (state?.archivingKeys ?: emptySet()),
                                    onClick = { openBrowser(item) },
                                    onOpenSession = onOpenSession,
                                    onShowAllSessions = { allSessionsSheetItem = item },
                                    onStartConversation = {
                                        val target = PullRequestsOverviewModel.resolveCreateTarget(
                                            item = item,
                                            snapshot = snapshot,
                                            onlineMachineIds = onlineMachineIds,
                                            allowHostedGitHub = mode == WorkspaceContentMode.PLAINTEXT,
                                        )
                                        onStartConversation(item, target)
                                    },
                                    onArchiveSessions = { triggerArchive(item) },
                                    onCopyLink = {
                                        clipboard.setText(AnnotatedString(item.url))
                                        onNotice(copiedLinkMsg)
                                    },
                                    onCopyBranch = { branch ->
                                        clipboard.setText(AnnotatedString(branch))
                                        onNotice(copiedBranchMsg)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Linked conversations picker sheet (LodyGlassFormSheet).
    val sheetItem = allSessionsSheetItem
    if (sheetItem != null) {
        LodyGlassFormSheet(
            title = stringResource(R.string.prs_sessions_sheet_title, sheetItem.formattedNumber),
            closeLabel = stringResource(R.string.home_filter_close),
            onDismiss = { allSessionsSheetItem = null },
        ) {
            sheetItem.linkedSessions.forEach { linked ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = LodySize.controlLg)
                        .clip(RoundedCornerShape(LodyRadius.md))
                        .clickable {
                            allSessionsSheetItem = null
                            onOpenSession(linked.sessionId)
                        }
                        .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(sessionDotColor(linked.state)),
                    )
                    Text(
                        text = linked.title,
                        style = type.body,
                        color = if (linked.isArchived) colors.textTertiary else colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (linked.isArchived) {
                        Text(
                            text = stringResource(R.string.home_view_archived),
                            style = type.caption,
                            color = colors.textTertiary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PrHeaderTrailingControls(
    loading: Boolean,
    viewMenuOpen: Boolean,
    groupMode: PrOverviewGroupMode,
    sortMode: PrOverviewSortMode,
    onSearch: () -> Unit,
    onToggleMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    onSelectGroup: (PrOverviewGroupMode) -> Unit,
    onSelectSort: (PrOverviewSortMode) -> Unit,
    onRefresh: () -> Unit,
) {
    val colors = LodyTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.xxs)) {
        LodyRoundGlassButton(
            icon = LodyIcons.Search,
            contentDescription = stringResource(R.string.home_search),
            onClick = onSearch,
            fillAlpha = LodyOpacity.glassControlFill,
        )
        Box {
            LodyRoundGlassButton(
                icon = LodyIcons.Filter,
                contentDescription = stringResource(R.string.prs_view_options),
                onClick = onToggleMenu,
                fillAlpha = LodyOpacity.glassControlFill,
            )
            LodyDropdownMenu(expanded = viewMenuOpen, onDismissRequest = onDismissMenu) {
                LodyDropdownMenuItem(
                    text = { Text(stringResource(R.string.prs_group_repo)) },
                    leadingIcon = { Icon(LodyIcons.Folder, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm)) },
                    trailingIcon = if (groupMode == PrOverviewGroupMode.Repo) {
                        { Icon(LodyIcons.Check, contentDescription = null, tint = colors.accentFg, modifier = Modifier.size(LodyIconSize.sm)) }
                    } else null,
                    onClick = { onSelectGroup(PrOverviewGroupMode.Repo) },
                )
                LodyDropdownMenuItem(
                    text = { Text(stringResource(R.string.prs_group_flat)) },
                    leadingIcon = { Icon(LodyIcons.ListTodo, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm)) },
                    trailingIcon = if (groupMode == PrOverviewGroupMode.Flat) {
                        { Icon(LodyIcons.Check, contentDescription = null, tint = colors.accentFg, modifier = Modifier.size(LodyIconSize.sm)) }
                    } else null,
                    onClick = { onSelectGroup(PrOverviewGroupMode.Flat) },
                )
                HorizontalDivider(color = colors.borderSubtle)
                LodyDropdownMenuItem(
                    text = { Text(stringResource(R.string.prs_sort_attention)) },
                    leadingIcon = { Icon(LodyIcons.Alert, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm)) },
                    trailingIcon = if (sortMode == PrOverviewSortMode.Attention) {
                        { Icon(LodyIcons.Check, contentDescription = null, tint = colors.accentFg, modifier = Modifier.size(LodyIconSize.sm)) }
                    } else null,
                    onClick = { onSelectSort(PrOverviewSortMode.Attention) },
                )
                LodyDropdownMenuItem(
                    text = { Text(stringResource(R.string.prs_sort_updated)) },
                    leadingIcon = { Icon(LodyIcons.Clock, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm)) },
                    trailingIcon = if (sortMode == PrOverviewSortMode.Updated) {
                        { Icon(LodyIcons.Check, contentDescription = null, tint = colors.accentFg, modifier = Modifier.size(LodyIconSize.sm)) }
                    } else null,
                    onClick = { onSelectSort(PrOverviewSortMode.Updated) },
                )
            }
        }
        if (loading) {
            Box(Modifier.size(LodySize.controlLg), contentAlignment = Alignment.Center) {
                LodyLoadingIndicator(Modifier.size(LodyIconSize.md), color = colors.iconSecondary)
            }
        } else {
            LodyRoundGlassButton(
                icon = LodyIcons.Refresh,
                contentDescription = stringResource(R.string.prs_action_refresh),
                onClick = onRefresh,
                fillAlpha = LodyOpacity.glassControlFill,
            )
        }
    }
}

@Composable
private fun PrSearchHeader(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    pageColor: Color,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides pageColor) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(pageColor)
                .statusBarsPadding()
                .padding(horizontal = LodySpacing.sm, vertical = LodySpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            LodyRoundGlassButton(
                icon = LodyIcons.Back,
                contentDescription = stringResource(R.string.home_filter_close),
                onClick = onClose,
                fillAlpha = LodyOpacity.glassControlFill,
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(LodySize.controlMd)
                    .lodyFloatingCapsule()
                    .padding(horizontal = LodySpacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                Icon(LodyIcons.Search, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(
                            text = stringResource(R.string.prs_search_placeholder),
                            style = type.body,
                            color = colors.textPlaceholder,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = type.body.copy(color = colors.textPrimary),
                        cursorBrush = SolidColor(colors.accentDefault),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (query.isNotEmpty()) {
                    Icon(
                        LodyIcons.Close,
                        contentDescription = stringResource(R.string.home_filter_clear),
                        tint = colors.iconSecondary,
                        modifier = Modifier
                            .size(LodyIconSize.sm)
                            .clickable { onQueryChange("") },
                    )
                }
            }
        }
    }
}

@Composable
private fun PrFilterStrip(
    filter: PrOverviewFilter,
    counts: PrOverviewStateCounts,
    repos: List<PrOverviewRepoOption>,
    repoMenuOpen: Boolean,
    onToggleRepoMenu: () -> Unit,
    onDismissRepoMenu: () -> Unit,
    onSelectState: (PrOverviewStateFilter) -> Unit,
    onToggleSettled: () -> Unit,
    onToggleAttention: () -> Unit,
    onToggleLinked: () -> Unit,
    onSelectRepo: (String) -> Unit,
) {
    val colors = LodyTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val stateTabs = listOf(
            Triple(PrOverviewStateFilter.Open, stringResource(R.string.prs_state_open), counts.open),
            Triple(PrOverviewStateFilter.Merged, stringResource(R.string.prs_state_merged), counts.merged),
            Triple(PrOverviewStateFilter.Closed, stringResource(R.string.prs_state_closed), counts.closed),
            Triple(PrOverviewStateFilter.All, stringResource(R.string.prs_state_all), counts.all),
        )
        for ((stateOption, label, count) in stateTabs) {
            val text = if (count > 0) "$label $count" else label
            PrFilterChip(
                text = text,
                active = filter.state == stateOption,
                warningTone = false,
                onClick = { onSelectState(stateOption) },
            )
        }

        val settledLabel = stringResource(R.string.prs_filter_settled_unmerged)
        PrFilterChip(
            text = if (counts.settledUnmerged > 0) "$settledLabel ${counts.settledUnmerged}" else settledLabel,
            active = filter.attention == PrOverviewAttentionFilter.SettledUnmerged,
            warningTone = true,
            onClick = onToggleSettled,
        )

        val attentionLabel = stringResource(R.string.prs_filter_needs_attention)
        PrFilterChip(
            text = if (counts.needsAttention > 0) "$attentionLabel ${counts.needsAttention}" else attentionLabel,
            active = filter.attention == PrOverviewAttentionFilter.NeedsAction,
            warningTone = true,
            onClick = onToggleAttention,
        )

        PrFilterChip(
            text = stringResource(R.string.prs_filter_linked_only),
            active = filter.linkedOnly,
            warningTone = false,
            onClick = onToggleLinked,
        )

        if (repos.size > 1 || filter.repoKey != "all") {
            val selectedRepo = repos.firstOrNull { it.repoKey == filter.repoKey }
            val repoLabel = selectedRepo?.repoFullName?.substringAfterLast('/') ?: stringResource(R.string.prs_filter_all_repos)
            Box {
                PrFilterChip(
                    text = repoLabel,
                    active = selectedRepo != null,
                    warningTone = false,
                    trailingChevron = true,
                    onClick = onToggleRepoMenu,
                )
                LodyDropdownMenu(expanded = repoMenuOpen, onDismissRequest = onDismissRepoMenu) {
                    LodyDropdownMenuItem(
                        text = { Text(stringResource(R.string.prs_filter_all_repos)) },
                        trailingIcon = if (filter.repoKey == "all") {
                            { Icon(LodyIcons.Check, contentDescription = null, tint = colors.accentFg, modifier = Modifier.size(LodyIconSize.sm)) }
                        } else null,
                        onClick = { onSelectRepo("all") },
                    )
                    for (repo in repos) {
                        LodyDropdownMenuItem(
                            text = {
                                Text(
                                    text = if (repo.openCount > 0) "${repo.repoFullName} (${repo.openCount})" else repo.repoFullName,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    if (repo.provider == PrOverviewProvider.GitLab) LodyIcons.Gitlab else LodyIcons.Github,
                                    contentDescription = null,
                                    modifier = Modifier.size(LodyIconSize.sm),
                                )
                            },
                            trailingIcon = if (repo.repoKey == filter.repoKey) {
                                { Icon(LodyIcons.Check, contentDescription = null, tint = colors.accentFg, modifier = Modifier.size(LodyIconSize.sm)) }
                            } else null,
                            onClick = { onSelectRepo(repo.repoKey) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PrFilterChip(
    text: String,
    active: Boolean,
    warningTone: Boolean,
    trailingChevron: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    val bg = when {
        active && warningTone -> colors.warningSubtle
        active -> colors.accentSubtle
        else -> colors.fillSecondary
    }
    val fg = when {
        active && warningTone -> colors.warningOnSubtle
        active -> colors.accentFg
        else -> colors.textSecondary
    }
    Row(
        modifier = Modifier
            .heightIn(min = 34.dp)
            .clip(CircleShape)
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(text = text, style = LodyTheme.typography.label, color = fg, maxLines = 1)
        if (trailingChevron) {
            Icon(LodyIcons.ChevronDown, contentDescription = null, tint = fg, modifier = Modifier.size(12.dp))
        }
    }
}

@Composable
private fun PrRepoGroupHeader(group: PrOverviewGroup, pageColor: Color) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Column(Modifier.fillMaxWidth().background(pageColor)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            Icon(
                imageVector = if (group.provider == PrOverviewProvider.GitLab) LodyIcons.Gitlab else LodyIcons.Github,
                contentDescription = null,
                tint = colors.iconSecondary,
                modifier = Modifier.size(LodyIconSize.sm),
            )
            Text(
                text = group.repoFullName,
                style = type.subhead,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val summary = buildList {
                if (group.openCount > 0) add(stringResource(R.string.prs_repo_open_count, group.openCount))
                else add(group.items.size.toString())
                if (group.attentionCount > 0) add(stringResource(R.string.prs_repo_attention_count, group.attentionCount))
            }.joinToString(" · ")
            Text(
                text = summary,
                style = type.caption,
                color = if (group.attentionCount > 0) colors.warningOnSubtle else colors.textSecondary,
                maxLines = 1,
            )
        }
        HorizontalDivider(
            modifier = Modifier.padding(horizontal = LodyLayout.screenPaddingX),
            color = colors.borderSubtle,
        )
    }
}

@get:StringRes
internal val PrOverviewItem.unmergedBadgeRes: Int?
    get() = when {
        !settledButUnmerged -> null
        allLinkedArchived -> R.string.prs_badge_archived_unmerged
        else -> R.string.prs_badge_settled_unmerged
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PrOverviewRow(
    item: PrOverviewItem,
    showRepoName: Boolean,
    nowMs: Long,
    archiving: Boolean,
    onClick: () -> Unit,
    onOpenSession: (String) -> Unit,
    onShowAllSessions: () -> Unit,
    onStartConversation: () -> Unit,
    onArchiveSessions: () -> Unit,
    onCopyLink: () -> Unit,
    onCopyBranch: (String) -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    var menuOpen by remember { mutableStateOf(false) }

    Box {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { menuOpen = true },
                )
                .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.md),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                verticalAlignment = Alignment.Top,
            ) {
                Box(Modifier.padding(top = 2.dp)) {
                    LodyPullRequestIcon(item.displayStatus.wire, item.ci, size = 18.dp)
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // Title + compact age
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = item.title,
                            style = type.bodyEmphasis,
                            color = colors.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (item.updatedAtMs > 0L) {
                            Text(
                                text = formatCompactAge(item.updatedAtMs, nowMs),
                                style = type.footnote,
                                color = colors.textTertiary,
                                maxLines = 1,
                            )
                        }
                    }

                    // Metadata line
                    val commentsText = item.commentCount?.takeIf { it > 0 }?.let { stringResource(R.string.prs_meta_comments, it) }
                    val meta = buildAnnotatedString {
                        fun sep() {
                            if (length > 0) append(" · ")
                        }
                        append(item.formattedNumber)
                        if (showRepoName) {
                            sep()
                            append(item.repoFullName)
                        }
                        if (!item.headRefName.isNullOrBlank()) {
                            sep()
                            append(if (!item.baseRefName.isNullOrBlank()) "${item.headRefName} → ${item.baseRefName}" else item.headRefName)
                        }
                        if (!item.authorLogin.isNullOrBlank()) {
                            sep()
                            append("@${item.authorLogin}")
                        }
                        if (item.additions != null && item.deletions != null) {
                            sep()
                            withStyle(SpanStyle(color = colors.diffAddedText)) { append("+${item.additions}") }
                            append(" ")
                            withStyle(SpanStyle(color = colors.diffRemovedText)) { append("−${item.deletions}") }
                        }
                        if (commentsText != null) {
                            sep()
                            append(commentsText)
                        }
                    }
                    Text(
                        text = meta,
                        style = type.footnote,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    // Badges row
                    val badges = buildList {
                        item.unmergedBadgeRes?.let { label ->
                            add(Triple(stringResource(label), colors.warningSubtle, colors.warningOnSubtle))
                        }
                        if (item.displayStatus.isOpenLike) {
                            if (item.merge == "d") {
                                add(Triple(stringResource(R.string.prs_badge_conflicts), colors.dangerSubtle, colors.dangerOnSubtle))
                            }
                            when (item.reviewDecision) {
                                PrOverviewReviewDecision.ChangesRequested ->
                                    add(Triple(stringResource(R.string.prs_badge_changes_requested), colors.dangerSubtle, colors.dangerOnSubtle))
                                PrOverviewReviewDecision.Approved ->
                                    add(Triple(stringResource(R.string.prs_badge_approved), colors.successSubtle, colors.successOnSubtle))
                                else -> Unit
                            }
                            when {
                                item.displayStatus == PrOverviewDisplayStatus.Queued ->
                                    add(Triple(stringResource(R.string.prs_badge_queued), colors.warningSubtle, colors.warningOnSubtle))
                                item.displayStatus == PrOverviewDisplayStatus.Draft ->
                                    add(Triple(stringResource(R.string.prs_badge_draft), colors.fillSecondary, colors.textSecondary))
                                item.merge == "c" && (item.ci == null || item.ci == "s") ->
                                    add(Triple(stringResource(R.string.prs_badge_ready), colors.successSubtle, colors.successOnSubtle))
                            }
                            when (item.ci) {
                                "f", "e" -> add(Triple(stringResource(R.string.prs_badge_ci_failed), colors.dangerSubtle, colors.dangerOnSubtle))
                                "p" -> add(Triple(stringResource(R.string.prs_badge_ci_pending), colors.warningSubtle, colors.warningOnSubtle))
                            }
                        }
                    }.take(3)

                    if (badges.isNotEmpty()) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            for ((label, bg, fg) in badges) {
                                Text(
                                    text = label,
                                    style = type.caption,
                                    color = fg,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(LodyRadius.sm))
                                        .background(bg)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }

                    // Action strip: linked session chip / Start chat / Archive chats
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val primary = item.primarySession
                        if (primary != null) {
                            Row(
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .clip(CircleShape)
                                    .background(colors.fillSecondary)
                                    .clickable { onOpenSession(primary.sessionId) }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(sessionDotColor(primary.state)),
                                )
                                Text(
                                    text = primary.title,
                                    style = type.caption,
                                    color = if (primary.isArchived) colors.textTertiary else colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            val extraCount = item.linkedSessions.size - 1
                            if (extraCount > 0) {
                                Text(
                                    text = "+$extraCount",
                                    style = type.caption,
                                    color = colors.textSecondary,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(colors.fillSecondary)
                                        .clickable(onClick = onShowAllSessions)
                                        .padding(horizontal = 9.dp, vertical = 5.dp),
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(colors.accentSubtle)
                                    .clickable(onClick = onStartConversation)
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(LodyIcons.Plus, contentDescription = null, tint = colors.accentFg, modifier = Modifier.size(12.dp))
                                Text(
                                    text = stringResource(R.string.prs_action_start_conversation),
                                    style = type.caption,
                                    color = colors.accentFg,
                                    maxLines = 1,
                                )
                            }
                        }

                        if (item.mergedWithActiveSessions) {
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(colors.fillSecondary)
                                    .clickable(enabled = !archiving, onClick = onArchiveSessions)
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(LodyIcons.Archive, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(12.dp))
                                Text(
                                    text = stringResource(if (archiving) R.string.prs_action_archiving else R.string.prs_action_archive_chats),
                                    style = type.caption,
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Long-press context menu
        LodyDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            LodyDropdownMenuItem(
                text = { Text(stringResource(R.string.prs_context_open_in_browser)) },
                leadingIcon = { Icon(LodyIcons.ExternalLink, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm)) },
                onClick = { menuOpen = false; onClick() },
            )
            LodyDropdownMenuItem(
                text = { Text(stringResource(R.string.prs_context_copy_link)) },
                leadingIcon = { Icon(LodyIcons.Link, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm)) },
                onClick = { menuOpen = false; onCopyLink() },
            )
            if (!item.headRefName.isNullOrBlank()) {
                LodyDropdownMenuItem(
                    text = { Text(stringResource(R.string.prs_context_copy_branch)) },
                    leadingIcon = { Icon(LodyIcons.Branch, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm)) },
                    onClick = { menuOpen = false; onCopyBranch(item.headRefName) },
                )
            }
            LodyDropdownMenuItem(
                text = { Text(stringResource(R.string.prs_action_start_conversation)) },
                leadingIcon = { Icon(LodyIcons.Plus, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm)) },
                onClick = { menuOpen = false; onStartConversation() },
            )
            if (item.mergedWithActiveSessions) {
                LodyDropdownMenuItem(
                    text = { Text(stringResource(R.string.prs_action_archive_chats)) },
                    leadingIcon = { Icon(LodyIcons.Archive, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm)) },
                    onClick = { menuOpen = false; onArchiveSessions() },
                )
            }
        }
    }

    HorizontalDivider(
        modifier = Modifier.padding(start = LodyLayout.screenPaddingX + 30.dp, end = LodyLayout.screenPaddingX),
        color = colors.borderSubtle,
    )
}

@Composable
private fun PrEmptyState(
    loading: Boolean,
    error: String?,
    hasItemsButFiltered: Boolean,
    onRetry: () -> Unit,
    onResetFilters: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = LodySpacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        when {
            loading -> {
                LodyLoadingIndicator(Modifier.size(LodySize.controlMd), color = colors.iconSecondary)
                Spacer(Modifier.height(LodySpacing.md))
                Text(stringResource(R.string.prs_state_loading), style = type.body, color = colors.textSecondary)
            }
            error != null -> {
                Icon(LodyIcons.Alert, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.xl))
                Spacer(Modifier.height(LodySpacing.md))
                Text(
                    stringResource(R.string.prs_error_partial_refresh),
                    style = type.body,
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(LodySpacing.lg))
                LodyButton(onClick = onRetry) { Text(stringResource(R.string.chat_retry)) }
            }
            hasItemsButFiltered -> {
                Icon(LodyIcons.Filter, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.xl))
                Spacer(Modifier.height(LodySpacing.md))
                Text(stringResource(R.string.prs_empty_filtered_title), style = type.headline, color = colors.textPrimary, textAlign = TextAlign.Center)
                Spacer(Modifier.height(LodySpacing.xs))
                Text(stringResource(R.string.prs_empty_filtered_body), style = type.bodySmall, color = colors.textSecondary, textAlign = TextAlign.Center)
                Spacer(Modifier.height(LodySpacing.lg))
                LodyButton(onClick = onResetFilters) { Text(stringResource(R.string.prs_action_reset_filters)) }
            }
            else -> {
                Icon(LodyIcons.PullRequest, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.xl))
                Spacer(Modifier.height(LodySpacing.md))
                Text(stringResource(R.string.prs_empty_title), style = type.headline, color = colors.textPrimary, textAlign = TextAlign.Center)
                Spacer(Modifier.height(LodySpacing.xs))
                Text(stringResource(R.string.prs_empty_body), style = type.bodySmall, color = colors.textSecondary, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun sessionDotColor(state: PrOverviewSessionState): Color {
    val colors = LodyTheme.colors
    return when (state) {
        PrOverviewSessionState.Waiting -> colors.stateWaiting
        PrOverviewSessionState.Working -> colors.stateRunning
        PrOverviewSessionState.Failed -> colors.stateFailed
        PrOverviewSessionState.Unread -> colors.accentDefault
        PrOverviewSessionState.Focus -> colors.stateDone
        PrOverviewSessionState.Later -> colors.textSecondary
        PrOverviewSessionState.Settled -> colors.stateIdle
        PrOverviewSessionState.Archived -> colors.textTertiary
    }
}

private fun formatCompactAge(timestampMs: Long, nowMs: Long): String {
    val diffSec = ((nowMs - timestampMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 60L -> "1m"
        diffSec < 3600L -> "${diffSec / 60L}m"
        diffSec < 86_400L -> "${diffSec / 3600L}h"
        diffSec < 86_400L * 30L -> "${diffSec / 86_400L}d"
        else -> "${diffSec / (86_400L * 30L)}mo"
    }
}
