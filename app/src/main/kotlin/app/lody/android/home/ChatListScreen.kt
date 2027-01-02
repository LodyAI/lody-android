// Home in the mobile design language; iOS counterpart: LodyKit HomeController + HomeTabs + ChatListView.
//
// Chats tab: workspace capsule leading, search and view trailing; search expands over the bar and
// hides the capsule. Connection trouble floats as a centred pill over the bar (web parity). Chats
// are grouped by time. A row leads with its title and trails with status or age; an optional second line carries
// project, branch and PR state, chosen in the view menu. A floating bar holds labelled Chats /
// Schedules / Settings tabs and a separate create button: a new chat, or "+" for a new schedule on
// Schedules. The Projects tab is hidden for now; its cards, menus and sheets stay for its return.

package app.lody.android.home

import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem as DropdownMenuItem
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.IntOffset
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.platform.LocalViewConfiguration
import sh.calvin.reorderable.ReorderableItem
import androidx.compose.ui.platform.LocalWindowInfo
import sh.calvin.reorderable.rememberReorderableLazyListState
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.lodyFloatingSurface
import app.lody.android.runtime.StatusClock
import app.lody.android.auth.WorkspaceMember
import app.lody.android.chat.launchSessionRename

import app.lody.android.designsystem.LodyFilledIconButton

import app.lody.android.designsystem.LodyIconButton as IconButton

import androidx.activity.compose.BackHandler
import app.lody.android.navigation.BackGestureContent
import app.lody.android.navigation.pushTransition
import app.lody.android.navigation.rememberBackGesture
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.collectIsPressedAsState
import app.lody.android.designsystem.LodyRadius
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.CompositionLocalProvider
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.text.AnnotatedString
import app.lody.android.designsystem.LodyNumericMaxBlur
import app.lody.android.designsystem.LodyNumericWaveOffset
import app.lody.android.designsystem.bakeBlurredText
import app.lody.android.designsystem.buildWaveSlices
import app.lody.android.designsystem.computeWaveTiming
import app.lody.android.designsystem.countGraphemes
import app.lody.android.designsystem.drawNumericTextWaveLayer
import app.lody.android.designsystem.lodyAnimationsEnabled
import app.lody.android.designsystem.waveEnterTransform
import app.lody.android.designsystem.waveExitTransform
import app.lody.android.designsystem.waveLocalProgress
import androidx.compose.ui.platform.LocalDensity
import app.lody.android.designsystem.LodyMenuIcon
import app.lody.android.designsystem.LodyMenuIcons
import app.lody.android.designsystem.LodyMenuItemHeight
import app.lody.android.designsystem.LodyMotion
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import app.lody.android.designsystem.LodySpring
import app.lody.android.designsystem.lodyGlassPress
import app.lody.android.designsystem.rememberLodyGlassPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.draw.rotate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.lodyPressInk
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.ceil
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lody.android.R
import app.lody.android.auth.Workspace
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.designsystem.LodyBarIconButton
import app.lody.android.designsystem.LodyColors
import app.lody.android.designsystem.LodyElevations
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyVerticalScrollbar
import app.lody.android.designsystem.LodyRoundGlassButton
import app.lody.android.designsystem.LodyWorkingGrid
import app.lody.android.designsystem.lodyFloatingCapsule
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LodyTabLensGeometry
import app.lody.android.designsystem.LodyTabLensLayer
import app.lody.android.designsystem.LodyTabLensMetrics
import app.lody.android.designsystem.lodyGlassSupported
import app.lody.android.designsystem.rememberLodyTabLens
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.lodyFloatingSelection
import app.lody.android.designsystem.lodyBackdropSource
import app.lody.android.designsystem.rememberLodyBackdrop
import app.lody.android.designsystem.lodyFloatingOutlineColor
import app.lody.android.designsystem.shadow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.format.DateTimeFormatter

/** Everything Home renders; HomeActivity derives it from account and catalog state. */
data class ChatListUiState(
    val workspaceName: String,
    val initial: String,
    /** The selected workspace's logo and the user's avatar (HTTPS), null when they have none. */
    val workspaceImage: String? = null,
    val accountImage: String? = null,
    /** Catalog connection; Home floats a pill over the bar unless live. */
    val sync: HomeSyncState,
    val accountName: String,
    val snapshot: CatalogSnapshot?,
    /** The signed-in user, for "My tasks". */
    val userId: String?,
    val placeholder: String,
    val workspaces: List<Workspace>,
    val workspaceId: String?,
    val members: Map<String, WorkspaceMember> = emptyMap(),
    val accountEmail: String = "",
    /** Live online machine IDs for the active workspace; null when presence is not yet live. */
    val onlineMachineIds: Set<String>? = null,
)

// Only delay the list projection. Commands, permissions and sync always see the latest snapshot.
// snapshotFlow reads the latest value after each interval, even if updates never stop.
@Composable
internal fun rememberListSnapshot(snapshot: CatalogSnapshot): CatalogSnapshot {
    val latest by androidx.compose.runtime.rememberUpdatedState(snapshot)
    var displayed by remember { mutableStateOf(snapshot) }
    LaunchedEffect(Unit) {
        snapshotFlow { latest }.collect {
            displayed = it
            delay(250)
        }
    }
    return displayed
}

enum class HomeTab(@StringRes val label: Int) {
    Chats(R.string.home_tab_chats),
    Today(R.string.today_title),
    PullRequests(R.string.prs_title),
    Schedules(R.string.home_tab_schedules),
    Settings(R.string.home_tab_settings);

    val icon: ImageVector
        get() = when (this) {
            Chats -> LodyIcons.Sessions
            Today -> LodyIcons.CalendarDays
            PullRequests -> LodyIcons.PullRequest
            Schedules -> LodyIcons.Clock
            Settings -> LodyIcons.Settings
        }
}

private val BarHeight = LodySize.controlLg + LodySpacing.sm

/** One Chats scroll sample, read in a single snapshot so direction and position agree. */
private data class HomeBarScrollSample(
    val index: Int,
    val offset: Int,
    val scrolling: Boolean,
    val direction: Int,
    val firstItemSize: Int,
)

@Composable
fun ChatListScreen(
    state: ChatListUiState,
    onSelectWorkspace: (Workspace) -> Unit,
    onSignOut: () -> Unit,
    onOpenChat: (ChatItem) -> Unit,
    /** Archives or unarchives a conversation (runtime `archiveSession`); null while no workspace is selected. */
    onDeleteArchive: (suspend (app.lody.android.runtime.RuntimeScope, String, List<String>) -> Unit)? = null,
    /** Marks one conversation or child Tab read up to `lastReadAt` (runtime `markSessionRead`). */
    onMarkSessionRead: (suspend (app.lody.android.runtime.RuntimeScope, String, Long) -> Unit)? = null,
    onSetArchived: (suspend (String, Boolean) -> Unit)? = null,
    /** Renames a conversation (runtime `renameSession`); null while no workspace is selected. */
    onRenameSession: (suspend (String, String) -> Unit)? = null,
    /** Regenerates a candidate title draft from recent history (runtime `generateSessionTitle`). */
    onGenerateSessionTitle: (suspend (String) -> app.lody.android.runtime.GeneratedSessionTitleResult)? = null,
    /** Status view and pin-section writes (runtime `statusViewCommand`); null while no workspace is selected. */
    statusView: StatusViewService? = null,
    onNewChat: () -> Unit,
    /** The Schedules tab's list and writes; none leaves the tab loading. */
    schedules: app.lody.android.schedules.ScheduleService? = null,
    /** Optional host-owned Schedules state reused across sidebar and detail panes without duplicate listeners. */
    scheduleList: app.lody.android.schedules.SchedulesState? = null,
    /** Grouped Settings & creation services shared with [SettingsModalHost]. */
    settingsDeps: SettingsDependencies = SettingsDependencies(),
    scope: app.lody.android.runtime.RuntimeScope? = null,
    /** Opens a conversation by id (a schedule's last run). */
    onOpenSession: (String) -> Unit = {},
    /** Today daily outline notes service; null disables the Today canvas. */
    todayService: app.lody.android.today.TodayService? = null,
    /** Marks a conversation read or unread from Today's session mention sheet. */
    onToggleSessionRead: ((String, Boolean) -> Unit)? = null,
    /** Submits a task created from Today's Convert to Task flow (stays on Today). */
    onSubmitConvertedTask: ((app.lody.android.runtime.CreateRequest) -> Unit)? = null,
    /** Appends a conversation mention to the user's local-today page. */
    onAddToToday: (suspend (String) -> Unit)? = null,
    /** Non-disruptively loads a conversation's latest snapshot for context-menu tail previews. */
    peekSession: ((String) -> kotlinx.coroutines.flow.Flow<app.lody.android.runtime.SessionSnapshot?>)? = null,
    /** External deep-link or toast jump targeting Today. */
    externalTodayTarget: app.lody.android.today.TodayExternalTarget? = null,
    onConsumedExternalTodayTarget: () -> Unit = {},
    /** Type-safe host mode: either a full compact tab host or a regular-width Chats sidebar. */
    hostMode: HomeListHostMode,
    e2eeWorkspaceState: app.lody.android.e2ee.E2eeWorkspaceState? = null,
    e2eeRuntimeAvailable: Boolean = true,
    onE2eeUnlockRecovery: () -> Unit = {},
    onE2eePairDevice: (app.lody.android.e2ee.pairing.E2eePairingRole) -> Unit = {},
    onE2eeReplaceCheckpoint: () -> Unit = {},
    onE2eeRetry: () -> Unit = {},
    pullRequestsContent: (@Composable (PaddingValues) -> Unit)? = null,
    /** Replaces an empty Chats list while a plaintext workspace waits for its first computer. */
    firstRunGuide: (@Composable (PaddingValues) -> Unit)? = null,
) {
    val colors = LodyTheme.colors
    val sidebarHost = hostMode as? HomeListHostMode.RegularSidebar
    val compactHost = hostMode as? HomeListHostMode.Compact
    val sidebarMode = sidebarHost != null
    val selectedSessionId = sidebarHost?.selectedSessionId
    val chatsListState = rememberLazyListState()
    val barScroll = remember { HomeBarScrollState() }
    var barCollapsed by remember { mutableStateOf(false) }
    val threshold = with(LocalDensity.current) { LodySpacing.xxl.toPx() }
    LaunchedEffect(chatsListState, threshold) {
        snapshotFlow {
            val index = chatsListState.firstVisibleItemIndex
            HomeBarScrollSample(
                index = index,
                offset = chatsListState.firstVisibleItemScrollOffset,
                scrolling = chatsListState.isScrollInProgress,
                direction = when {
                    chatsListState.lastScrolledForward -> 1
                    chatsListState.lastScrolledBackward -> -1
                    else -> 0
                },
                firstItemSize = chatsListState.layoutInfo.visibleItemsInfo
                    .firstOrNull { it.index == index }?.size ?: 0,
            )
        }.collect { sample ->
            barScroll.update(
                sample.index, sample.offset, sample.scrolling,
                sample.direction, sample.firstItemSize, threshold,
            )
            barCollapsed = barScroll.collapsed
        }
    }
    val tab = if (sidebarMode) HomeTab.Chats else compactHost!!.activeTab
    val setTab: (HomeTab) -> Unit = { next -> compactHost?.onSelectTab?.invoke(next) }
    val settingsPage = compactHost?.settingsPage ?: SettingsPage.Root
    val setSettingsPage: (SettingsPage) -> Unit = { next -> compactHost?.onSettingsPageChange?.invoke(next) }
    var hideBottomBarForToday by remember { mutableStateOf(false) }
    var pendingTodayTarget by remember { mutableStateOf<app.lody.android.today.TodayExternalTarget?>(null) }
    LaunchedEffect(tab) {
        if (tab != HomeTab.Today) hideBottomBarForToday = false
    }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val snackbar = remember { SnackbarHostState() }
    val notices = androidx.compose.runtime.rememberCoroutineScope()
    val notice = { text: String -> notices.launch { snackbar.showSnackbar(text) }; Unit }
    val editLabel = stringResource(R.string.settings_agent_edit)
    val activeScheduleList = scheduleList ?: app.lody.android.schedules.rememberSchedulesState(schedules, scope)
    // The screen owns the pill's shown state so the workspace capsule can collapse with it.
    val syncShown = rememberHomeSyncShown(state.sync)
    var scheduleEditor by rememberSaveable(scope, stateSaver = ScheduleEditorTarget.NullableSaver) {
        mutableStateOf<ScheduleEditorTarget?>(null)
    }
    LaunchedEffect(tab, activeScheduleList, state.sync) {
        if (tab == HomeTab.Schedules) activeScheduleList?.refresh()
    }
    LaunchedEffect(externalTodayTarget) {
        if (externalTodayTarget != null && !sidebarMode) {
            searching = false; query = ""
            setSettingsPage(SettingsPage.Root)
            scheduleEditor = null
            setTab(HomeTab.Today)
        }
    }
    val closeSearch = { searching = false; query = "" }
    val context = LocalContext.current
    var details by remember { mutableStateOf(ChatRowDetails.load(context)) }
    val toggleDetail = { detail: ChatRowDetail ->
        details = if (detail in details) details - detail else details + detail
        ChatRowDetails.save(context, details)
    }
    var grouping by remember { mutableStateOf(HomeGroupings.load(context)) }
    val selectGrouping = { next: HomeGrouping -> grouping = next; HomeGroupings.save(context, next) }
    val scopeKey = HomeGroupings.scopeKey(state.userId, state.workspaceId)
    var homeScope by remember(scopeKey) { mutableStateOf(HomeGroupings.loadScope(context, scopeKey)) }
    // The view menu's Archived switch (iOS `HomeArchive`): in memory, so every launch opens on open chats.
    var archived by remember { mutableStateOf(false) }
    var selectedMachines by remember(state.workspaceId) { mutableStateOf(HomeMachineFilters.load(context, state.workspaceId)) }
    val ownerSetSaver = remember {
        androidx.compose.runtime.saveable.listSaver<Set<String>, String>(
            save = { it.toList() },
            restore = { it.toCollection(linkedSetOf()) },
        )
    }
    var selectedOwners by rememberSaveable(state.workspaceId, stateSaver = ownerSetSaver) { mutableStateOf(emptySet<String>()) }
    var machineFilterSheetOpen by remember(state.workspaceId) { mutableStateOf(false) }
    var ownerFilterSheetOpen by remember(state.workspaceId) { mutableStateOf(false) }
    val updateMachines: (Set<String>) -> Unit = { next ->
        selectedMachines = next
        HomeMachineFilters.save(context, state.workspaceId, next)
    }
    val selectScope = { next: HomeScope ->
        homeScope = next
        HomeGroupings.saveScope(context, scopeKey, next)
        if (selectedOwners.isNotEmpty()) selectedOwners = emptySet()
    }
    var settledExpanded by rememberSaveable { mutableStateOf(false) }
    val owner = state.userId.takeIf { homeScope == HomeScope.Mine }
    val (activeHolds, effectiveSnapshot) = LocalHomeOptimisticHolds.current?.let { it to state.snapshot }
        ?: rememberHeldCatalogSnapshot(state.userId, state.workspaceId, state.snapshot)
    val machineCandidates = remember(effectiveSnapshot, state.onlineMachineIds, archived) {
        HomeFilterModel.machineCandidates(effectiveSnapshot, state.onlineMachineIds, archived)
    }
    val ownerCandidates = remember(effectiveSnapshot, state.members, state.userId, archived) {
        HomeFilterModel.ownerCandidates(effectiveSnapshot, state.members, state.userId, archived)
    }
    LaunchedEffect(state.workspaceId, effectiveSnapshot, state.onlineMachineIds, archived) {
        if (!archived && effectiveSnapshot != null) {
            val pruned = HomeFilterModel.prunePersistedMachines(selectedMachines, effectiveSnapshot, state.onlineMachineIds)
            if (pruned != selectedMachines) {
                selectedMachines = pruned
                HomeMachineFilters.save(context, state.workspaceId, pruned)
            }
        }
    }
    LaunchedEffect(ownerCandidates) {
        val pruned = HomeFilterModel.pruneOwners(selectedOwners, ownerCandidates)
        if (pruned != selectedOwners) selectedOwners = pruned
    }
    val activeMachineFilter = remember(selectedMachines, machineCandidates) {
        HomeFilterModel.effectiveMachineFilter(selectedMachines, machineCandidates)
    }
    val activeOwnerFilter = remember(selectedOwners, ownerCandidates) {
        HomeFilterModel.effectiveOwnerFilter(selectedOwners, ownerCandidates)
    }
    val activeMachineItems = remember(machineCandidates, activeMachineFilter) {
        machineCandidates.filter { it.id in activeMachineFilter }
    }
    val activeOwnerItems = remember(ownerCandidates, activeOwnerFilter) {
        ownerCandidates.filter { it.id in activeOwnerFilter }
    }
    val hasActiveFilters = activeMachineFilter.isNotEmpty() || activeOwnerFilter.isNotEmpty()
    val clearAllFilters = {
        updateMachines(emptySet())
        selectedOwners = emptySet()
    }
    val archivedDone = stringResource(R.string.home_archived_done)
    val archiveFailed = stringResource(R.string.home_archive_failed)
    val unarchived = stringResource(R.string.home_unarchived)
    val unarchiveFailed = stringResource(R.string.home_unarchive_failed)
    // Long-press Archive / Unarchive (iOS row actions): one write per tap, never retried; the
    // catalog then moves the row between the open and archived lists.
    val snapshotNow by androidx.compose.runtime.rememberUpdatedState(effectiveSnapshot)
    val confirmedSnapshot = activeHolds.confirmedSnapshot ?: state.snapshot
    val confirmedSnapshotNow by androidx.compose.runtime.rememberUpdatedState(confirmedSnapshot)
    val setArchived: ((ChatItem, Boolean) -> Unit)? = onSetArchived?.let { write -> { chat: ChatItem, value: Boolean ->
        notices.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            val ok = activeHolds.runArchive(chat.id, value, snapshotNow?.sessions.orEmpty()) {
                write(chat.id, value)
            }
            snackbar.showSnackbar(when {
                value && ok -> archivedDone
                value -> archiveFailed
                ok -> unarchived
                else -> unarchiveFailed
            })
        }
        Unit
    } }
    // Status view actions: the Later sheet, the sub-conversation question and Undo live in one host.
    val statusList = if (activeOwnerFilter.isEmpty() && homeScope == HomeScope.Mine) app.lody.android.runtime.StatusViewScope.Mine else app.lody.android.runtime.StatusViewScope.Team
    // A role discovered after the runtime started can revoke an already-open action sheet.
    val readOnly = state.userId?.let { state.members[it] }?.readOnly == true
    val readOnlyNow by androidx.compose.runtime.rememberUpdatedState(readOnly)
    val roleNow by androidx.compose.runtime.rememberUpdatedState(
        app.lody.android.auth.WorkspaceRole.parse(state.userId?.let { state.members[it] }?.role),
    )
    val statusActions = rememberStatusActions(statusView.takeUnless { readOnly }, snackbar, statusList, holds = activeHolds) { snapshotNow?.sessions.orEmpty() }
    val statusFailed = stringResource(R.string.status_write_failed)
    val dropRefused = stringResource(R.string.status_drop_refused)
    // The row whose parent conversation is being chosen.
    var parentFor by remember { mutableStateOf<ChatItem?>(null) }
    // A section name prompt: (section id or null for a new one, its name, the row to move into a new one).
    var sectionDialog by remember { mutableStateOf<Triple<String?, String, String?>?>(null) }
    var deleting by remember { mutableStateOf<Pair<String, String>?>(null) }
    var renameTarget by remember(scope) { mutableStateOf<app.lody.android.chat.RenameSessionTarget?>(null) }
    var renameOnlineMachines by remember(scope) { mutableStateOf<Set<String>?>(null) }
    val creation = settingsDeps.creation
    LaunchedEffect(renameTarget?.id, scope, creation) {
        if (renameTarget == null || scope == null || creation == null) {
            renameOnlineMachines = null
            return@LaunchedEffect
        }
        launch {
            try {
                creation.observeOptions(scope).collect { options ->
                    if (options != null) {
                        renameOnlineMachines = options.onlineMachineIds
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the last known presence or null (unknown) on transient observation failure.
            }
        }
        try {
            val loaded = creation.options(scope, null)
            renameOnlineMachines = loaded.onlineMachineIds
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep null (unknown) so a transient read error never falsely disables as offline.
        }
    }
    LaunchedEffect(readOnly) {
        if (readOnly) renameTarget = null
    }
    val renameFailedText = stringResource(R.string.session_rename_failed)
    val openRenameDialog: ((ChatItem) -> Unit)? = onRenameSession?.takeUnless { readOnly }?.let {
        { chat: ChatItem ->
            val session = snapshotNow?.sessions?.firstOrNull { it.id == chat.id }
            renameTarget = app.lody.android.chat.RenameSessionTarget(
                id = chat.id,
                title = session?.title?.ifBlank { null } ?: chat.title,
                machineId = session?.machineId.orEmpty(),
                archived = session?.archived ?: false,
            )
        }
    }
    // Section management follows the layout's grant, and waits until the section rows were read.
    val manageSections = effectiveSnapshot?.statusView?.let { it.sectionsLoaded && it.team.canManageSections } == true
    val pinSections = remember(effectiveSnapshot?.pinSections) { listOf<Pair<String?, String?>>(null to null) + effectiveSnapshot?.pinSections.orEmpty().map { it.id to it.name } }
    val statusControls = remember(statusActions, statusView, manageSections, statusList, readOnly, pinSections, activeHolds) {
        if (statusActions == null || statusView == null || readOnly) null else {
            val run: (app.lody.android.runtime.StatusViewCommand, (Boolean) -> Unit) -> Unit = { command, done ->
                notices.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    if (readOnlyNow) {
                        done(false)
                        return@launch
                    }
                    val ok = activeHolds.runStatus(statusList, command) { statusView.run(command, statusList) } > 0
                    done(ok)
                    if (!ok) snackbar.showSnackbar(statusFailed)
                }
            }
            // A drop the runtime refused (no writes) says so; an error says the write failed.
            val drop: (app.lody.android.runtime.StatusViewCommand.Move) -> Unit = { command ->
                notices.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    if (readOnlyNow) return@launch
                    val writes = activeHolds.runStatus(statusList, command) { statusView.run(command, statusList) }
                    if (writes == 0) snackbar.showSnackbar(dropRefused) else if (writes < 0) snackbar.showSnackbar(statusFailed)
                }
            }
            StatusListControls(
                actions = statusActions,
                run = run,
                drop = drop,
                parentOf = { id -> snapshotNow?.let { ChatListModel.parentOf(it, id) } },
                onPickParent = { chat -> parentFor = chat },
                manageSections = manageSections,
                onNewSection = { moving -> sectionDialog = Triple(null, "", moving) },
                onRenameSection = { id, name -> sectionDialog = Triple(id, name, null) },
                onDeleteSection = { id, name -> deleting = id to name },
                target = { chat ->
                    val tree = snapshotNow?.let { ChatListModel.openedTree(it, chat.id) }.orEmpty()
                    // Where pinned rows sit in this scope's layout, so Undo after Settle pins them back.
                    val layout = snapshotNow?.statusView?.let { if (statusList == app.lody.android.runtime.StatusViewScope.Mine) it.mine else it.team }
                    val visibleIds = ChatListModel.visibleChildIds(layout, chat.id)
                    StatusTarget(
                        chat.id, chat.tier, tree.map { it.id },
                        tree.filter { ChatListModel.attention(it) == ChatAttention.Running }.mapTo(mutableSetOf()) { it.id },
                        ChatListModel.pinPlaces(layout),
                        visibleOpened = visibleIds,
                        follows = ChatListModel.following(layout),
                    )
                },
                pinSections = pinSections,
            )
        }
    }
    LaunchedEffect(readOnly) {
        if (readOnly) { sectionDialog = null; deleting = null; parentFor = null }
    }
    parentFor.takeUnless { readOnly }?.let { chat ->
        val candidates = remember(chat.id, effectiveSnapshot) {
            effectiveSnapshot?.let { snapshot ->
                val projects = snapshot.projects.associateBy { it.id }
                ChatListModel.parentCandidates(snapshot, chat.id).map { session ->
                    ParentCandidate(session.id, session.title, projects[session.projectId]?.name.orEmpty())
                }
            }.orEmpty()
        }
        val hasParent = effectiveSnapshot?.let { ChatListModel.parentOf(it, chat.id) } != null
        ParentPickerSheet(
            stringResource(if (hasParent) R.string.status_parent_change else R.string.status_parent_set),
            candidates,
            onDismiss = { parentFor = null },
        ) { parentId ->
            parentFor = null
            statusControls?.run?.invoke(app.lody.android.runtime.StatusViewCommand.SetParent(chat.id, parentId)) {}
        }
    }
    sectionDialog.takeUnless { readOnly }?.let { (id, name, moving) ->
        SectionNameDialog(stringResource(if (id == null) R.string.status_section_new else R.string.status_section_rename), name, onDismiss = { sectionDialog = null }) { next ->
            sectionDialog = null
            val created = java.util.UUID.randomUUID().toString()
            statusControls?.run?.invoke(
                if (id == null) app.lody.android.runtime.StatusViewCommand.CreateSection(created, next)
                else app.lody.android.runtime.StatusViewCommand.RenameSection(id, next),
            ) { ok ->
                // From a row's menu, the row then moves into the section it named.
                if (ok && id == null && moving != null) statusControls.run(app.lody.android.runtime.StatusViewCommand.Move(moving, app.lody.android.runtime.StatusViewTarget.Pinned(created), null)) {}
            }
        }
    }
    deleting.takeUnless { readOnly }?.let { (id, name) ->
        DeleteSectionDialog(name, onDismiss = { deleting = null }) {
            deleting = null
            statusControls?.run?.invoke(app.lody.android.runtime.StatusViewCommand.DeleteSection(id)) {}
        }
    }
    // The Schedules view menu's Show finished switch: in memory, so ended schedules start hidden.
    var showFinished by remember { mutableStateOf(false) }
    val listSnapshot = if (effectiveSnapshot == null || effectiveSnapshot.sessions.isEmpty() || searching || archived) {
        effectiveSnapshot
    } else {
        androidx.compose.runtime.key(
            state.userId, state.workspaceId, readOnly, activeHolds.state,
            grouping, owner, activeMachineFilter, activeOwnerFilter,
        ) { rememberListSnapshot(effectiveSnapshot) }
    }
    val sections = remember(listSnapshot, grouping, owner, archived, activeMachineFilter, activeOwnerFilter) {
        listSnapshot?.let {
            ChatListModel.home(
                snapshot = it,
                grouping = grouping,
                owner = owner,
                archived = archived,
                machineIds = activeMachineFilter,
                ownerIds = activeOwnerFilter,
            )
        }.orEmpty()
    }
    // An empty Chats page has no LazyColumn to emit scroll samples, so expand the bar here.
    LaunchedEffect(tab, searching, sections.isEmpty()) {
        if (tab == HomeTab.Chats && !searching && sections.isEmpty()) {
            barScroll.expand()
            barCollapsed = false
        }
    }
    val archivedTimeline = remember(effectiveSnapshot, archived) { if (archived) effectiveSnapshot?.let { ChatListModel.timeline(it, archived = true) }.orEmpty() else emptyList() }
    val openTimeline = remember(effectiveSnapshot, searching, archived) {
        if (searching && !archived) effectiveSnapshot?.let { ChatListModel.timeline(it) }.orEmpty() else emptyList()
    }

    BackHandler(enabled = searching) { closeSearch() }

    // Settings pages take the same back gesture as a conversation, with Home held underneath.
    SettingsNavigator(
        page = settingsPage,
        onPageChange = setSettingsPage,
        state = state,
        deps = settingsDeps,
        scope = scope,
    ) {
    val editing = scheduleEditor
    if (editing != null && activeScheduleList != null) {
        // Full screen over Home, like a new chat; the list keeps its state underneath.
        app.lody.android.schedules.ScheduleEditorScreen(
            activeScheduleList, editing.scheduleIdOrNull, effectiveSnapshot, creation,
            onClose = { scheduleEditor = null }, onNotice = notice,
            onSaveFailed = { message ->
                notices.launch {
                    val answer = snackbar.showSnackbar(message, editLabel, duration = androidx.compose.material3.SnackbarDuration.Long)
                    if (answer == androidx.compose.material3.SnackbarResult.ActionPerformed) scheduleEditor = editing
                }
            },
            onOpenSession = { scheduleEditor = null; onOpenSession(it) },
        )
        return@SettingsNavigator
    }

    val archivedPage = archived && tab == HomeTab.Chats
    val selectedWorkspace = state.workspaces.firstOrNull { it.id == state.workspaceId }
    val e2eeLocked = selectedWorkspace?.contentMode == app.lody.android.auth.WorkspaceContentMode.E2EE &&
        e2eeWorkspaceState?.kind?.allowsContent != true
    val markAllReadPlan = remember(effectiveSnapshot, archived, owner, activeMachineFilter, activeOwnerFilter, scope, onMarkSessionRead, e2eeLocked) {
        if (archived || e2eeLocked || effectiveSnapshot == null || scope == null || onMarkSessionRead == null) {
            ChatListModel.MarkAllReadPlan()
        } else {
            ChatListModel.markAllReadPlan(
                snapshot = effectiveSnapshot,
                owner = owner,
                machineIds = activeMachineFilter,
                ownerIds = activeOwnerFilter,
                now = StatusClock.now(),
            )
        }
    }
    var markAllReadConfirm by remember(scope) { mutableStateOf<ChatListModel.MarkAllReadPlan?>(null) }
    var markingAllRead by remember(scope) { mutableStateOf(false) }
    val currentScope by androidx.compose.runtime.rememberUpdatedState(scope)
    val markAllReadDoneText = stringResource(R.string.home_mark_all_read_done)
    val markAllReadFailedText = stringResource(R.string.home_mark_all_read_failed)
    val canSelect = archivedPage && !searching && !readOnly && scope != null && onDeleteArchive != null &&
        selectedWorkspace?.contentMode == app.lody.android.auth.WorkspaceContentMode.PLAINTEXT
    val selection = remember(scope, canSelect) { if (canSelect) ArchiveSelection() else null }
    val archiveResources = androidx.compose.ui.platform.LocalResources.current
    val archiveEditing = selection?.takeIf { it.active }
    val currentSelection by androidx.compose.runtime.rememberUpdatedState(selection)
    BackHandler(enabled = archiveEditing != null) { archiveEditing?.cancel() }
    val pageColor = if (archivedPage) LodyTheme.colors.bgArchived else LodyTheme.colors.bgBase
    val backdrop = rememberLodyBackdrop(pageColor)
    val inOnboardingTab = tab == HomeTab.Chats && !searching && !archived
    // A plaintext workspace has the first-run guide, because its computers register themselves.
    val encryptedGuide = selectedWorkspace?.contentMode == app.lody.android.auth.WorkspaceContentMode.E2EE &&
        effectiveSnapshot?.let { it.machineIds.isEmpty() && it.sessions.isEmpty() } == true
    val showOnboarding = inOnboardingTab && (encryptedGuide || firstRunGuide != null)
    val todayAddedText = stringResource(R.string.today_added_toast)
    val todayOpenAction = stringResource(R.string.today_open_action)
    val todayAddFailedText = stringResource(R.string.today_error_add_failed)
    val todayE2eeBlockedText = stringResource(R.string.today_e2ee_blocked_toast)
    val e2eeUnlockToCreateText = stringResource(R.string.e2ee_unlock_to_start_chat)
    val addToTodayAction: ((ChatItem) -> Unit)? = if (onAddToToday != null && selectedWorkspace?.contentMode == app.lody.android.auth.WorkspaceContentMode.PLAINTEXT) {
        { chat ->
            notices.launch {
                try {
                    onAddToToday(chat.id)
                    val res = snackbar.showSnackbar(
                        message = todayAddedText,
                        actionLabel = todayOpenAction,
                        duration = androidx.compose.material3.SnackbarDuration.Short,
                    )
                    if (res == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                        searching = false; query = ""
                        if (sidebarHost != null) {
                            sidebarHost.onSelectDestination(RegularDetailDestination.Today)
                        } else {
                            pendingTodayTarget = app.lody.android.today.TodayExternalTarget(
                                ownerUserId = scope?.accountId,
                                anchorDate = app.lody.android.today.TodayDateHelper.localToday(),
                            )
                            setTab(HomeTab.Today)
                        }
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (e: app.lody.android.auth.AuthFailure) {
                    snackbar.showSnackbar(if (e.message == "workspace_e2ee_unsupported") todayE2eeBlockedText else todayAddFailedText)
                } catch (_: Exception) {
                    snackbar.showSnackbar(todayAddFailedText)
                }
            }
            Unit
        }
    } else null
    val todayActive = tab == HomeTab.Today && selectedWorkspace?.contentMode == app.lody.android.auth.WorkspaceContentMode.PLAINTEXT && todayService != null && scope != null
    val activeRename = renameTarget
    if (activeRename != null && onRenameSession != null && !readOnly) {
        val latestSession = effectiveSnapshot?.sessions?.firstOrNull { it.id == activeRename.id }
        val effectiveTarget = if (latestSession != null) {
            activeRename.copy(machineId = latestSession.machineId, archived = latestSession.archived)
        } else activeRename
        val capabilities = effectiveSnapshot?.machineCapabilities?.get(effectiveTarget.machineId).orEmpty()
        val machineOnline = renameOnlineMachines?.let { effectiveTarget.machineId in it }
        app.lody.android.chat.RenameSessionDialog(
            target = effectiveTarget,
            machineOnline = machineOnline,
            machineCapabilities = capabilities,
            onGenerateTitle = onGenerateSessionTitle,
            onDismiss = { renameTarget = null },
            onSave = { nextTitle ->
                renameTarget = null
                notices.launchSessionRename(snackbar, renameFailedText) {
                    onRenameSession(effectiveTarget.id, nextTitle)
                }
            },
        )
    }
    CompositionLocalProvider(LocalArchiveSelection provides selection, LocalArchivedPage provides archivedPage, LocalLodyBackdrop provides backdrop, LocalLodyGlassPage provides pageColor, LocalHomeOptimisticHolds provides activeHolds) {
    markAllReadConfirm?.let { pendingPlan ->
        val activeScope = scope
        if (activeScope == null || onMarkSessionRead == null) {
            markAllReadConfirm = null
        } else {
            MarkAllReadConfirmation(
                count = pendingPlan.conversationCount,
                dismiss = { markAllReadConfirm = null },
                confirm = {
                    markAllReadConfirm = null
                    if (markingAllRead || pendingPlan.isEmpty) return@MarkAllReadConfirmation
                    markingAllRead = true
                    notices.launch {
                        var failed = 0
                        try {
                            for (receipt in pendingPlan.receipts) {
                                if (currentScope != activeScope) break
                                val lastReadAt = receipt.lastReadAt ?: continue
                                try {
                                    onMarkSessionRead(activeScope, receipt.sessionId, lastReadAt)
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    failed += 1
                                }
                            }
                        } finally {
                            markingAllRead = false
                        }
                        if (currentScope == activeScope) {
                            notice(if (failed == 0) markAllReadDoneText else markAllReadFailedText)
                        }
                    }
                },
            )
        }
    }
    archiveEditing?.confirmation?.let { plan ->
        val worktree = confirmedSnapshot?.sessions.orEmpty().any { it.id in plan && !ChatListModel.isChat(it.projectId) }
        ArchiveConfirmation(plan.size, worktree, dismiss = { archiveEditing.confirmation = null }) {
            archiveEditing.confirmation = null
            archiveEditing.busy = true
            notices.launch {
                try {
                    val failed = deleteArchives(plan, {
                        if (currentSelection === archiveEditing && !readOnlyNow) confirmedSnapshotNow?.sessions.orEmpty() else emptyList()
                    }, allowed = { canPermanentlyDelete(confirmedSnapshotNow?.sessions.orEmpty(), it, state.userId, roleNow) }) { id, ids -> checkNotNull(onDeleteArchive)(checkNotNull(scope), id, ids) }
                    if (currentSelection !== archiveEditing) return@launch
                    archiveEditing.selected = failed.intersect(archiveEditing.visible)
                    archiveEditing.active = archiveEditing.selected.isNotEmpty()
                    if (failed.isNotEmpty()) notice(archiveResources.getString(R.string.home_batch_failed, failed.size))
                } finally {
                    archiveEditing.busy = false
                }
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
    Scaffold(
        containerColor = homePageColor(),
        // Bars handle their own edges; Scaffold supplies the bottom inset when search hides the bar.
        contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
            .only((if (sidebarMode) WindowInsetsSides.Start else WindowInsetsSides.Horizontal) + WindowInsetsSides.Bottom),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            if (!todayActive && tab != HomeTab.PullRequests) {
                // The top bar is opaque page colour: its capsules are glass over that, not over the list.
                CompositionLocalProvider(LocalLodyBackdrop provides null) {
                val topBarHorizontalSides = if (sidebarMode) WindowInsetsSides.Start else WindowInsetsSides.Horizontal
                when {
                    archiveEditing != null -> Row(
                        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + topBarHorizontalSides))
                            .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.xs),
                        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.home_batch_count, archiveEditing.selected.size), style = LodyTheme.typography.headline, color = LodyTheme.colors.textPrimary)
                        LodyGlassCapsuleButton(stringResource(android.R.string.cancel), onClick = archiveEditing::cancel, enabled = !archiveEditing.busy)
                    }
                    searching -> SearchTopBar(
                        query,
                        onQueryChange = { query = it },
                        onClose = closeSearch,
                        insetsSides = WindowInsetsSides.Top + topBarHorizontalSides,
                    )
                    // Schedules keeps the Chats header (workspace, sync, search) with its own view menu.
                    tab == HomeTab.Chats || tab == HomeTab.Schedules -> Column(Modifier.fillMaxWidth().background(homePageColor())) {
                        HomeHeader(
                            state, syncShown, onSearch = { searching = true }, onSelectWorkspace = onSelectWorkspace,
                            menuKey = tab,
                            insetsSides = WindowInsetsSides.Top + topBarHorizontalSides,
                            filterActive = tab == HomeTab.Chats && hasActiveFilters,
                        ) { expanded, onDismiss ->
                            if (tab == HomeTab.Chats) {
                                ViewMenu(
                                    expanded = expanded,
                                    onDismiss = onDismiss,
                                    scope = homeScope,
                                    onSelectScope = selectScope,
                                    grouping = grouping,
                                    onSelectGrouping = selectGrouping,
                                    details = details,
                                    onToggle = toggleDetail,
                                    archived = archived,
                                    onArchived = { archived = it },
                                    canMarkAllRead = !markingAllRead && !markAllReadPlan.isEmpty,
                                    onMarkAllRead = { markAllReadConfirm = markAllReadPlan },
                                    machineCandidates = machineCandidates,
                                    selectedMachines = activeMachineFilter,
                                    ownerCandidates = ownerCandidates,
                                    selectedOwners = activeOwnerFilter,
                                    onOpenMachines = { onDismiss(); machineFilterSheetOpen = true },
                                    onOpenOwners = { onDismiss(); ownerFilterSheetOpen = true },
                                    onClearFilters = clearAllFilters,
                                )
                            } else {
                                ScheduleViewMenu(expanded, onDismiss, showFinished) { showFinished = it }
                            }
                        }
                        if (tab == HomeTab.Chats && hasActiveFilters && !showOnboarding) {
                            HomeActiveFilterBar(
                                machines = activeMachineItems,
                                owners = activeOwnerItems,
                                pageColor = homePageColor(),
                                insetsSides = topBarHorizontalSides,
                                onTapMachines = { machineFilterSheetOpen = true },
                                onTapOwners = { ownerFilterSheetOpen = true },
                                onRemoveMachine = { id -> updateMachines(selectedMachines - id) },
                                onRemoveOwner = { id -> selectedOwners = selectedOwners - id },
                                onClearAll = clearAllFilters,
                            )
                        }
                    }
                    else -> TitleTopBar(stringResource(tab.label), onBack = null)
                }
                }
            }
        },
        bottomBar = {
            if (archiveEditing != null) {
                ArchiveSelectionBar(archiveEditing) {
                    val sessions = confirmedSnapshotNow?.sessions.orEmpty()
                    val plan = archiveEditing.selected.associateWith { archiveTargets(sessions, it).orEmpty() }
                    when {
                        plan.values.any { it.isEmpty() } -> notice(archiveResources.getString(R.string.session_delete_busy))
                        plan.keys.any { !canPermanentlyDelete(sessions, it, state.userId, roleNow) } ->
                            notice(archiveResources.getString(if (roleNow == null) R.string.session_delete_failed else R.string.home_batch_denied))
                        else -> archiveEditing.confirmation = plan
                    }
                }
            } else if (!searching && !(tab == HomeTab.Today && hideBottomBarForToday)) {
                if (sidebarHost != null) {
                    val addsSchedule = sidebarHost.activeDestination == RegularDetailDestination.Schedules
                    InboxPadBar(
                        destination = sidebarHost.activeDestination,
                        onSelect = sidebarHost.onSelectDestination,
                        onOpenSettings = sidebarHost.onOpenSettings,
                        addsSchedule = addsSchedule,
                        onCreate = {
                            val activeWs = state.workspaces.firstOrNull { it.id == state.workspaceId }
                            val allowsCreate = activeWs?.contentMode == app.lody.android.auth.WorkspaceContentMode.PLAINTEXT ||
                                (activeWs?.contentMode == app.lody.android.auth.WorkspaceContentMode.E2EE &&
                                    e2eeWorkspaceState?.kind == app.lody.android.e2ee.E2eeWorkspaceStateKind.READY)
                            if (!allowsCreate) {
                                notice(
                                    if (activeWs?.contentMode == app.lody.android.auth.WorkspaceContentMode.E2EE && e2eeRuntimeAvailable) {
                                        e2eeUnlockToCreateText
                                    } else {
                                        state.placeholder
                                    },
                                )
                            } else if (addsSchedule) {
                                sidebarHost.onNewSchedule()
                            } else {
                                onNewChat()
                            }
                        },
                    )
                } else {
                    val adds = tab == HomeTab.Schedules && activeScheduleList != null
                    HomeBottomBar(
                        selected = tab,
                        collapsed = tab == HomeTab.Chats && barCollapsed,
                        onSelect = { next ->
                            // The compact bar shows only the selected tab; tapping it restores the full bar.
                            if (next == tab && barCollapsed) {
                                barScroll.expand()
                                barCollapsed = false
                            } else setTab(next)
                        },
                        adds = adds,
                        onCreate = {
                            val activeWs = state.workspaces.firstOrNull { it.id == state.workspaceId }
                            val allowsCreate = activeWs?.contentMode == app.lody.android.auth.WorkspaceContentMode.PLAINTEXT ||
                                (activeWs?.contentMode == app.lody.android.auth.WorkspaceContentMode.E2EE &&
                                    e2eeWorkspaceState?.kind == app.lody.android.e2ee.E2eeWorkspaceStateKind.READY)
                            if (!allowsCreate) {
                                notice(
                                    if (activeWs?.contentMode == app.lody.android.auth.WorkspaceContentMode.E2EE && e2eeRuntimeAvailable) {
                                        e2eeUnlockToCreateText
                                    } else {
                                        state.placeholder
                                    },
                                )
                            } else if (adds) scheduleEditor = ScheduleEditorTarget.New else onNewChat()
                        },
                    )
                }
            }
        },
    ) { padding ->
        // The bars float over this content; their glass samples it. Each tab marks the page
        // under its chrome. HomeList records the Chats page itself, so the project index
        // floating over that list stays outside the source subtree and samples the list.
        when {
            tab == HomeTab.Today && selectedWorkspace?.contentMode == app.lody.android.auth.WorkspaceContentMode.E2EE -> {
                if (e2eeRuntimeAvailable) {
                    val gateState = e2eeWorkspaceState ?: app.lody.android.e2ee.E2eeWorkspaceState(
                        selectedWorkspace.id,
                        app.lody.android.e2ee.E2eeWorkspaceStateKind.LOCKED,
                    )
                    Box(Modifier.fillMaxSize().padding(padding).lodyBackdropSource(backdrop)) {
                        app.lody.android.today.TodayE2eeLockScreen(
                            e2eeState = gateState,
                            workspaceName = selectedWorkspace.name,
                            onUnlockWithRecovery = onE2eeUnlockRecovery,
                            onPairDevice = { onE2eePairDevice(app.lody.android.e2ee.pairing.E2eePairingRole.Requester) },
                            onReplaceCheckpoint = onE2eeReplaceCheckpoint,
                            onRetry = onE2eeRetry,
                        )
                    }
                } else {
                    WorkspaceUnavailablePlaceholder(
                        placeholder = state.placeholder,
                        workspace = selectedWorkspace,
                        onRetry = onSelectWorkspace,
                        modifier = Modifier.padding(padding).lodyBackdropSource(backdrop),
                    )
                }
            }
            tab != HomeTab.Settings && selectedWorkspace?.contentMode == app.lody.android.auth.WorkspaceContentMode.E2EE &&
                !e2eeRuntimeAvailable -> {
                WorkspaceUnavailablePlaceholder(
                    placeholder = state.placeholder,
                    workspace = selectedWorkspace,
                    onRetry = onSelectWorkspace,
                    modifier = Modifier.padding(padding).lodyBackdropSource(backdrop),
                )
            }
            tab != HomeTab.Settings && selectedWorkspace?.contentMode == app.lody.android.auth.WorkspaceContentMode.E2EE &&
                e2eeWorkspaceState?.kind != app.lody.android.e2ee.E2eeWorkspaceStateKind.READY -> {
                val gateState = e2eeWorkspaceState ?: app.lody.android.e2ee.E2eeWorkspaceState(
                    selectedWorkspace.id,
                    app.lody.android.e2ee.E2eeWorkspaceStateKind.LOCKED,
                )
                Box(Modifier.fillMaxSize().lodyBackdropSource(backdrop)) {
                    app.lody.android.e2ee.gate.E2eeGateStateView(
                        state = gateState,
                        workspaceName = selectedWorkspace.name,
                        contentPadding = padding,
                        onUnlockWithRecovery = onE2eeUnlockRecovery,
                        onPairDevice = { onE2eePairDevice(app.lody.android.e2ee.pairing.E2eePairingRole.Requester) },
                        onReplaceCheckpoint = onE2eeReplaceCheckpoint,
                        onRetry = onE2eeRetry,
                    )
                }
            }
            tab != HomeTab.Settings && selectedWorkspace?.contentMode != app.lody.android.auth.WorkspaceContentMode.PLAINTEXT &&
                selectedWorkspace?.contentMode != app.lody.android.auth.WorkspaceContentMode.E2EE -> {
                WorkspaceUnavailablePlaceholder(
                    placeholder = state.placeholder,
                    workspace = selectedWorkspace,
                    onRetry = onSelectWorkspace,
                    modifier = Modifier.padding(padding).lodyBackdropSource(backdrop),
                )
            }
            tab == HomeTab.Today && todayService != null && scope != null -> {
                val target = externalTodayTarget ?: pendingTodayTarget
                Box(Modifier.fillMaxSize().lodyBackdropSource(backdrop)) {
                    app.lody.android.today.TodayTabHost(
                        scope = scope,
                        service = todayService,
                        snapshot = effectiveSnapshot,
                        members = state.members,
                        creation = creation,
                        statusActions = statusActions,
                        onToggleSessionRead = { sessionId, markAsRead -> onToggleSessionRead?.invoke(sessionId, markAsRead) },
                        onOpenSession = onOpenSession,
                        onSubmitConvertedTask = { req -> onSubmitConvertedTask?.invoke(req) },
                        externalTarget = target,
                        onConsumedExternalTarget = {
                            if (externalTodayTarget != null) onConsumedExternalTodayTarget()
                            else pendingTodayTarget = null
                        },
                        bottomBarPadding = padding,
                        onChromeOccupancyChanged = { hideBottomBarForToday = it },
                    )
                }
            }
            tab == HomeTab.PullRequests && pullRequestsContent != null -> Box(Modifier.fillMaxSize().lodyBackdropSource(backdrop)) {
                pullRequestsContent(padding)
            }
            tab == HomeTab.Schedules -> Box(Modifier.fillMaxSize().lodyBackdropSource(backdrop)) {
                app.lody.android.schedules.SchedulesList(
                    activeScheduleList, if (searching) query else "", showFinished, { showFinished = true }, padding,
                    onOpen = { scheduleEditor = ScheduleEditorTarget.Existing(it.scheduleId) },
                    onNew = { scheduleEditor = ScheduleEditorTarget.New },
                    onOpenSession = onOpenSession,
                    onNotice = notice,
                    snapshot = effectiveSnapshot,
                )
            }
            showOnboarding -> Box(Modifier.fillMaxSize().lodyBackdropSource(backdrop)) {
                if (encryptedGuide) HomeOnboarding(padding) else firstRunGuide?.invoke(padding)
            }
            searching -> HomeList(
                ChatListModel.searchTimeline(if (archived && tab == HomeTab.Chats) archivedTimeline else openTimeline, query).map { HomeSection("bucket-${it.bucket}", HomeSection.Header.Bucket(it.bucket), it.chats) },
                details, padding, empty = stringResource(R.string.home_search_empty, query.trim()).takeIf { query.isNotBlank() },
                pinsLabels = false, onOpenChat = onOpenChat,
                onSetArchived = setArchived,
                onRename = openRenameDialog.takeIf { !(archived && tab == HomeTab.Chats) },
                onAddToToday = addToTodayAction.takeIf { !(archived && tab == HomeTab.Chats) },
                archivedList = archived && tab == HomeTab.Chats,
                owners = state.members.takeIf { it.isNotEmpty() },
                selectedSessionId = selectedSessionId,
                peekSession = peekSession,
            )
            // A project header already names the project, so rows drop it from their detail line.
            tab == HomeTab.Chats -> HomeList(
                sections,
                details,
                padding,
                // Active filters and archived empty states take precedence over the generic workspace placeholder.
                empty = when {
                    hasActiveFilters && effectiveSnapshot != null -> stringResource(R.string.home_filter_empty)
                    archived && effectiveSnapshot != null -> stringResource(R.string.home_archived_empty)
                    else -> state.placeholder
                },
                listState = chatsListState,
                projectIndex = !archived && grouping == HomeGrouping.Project,
                onProjectIndexJump = { barScroll.ignoreJump() },
                owners = state.members.takeIf { it.isNotEmpty() },
                settledExpanded = settledExpanded,
                onToggleSettled = { settledExpanded = !settledExpanded },
                onOpenChat = onOpenChat,
                onSetArchived = setArchived,
                onRename = openRenameDialog.takeIf { !archived },
                onAddToToday = addToTodayAction.takeIf { !archived },
                archivedList = archived,
                status = statusControls.takeIf { !archived },
                peekSession = peekSession,
                selectedSessionId = selectedSessionId,
            )
            else -> Box(Modifier.fillMaxSize().lodyBackdropSource(backdrop)) {
                SettingsHome(
                    state,
                    padding,
                    onSignOut,
                    onAgents = { setSettingsPage(SettingsPage.Agents) },
                    onPreferences = { setSettingsPage(SettingsPage.Preferences) },
                    onRoles = { setSettingsPage(SettingsPage.Roles) },
                    onShortcuts = { setSettingsPage(SettingsPage.Shortcuts) },
                    onGitIntegrations = { setSettingsPage(SettingsPage.GitIntegrations) },
                    onProjects = { setSettingsPage(SettingsPage.Projects) },
                    onMembers = { setSettingsPage(SettingsPage.Members) },
                    onUsage = { setSettingsPage(SettingsPage.Usage) },
                    onAbout = { setSettingsPage(SettingsPage.About) },
                    onDiagnostics = { setSettingsPage(SettingsPage.Diagnostics) },
                    onGeneral = { setSettingsPage(SettingsPage.General) },
                    onMachines = { setSettingsPage(SettingsPage.Machines) },
                )
            }
        }
    if (machineFilterSheetOpen && machineCandidates.size > 1) {
        HomeMachineFilterSheet(
            candidates = machineCandidates,
            selected = activeMachineFilter,
            onToggle = { id ->
                updateMachines(if (id in selectedMachines) selectedMachines - id else selectedMachines + id)
            },
            onClear = { updateMachines(emptySet()) },
            onDismiss = { machineFilterSheetOpen = false },
        )
    }
    if (ownerFilterSheetOpen && ownerCandidates.size > 1) {
        HomeOwnerFilterSheet(
            scope = homeScope,
            onSelectScope = selectScope,
            candidates = ownerCandidates,
            selected = activeOwnerFilter,
            onToggle = { id ->
                selectedOwners = if (id in selectedOwners) selectedOwners - id else selectedOwners + id
            },
            onClear = { selectedOwners = emptySet() },
            onDismiss = { ownerFilterSheetOpen = false },
        )
    }
    }
    }
    }
    }
}

// MARK: - Top bars

/** The space the workspace capsule may use: the bar, less its horizontal safe area and the controls' reserve. */
@Composable
private fun BoxWithConstraintsScope.workspaceMaxWidth(insetsSides: WindowInsetsSides = WindowInsetsSides.Horizontal): Dp {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val safe = WindowInsets.safeDrawing.only(insetsSides)
    val horizontal = with(density) { (safe.getLeft(this, layoutDirection) + safe.getRight(this, layoutDirection)).toDp() }
    return (maxWidth - horizontal - LodyLayout.homeTopBarTrailingReserve).coerceAtLeast(LodySize.touchTarget)
}

/**
 * Computes the horizontal start offset and maximum width for [HomeSyncPill] inside [HomeHeader].
 * Centers the pill optically over the bar when there is room, and clamps it inside the available
 * slot between the collapsed workspace avatar and the trailing Filter/Search capsule in narrow
 * widths (such as the 320 dp regular-width sidebar) so the controls never overlap.
 */
internal fun homeSyncPillHorizontalPlacement(
    totalWidthPx: Int,
    pillWidthPx: Int,
    startClearancePx: Int,
    endClearancePx: Int,
    isRtl: Boolean = false,
): Int {
    val leftBound = if (isRtl) endClearancePx else startClearancePx
    val rightBound = (totalWidthPx - (if (isRtl) startClearancePx else endClearancePx) - pillWidthPx)
        .coerceAtLeast(leftBound)
    val centered = (totalWidthPx - pillWidthPx) / 2
    return centered.coerceIn(leftBound, rightBound)
}

/** Chats and Schedules share the Home bar: workspace capsule, centred sync pill, view menu and search. */
@Composable
internal fun HomeHeader(
    state: ChatListUiState,
    syncShown: HomeSyncShown?,
    onSearch: () -> Unit,
    onSelectWorkspace: (Workspace) -> Unit,
    menuKey: Any = Unit,
    insetsSides: WindowInsetsSides = WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
    filterActive: Boolean = false,
    menu: @Composable (expanded: Boolean, onDismiss: () -> Unit) -> Unit,
) {
    BoxWithConstraints {
        val density = LocalDensity.current
        val layoutDirection = LocalLayoutDirection.current
        val safeHorizontal = WindowInsets.safeDrawing.only(insetsSides)
        val startSafePx = with(density) {
            if (layoutDirection == LayoutDirection.Rtl) safeHorizontal.getRight(this, layoutDirection)
            else safeHorizontal.getLeft(this, layoutDirection)
        }
        val endSafePx = with(density) {
            if (layoutDirection == LayoutDirection.Rtl) safeHorizontal.getLeft(this, layoutDirection)
            else safeHorizontal.getRight(this, layoutDirection)
        }
        val startClearancePx = startSafePx + with(density) {
            (LodyLayout.screenPaddingX + LodySize.touchTarget + LodySpacing.sm).roundToPx()
        }
        val trailingCapsuleWidth = LodySize.touchTarget * 2 + LodySpacing.md + LodySpacing.xxs * 2
        val endClearancePx = endSafePx + with(density) {
            (LodyLayout.screenPaddingX + trailingCapsuleWidth + LodySpacing.sm).roundToPx()
        }
        HomeTopBar(
            state,
            onSearch = onSearch,
            onSelectWorkspace = onSelectWorkspace,
            collapsed = syncShown != null,
            workspaceMaxWidth = workspaceMaxWidth(insetsSides),
            menuKey = menuKey,
            insetsSides = insetsSides,
            filterActive = filterActive,
            menu = menu,
        )
        Box(
            Modifier
                .matchParentSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .layout { measurable, constraints ->
                    val availableWidth = (constraints.maxWidth - startClearancePx - endClearancePx).coerceAtLeast(0)
                    val placeable = measurable.measure(
                        constraints.copy(minWidth = 0, maxWidth = availableWidth, minHeight = 0),
                    )
                    val x = homeSyncPillHorizontalPlacement(
                        totalWidthPx = constraints.maxWidth,
                        pillWidthPx = placeable.width,
                        startClearancePx = startClearancePx,
                        endClearancePx = endClearancePx,
                        isRtl = layoutDirection == LayoutDirection.Rtl,
                    )
                    val y = ((constraints.maxHeight - placeable.height) / 2).coerceAtLeast(0)
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        placeable.place(x, y)
                    }
                },
        ) {
            HomeSyncPill(syncShown)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeTopBar(
    state: ChatListUiState,
    onSearch: () -> Unit,
    onSelectWorkspace: (Workspace) -> Unit,
    collapsed: Boolean = false,
    workspaceMaxWidth: Dp,
    menuKey: Any = Unit,
    insetsSides: WindowInsetsSides = WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
    filterActive: Boolean = false,
    menu: @Composable (expanded: Boolean, onDismiss: () -> Unit) -> Unit,
) {
    val colors = LodyTheme.colors
    var menuOpen by remember(menuKey) { mutableStateOf(false) }
    TopAppBar(
        expandedHeight = LodySize.touchTarget + LodySpacing.sm,
        windowInsets = WindowInsets.safeDrawing.only(insetsSides),
        title = { WorkspaceCapsule(state, onSelectWorkspace, collapsed = collapsed, maxWidth = workspaceMaxWidth) },
        actions = {
            HomeBarActionCapsule(
                onOpenMenu = { menuOpen = true },
                onSearch = onSearch,
                filterActive = filterActive,
                menu = { menu(menuOpen) { menuOpen = false } },
            )
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = homePageColor(), scrolledContainerColor = homePageColor()),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TitleTopBar(title: String, onBack: (() -> Unit)?) {
    val colors = LodyTheme.colors
    TopAppBar(
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        title = { Text(title, style = LodyTheme.typography.headline, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
            if (onBack != null) {
                val back = stringResource(R.string.chat_back)
                IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = back }) {
                    Glyph(LodyIcons.Back, colors.iconPrimary)
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = homePageColor(), scrolledContainerColor = homePageColor()),
    )
}

/**
 * Workspace logo + name in a floating capsule; tapping switches workspace. The capsule hugs the
 * name up to the bar's remaining width (iOS `InboxChrome.layout`), so a long name ellipsizes
 * rather than stopping short. Connection state floats in [HomeSyncPill] instead, so the entry
 * collapses to a circular logo while the pill is up (as iOS).
 */
@Composable
private fun WorkspaceCapsule(
    state: ChatListUiState,
    onSelect: (Workspace) -> Unit,
    collapsed: Boolean,
    maxWidth: Dp,
) {
    val colors = LodyTheme.colors
    val onCreateWorkspace = LocalCreateWorkspace.current
    var open by remember { mutableStateOf(false) }
    val label = stringResource(R.string.home_account)
    // The circle's inset: the bar height less the avatar, as iOS `LodyMenuButtonStyle`.
    val capsuleInset = (LodySize.touchTarget - LodySize.avatarBar) / 2
    val endPadding by animateDpAsState(
        targetValue = if (collapsed) capsuleInset else LodySpacing.md,
        animationSpec = LodySpring.size(),
        label = "workspaceCapsuleEnd",
    )
    val capsuleInteraction = remember { MutableInteractionSource() }
    val capsulePress = rememberLodyGlassPress(capsuleInteraction)
    Box {
        Row(
            modifier = Modifier
                .widthIn(max = maxWidth)
                .height(LodySize.touchTarget)
                .lodyGlassPress(capsulePress)
                .lodyFloatingCapsule(pressAmount = { capsulePress.press })
                .clickable(
                    interactionSource = capsuleInteraction,
                    indication = LocalIndication.current,
                    role = Role.Button,
                ) { open = true }
                .semantics { contentDescription = "$label, ${state.workspaceName}" }
                .padding(start = capsuleInset, end = endPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The workspace's real logo once loaded, its initial until then (as iOS).
            Avatar(state.workspaceImage, state.initial, LodySize.avatarBar)
            // The name steps aside while the centred sync pill is up; its padding leaves with it so
            // the collapsed entry is a circle.
            AnimatedVisibility(
                visible = !collapsed,
                enter = fadeIn(tween(LodyMotion.menuEnterMillis, easing = LodyMotion.smoothOut)) + expandHorizontally(LodySpring.size()),
                exit = fadeOut(tween(LodyMotion.menuExitMillis, easing = LodyMotion.softInOut)) + shrinkHorizontally(LodySpring.size()),
            ) {
                Text(
                    state.workspaceName,
                    style = LodyTheme.typography.headline,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = LodySpacing.sm),
                )
            }
        }
        // A menu-width panel (iOS #2574 / #2586): 200–260 dp, each name on one line fading out at
        // its trailing edge, never wrapping.
        DropdownMenu(expanded = open, onDismissRequest = { open = false },
            modifier = Modifier.widthIn(min = 200.dp, max = 260.dp)) {
            if (state.workspaces.isEmpty()) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.home_no_workspaces), style = LodyTheme.typography.body, color = colors.textSecondary) },
                    onClick = { open = false },
                    enabled = false,
                )
            }
            state.workspaces.forEach { workspace ->
                DropdownMenuItem(
                    text = { app.lody.android.designsystem.LodyFadingText(workspace.name, LodyTheme.typography.body, colors.textPrimary, Modifier.fillMaxWidth()) },
                    leadingIcon = { Avatar(workspace.image, workspace.name, LodyIconSize.lg) },
                    trailingIcon = { Row(horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                        if (workspace.contentMode == app.lody.android.auth.WorkspaceContentMode.E2EE) Icon(LodyIcons.Lock, contentDescription = stringResource(R.string.workspace_encrypted_content_description), tint = colors.textSecondary, modifier = Modifier.size(LodyIconSize.sm))
                        if (workspace.id == state.workspaceId) Glyph(LodyIcons.Check, colors.accentFg, LodyIconSize.sm)
                    } },
                    onClick = { open = false; if (workspace.id != state.workspaceId || workspace.contentMode != app.lody.android.auth.WorkspaceContentMode.PLAINTEXT) onSelect(workspace) },
                )
            }
            if (onCreateWorkspace != null) {
                MenuDivider()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.workspace_create_title), style = LodyTheme.typography.body, color = colors.textPrimary) },
                    leadingIcon = { Icon(LodyIcons.Plus, contentDescription = null, modifier = Modifier.size(LodyIconSize.md)) },
                    onClick = { open = false; onCreateWorkspace() },
                )
            }
        }
    }
}

/**
 * The view menu: scope (my / team tasks) and grouping (time / project / status) as iOS-style
 * icon-above-label tiles, then check rows for row details and Archived. Every choice applies in
 * place while keeping the menu open.
 */
@Composable
internal fun ViewMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    scope: HomeScope,
    onSelectScope: (HomeScope) -> Unit,
    grouping: HomeGrouping,
    onSelectGrouping: (HomeGrouping) -> Unit,
    details: Set<ChatRowDetail>,
    onToggle: (ChatRowDetail) -> Unit,
    archived: Boolean,
    onArchived: (Boolean) -> Unit,
    canMarkAllRead: Boolean = false,
    onMarkAllRead: () -> Unit = {},
    machineCandidates: List<HomeMachineCandidate> = emptyList(),
    selectedMachines: Set<String> = emptySet(),
    ownerCandidates: List<HomeOwnerCandidate> = emptyList(),
    selectedOwners: Set<String> = emptySet(),
    onOpenMachines: () -> Unit = {},
    onOpenOwners: () -> Unit = {},
    onClearFilters: () -> Unit = {},
) {
    val showMachines = machineCandidates.size > 1
    val showOwners = ownerCandidates.size > 1
    val allLabel = stringResource(R.string.home_filter_all)
    val machineSummary = when (selectedMachines.size) {
        0 -> allLabel
        1 -> machineCandidates.firstOrNull { it.id in selectedMachines }?.name
            ?: stringResource(R.string.home_filter_selected_count, 1)
        else -> stringResource(R.string.home_filter_selected_count, selectedMachines.size)
    }
    val ownerSummary = when (selectedOwners.size) {
        0 -> allLabel
        1 -> ownerCandidates.firstOrNull { it.id in selectedOwners }?.shortName
            ?: stringResource(R.string.home_filter_selected_count, 1)
        else -> stringResource(R.string.home_filter_selected_count, selectedOwners.size)
    }

    ViewMenuDropdown(expanded, onDismiss) {
        MenuHeading(stringResource(R.string.home_view_scope))
        ChoiceTiles(HomeScope.entries, if (selectedOwners.isNotEmpty()) HomeScope.Team else scope, { it.icon }, { stringResource(it.label) }, onSelectScope)
        if (showMachines || showOwners) {
            MenuDivider()
            HomeFilterMenuSection(
                showMachines = showMachines,
                showOwners = showOwners,
                machineSummary = machineSummary,
                machinesActive = selectedMachines.isNotEmpty(),
                ownerSummary = ownerSummary,
                ownersActive = selectedOwners.isNotEmpty(),
                onOpenMachines = onOpenMachines,
                onOpenOwners = onOpenOwners,
                onClearFilters = onClearFilters,
            )
        }
        MenuDivider()
        MenuHeading(stringResource(R.string.home_view_grouping))
        ChoiceTiles(HomeGrouping.entries, grouping, { it.icon }, { stringResource(it.label) }, onSelectGrouping)
        MenuDivider()
        MenuHeading(stringResource(R.string.home_view_details))
        ChatRowDetail.entries.forEach { detail ->
            MenuCheckRow(detail.icon, stringResource(detail.label), detail in details) { onToggle(detail) }
        }
        MenuDivider()
        MenuActionRow(
            icon = LodyIcons.MailOpen,
            label = stringResource(R.string.home_view_mark_all_read),
            enabled = canMarkAllRead,
            onClick = { onDismiss(); onMarkAllRead() },
        )
        MenuCheckRow(LodyIcons.Archive, stringResource(R.string.home_view_archived), archived) { onArchived(!archived) }
        LocalArchiveSelection.current?.let { selection ->
            MenuCheckRow(LodyIcons.Check, stringResource(R.string.home_batch_select), false) { onDismiss(); selection.start() }
        }
        Spacer(Modifier.height(LodySpacing.xs))
    }
}

/** The Schedules view menu: one Show finished check row; off hides schedules that will not run again. */
@Composable
internal fun ScheduleViewMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    showFinished: Boolean,
    onShowFinished: (Boolean) -> Unit,
) {
    ViewMenuDropdown(expanded, onDismiss) {
        MenuCheckRow(LodyIcons.StateDone, stringResource(R.string.schedules_view_show_finished), showFinished) { onShowFinished(!showFinished) }
        Spacer(Modifier.height(LodySpacing.xs))
    }
}

private val MenuWidth = 256.dp

/** Whether the Chats page lists archived chats; it then uses the grey archived page colour. */
private val LocalArchivedPage = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable
private fun homePageColor() = if (LocalArchivedPage.current) LodyTheme.colors.bgArchived else LodyTheme.colors.bgBase

@Composable
private fun ViewMenuDropdown(
    expanded: Boolean,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        offset = DpOffset(0.dp, LodySpacing.xs),
        shape = RoundedCornerShape(LodyRadius.xl),
        modifier = Modifier.width(MenuWidth),
        content = content,
    )
}

/** Side-by-side single-choice tiles matching iOS `UIMenu.preferredElementSize = .medium`. */
@Composable
private fun <T> ChoiceTiles(
    options: List<T>,
    selected: T,
    icon: (T) -> ImageVector,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
) {
    val colors = LodyTheme.colors
    val shape = RoundedCornerShape(LodyRadius.xl)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = LodySpacing.md)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        options.forEach { option ->
            val chosen = option == selected
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(shape)
                    .background(if (chosen) colors.fillSecondary else Color.Transparent)
                    .selectable(selected = chosen, role = Role.RadioButton) { onSelect(option) }
                    .padding(horizontal = LodySpacing.xxs, vertical = LodySpacing.sm + LodySpacing.xxs),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
            ) {
                Glyph(icon(option), colors.iconPrimary, LodyIconSize.md)
                Text(
                    label(option),
                    style = LodyTheme.typography.caption,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun MenuDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = LodySpacing.lg, end = LodySpacing.lg, top = LodySpacing.sm),
        thickness = 0.5.dp,
        color = lodyFloatingOutlineColor(),
    )
}

@Composable
private fun MenuActionRow(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    val iconColor = if (enabled) colors.iconPrimary else colors.textTertiary
    val textColor = if (enabled) colors.textPrimary else colors.textTertiary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.touchTarget)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(start = LodySpacing.md, end = LodySpacing.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width(LodyIconSize.sm + LodySpacing.sm))
        Glyph(icon, iconColor, LodyIconSize.md)
        Spacer(Modifier.width(LodySpacing.md))
        Text(
            label,
            style = LodyTheme.typography.body,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun MarkAllReadConfirmation(
    count: Int,
    dismiss: () -> Unit,
    confirm: () -> Unit,
) {
    val colors = LodyTheme.colors
    val message = if (count == 1) {
        stringResource(R.string.home_mark_all_read_message_one)
    } else {
        stringResource(R.string.home_mark_all_read_message_other, count)
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = dismiss) {
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides colors.bgBase) {
            Column(
                Modifier
                    .lodyFloatingSurface(shape = RoundedCornerShape(LodyRadius.xl))
                    .padding(LodySpacing.xl),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                    Text(
                        stringResource(R.string.home_mark_all_read_title),
                        style = LodyTheme.typography.headline,
                        color = colors.textPrimary,
                    )
                    Text(
                        message,
                        style = LodyTheme.typography.body,
                        color = colors.textSecondary,
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    LodyGlassCapsuleButton(
                        stringResource(android.R.string.cancel),
                        onClick = dismiss,
                        modifier = Modifier.weight(1f),
                    )
                    LodyGlassCapsuleButton(
                        stringResource(R.string.home_mark_all_read_confirm),
                        onClick = confirm,
                        role = app.lody.android.designsystem.LodyGlassButtonRole.Primary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun MenuCheckRow(
    icon: ImageVector,
    label: String,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    val colors = LodyTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.touchTarget)
            .toggleable(value = checked, role = Role.Checkbox) { onToggle() }
            .padding(start = LodySpacing.md, end = LodySpacing.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(LodyIcons.Check, if (checked) colors.iconPrimary else Color.Transparent, LodyIconSize.sm)
        Spacer(Modifier.width(LodySpacing.sm))
        Glyph(icon, colors.iconPrimary, LodyIconSize.md)
        Spacer(Modifier.width(LodySpacing.md))
        Text(
            label,
            style = LodyTheme.typography.body,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun MenuHeading(text: String) {
    Text(
        text,
        style = LodyTheme.typography.footnote,
        color = LodyTheme.colors.textTertiary,
        modifier = Modifier
            .semantics { heading() }
            .padding(start = LodySpacing.lg, end = LodySpacing.lg, top = LodySpacing.sm + LodySpacing.xxs, bottom = LodySpacing.xs),
    )
}

private val HomeScope.label: Int
    get() = when (this) {
        HomeScope.Mine -> R.string.home_scope_mine
        HomeScope.Team -> R.string.home_scope_team
    }

private val HomeScope.icon: ImageVector
    get() = when (this) {
        HomeScope.Mine -> LodyIcons.User
        HomeScope.Team -> LodyIcons.Users
    }

private val HomeGrouping.label: Int
    get() = when (this) {
        HomeGrouping.Time -> R.string.home_grouping_time
        HomeGrouping.Project -> R.string.home_grouping_project
        HomeGrouping.Status -> R.string.home_grouping_status
    }

private val HomeGrouping.icon: ImageVector
    get() = when (this) {
        HomeGrouping.Time -> LodyIcons.Clock
        HomeGrouping.Project -> LodyIcons.Folder
        HomeGrouping.Status -> LodyIcons.StateIdle
    }

/** The search field takes the whole bar, so the workspace capsule steps aside while searching. */
@Composable
internal fun SearchTopBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    insetsSides: WindowInsetsSides = WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val placeholder = stringResource(R.string.home_search_placeholder)
    val close = stringResource(R.string.home_search_close)
    val clear = stringResource(R.string.home_search_clear)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(homePageColor())
            .windowInsetsPadding(WindowInsets.safeDrawing.only(insetsSides))
            .padding(horizontal = LodySpacing.xs, vertical = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose, modifier = Modifier.semantics { contentDescription = close }) {
            Glyph(LodyIcons.Back, colors.iconPrimary)
        }
        Row(
            modifier = Modifier
                .weight(1f)
                .height(LodySize.controlMd)
                .clip(CircleShape)
                .background(colors.bgSunken)
                .padding(horizontal = LodySpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            Glyph(LodyIcons.Search, colors.iconSecondary, LodyIconSize.sm)
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = type.body.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accentDefault),
                modifier = Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = placeholder },
                decorationBox = { inner ->
                    Box {
                        if (query.isEmpty()) Text(placeholder, style = type.body, color = colors.textPlaceholder)
                        inner()
                    }
                },
            )
            if (query.isNotEmpty()) {
                Box(Modifier.clip(CircleShape).clickable(role = Role.Button) { onQueryChange("") }.semantics { contentDescription = clear }) {
                    Glyph(LodyIcons.Close, colors.iconSecondary, LodyIconSize.sm)
                }
            }
        }
        Spacer(Modifier.width(LodySpacing.sm))
    }
}

// MARK: - Bottom bar

/** Icon-only tabs in a floating capsule plus a separate new-chat button. */
@Composable
internal fun HomeBottomBar(
    selected: HomeTab,
    collapsed: Boolean,
    onSelect: (HomeTab) -> Unit,
    adds: Boolean = false,
    onCreate: () -> Unit,
) {
    val colors = LodyTheme.colors
    // On Schedules the button adds a schedule ("+"); elsewhere it starts a chat.
    val create = stringResource(if (adds) R.string.schedules_new else R.string.home_new_chat)
    // Read animation progress only in layout/draw phases (and coarse settled flags) so the
    // 320 ms collapse/expand does not recompose the bar or reallocate glass GPU layers per frame.
    val progressState = animateFloatAsState(
        if (collapsed) 1f else 0f,
        LodySpring.size(), label = "home-bar-collapse",
    )
    val settledExpanded by remember(collapsed) { derivedStateOf { !collapsed && progressState.value <= 0.001f } }
    val settledCompact by remember(collapsed) { derivedStateOf { collapsed && progressState.value >= 0.999f } }
    BoxWithConstraints(
        Modifier.fillMaxWidth().windowInsetsPadding(
            WindowInsets.systemBars.union(WindowInsets.displayCutout)
                .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
        )
            .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.xs)
            .height(BarHeight),
    ) {
        val expandedWidth = maxWidth - BarHeight - LodySpacing.md
        val compactWidth = LodySize.controlLg
        // Holding the bar lifts the selection into a clear lens that follows the finger (iOS tab bar);
        // releasing selects the tab under it. The compact bar keeps plain taps.
        val lensOn = lodyGlassSupported && settledExpanded
        val lens = rememberLodyTabLens()
        val barLayer = rememberGraphicsLayer()
        val density = LocalDensity.current
        val layoutDirection = LocalLayoutDirection.current
        val isRtl = layoutDirection == LayoutDirection.Rtl
        val haptics = LocalHapticFeedback.current
        val tabs = HomeTab.entries
        val expandedWidthPx = with(density) { expandedWidth.toPx() }
        val compactWidthPx = with(density) { compactWidth.toPx() }
        val barHeightPx = with(density) { BarHeight.toPx() }
        val insetPx = with(density) { LodySpacing.xs.toPx() }
        val geometry = remember(expandedWidthPx, barHeightPx, insetPx) {
            val slot = (expandedWidthPx - insetPx * 2f) / tabs.size
            LodyTabLensGeometry(tabs.indices.map { insetPx + slot * (it + 0.5f) }, slot, barHeightPx - insetPx * 2f)
        }
        val useGlassBounds = lodyGlassSupported && !settledCompact
        val capsuleBounds: (() -> Rect)? = if (useGlassBounds && !settledExpanded) {
            {
                val p = progressState.value.coerceIn(0f, 1f)
                val shrink = (p * 2f).coerceAtMost(1f)
                val w = expandedWidthPx + (compactWidthPx - expandedWidthPx) * p
                val h = barHeightPx + (compactWidthPx - barHeightPx) * shrink
                val top = (barHeightPx - h) / 2f
                val left = if (isRtl) expandedWidthPx - w else 0f
                Rect(left, top, left + w, top + h)
            }
        } else null
        val tabContainerModifier = when {
            settledCompact -> Modifier.align(Alignment.CenterStart).size(compactWidth)
            lodyGlassSupported -> Modifier.align(Alignment.CenterStart).width(expandedWidth).height(BarHeight)
            else -> Modifier.align(Alignment.CenterStart).layout { measurable, constraints ->
                val p = progressState.value.coerceIn(0f, 1f)
                val shrink = (p * 2f).coerceAtMost(1f)
                val w = (expandedWidthPx + (compactWidthPx - expandedWidthPx) * p).roundToInt().coerceAtLeast(0)
                val h = (barHeightPx + (compactWidthPx - barHeightPx) * shrink).roundToInt().coerceAtLeast(0)
                val placeable = measurable.measure(Constraints.fixed(w, h))
                layout(w, h) { placeable.place(0, 0) }
            }
        }
        Box(
            tabContainerModifier.graphicsLayer {
                val grown = 1f + LodyTabLensMetrics.PRESS_GROWTH * lens.liftAmount.coerceIn(0f, 1f)
                scaleX = grown
                scaleY = grown
            },
        ) {
            val selectedIndex = selected.ordinal
            Layout(
                content = {
                    tabs.forEachIndexed { index, tab ->
                        val isSelected = tab == selected
                        if (!isSelected && settledCompact) return@forEachIndexed
                        val tint = if (isSelected) colors.accentFg else colors.iconSecondary
                        val label = stringResource(tab.label)
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .then(
                                    if (isSelected) {
                                        val markLayerSize = if (useGlassBounds) {
                                            IntSize(ceil(geometry.restWidth).toInt().coerceAtLeast(1), ceil(geometry.restHeight).toInt().coerceAtLeast(1))
                                        } else null
                                        Modifier.lodyFloatingSelection(layerSize = markLayerSize) { if (lens.up) 1f - lens.strength else 1f }
                                    } else Modifier,
                                )
                                .selectable(
                                    selected = isSelected,
                                    interactionSource = null,
                                    indication = if (lensOn) null else LocalIndication.current,
                                    enabled = !collapsed || isSelected,
                                    role = Role.Tab,
                                ) { onSelect(tab) }
                                .then(if (collapsed && !isSelected) Modifier.clearAndSetSemantics {} else Modifier.semantics { contentDescription = label })
                                .graphicsLayer {
                                    if (lens.up) {
                                        val zoom = LodyTabLensMetrics.glyphZoom(
                                            geometry.centers[index] - lens.centerX,
                                            LodyTabLensMetrics.lensWidth(geometry.restWidth, LodyTabLensMetrics.LIFT_GROW.toPx(), lens.liftAmount, 0f),
                                            lens.liftAmount, LodyTabLensMetrics.GLYPH_HALF.toPx(),
                                        )
                                        scaleX = zoom
                                        scaleY = zoom
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            val iconAlphaMod = if (!isSelected && !settledExpanded) {
                                Modifier.graphicsLayer { alpha = 1f - (progressState.value * 2f).coerceAtMost(1f) }
                            } else Modifier
                            Glyph(tab.icon, tint, modifier = iconAlphaMod)
                        }
                    }
                },
                modifier = Modifier.matchParentSize()
                    .drawWithContent {
                        // The lens is the only reader of this recording; without it the bar draws
                        // straight through instead of into a layer every frame.
                        if (lensOn && lens.up) {
                            barLayer.record { this@drawWithContent.drawContent() }
                            drawLayer(barLayer)
                        } else drawContent()
                    }
                    .lodyFloatingCapsule(
                        elevation = LodyElevations.md,
                        outline = false,
                        press = if (lens.up) lens.liftAmount else 0f,
                        bounds = capsuleBounds,
                    )
                    .then(if (lensOn) Modifier.pointerInput(geometry, selected) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            lens.raise(geometry.centers[selected.ordinal])
                            lens.follow(geometry.travel(down.position.x))
                            var dragging = false
                            var ticked = selected.ordinal
                            var landed = false
                            try {
                                while (true) {
                                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) {
                                        change.consume()
                                        val target = geometry.nearest(change.position.x)
                                        if (target != ticked) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                        lens.drop(geometry.centers[target])
                                        landed = true
                                        onSelect(tabs[target])
                                        break
                                    }
                                    if (!dragging && abs(change.position.x - down.position.x) > viewConfiguration.touchSlop) dragging = true
                                    if (dragging) {
                                        change.consume()
                                        lens.follow(geometry.travel(change.position.x))
                                        val over = geometry.nearest(change.position.x)
                                        if (over != ticked) {
                                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                            ticked = over
                                        }
                                    }
                                }
                            } finally {
                                if (!landed) lens.drop(geometry.centers[selected.ordinal])
                            }
                        }
                    } else Modifier)
                    .selectableGroup(),
            ) { measurables, constraints ->
                if (settledCompact) {
                    val innerW = (constraints.maxWidth - (insetPx * 2f).roundToInt()).coerceAtLeast(0)
                    val innerH = (constraints.maxHeight - (insetPx * 2f).roundToInt()).coerceAtLeast(0)
                    val insetInt = insetPx.roundToInt()
                    val placeables = measurables.map { it.measure(Constraints.fixed(innerW, innerH)) }
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        for (placeable in placeables) placeable.placeRelative(insetInt, insetInt)
                    }
                } else {
                    val p = progressState.value
                    val shrink = (p * 2f).coerceAtMost(1f)
                    val capW = if (lodyGlassSupported) expandedWidthPx + (compactWidthPx - expandedWidthPx) * p else constraints.maxWidth.toFloat()
                    val capH = if (lodyGlassSupported) barHeightPx + (compactWidthPx - barHeightPx) * shrink else constraints.maxHeight.toFloat()
                    val capTop = if (lodyGlassSupported) ((barHeightPx - capH) / 2f).roundToInt() else 0
                    val innerW = (capW - insetPx * 2f).coerceAtLeast(0f)
                    val innerH = (capH - insetPx * 2f).roundToInt().coerceAtLeast(0)
                    val inactiveWeight = (1f - p).coerceAtLeast(0.001f)
                    val totalWeight = 1f + (measurables.size - 1) * inactiveWeight
                    var cursorX = insetPx
                    val placements = measurables.mapIndexed { index, measurable ->
                        val weight = if (index == selectedIndex) 1f else inactiveWeight
                        val nextX = if (index == measurables.lastIndex) insetPx + innerW else cursorX + innerW * (weight / totalWeight)
                        val slotW = (nextX - cursorX).roundToInt().coerceAtLeast(0)
                        val x = cursorX.roundToInt()
                        cursorX = nextX
                        x to measurable.measure(Constraints.fixed(slotW, innerH))
                    }
                    val y = capTop + insetPx.roundToInt()
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        for ((x, placeable) in placements) {
                            placeable.placeRelative(x, y)
                        }
                    }
                }
            }
            LodyTabLensLayer(lens, barLayer, geometry.takeIf { lensOn }, Modifier.matchParentSize())
        }
        val createBounds: (() -> Rect)? = if (useGlassBounds && !settledExpanded) {
            {
                val shrink = (progressState.value.coerceIn(0f, 1f) * 2f).coerceAtMost(1f)
                val s = barHeightPx + (compactWidthPx - barHeightPx) * shrink
                val top = (barHeightPx - s) / 2f
                val left = if (isRtl) 0f else barHeightPx - s
                Rect(left, top, left + s, top + s)
            }
        } else null
        val createSizeModifier = when {
            settledCompact -> Modifier.align(Alignment.CenterEnd).size(compactWidth)
            lodyGlassSupported -> Modifier.align(Alignment.CenterEnd).size(BarHeight)
            else -> Modifier.align(Alignment.CenterEnd).layout { measurable, _ ->
                val shrink = (progressState.value.coerceIn(0f, 1f) * 2f).coerceAtMost(1f)
                val s = (barHeightPx + (compactWidthPx - barHeightPx) * shrink).roundToInt().coerceAtLeast(0)
                val placeable = measurable.measure(Constraints.fixed(s, s))
                layout(s, s) { placeable.place(0, 0) }
            }
        }
        val createInteraction = remember { MutableInteractionSource() }
        val createGlassPress = rememberLodyGlassPress(createInteraction)
        Box(
            modifier = createSizeModifier
                .lodyGlassPress(createGlassPress)
                .lodyFloatingCapsule(
                    elevation = LodyElevations.md,
                    outline = false,
                    bounds = createBounds,
                    pressAmount = { createGlassPress.press },
                )
                .clickable(
                    interactionSource = createInteraction,
                    indication = null,
                    role = Role.Button,
                    onClick = onCreate,
                )
                .semantics { contentDescription = create },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.graphicsLayer {
                    if (useGlassBounds && !settledExpanded) {
                        val shrink = (progressState.value.coerceIn(0f, 1f) * 2f).coerceAtMost(1f)
                        val s = barHeightPx + (compactWidthPx - barHeightPx) * shrink
                        val shift = (barHeightPx - s) / 2f
                        translationX = if (isRtl) -shift else shift
                    }
                },
            ) {
                androidx.compose.animation.Crossfade(adds, label = "create-glyph") { plus ->
                    Glyph(if (plus) LodyIcons.Plus else LodyIcons.Compose, colors.iconPrimary, LodyIconSize.lg)
                }
            }
        }
    }
}

/**
 * Floating bottom navigation bar inside the regular-width Chats sidebar (matching iOS `InboxPadBar`):
 * a single translucent pill holding Chats, Today, Pull Requests, Schedules, and Settings (modal)
 * beside a circular Compose / New-schedule glass button.
 */
@Composable
private fun InboxPadBar(
    destination: RegularDetailDestination,
    onSelect: (RegularDetailDestination) -> Unit,
    onOpenSettings: () -> Unit,
    addsSchedule: Boolean,
    onCreate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val createLabel = stringResource(if (addsSchedule) R.string.schedules_new else R.string.home_new_chat)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(
                WindowInsets.systemBars.union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Bottom + WindowInsetsSides.Start),
            )
            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(BarHeight)
                .lodyFloatingCapsule(elevation = LodyElevations.md, outline = false)
                .padding(LodySpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RegularDetailDestination.entries.forEach { dest ->
                val tab = dest.toHomeTab()
                val selected = destination == dest
                val label = stringResource(tab.label)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .then(if (selected) Modifier.lodyFloatingSelection() else Modifier)
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            onClick = { onSelect(dest) },
                        )
                        .semantics { contentDescription = label },
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(tab.icon, if (selected) colors.accentFg else colors.iconSecondary)
                }
            }
            val settingsLabel = stringResource(HomeTab.Settings.label)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onOpenSettings)
                    .semantics { contentDescription = settingsLabel },
                contentAlignment = Alignment.Center,
            ) {
                Glyph(HomeTab.Settings.icon, colors.iconSecondary)
            }
        }
        LodyRoundGlassButton(
            icon = if (addsSchedule) LodyIcons.Plus else LodyIcons.Compose,
            contentDescription = createLabel,
            onClick = onCreate,
            touchSize = BarHeight,
            visualSize = BarHeight,
            iconSize = LodyIconSize.lg,
            elevation = LodyElevations.md,
            outline = false,
        )
    }
}

// MARK: - Lists

/**
 * Flat groups with a text header. Each row (opened children included) is its own list item. With
 * [status], rows offer the Status view actions: a long press opens the context menu with a tail
 * preview of the conversation, and moving while still pressed turns into a drag (a dragged opener
 * carries its children); swipes reveal Settle / Later (Focus / Archive on Settled) trailing and
 * pin / unpin leading. Settled folds after [ChatListModel.SETTLED_LIMIT] conversations.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HomeList(
    sections: List<HomeSection>,
    details: Set<ChatRowDetail>,
    padding: PaddingValues,
    empty: String?,
    listState: LazyListState = rememberLazyListState(),
    settledExpanded: Boolean = false,
    onToggleSettled: () -> Unit = {},
    owners: Map<String, WorkspaceMember>? = null,
    pinsLabels: Boolean = true,
    projectIndex: Boolean = false,
    /** Called before the project index scrolls the list programmatically. */
    onProjectIndexJump: (() -> Unit)? = null,
    /** A long press offers Archive, or in an [archivedList] Unarchive only (iOS row actions). */
    onSetArchived: ((ChatItem, Boolean) -> Unit)? = null,
    /** Opens the rename dialog for an open conversation from its row action menu. */
    onRename: ((ChatItem) -> Unit)? = null,
    /** Appends a conversation to Today from its row action menu. */
    onAddToToday: ((ChatItem) -> Unit)? = null,
    archivedList: Boolean = false,
    status: StatusListControls? = null,
    peekSession: ((String) -> kotlinx.coroutines.flow.Flow<app.lody.android.runtime.SessionSnapshot?>)? = null,
    selectedSessionId: String? = null,
    onOpenChat: (ChatItem) -> Unit,
) {
    if (sections.isEmpty()) {
        // The empty page still sits under the floating chrome; mark it or the bar tones flat.
        Box(Modifier.fillMaxSize().lodyBackdropSource(LocalLodyBackdrop.current)) { EmptyText(empty.orEmpty(), padding) }
        return
    }
    val now = rememberNow()
    // Resolved here: LazyListScope builders are not composable.
    val titles = sections.associate { it.id to it.header.title() }
    val showLess = stringResource(R.string.home_group_show_less)
    val focusDrop = stringResource(R.string.status_focus_drop)
    val hiddenLabels = sections.filter { it.hiddenCount > 0 }.associate { it.id to pluralStringResource(R.plurals.status_section_hidden, it.hiddenCount, it.hiddenCount) }
    val context = LocalContext.current
    val treeFold = rememberTreeFoldState()
    var menuFor by remember { mutableStateOf<String?>(null) }
    var openSwipeId by remember { mutableStateOf<String?>(null) }
    val toggleOpener: (String) -> Unit = { id ->
        if (treeFold.toggle(id) && (openSwipeId != null || menuFor != null)) {
            val childIds = sections.asSequence()
                .flatMap { it.chats.asSequence() }
                .filter { it.nestedUnder == id }
                .mapTo(hashSetOf()) { it.id }
            if (openSwipeId in childIds) openSwipeId = null
            if (menuFor in childIds) menuFor = null
        }
    }
    // Home labels collapse their group; search labels never do. Archived buckets reuse activity ids.
    // The stored set records changes from each group's default (Later and Settled start collapsed).
    var collapsedGroups by remember { mutableStateOf(CollapsedGroups.load(context)) }
    val groupKey = { id: String -> if (archivedList) "archived:$id" else id }
    val toggleGroup = { id: String ->
        treeFold.cancelAnimations()
        val key = groupKey(id)
        collapsedGroups = if (key in collapsedGroups) collapsedGroups - key else collapsedGroups + key
        CollapsedGroups.save(context, collapsedGroups)
    }
    val folded = treeFold.folded
    val keepingChildren = treeFold.keepingChildren
    val shown = remember(sections, folded, collapsedGroups, pinsLabels, archivedList, keepingChildren) {
        sections.map {
            val changed = groupKey(it.id) in collapsedGroups
            it.copy(
                chats = ChatListModel.fold(it.chats, folded, keepingChildren = keepingChildren),
                collapsed = pinsLabels && changed != (!archivedList && ChatListModel.collapsedByDefault(it.id)),
            )
        }
    }
    val archiveSelection = LocalArchiveSelection.current
    LaunchedEffect(archiveSelection?.active) {
        if (archiveSelection?.active == true) treeFold.cancelAnimations()
    }
    val confirmedSnapshot = LocalHomeOptimisticHolds.current?.confirmedSnapshot
    val confirmedArchivedIds = remember(confirmedSnapshot) {
        confirmedSnapshot?.sessions?.asSequence()?.filter { it.archived }?.mapTo(mutableSetOf()) { it.id }
    }
    LaunchedEffect(shown, archiveSelection, confirmedArchivedIds) {
        archiveSelection?.update(
            shown.flatMap { it.visibleChats(true) }
                .mapNotNullTo(mutableSetOf()) { chat ->
                    chat.id.takeIf { confirmedArchivedIds == null || it in confirmedArchivedIds }
                },
        )
    }
    val reorder = status != null && pinsLabels && !archivedList && archiveSelection?.active != true
    // Drags reorder [ListSlot]s locally; incoming catalogs stay frozen until release, when
    // [HomeOptimisticHoldController] owns the dropped placement.
    val computed = remember(shown, settledExpanded) { StatusMoves.slots(shown, settledExpanded) }
    var drag by remember { mutableStateOf<ActiveDrag?>(null) }
    val activeDrag = drag
    val windowInfo = LocalWindowInfo.current
    val windowFocused = windowInfo.isWindowFocused
    val slop = LocalViewConfiguration.current.touchSlop
    BackHandler(enabled = activeDrag != null) { drag = null }
    LaunchedEffect(windowFocused) {
        if (!windowFocused && drag != null) drag = null
    }
    LaunchedEffect(reorder) {
        if (!reorder && drag != null) drag = null
    }
    val slots = activeDrag?.slots ?: computed
    val childFoldMap = treeFold.rememberChildFolds(slots)
    val disableItemAnim = treeFold.disableItemAnimations
    val haptics = LocalHapticFeedback.current
    val direction = LocalLayoutDirection.current
    // The list sits below the app bar. Only the bottom bar overlaps its viewport.
    val reorderState = rememberReorderableLazyListState(listState, scrollThresholdPadding = PaddingValues(bottom = padding.calculateBottomPadding())) { from, to ->
        val current = drag ?: return@rememberReorderableLazyListState
        val target = to.key as String
        // A dragged opener lifts its children on its first move; the optimistic hold carries them back on release.
        val base = if (current.moved) current.slots else StatusMoves.lift(current.slots, (from.key as String).removePrefix(ListSlot.rowKey("")))
        val next = StatusMoves.swap(base, from.key as String, target)
        val moved = next !== base
        drag = current.copy(
            slots = if (moved) StatusMoves.settle(next) else current.slots,
            moved = current.moved || moved,
            target = target,
        )
        if (moved) {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
        }
    }
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress && openSwipeId != null) openSwipeId = null
    }
    val sectionOrder = shown.mapNotNull { (it.header as? HomeSection.Header.Pinned)?.sectionId }
    // Keep the sticky slot below the app bar; content padding alone scrolls away.
    ProjectIndexList(shown, titles, listState, projectIndex, padding.calculateBottomPadding(),
        Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()), settledExpanded = settledExpanded,
        onJump = onProjectIndexJump) {
        LazyColumn(
            Modifier.fillMaxSize().lodyVerticalScrollbar(
                listState,
                bottomPadding = padding.calculateBottomPadding(),
                enabled = !(projectIndex && shown.size >= 2),
            ),
            state = listState,
            contentPadding = PaddingValues(
                start = padding.calculateStartPadding(direction),
                end = padding.calculateEndPadding(direction),
                bottom = padding.calculateBottomPadding(),
            ),
        ) {
            var open: HomeSection? = null
            fun LazyItemScope.itemAnim(): Modifier = if (disableItemAnim) Modifier else Modifier.animateItem()
            fun trailer(section: HomeSection) {
                if (section.folds) item(key = "${section.id}/more") {
                    MoreRow(
                        if (settledExpanded) showLess else pluralStringResource(R.plurals.home_group_show_all, section.rootCount, section.rootCount),
                        onToggleSettled,
                        itemAnim(),
                    )
                }
                if (section.showsHiddenLabel) hiddenLabels[section.id]?.let { label -> item(key = "${section.id}/hidden") { MoreRow(label, {}, itemAnim(), enabled = false) } }
            }
            slots.forEachIndexed { index, slot ->
                when (slot) {
                    is ListSlot.Header -> {
                        open?.let(::trailer)
                        val section = shown.firstOrNull { it.id == slot.section.id } ?: slot.section
                        open = section
                        // Project groups lead their label with the project's logo.
                        val logo = section.repository.takeIf { section.header is HomeSection.Header.Project }
                        val header = @Composable { headerModifier: Modifier ->
                            SectionTitle(
                                titles[section.id].orEmpty(), logo, collapsed = if (pinsLabels) section.collapsed else null, onToggle = { toggleGroup(section.id) },
                                count = section.rootCount.takeIf { section.header is HomeSection.Header.Tier || (section.header is HomeSection.Header.Pinned && section.collapsed) },
                                menu = status?.takeIf { reorder && it.manageSections && section.header is HomeSection.Header.Pinned }?.let { controls ->
                                    { close -> SectionMenu(section, sectionOrder, controls, close) }
                                },
                                first = index == 0,
                                modifier = headerModifier,
                            )
                        }
                        if (pinsLabels) {
                            stickyHeader(key = slot.key) {
                                // Headers are drop targets, never dragged: crossing one moves a row into the next section.
                                if (reorder) ReorderableItem(reorderState, slot.key, animateItemModifier = itemAnim()) { header(Modifier) } else header(itemAnim())
                            }
                        } else {
                            item(key = slot.key) { header(itemAnim()) }
                        }
                    }
                    is ListSlot.Gap -> {
                        // An empty Focus's landing slot: a drop target when rows can move, else just its hint.
                        item(key = slot.key) {
                            if (reorder) ReorderableItem(reorderState, slot.key, animateItemModifier = itemAnim()) { MoreRow(focusDrop, {}, enabled = false) }
                            else MoreRow(focusDrop, {}, itemAnim(), enabled = false)
                        }
                    }
                    is ListSlot.Row -> {
                        val section = open ?: return@forEachIndexed
                        // A dropped row stays out of a collapsed section; only a dragged one must stay composed.
                        if (section.collapsed && activeDrag == null) return@forEachIndexed
                        val chat = slot.chat
                        val foldInfo = childFoldMap[chat.id]
                        val collapsing = foldInfo?.isCollapsing == true
                        val rowFoldModifier = Modifier.treeChildFold(foldInfo)
                        val allowsSection = StatusMoves.target(section) != null || section.header is HomeSection.Header.Tier
                        // A row its parent places moves with that parent.
                        val movable = !collapsing && reorder && allowsSection && (if (section.header is HomeSection.Header.Pinned) chat.canPrefer else !chat.followsParent && (chat.canManage || chat.canPrefer))
                        item(key = slot.key) {
                            val row = @Composable { press: (() -> Modifier)?, dragging: Boolean, modifier: Modifier ->
                                ListRow(
                                    section = section,
                                    chat = chat,
                                    details = details,
                                    now = now,
                                    owners = owners,
                                    folded = folded,
                                    toggleOpener = toggleOpener,
                                    archivedList = archivedList,
                                    onSetArchived = onSetArchived,
                                    onRename = onRename,
                                    onAddToToday = onAddToToday,
                                    status = status.takeIf { pinsLabels },
                                    sections = shown,
                                    menuOpen = menuFor == chat.id,
                                    onMenu = { open ->
                                        if (open) openSwipeId = null
                                        menuFor = if (open) chat.id else if (menuFor == chat.id) null else menuFor
                                    },
                                    openSwipeId = openSwipeId,
                                    onOpenSwipe = { openSwipeId = it },
                                    peekSession = peekSession,
                                    press = press,
                                    dragging = dragging,
                                    collapsing = collapsing,
                                    selectedSessionId = selectedSessionId,
                                    onOpenChat = onOpenChat,
                                    modifier = modifier,
                                )
                            }
                            if (reorder) {
                                ReorderableItem(reorderState, slot.key, animateItemModifier = itemAnim()) { dragging ->
                                    val gesture = remember { DragGesture() }
                                    row(if (!movable) null else { -> Modifier.draggableHandle(
                                        onDragStarted = {
                                            val dragSlots = treeFold.prepareDrag(slots)
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            menuFor = null
                                            openSwipeId = null
                                            drag = ActiveDrag(dragSlots, dragSlots)
                                        },
                                        onDragStopped = {
                                            val current = drag ?: return@draggableHandle
                                            // A header drop becomes the top of that section on release.
                                            val landed = StatusMoves.belowHeader(current.slots, chat.id, current.target)
                                            val moved = current.moved || landed !== current.slots
                                            val command = if (moved) StatusMoves.drop(landed, current.original, chat.id) else null
                                            drag = null
                                            // A cancelled gesture (back swipe, notification shade) never writes or opens the menu;
                                            // a press released without moving opens the menu.
                                            when (StatusMoves.release(gesture.ended && windowInfo.isWindowFocused, moved, gesture.travelled, slop, command)) {
                                                StatusMoves.Release.Menu -> {
                                                    openSwipeId = null
                                                    menuFor = chat.id
                                                }
                                                StatusMoves.Release.Revert -> Unit
                                                StatusMoves.Release.Commit -> status.drop(command!!)
                                            }
                                        },
                                        dragGestureDetector = gesture,
                                    ) }, dragging, rowFoldModifier)
                                }
                            } else row(null, false, itemAnim().then(rowFoldModifier))
                        }
                    }
                }
            }
            open?.let(::trailer)
        }
    }
}

/** An in-flight drag gesture holding local slot positions until release. */
private data class ActiveDrag(
    val slots: List<ListSlot>,
    val original: List<ListSlot>,
    val moved: Boolean = false,
    val target: String? = null,
)

/**
 * The long-press drag detector, recording how the gesture finished: the drag library reports a
 * normal release, a cancel and a disposal through the same `onDragStopped`.
 */
private class DragGesture : sh.calvin.reorderable.DragGestureDetector {
    var ended = false
        private set
    var travelled = 0f
        private set

    override suspend fun androidx.compose.ui.input.pointer.PointerInputScope.detect(
        onDragStart: (androidx.compose.ui.geometry.Offset) -> Unit,
        onDragEnd: () -> Unit,
        onDragCancel: () -> Unit,
        onDrag: (change: androidx.compose.ui.input.pointer.PointerInputChange, dragAmount: androidx.compose.ui.geometry.Offset) -> Unit,
    ) = detectDragGesturesAfterLongPress(
        onDragStart = { ended = false; travelled = 0f; onDragStart(it) },
        onDragEnd = { ended = true; onDragEnd() },
        onDragCancel = { ended = false; onDragCancel() },
        onDrag = { change, amount -> travelled += amount.getDistance(); onDrag(change, amount) },
    )
}

/**
 * What the Home list needs for Status view actions: the action host (Later sheet, questions,
 * Undo), a raw command runner reporting success, and whether section management is offered.
 */
internal class StatusListControls(
    val actions: StatusActions,
    val run: (app.lody.android.runtime.StatusViewCommand, (Boolean) -> Unit) -> Unit,
    val manageSections: Boolean,
    /** New section…; with a row id, that row then moves into it (the row menu's entry). */
    val onNewSection: (String?) -> Unit,
    val onRenameSection: (String, String) -> Unit,
    val onDeleteSection: (String, String) -> Unit,
    /** A row's action target, its opened sub-conversations counted across tiers. */
    val target: (ChatItem) -> StatusTarget = { StatusTarget(it.id, it.tier) },
    /** Every pin section by id and name, the default (null, null) first, even while it is hidden. */
    val pinSections: List<Pair<String?, String?>> = listOf(null to null),
    /** A dropped row's move: a refusal (no writes) says the drop was not allowed, an error that it failed. */
    val drop: (app.lody.android.runtime.StatusViewCommand.Move) -> Unit = { command -> run(command) {} },
    /** The row's parent by the runtime's rule, for "Change parent…" and "Detach as standalone". */
    val parentOf: (String) -> String? = { null },
    /** Opens the parent picker for a row; null offers no parent actions. */
    val onPickParent: ((ChatItem) -> Unit)? = null,
)

@Composable
private fun SectionMenu(section: HomeSection, order: List<String>, controls: StatusListControls, close: () -> Unit) {
    val header = section.header as HomeSection.Header.Pinned
    val colors = LodyTheme.colors
    @Composable fun entry(text: Int, enabled: Boolean = true, onClick: () -> Unit) = DropdownMenuItem(
        text = { Text(stringResource(text), style = LodyTheme.typography.body, color = if (enabled) colors.textPrimary else colors.textTertiary) },
        modifier = Modifier.height(LodyMenuItemHeight),
        enabled = enabled, onClick = { close(); onClick() },
    )
    entry(R.string.status_section_new) { controls.onNewSection(null) }
    val id = header.sectionId ?: return
    entry(R.string.status_section_rename) { controls.onRenameSection(id, header.name.orEmpty()) }
    val up = StatusMoves.section(order, id, -1)
    val down = StatusMoves.section(order, id, 1)
    entry(R.string.status_action_move_up, up != null) { up?.let { controls.run(it) {} } }
    entry(R.string.status_action_move_down, down != null) { down?.let { controls.run(it) {} } }
    entry(R.string.status_section_delete) { controls.onDeleteSection(id, header.name.orEmpty()) }
}

/** One row (an opener or an opened child) with its swipe actions and context menu. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ListRow(
    section: HomeSection,
    chat: ChatItem,
    details: Set<ChatRowDetail>,
    now: Long,
    owners: Map<String, WorkspaceMember>?,
    folded: Set<String>,
    toggleOpener: (String) -> Unit,
    archivedList: Boolean,
    onSetArchived: ((ChatItem, Boolean) -> Unit)?,
    onRename: ((ChatItem) -> Unit)?,
    onAddToToday: ((ChatItem) -> Unit)?,
    status: StatusListControls?,
    sections: List<HomeSection>,
    menuOpen: Boolean,
    onMenu: (Boolean) -> Unit,
    openSwipeId: String?,
    onOpenSwipe: (String?) -> Unit,
    peekSession: ((String) -> kotlinx.coroutines.flow.Flow<app.lody.android.runtime.SessionSnapshot?>)?,
    /** The long-press drag handle (a long press without a move opens the menu); null when the row cannot move. */
    press: (() -> Modifier)?,
    dragging: Boolean,
    collapsing: Boolean = false,
    selectedSessionId: String? = null,
    onOpenChat: (ChatItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val root = chat.nestedUnder == null
    val rowDetails = when {
        // The global Settled group of the time and project groupings names each row's project.
        section.showsPlace -> details + ChatRowDetail.Project
        // A project header already names the project, so its top-level rows drop it.
        (section.header is HomeSection.Header.Project || section.header is HomeSection.Header.Chats) && root -> details - ChatRowDetail.Project
        else -> details
    }
    val labels = RowLabels.current()
    val move = { command: app.lody.android.runtime.StatusViewCommand? -> command?.let { status?.run?.invoke(it) {} }; Unit }
    val actions = rowActions(chat, section, sections, status, onSetArchived, onRename, onAddToToday, archivedList, labels)
    val up = status?.takeIf { root }?.let { StatusMoves.by(section, chat, -1) }
    val down = status?.takeIf { root }?.let { StatusMoves.by(section, chat, 1) }
    val expanded = chat.treeParent && chat.id !in folded
    val foldLabel = stringResource(if (expanded) R.string.home_tree_collapse else R.string.home_tree_expand)
    val semantics = buildList {
        if (chat.treeParent) add(CustomAccessibilityAction(foldLabel) { toggleOpener(chat.id); true })
        if (up != null) add(CustomAccessibilityAction(labels.moveUp) { move(up); true })
        if (down != null) add(CustomAccessibilityAction(labels.moveDown) { move(down); true })
        if (actions.hasMenu) add(CustomAccessibilityAction(labels.actions) { onMenu(true); true })
    }
    Column(modifier.graphicsLayer { if (dragging) { shadowElevation = 12f; alpha = 0.96f } }.background(if (dragging) LodyTheme.colors.bgRaised else Color.Transparent)) {
        SwipeActions(
            // Keep the swipe container mounted during a long press and drawer collapse. Removing
            // it disposes the drag handle or recreates the ChatRow subtree (resetting avatars).
            actions.leading,
            actions.trailing,
            isOpen = !collapsing && openSwipeId == chat.id,
            enabled = !collapsing,
            onOpenChange = { open -> if (!collapsing) onOpenSwipe(if (open) chat.id else if (openSwipeId == chat.id) null else openSwipeId) },
        ) { swiped ->
            ChatRow(
                chat = chat,
                details = rowDetails,
                now = now,
                owner = owners?.get(chat.ownerId),
                expanded = if (chat.treeParent) expanded else null,
                onToggle = { toggleOpener(chat.id) },
                menuOpen = menuOpen && !collapsing,
                onMenu = if (actions.hasMenu && !collapsing) onMenu else null,
                press = press,
                actions = if (collapsing) emptyList() else semantics,
                treeLine = !swiped && !dragging,
                selected = selectedSessionId != null && chat.id == selectedSessionId,
                menu = { close ->
                    SessionContextOverlay(
                        chat = chat,
                        section = section,
                        row = actions,
                        sections = sections,
                        status = status,
                        archivedList = archivedList,
                        peekSession = peekSession,
                        onOpenChat = { onOpenChat(chat) },
                        onDismiss = close,
                    )
                },
                onClick = if (collapsing) null else ({ onOpenChat(chat) }),
            )
        }
    }
}

/** What one row offers: status actions, pin, archive, and the swipes revealing them. */
internal class RowActions(
    val target: StatusTarget,
    /** Later and the tier-dependent Settle / Move to Focus. */
    val status: Boolean,
    val later: Boolean,
    val settle: Boolean,
    val focus: Boolean,
    val pin: (() -> Unit)?,
    val rename: (() -> Unit)?,
    val archive: (() -> Unit)?,
    val addToToday: (() -> Unit)?,
    val leading: SwipeAction?,
    val trailing: List<SwipeAction>,
    /** Opens the parent picker ("Set / Change parent conversation…"). */
    val setParent: (() -> Unit)? = null,
    /** Clears the parent ("Detach as standalone"); only for a row that has one. */
    val detach: (() -> Unit)? = null,
    val hasParent: Boolean = false,
) {
    val hasMenu get() = status || settle || pin != null || rename != null || archive != null || addToToday != null || setParent != null
}

@Composable
private fun rowActions(
    chat: ChatItem,
    section: HomeSection,
    sections: List<HomeSection>,
    controls: StatusListControls?,
    onSetArchived: ((ChatItem, Boolean) -> Unit)?,
    onRename: ((ChatItem) -> Unit)?,
    onAddToToday: ((ChatItem) -> Unit)?,
    archivedList: Boolean,
    labels: RowLabels,
): RowActions {
    val rename = if (!archivedList) onRename?.let { action -> { action(chat) } } else null
    val archive = onSetArchived?.let { action -> { action(chat, !archivedList) } }
    val addToToday = if (!archivedList) onAddToToday?.let { action -> { action(chat) } } else null
    val actions = controls?.actions
    val tier = chat.tier
    val status = actions != null && chat.canManage && tier != null
    val settled = tier == app.lody.android.runtime.StatusTier.Settled
    val target = controls?.target?.invoke(chat) ?: StatusTarget(chat.id, tier)
    val pin = controls?.takeIf { chat.canPrefer }?.let { c -> { c.run(app.lody.android.runtime.StatusViewCommand.SetPinned(chat.id, !chat.pinned)) {} } }
    val later = status && !chat.followsParent
    val trailing = buildList {
        if (status && !settled) {
            add(SwipeAction(labels.settle, LodyIcons.Check, SwipeTone.Success) { actions!!.settle(target) })
            if (later && tier != app.lody.android.runtime.StatusTier.Pinned) add(SwipeAction(labels.later, LodyIcons.Clock, SwipeTone.Warning) { actions!!.later(target) })
        } else if (settled) {
            if (status && tier == app.lody.android.runtime.StatusTier.Settled) {
                add(SwipeAction(labels.focus, LodyIcons.Undo, SwipeTone.Unread) { actions!!.focus(target) })
            }
            if (archive != null && controls != null) add(SwipeAction(labels.archive, LodyIcons.Inbox, SwipeTone.Gray, onClick = archive))
        }
    }
    val leading = pin?.let {
        SwipeAction(
            if (chat.pinned) labels.unpin else labels.pin,
            LodyIcons.Pin,
            if (chat.pinned) SwipeTone.Neutral else SwipeTone.Accent,
            onClick = it,
        )
    }
    // Desktop's parent actions: any active row the member may manage, except an internal Tab.
    val parentId = controls?.parentOf?.invoke(chat.id)
    val parents = controls?.takeIf { !archivedList && chat.canManage && chat.tier != null }
    val setParent = parents?.onPickParent?.let { pick -> { pick(chat) } }
    val detach = parents?.takeIf { parentId != null }?.let { c -> { c.run(app.lody.android.runtime.StatusViewCommand.SetParent(chat.id, null)) {} } }
    return RowActions(
        target, status, later, settle = status && !settled, focus = status && target.canMoveToFocus, pin, rename, archive, addToToday, leading, trailing,
        setParent = setParent, detach = detach, hasParent = parentId != null,
    )
}

/** Localized row action labels, resolved once per row. */
private data class RowLabels(
    val later: String, val settle: String, val focus: String, val pin: String, val unpin: String, val archive: String,
    val moveUp: String, val moveDown: String, val actions: String,
) {
    companion object {
        @Composable fun current() = RowLabels(
            stringResource(R.string.status_later), stringResource(R.string.status_swipe_settle), stringResource(R.string.status_focus),
            stringResource(R.string.status_action_pin), stringResource(R.string.status_action_unpin),
            stringResource(R.string.home_archive), stringResource(R.string.status_action_move_up),
            stringResource(R.string.status_action_move_down), stringResource(R.string.bar_more),
        )
    }
}

internal enum class SwipeTone { Unread, Accent, Success, Warning, Gray, Neutral }

internal fun SwipeTone.containerColor(colors: LodyColors): Color = when (this) {
    SwipeTone.Unread -> colors.accentDefault
    SwipeTone.Accent -> colors.accentSolid
    SwipeTone.Success -> colors.successSolid
    SwipeTone.Warning -> colors.warningSolid
    SwipeTone.Gray -> colors.graySolid
    SwipeTone.Neutral -> colors.neutralSolid
}

internal fun SwipeTone.foregroundColor(colors: LodyColors): Color = when (this) {
    // The unread accent stays vivid, so its label follows the theme's opposing ink.
    SwipeTone.Unread -> colors.textOnAccentDefault
    else -> colors.textOnAccent
}

internal class SwipeAction(
    val label: String,
    val icon: ImageVector,
    val tone: SwipeTone,
    val onClick: () -> Unit,
)

internal fun swipeSlotWidthPx(
    labelWidthsPx: List<Int>,
    horizontalPaddingPx: Int,
    minPx: Float,
    maxPx: Float,
    rowWidthPx: Int = 0,
): Float {
    if (labelWidthsPx.isEmpty()) return 0f
    val widest = labelWidthsPx.max()
    val needed = (widest + horizontalPaddingPx * 2).toFloat()
    val perTileCap = if (rowWidthPx > 0) (rowWidthPx * 0.72f) / labelWidthsPx.size else maxPx
    val cap = minOf(maxPx, perTileCap).coerceAtLeast(minPx.coerceAtMost(perTileCap))
    return maxOf(minPx, needed).coerceAtMost(cap)
}

internal fun swipeSnapTarget(
    drag: Float,
    startReveal: Float,
    startMax: Float,
    endMax: Float,
    endSlotPx: Float,
): Float = when {
    startReveal > 0f -> if (drag < startMax * 0.7f) 0f else startMax
    startReveal < 0f -> if (drag > -endMax * 0.75f) 0f else -endMax
    drag > startMax * 0.35f && startMax > 0f -> startMax
    drag < -minOf(endSlotPx * 0.55f, endMax * 0.4f) && endMax > 0f -> -endMax
    else -> 0f
}

/**
 * Swipe to reveal row actions, then tap one (no full-swipe commit), as the Tab panel's Close. The
 * same actions stay in the long-press menu and TalkBack's actions.
 */
@Composable
internal fun SwipeActions(
    leading: SwipeAction?,
    trailing: List<SwipeAction>,
    isOpen: Boolean = true,
    enabled: Boolean = true,
    onOpenChange: (Boolean) -> Unit = {},
    content: @Composable (swiped: Boolean) -> Unit,
) {
    if (leading == null && trailing.isEmpty()) {
        content(false)
        return
    }
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val labelStyle = LodyTheme.typography.label
    val leadingLabel = leading?.label
    val trailingLabels = trailing.map { it.label }
    val leadingWidths = remember(leadingLabel, labelStyle, density) {
        listOfNotNull(leadingLabel).map { measurer.measure(it, style = labelStyle, maxLines = 1, softWrap = false).size.width }
    }
    val trailingWidths = remember(trailingLabels, labelStyle, density) {
        trailingLabels.map { measurer.measure(it, style = labelStyle, maxLines = 1, softWrap = false).size.width }
    }
    var rowWidthPx by remember { mutableIntStateOf(0) }
    val horizontalPaddingPx = with(density) { LodySpacing.md.roundToPx() }
    val minPx = with(density) { LodySize.swipeActionMin.toPx() }
    val maxPx = with(density) { LodySize.swipeActionMax.toPx() }
    val startSlotPx = swipeSlotWidthPx(leadingWidths, horizontalPaddingPx, minPx, maxPx, rowWidthPx)
    val endSlotPx = swipeSlotWidthPx(trailingWidths, horizontalPaddingPx, minPx, maxPx, rowWidthPx)
    val startMax = if (leading != null) startSlotPx else 0f
    val endMax = trailing.size * endSlotPx
    val startSlot = with(density) { startSlotPx.toDp() }
    val endSlot = with(density) { endSlotPx.toDp() }
    var reveal by remember { mutableFloatStateOf(0f) }
    var drag by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val rtl = LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    LaunchedEffect(isOpen, enabled) {
        if (!enabled) {
            dragging = false
            if (reveal != 0f) reveal = 0f
        } else if (!isOpen && !dragging && reveal != 0f) {
            reveal = 0f
        }
    }
    LaunchedEffect(startMax, endMax) {
        if (dragging) return@LaunchedEffect
        val next = when {
            reveal > 0f && startMax <= 0f -> 0f
            reveal < 0f && endMax <= 0f -> 0f
            reveal > 0f -> startMax
            reveal < 0f -> -endMax
            else -> 0f
        }
        if (next != reveal) {
            reveal = next
            if (next == 0f && isOpen) onOpenChange(false)
        }
    }
    val offset by animateFloatAsState(
        targetValue = if (!enabled) 0f else if (dragging) drag else reveal,
        animationSpec = if (!enabled || dragging) snap() else LodySpring.spatial(),
        label = "rowSwipe",
    )
    val offsetPx = offset.roundToInt()
    val revealedWidthPx = abs(offsetPx)
    val revealedDp = with(density) { revealedWidthPx.toDp() }
    Box(
        Modifier
            .fillMaxWidth()
            .onSizeChanged { rowWidthPx = it.width }
            .clipToBounds(),
    ) {
        if (revealedWidthPx > 0) {
            Box(Modifier.matchParentSize()) {
                if (leading != null && offsetPx > 0) {
                    Row(Modifier.align(Alignment.CenterStart).width(revealedDp).fillMaxHeight()) {
                        SwipeButton(leading, startSlot, Modifier.weight(1f).fillMaxHeight(), enabled = enabled && !dragging && reveal != 0f) {
                            reveal = 0f
                            onOpenChange(false)
                            leading.onClick()
                        }
                    }
                }
                if (trailing.isNotEmpty() && offsetPx < 0) {
                    Row(Modifier.align(Alignment.CenterEnd).width(revealedDp).fillMaxHeight()) {
                        trailing.forEach { action ->
                            SwipeButton(action, endSlot, Modifier.weight(1f).fillMaxHeight(), enabled = enabled && !dragging && reveal != 0f) {
                                reveal = 0f
                                onOpenChange(false)
                                action.onClick()
                            }
                        }
                    }
                }
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .offset { IntOffset(if (rtl) -offsetPx else offsetPx, 0) }
                .background(homePageColor())
                .pointerInput(enabled, startMax, endMax, rtl) {
                    if (!enabled) return@pointerInput
                    var startReveal = 0f
                    try {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                startReveal = reveal
                                drag = reveal
                                dragging = true
                                onOpenChange(true)
                            },
                            onDragEnd = {
                                reveal = swipeSnapTarget(drag, startReveal, startMax, endMax, endSlotPx)
                                dragging = false
                                onOpenChange(reveal != 0f)
                            },
                            onDragCancel = {
                                dragging = false
                                if (reveal == 0f) onOpenChange(false)
                            },
                            onHorizontalDrag = { change, amount ->
                                change.consume()
                                drag = (drag + if (rtl) -amount else amount).coerceIn(-endMax, startMax)
                            },
                        )
                    } finally {
                        // Restarting this handler (a key changed) cancels the gesture coroutine
                        // without calling onDragCancel, so release the drag here as well.
                        if (dragging) {
                            dragging = false
                            reveal = 0f
                            onOpenChange(false)
                        }
                    }
                },
        ) {
            content(revealedWidthPx > 0)
            // While revealed, a tap on the row only closes the actions.
            if (enabled && reveal != 0f) {
                Box(
                    Modifier
                        .matchParentSize()
                        .clickable(interactionSource = null, indication = null) {
                            reveal = 0f
                            onOpenChange(false)
                        },
                )
            }
        }
    }
}

@Composable
private fun SwipeButton(
    action: SwipeAction,
    slotWidth: Dp,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    val bg = action.tone.containerColor(colors)
    val fg = action.tone.foregroundColor(colors)
    BoxWithConstraints(
        modifier
            .background(bg)
            .clipToBounds()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val compact = maxHeight < LodySize.controlLg + LodySpacing.xs
        val iconSize = if (compact) LodyIconSize.sm else LodyIconSize.md
        val gap = if (compact) LodySpacing.xxs else LodySpacing.xs
        Column(
            Modifier
                .requiredWidth(slotWidth)
                .padding(horizontal = LodySpacing.md),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
        ) {
            Glyph(action.icon, fg, iconSize)
            Text(
                action.label,
                style = LodyTheme.typography.label,
                color = fg,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HomeSection.Header.title(): String = when (this) {
    is HomeSection.Header.Bucket -> stringResource(bucket.label)
    is HomeSection.Header.Project -> name
    is HomeSection.Header.Pinned -> name ?: stringResource(R.string.home_group_pinned)
    HomeSection.Header.Chats -> stringResource(R.string.home_group_chats)
    is HomeSection.Header.Tier -> stringResource(
        when (tier) {
            app.lody.android.runtime.StatusTier.Later -> R.string.status_later
            app.lody.android.runtime.StatusTier.Settled -> R.string.status_settled
            else -> R.string.status_focus
        },
    )
}

@Composable
private fun MoreRow(title: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Text(
        title,
        style = LodyTheme.typography.body,
        color = LodyTheme.colors.textTertiary,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.listRow)
            .then(if (enabled) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(start = LodyLayout.childIndent, end = LodyLayout.screenPaddingX)
            .wrapContentHeight(Alignment.CenterVertically),
    )
}

private val TimeBucket.label: Int
    get() = when (this) {
        TimeBucket.Today -> R.string.home_bucket_today
        TimeBucket.Yesterday -> R.string.home_bucket_yesterday
        TimeBucket.Week -> R.string.home_bucket_week
        TimeBucket.Month -> R.string.home_bucket_month
        TimeBucket.Older -> R.string.home_bucket_older
    }

/** Projects as cards (iOS `ProjectCardView`), newest activity first. Unused while the Projects tab is hidden. */
@Composable
private fun ProjectCardList(cards: List<ProjectCard>, padding: PaddingValues, empty: String, onOpen: (ProjectCard) -> Unit) {
    if (cards.isEmpty()) {
        EmptyText(empty, padding)
        return
    }
    val now = System.currentTimeMillis()
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = padding.calculateTopPadding() + LodySpacing.xs,
            bottom = padding.calculateBottomPadding() + LodySpacing.lg,
            start = LodyLayout.screenPaddingX, end = LodyLayout.screenPaddingX,
        ),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        items(cards, key = { it.id }) { card -> ProjectCardView(card, now, Modifier.animateItem()) { onOpen(card) } }
    }
}

/**
 * A 40 dp logo centred on both lines (the GitHub owner's avatar, else the name's initial). Line 1:
 * the name and when it last moved. Line 2: the computer (local) or "GitHub", and the most pressing
 * state of its open chats: needs you, running, just finished, open PRs, else how many there are.
 */
@Composable
private fun ProjectCardView(card: ProjectCard, now: Long, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val shape = RoundedCornerShape(LodyRadius.xl)
    val (summary, count) = card.summary
    val res = LocalContext.current.resources
    val summaryText = when (summary) {
        ProjectCard.Summary.Attention -> res.getQuantityString(R.plurals.home_project_attention, count, count)
        ProjectCard.Summary.Running -> res.getQuantityString(R.plurals.home_project_running, count, count)
        ProjectCard.Summary.Finished -> res.getQuantityString(R.plurals.home_project_finished, count, count)
        ProjectCard.Summary.PullRequests -> res.getQuantityString(R.plurals.home_project_prs, count, count)
        ProjectCard.Summary.Open -> res.getQuantityString(R.plurals.home_project_open, count, count)
        ProjectCard.Summary.Empty -> ""
    }
    val summaryColor = when (summary) {
        ProjectCard.Summary.Attention -> colors.warningDefault
        ProjectCard.Summary.Running, ProjectCard.Summary.Finished -> colors.accentFg
        ProjectCard.Summary.PullRequests, ProjectCard.Summary.Open -> colors.textSecondary
        ProjectCard.Summary.Empty -> colors.textTertiary
    }
    val place = card.machine ?: if (card.github) "GitHub" else ""
    // The logo is centred on both lines; the text column carries the name and the state.
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.bgSunken, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        // GitHub: the repository owner's avatar (its initial until it loads). Otherwise the
        // project name's first letter.
        val initial = (if (card.github) card.title.substringAfterLast('/') else card.title).take(1).uppercase()
        if (card.github && card.avatar != null) {
            RepositoryIcon(card.title, LodySize.avatarLg, opacity = 0.8f)
        } else {
            Box(Modifier.size(LodySize.avatarLg).background(colors.fillSecondary, CircleShape), contentAlignment = Alignment.Center) {
                Text(initial, style = type.headline, color = colors.textSecondary)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                Text(card.title, style = type.headline, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                card.updatedAt?.let { Text(ageText(it, now), style = type.footnote, color = colors.textTertiary) }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                Text(place, style = type.footnote, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                when (summary) {
                    ProjectCard.Summary.Running -> LodyWorkingGrid()
                    ProjectCard.Summary.Attention -> Glyph(LodyIcons.Hand, colors.warningDefault, LodyIconSize.sm)
                    ProjectCard.Summary.Finished -> Box(Modifier.size(LodySpacing.sm).background(colors.accentDefault, CircleShape))
                    ProjectCard.Summary.PullRequests -> Glyph(LodyIcons.PullRequest, colors.iconSecondary, LodyIconSize.sm)
                    else -> Unit
                }
                if (summaryText.isNotEmpty()) Text(summaryText, style = type.subhead, color = summaryColor, maxLines = 1)
            }
        }
    }
}

/** The Projects view menu: scope (shared with Chats), source, and whether empty projects show. */
@Composable
private fun ProjectsViewMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    scope: HomeScope,
    onSelectScope: (HomeScope) -> Unit,
    source: ProjectSource,
    onSelectSource: (ProjectSource) -> Unit,
    hideEmpty: Boolean,
    onHideEmpty: (Boolean) -> Unit,
) {
    ViewMenuDropdown(expanded, onDismiss) {
        MenuHeading(stringResource(R.string.home_view_scope))
        ChoiceTiles(HomeScope.entries, scope, { it.icon }, { stringResource(it.label) }, onSelectScope)
        MenuDivider()
        MenuHeading(stringResource(R.string.home_projects_source))
        ChoiceTiles(ProjectSource.entries, source, { it.icon }, { stringResource(it.label) }, onSelectSource)
        MenuDivider()
        MenuCheckRow(LodyIcons.EyeOff, stringResource(R.string.home_projects_hide_empty), hideEmpty) { onHideEmpty(!hideEmpty) }
        Spacer(Modifier.height(LodySpacing.xs))
    }
}

private val ProjectSource.label: Int
    get() = when (this) {
        ProjectSource.All -> R.string.home_projects_source_all
        ProjectSource.GitHub -> R.string.home_projects_source_github
        ProjectSource.Local -> R.string.home_projects_source_local
    }

private val ProjectSource.icon: ImageVector
    get() = when (this) {
        ProjectSource.All -> LodyIcons.ProjectGroup
        ProjectSource.GitHub -> LodyIcons.Github
        ProjectSource.Local -> LodyIcons.Desktop
    }

// MARK: - Rows

@Composable
internal fun SectionTitle(
    text: String,
    repository: String? = null,
    collapsed: Boolean? = null,
    onToggle: () -> Unit = {},
    /** Status tiers (and collapsed pin sections) name how many conversations they hold. */
    count: Int? = null,
    /** A pin section's header menu (New section, Rename, Move up / down, Delete). */
    menu: (@Composable (close: () -> Unit) -> Unit)? = null,
    first: Boolean = false,
    modifier: Modifier = Modifier,
) {
    // `collapsed` is null where the group cannot fold (search). The chevron points down while open.
    val angle by animateFloatAsState(if (collapsed == true) 0f else 90f, LodySpring.snappy(), label = "group")
    val action = stringResource(if (collapsed == true) R.string.home_group_expand else R.string.home_group_collapse)
    val state = stringResource(if (collapsed == true) R.string.home_tree_collapsed else R.string.home_tree_expanded)
    val counted = count?.let { pluralStringResource(R.plurals.status_tier_count, it, it) }
    var menuOpen by remember { mutableStateOf(false) }
    val topPadding = if (first) LodySpacing.sm else LodySpacing.lg
    Row(
        modifier
            .fillMaxWidth()
            .background(homePageColor())
            .padding(end = if (menu != null) LodySpacing.xs else LodyLayout.screenPaddingX),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
                .then(if (collapsed != null) Modifier.clickable(role = Role.Button, onClickLabel = action, onClick = onToggle) else Modifier)
                .semantics(mergeDescendants = true) {
                    heading()
                    if (collapsed != null) stateDescription = state
                    if (counted != null) contentDescription = "$text, $counted"
                }
                .padding(start = LodyLayout.screenPaddingX, top = topPadding, bottom = LodySpacing.xs),
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The project's logo in its original colours, unlike the muted row marks.
            if (!repository.isNullOrBlank()) RepositoryIcon(repository, muted = false)
            // iOS `groupLabel`: 16 / 22 medium in tertiary ink, unlike the rows it heads.
            Text(text, style = LodyTheme.typography.subhead.copy(fontSize = GroupLabelSize, lineHeight = GroupLabelLineHeight), color = LodyTheme.colors.textTertiary)
            if (count != null) Text(count.toString(), style = LodyTheme.typography.footnote.copy(fontFeatureSettings = "tnum"), color = LodyTheme.colors.textTertiary)
            if (collapsed != null) Glyph(LodyIcons.Forward, LodyTheme.colors.textSecondary, FamilyChevron, Modifier.rotate(angle))
        }
        // The menu is centred on the text line without adding height, so labels with and without
        // a menu keep the same spacing; its button keeps its full touch target.
        if (menu != null) Box(
            Modifier.padding(top = topPadding, bottom = LodySpacing.xs).height(0.dp).wrapContentHeight(unbounded = true),
        ) {
            IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(LodySize.controlMd)) {
                Icon(LodyIcons.More, stringResource(R.string.status_section_actions), tint = LodyTheme.colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) { menu { menuOpen = false } }
        }
    }
}

/**
 * One row, on one line by default: root rows align flush with `screenPaddingX` (16 dp), then
 * the title and trailing marks (status, PR or age, avatar). iOS counterpart: `ChatRowContent`.
 *
 * [expanded] is set on a row with nested chats: whether they are shown. When not in archive
 * multi-selection, a full-width summary bar sits 10 dp below the opener's content with a 5 dp
 * upward caret at `x = 28 dp`. Expanded, nested rows step in to `28 dp` and draw a continuous
 * 2 dp vertical rail aligned to `16 dp` (`16..18 dp`) with rounded top/bottom caps.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(
    chat: ChatItem,
    details: Set<ChatRowDetail>,
    now: Long,
    owner: WorkspaceMember? = null,
    expanded: Boolean? = null,
    onToggle: () -> Unit = {},
    /** The long-press context preview + action menu overlay. */
    menuOpen: Boolean = false,
    onMenu: ((Boolean) -> Unit)? = null,
    menu: @Composable (close: () -> Unit) -> Unit = {},
    /** A long-press drag handle that replaces the plain long press (a long press without a move opens the menu). */
    press: (() -> Modifier)? = null,
    actions: List<CustomAccessibilityAction> = emptyList(),
    /** False while the row is swiped aside, so its tree rail does not travel with the content. */
    treeLine: Boolean = true,
    /** Highlighted while open beside the sidebar on regular widths (iOS `ChatListView.selectedRowId`). */
    selected: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)?,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val haptics = LocalHapticFeedback.current
    val editing = LocalArchiveSelection.current?.takeIf { it.active }
    val selectable = editing != null && chat.id in editing.visible
    val highlighted = editing?.let { chat.id in it.selected } ?: selected
    val chatPlace = stringResource(R.string.home_row_chat)
    val place = when {
        ChatRowDetail.Project !in details -> null
        chat.place.isNotEmpty() -> chat.place
        chat.placeIsChat -> chatPlace
        else -> null
    }
    val branch = chat.branch.takeIf { ChatRowDetail.Branch in details && it.isNotEmpty() }
    val pr = chat.prStatus.takeIf { ChatRowDetail.PullRequest in details && it in PrStatuses }
    val twoLine = place != null || branch != null
    val nested = chat.nestedUnder != null
    val rail = colors.borderSubtle
    if (menuOpen && onMenu != null) {
        menu { onMenu(false) }
    }
    // Folded, the summary bar carries the child preview; TalkBack hears each count.
    val childSummary = chat.childCounts.takeIf { expanded == false && it.isNotEmpty() }?.let { counts ->
        ChatListModel.FOLDED_PRIORITY.mapNotNull { attention -> counts[attention]?.let { foldedCount(attention, it) } }.joinToString(", ")
    }
    val showSummaryBar = expanded != null && editing == null
    val idleLabel = stringResource(R.string.status_idle)
    Column(
        modifier
            .fillMaxWidth()
            // A little air between an expanded family (or a two-line folded opener) and the next conversation.
            .padding(
                bottom = when {
                    nested && chat.lastChild && editing == null -> LodySpacing.sm
                    expanded == false && twoLine && showSummaryBar -> LodySpacing.xs
                    else -> 0.dp
                },
            )
            .then(if (highlighted) Modifier.background(colors.fillSelected) else Modifier)
            .drawBehind {
                if (!treeLine || editing != null) return@drawBehind
                if (nested) drawChildRail(rail, chat.firstChild, chat.lastChild, twoLine)
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // Child rows sit on the 40 dp control height, as on iOS (`LodySize.controlMd`).
                // Openers with a summary bar keep an 8 dp bottom inset so the bar's 2 dp top hit
                // padding completes the 10 dp gap while keeping the single-line opener hit area at 42 dp.
                .then(if (!showSummaryBar) Modifier.heightIn(min = if (nested) LodySize.controlMd else LodySize.listRow) else Modifier)
                .then(
                    if (press != null && editing == null) {
                        Modifier.clickable(onClick = { onClick?.invoke() }).then(press())
                    } else if ((editing == null && (onClick != null || onMenu != null)) || selectable) {
                        Modifier.combinedClickable(
                            onClick = { if (selectable) editing.toggle(chat.id) else onClick?.invoke() },
                            onLongClick = onMenu?.takeIf { editing == null }?.let { toggle ->
                                {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    toggle(true)
                                }
                            },
                        )
                    } else Modifier,
                )
                .then(if (selectable || selected) Modifier.semantics { this.selected = highlighted } else Modifier)
                .then(if (editing == null && actions.isNotEmpty()) Modifier.semantics { customActions = actions } else Modifier)
                .padding(horizontal = LodyLayout.screenPaddingX)
                .let { mod ->
                    when {
                        showSummaryBar -> mod.padding(
                            top = if (twoLine) LodySpacing.sm else TreeParentTopPad,
                            bottom = TreeParentBottomPad,
                        )
                        twoLine -> mod.padding(vertical = LodySpacing.sm)
                        else -> mod
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectable) {
                Box(
                    Modifier
                        .size(LodyIconSize.lg)
                        .border(1.dp, if (highlighted) colors.accentSolid else colors.borderStrong, CircleShape)
                        .background(if (highlighted) colors.accentSolid else Color.Transparent, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (highlighted) Glyph(LodyIcons.Check, colors.textOnAccent, LodyIconSize.sm)
                }
                Spacer(Modifier.width(LodySpacing.md))
            } else if (nested && editing == null) {
                Spacer(Modifier.width(TreeLevel))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        chat.title,
                        style = when {
                            nested -> type.callout.copy(fontWeight = FontWeight.W400)
                            chat.unread -> type.bodyEmphasis
                            else -> type.body
                        },
                        // Archived chats read in tertiary ink on the grey page (iOS #2541).
                        color = if (LocalArchivedPage.current) colors.textTertiary else colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (chat.attention != null) {
                        Box(Modifier.padding(start = LodySpacing.sm).size(LodyIconSize.sm), contentAlignment = Alignment.Center) { AttentionGlyph(chat.attention) }
                    }
                    // On the title line the PR mark appears only when no detail line carries it;
                    // a status mark takes the spot the age would use, as on iOS.
                    if (chat.attention == null && pr != null && !twoLine) PullRequestMark(pr, chat.prCi, Modifier.padding(start = LodySpacing.sm))
                    val wakes = chat.snoozedUntil?.takeIf { chat.tier == app.lody.android.runtime.StatusTier.Later && it > now }
                    if (wakes != null) {
                        // A Later row's wake-up countdown parks at the trailing edge in neutral ink, after
                        // any status mark (an unread or waiting Later row still shows when it returns).
                        val left = countdownText(wakes, now)
                        val described = stringResource(R.string.status_returns_in, left)
                        Row(Modifier.padding(start = LodySpacing.sm).semantics(mergeDescendants = true) { contentDescription = described },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.xxs)) {
                            Glyph(LodyIcons.Clock, colors.iconTertiary, LodyIconSize.xs)
                            Text(left, style = type.footnote.copy(fontFeatureSettings = "tnum"), color = colors.textTertiary, maxLines = 1)
                        }
                    }
                    // Seven quiet days earn a subtle mark only; the row stays where it is (never settled).
                    if (chat.idle && chat.attention == null && wakes == null) {
                        Glyph(LodyIcons.Moon, colors.iconTertiary, LodyIconSize.xs,
                            Modifier.padding(start = LodySpacing.sm).semantics { contentDescription = idleLabel })
                    }
                    if (chat.attention == null && wakes == null) chat.activityAt?.let { at ->
                        Text(
                            ageText(at, now),
                            style = type.footnote.copy(fontFeatureSettings = "tnum"),
                            color = colors.textTertiary,
                            maxLines = 1,
                            modifier = Modifier.padding(start = LodySpacing.sm),
                        )
                    }
                    if (owner != null) {
                        Avatar(owner.image, owner.name.ifBlank { "?" }, LodySize.avatarSm, Modifier.padding(start = LodySpacing.sm))
                    }
                }
                if (twoLine) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // Project and branch share the leading space so the PR mark stays pinned trailing.
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs)) {
                            if (place != null) {
                                when {
                                    chat.placeIsRepo -> RepositoryIcon(chat.repository)
                                    chat.placeIsChat -> Glyph(LodyIcons.Session, colors.iconSecondary, LodyIconSize.sm)
                                    else -> Glyph(LodyIcons.Folder, colors.iconSecondary, LodyIconSize.sm)
                                }
                                Text(place, style = type.footnote, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            }
                            if (branch != null) {
                                Glyph(LodyIcons.Branch, colors.iconTertiary, LodyIconSize.sm, Modifier.padding(start = if (place != null) LodySpacing.xs else 0.dp))
                                Text(branch, style = type.footnote, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.weight(1f, fill = false))
                            }
                        }
                        if (pr != null) PullRequestMark(pr, chat.prCi, Modifier.padding(start = LodySpacing.sm))
                    }
                }
            }
        }
        if (showSummaryBar) {
            TreeSummaryBar(
                expanded = expanded,
                childCount = chat.childCount,
                preview = chat.childPreview,
                hasAttention = chat.childAttention != null,
                unreadCount = chat.childCounts[ChatAttention.Unread] ?: 0,
                showPr = ChatRowDetail.PullRequest in details,
                childSummary = childSummary,
                onToggle = onToggle,
            )
        }
    }
}

private data class FoldedSummarySnapshot(
    val preview: FoldedChildPreview?,
    val hasAttention: Boolean,
    val unreadCount: Int,
    val childCount: Int,
    val showPr: Boolean,
)

private class LatestFoldedHolder(var value: FoldedSummarySnapshot?)

private class ActiveSummaryWave(
    val expanding: Boolean,
    val folded: FoldedSummarySnapshot?,
    val waveSpan: Float,
)

private fun summarySlotCount(expandedText: String, folded: FoldedSummarySnapshot?): Int {
    val expandedCount = countGraphemes(expandedText)
    val previewCount = folded?.preview?.title?.let(::countGraphemes) ?: 0
    val foldedCount = if (folded != null) previewCount + 2 else 0
    return maxOf(expandedCount, foldedCount)
}

@Composable
private fun TreeSummaryChevron(highlight: Boolean, rotationState: State<Float>) {
    val tint by animateColorAsState(
        targetValue = if (highlight) LodyTheme.colors.accentFg else LodyTheme.colors.iconSecondary,
        animationSpec = tween(LodyMotion.slowMillis, easing = LodyMotion.smoothOut),
        label = "treeSummaryChevronTint",
    )
    Glyph(
        LodyIcons.ChevronDown,
        tint,
        TreeSummaryChevron,
        Modifier.graphicsLayer { rotationZ = rotationState.value },
    )
}

@Composable
private fun TreeSummaryBar(
    expanded: Boolean,
    childCount: Int,
    preview: FoldedChildPreview?,
    hasAttention: Boolean,
    unreadCount: Int,
    showPr: Boolean,
    childSummary: String?,
    onToggle: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val barColor = colors.bgSunken
    val pressColor = lodyPressInk(colors)
    val interaction = remember { MutableInteractionSource() }
    val pressedState = interaction.collectIsPressedAsState()
    val highlightCount = !expanded && (hasAttention || unreadCount > 0)
    val toggleLabel = stringResource(if (expanded) R.string.home_tree_collapse else R.string.home_tree_expand)
    val stateDesc = stringResource(if (expanded) R.string.home_tree_expanded else R.string.home_tree_collapsed)
    val expandedCountLabel = pluralStringResource(R.plurals.home_tree_expanded_count, childCount, childCount)
    val previewPrDesc = preview?.takeIf { showPr && it.attention == null && it.prStatus in PrStatuses }
        ?.let { pullRequestDescription(it.prStatus, it.prCi) }
    val a11yDescription = if (expanded) {
        expandedCountLabel
    } else {
        listOfNotNull(
            expandedCountLabel,
            preview?.title?.takeIf { it.isNotBlank() },
            childSummary ?: previewPrDesc,
        ).joinToString(", ")
    }
    val chevronRotationState = animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = LodySpring.smooth(),
        label = "treeSummaryChevron",
    )
    val animationsEnabled = lodyAnimationsEnabled()
    val currentFolded = if (!expanded) FoldedSummarySnapshot(preview, hasAttention, unreadCount, childCount, showPr) else null
    val latestFoldedHolder = remember { LatestFoldedHolder(currentFolded) }
    var settledExpanded by remember { mutableStateOf(expanded) }
    var activeWave by remember { mutableStateOf<ActiveSummaryWave?>(null) }
    val waveProgress = remember { Animatable(1f) }

    val currentWave = activeWave
    val stateChanged = expanded != settledExpanded
    val pending = stateChanged && animationsEnabled
    val isAnimating = animationsEnabled && (pending || currentWave != null)

    SideEffect {
        if (!stateChanged && !expanded) {
            latestFoldedHolder.value = currentFolded
        }
    }

    LaunchedEffect(expanded, animationsEnabled) {
        if (!animationsEnabled) {
            settledExpanded = expanded
            activeWave = null
            waveProgress.snapTo(1f)
            return@LaunchedEffect
        }
        if (expanded != settledExpanded) {
            val snapshot = if (!expanded) currentFolded.also { latestFoldedHolder.value = it } else latestFoldedHolder.value
            val timing = computeWaveTiming(summarySlotCount(expandedCountLabel, snapshot))
            val wave = ActiveSummaryWave(expanded, snapshot, timing.waveSpan)
            waveProgress.snapTo(0f)
            settledExpanded = expanded
            activeWave = wave
            try {
                waveProgress.animateTo(1f, tween(timing.durationMillis, easing = LinearEasing))
            } finally {
                if (activeWave === wave) activeWave = null
            }
        } else if (activeWave != null) {
            waveProgress.snapTo(1f)
            activeWave = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = TreeSummaryHitHeight)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClickLabel = toggleLabel,
                onClick = onToggle,
            )
            .clearAndSetSemantics {
                stateDescription = stateDesc
                contentDescription = a11yDescription
            }
            .padding(horizontal = LodyLayout.screenPaddingX),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = TreeSummaryHitTopPad, bottom = TreeSummaryHitBottomPad)
                .heightIn(min = TreeSummaryHeight)
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val r = LodyRadius.sm.toPx()
                    val halfW = CaretWidth.toPx() / 2f
                    val caretH = CaretHeight.toPx()
                    val tipX = if (layoutDirection == LayoutDirection.Rtl) w - CaretOffsetX.toPx() else CaretOffsetX.toPx()
                    val apexY = -caretH * 1.14f
                    val sx = halfW * 0.25f
                    val sy = apexY * 0.75f
                    val path = Path().apply {
                        moveTo(r, 0f)
                        lineTo(tipX - halfW, 0f)
                        lineTo(tipX - sx, sy)
                        quadraticTo(tipX, apexY, tipX + sx, sy)
                        lineTo(tipX + halfW, 0f)
                        lineTo(w - r, 0f)
                        arcTo(Rect(w - 2 * r, 0f, w, 2 * r), -90f, 90f, false)
                        lineTo(w, h - r)
                        arcTo(Rect(w - 2 * r, h - 2 * r, w, h), 0f, 90f, false)
                        lineTo(r, h)
                        arcTo(Rect(0f, h - 2 * r, 2 * r, h), 90f, 90f, false)
                        lineTo(0f, r)
                        arcTo(Rect(0f, 0f, 2 * r, 2 * r), 180f, 90f, false)
                        close()
                    }
                    onDrawBehind {
                        drawPath(path, barColor)
                        if (pressedState.value) drawPath(path, pressColor)
                    }
                }
                .padding(horizontal = TreeSummaryPaddingX),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            if (!isAnimating) {
                if (expanded) {
                    Text(
                        expandedCountLabel,
                        style = type.captionRegular,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = TreeSummaryHeight)
                            .wrapContentHeight(Alignment.CenterVertically),
                    )
                } else {
                    Row(
                        Modifier
                            .weight(1f)
                            .heightIn(min = TreeSummaryHeight),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                    ) {
                        when {
                            preview?.attention != null -> AttentionGlyph(preview.attention, TreeSummaryIcon)
                            preview != null && showPr && preview.prStatus in PrStatuses -> PullRequestMark(preview.prStatus, preview.prCi, size = TreeSummaryIcon)
                            else -> Glyph(LodyIcons.Session, colors.iconSecondary, TreeSummaryIcon)
                        }
                        Text(
                            preview?.title.orEmpty(),
                            style = type.captionRegular,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        val countText = if (unreadCount > 0) {
                            pluralStringResource(R.plurals.home_tree_folded_unread, unreadCount, unreadCount, childCount)
                        } else {
                            pluralStringResource(R.plurals.home_tree_folded_count, childCount, childCount)
                        }
                        Text(
                            countText,
                            style = (if (highlightCount) type.caption else type.captionRegular).copy(fontFeatureSettings = "tnum"),
                            color = if (highlightCount) colors.accentFg else colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                }
            } else {
                val expanding = if (pending) expanded else currentWave!!.expanding
                val foldedState = if (pending) {
                    if (!expanded) currentFolded else latestFoldedHolder.value
                } else {
                    currentWave!!.folded
                }
                val waveSpan = if (pending) {
                    computeWaveTiming(summarySlotCount(expandedCountLabel, foldedState)).waveSpan
                } else {
                    currentWave!!.waveSpan
                }
                val direction = if (expanding) 1 else -1
                val density = LocalDensity.current
                val maxOffsetPx = with(density) { LodyNumericWaveOffset.toPx() }
                val maxBlurPx = with(density) { LodyNumericMaxBlur.toPx() }
                val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                val textMeasurer = rememberTextMeasurer()
                val previewColor = colors.textSecondary
                val foldedPreviewText = foldedState?.preview?.title.orEmpty()
                val foldedHighlight = foldedState != null && (foldedState.hasAttention || foldedState.unreadCount > 0)
                val foldedCountStyle = (if (foldedHighlight) type.caption else type.captionRegular).copy(fontFeatureSettings = "tnum")
                val foldedCountColor = if (foldedHighlight) colors.accentFg else colors.textSecondary
                val foldedCountText = if (foldedState != null) {
                    if (foldedState.unreadCount > 0) {
                        pluralStringResource(R.plurals.home_tree_folded_unread, foldedState.unreadCount, foldedState.unreadCount, foldedState.childCount)
                    } else {
                        pluralStringResource(R.plurals.home_tree_folded_count, foldedState.childCount, foldedState.childCount)
                    }
                } else ""
                val pendingState = rememberUpdatedState(pending)

                fun Modifier.waveSlotGraphics(pos: Float): Modifier = graphicsLayer {
                    val master = if (pendingState.value) 0f else waveProgress.value
                    val localT = waveLocalProgress(master, pos, waveSpan)
                    val tr = if (expanding) waveExitTransform(localT, direction) else waveEnterTransform(localT, direction)
                    alpha = tr.alpha
                    translationY = tr.offsetYFactor * maxOffsetPx
                    scaleX = tr.scale
                    scaleY = tr.scale
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val blurPx = tr.blurFraction * maxBlurPx
                        renderEffect = if (tr.alpha > 0.01f && blurPx >= 0.5f) BlurEffect(blurPx, blurPx, TileMode.Decal) else null
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = TreeSummaryHeight)
                        .clipToBounds(),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = (if (expanding) expandedCountLabel else foldedPreviewText).ifEmpty { " " },
                        style = type.captionRegular,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(Alignment.CenterVertically)
                            .alpha(0f),
                    )
                    if (foldedState != null) {
                        Box(Modifier.align(Alignment.CenterStart).waveSlotGraphics(0f)) {
                            when {
                                foldedState.preview?.attention != null -> AttentionGlyph(foldedState.preview.attention, TreeSummaryIcon)
                                foldedState.preview != null && foldedState.showPr && foldedState.preview.prStatus in PrStatuses -> {
                                    PullRequestMark(foldedState.preview.prStatus, foldedState.preview.prCi, size = TreeSummaryIcon)
                                }
                                else -> Glyph(LodyIcons.Session, colors.iconSecondary, TreeSummaryIcon)
                            }
                        }
                        Text(
                            foldedCountText,
                            style = foldedCountStyle,
                            color = foldedCountColor,
                            maxLines = 1,
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .waveSlotGraphics(1f),
                        )
                    }
                    Spacer(
                        Modifier
                            .matchParentSize()
                            .drawWithCache {
                                val fullW = size.width.toInt().coerceAtLeast(1)
                                val expandedLayout = textMeasurer.measure(
                                    AnnotatedString(expandedCountLabel),
                                    style = type.captionRegular,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    constraints = Constraints(minWidth = fullW, maxWidth = fullW),
                                )
                                val expandedSlicesRaw = buildWaveSlices(expandedLayout, expandedCountLabel)
                                val expandedSlices = if (rtl) expandedSlicesRaw.sortedByDescending { it.left } else expandedSlicesRaw
                                val expandedBlurred = if (expandedSlices.isNotEmpty()) bakeBlurredText(expandedLayout, previewColor, density) else null
                                val expandedY = (size.height - expandedLayout.size.height) * 0.5f

                                val countWidth = if (foldedState != null && foldedCountText.isNotEmpty()) {
                                    textMeasurer.measure(AnnotatedString(foldedCountText), style = foldedCountStyle, maxLines = 1).size.width
                                } else 0
                                val iconSlotPx = (TreeSummaryIcon + LodySpacing.xs).toPx()
                                val countGapPx = LodySpacing.xs.toPx()
                                val previewMaxW = (size.width - iconSlotPx - countGapPx - countWidth).toInt()
                                val foldedLayout = if (foldedState != null && foldedPreviewText.isNotEmpty() && previewMaxW > 0) {
                                    textMeasurer.measure(
                                        AnnotatedString(foldedPreviewText),
                                        style = type.captionRegular,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        constraints = Constraints(minWidth = previewMaxW, maxWidth = previewMaxW),
                                    )
                                } else null
                                val foldedSlicesRaw = foldedLayout?.let { buildWaveSlices(it, foldedPreviewText) }.orEmpty()
                                val foldedSlices = if (rtl) foldedSlicesRaw.sortedByDescending { it.left } else foldedSlicesRaw
                                val foldedBlurred = foldedLayout?.takeIf { foldedSlices.isNotEmpty() }?.let { bakeBlurredText(it, previewColor, density) }
                                val foldedX = if (rtl) countGapPx + countWidth else iconSlotPx
                                val foldedY = if (foldedLayout != null) (size.height - foldedLayout.size.height) * 0.5f else 0f
                                val foldedTotal = foldedSlices.size + 2

                                onDrawBehind {
                                    val master = if (pendingState.value) 0f else waveProgress.value
                                    if (foldedLayout != null && foldedSlices.isNotEmpty()) {
                                        drawNumericTextWaveLayer(
                                            layout = foldedLayout,
                                            blurred = foldedBlurred,
                                            slices = foldedSlices,
                                            xOffset = foldedX,
                                            yOffset = foldedY,
                                            color = previewColor,
                                            masterProgress = master,
                                            entering = !expanding,
                                            direction = direction,
                                            maxOffsetPx = foldedLayout.size.height * 0.45f,
                                            waveSpan = waveSpan,
                                            slotIndexOffset = 1,
                                            totalSlots = foldedTotal,
                                        )
                                    }
                                    if (expandedSlices.isNotEmpty()) {
                                        drawNumericTextWaveLayer(
                                            layout = expandedLayout,
                                            blurred = expandedBlurred,
                                            slices = expandedSlices,
                                            xOffset = 0f,
                                            yOffset = expandedY,
                                            color = previewColor,
                                            masterProgress = master,
                                            entering = expanding,
                                            direction = direction,
                                            maxOffsetPx = expandedLayout.size.height * 0.45f,
                                            waveSpan = waveSpan,
                                        )
                                    }
                                }
                            },
                    )
                }
            }
            TreeSummaryChevron(highlight = highlightCount, rotationState = chevronRotationState)
        }
    }
}


/**
 * C1 v2 tree geometry: root rows align flush with `LodyLayout.screenPaddingX` (16 dp), while
 * nested children step in by `TreeLevel` (12 dp) to `28 dp`. A parent row's summary bar carries
 * a 5 dp upward caret centred at `x = 28 dp` (`CaretOffsetX = 12 dp` from the bar's leading edge),
 * and expanded children draw a continuous 2 dp vertical rail whose leading edge aligns with
 * `ChildRailStartX` (`16 dp`, spanning `16..18 dp`), starting at `y = 0` on the first child and
 * ending with a rounded cap at the last child's bottom content edge (`ChildRailBottomCapInset` =
 * 10 dp for single-line / 8 dp for two-line rows).
 */
private val FamilyChevron = LodyIconSize.xs
private val ChildRailWidth = LodyStroke.focus
private val ChildRailStartX = LodyLayout.screenPaddingX
private val ChildRailBottomCapInset = LodySpacing.sm + LodySpacing.xxs
private val CaretOffsetX = LodySpacing.md
private val TreeParentTopPad = LodySpacing.md
private val TreeParentBottomPad = LodySpacing.sm
private val TreeSummaryHeight = LodySize.controlXs
private val TreeSummaryHitTopPad = LodySpacing.xxs
private val TreeSummaryHitBottomPad = LodySpacing.sm
private val TreeSummaryHitHeight = TreeSummaryHeight + TreeSummaryHitTopPad + TreeSummaryHitBottomPad
private val TreeSummaryPaddingX = LodyLayout.listRowPaddingY
private val TreeSummaryIcon = LodyIconSize.xs
private val TreeSummaryChevron = LodyIconSize.xs
private val CaretWidth = 11.dp
private val CaretHeight = 5.dp

/** One nesting level: how far a nested row's title steps in (`16 + 12 = 28 dp`). */
private val TreeLevel = LodySpacing.md

// Group labels follow the iOS `groupLabel` (16 / 22 medium); row type keeps the shared scale.
private val GroupLabelSize = 16.sp
private val GroupLabelLineHeight = 22.sp

/**
 * Seamless 2 dp vertical rail aligned to `16..18 dp` (mirrored in RTL), starting at `y = 0` on
 * the first child (8 dp below the summary bar) and ending with a rounded cap at the last child's
 * content bottom edge (never extending past the last child).
 */
private fun DrawScope.drawChildRail(color: Color, first: Boolean, last: Boolean, twoLine: Boolean) {
    val w = ChildRailWidth.toPx()
    val r = w / 2f
    val startPx = ChildRailStartX.toPx()
    val left = if (layoutDirection == LayoutDirection.Rtl) size.width - startPx - w else startPx
    val bottomInset = (if (twoLine) LodySpacing.sm else ChildRailBottomCapInset).toPx()
        .coerceAtMost((size.height - w).coerceAtLeast(0f))
    val bottomY = if (last) size.height - bottomInset else size.height
    if (bottomY < w) return
    when {
        first && last -> drawRoundRect(color, Offset(left, 0f), Size(w, bottomY), CornerRadius(r, r))
        first && !last -> clipRect { drawRoundRect(color, Offset(left, 0f), Size(w, size.height + r), CornerRadius(r, r)) }
        !first && last -> clipRect { drawRoundRect(color, Offset(left, -r), Size(w, bottomY + r), CornerRadius(r, r)) }
        else -> drawRect(color, Offset(left, 0f), Size(w, size.height))
    }
}

private val PrStatuses = setOf("open", "queued", "merged", "closed", "draft")

@Composable
private fun pullRequestDescription(status: String, ci: String): String {
    val label = when (status) {
        "merged" -> R.string.home_pr_merged
        "closed" -> R.string.home_pr_closed
        "draft" -> R.string.home_pr_draft
        "queued" -> R.string.home_pr_queued
        else -> R.string.home_pr_open
    }
    val ciLabel = when (ci) {
        "pass" -> stringResource(R.string.home_ci_pass)
        "fail" -> stringResource(R.string.home_ci_fail)
        "pending" -> stringResource(R.string.home_ci_pending)
        "expected" -> stringResource(R.string.home_ci_expected)
        else -> null
    }
    return listOfNotNull(stringResource(label), ciLabel).joinToString(", ")
}

/** Web `SessionPrIcon`: open, queued, merged, closed and draft each have their own mark and colour. */
@Composable
private fun PullRequestMark(status: String, ci: String, modifier: Modifier = Modifier, size: Dp = LodyIconSize.sm) {
    val description = pullRequestDescription(status, ci)
    app.lody.android.designsystem.LodyPullRequestIcon(status, ci, modifier.semantics { contentDescription = description }, size = size)
}

/** Wall clock for row ages, refreshed each minute while the list is on screen. */
@Composable
private fun rememberNow(): Long {
    // The server clock the Status view layout was computed on (device clock until a live catalog).
    var now by remember { mutableStateOf(app.lody.android.runtime.StatusClock.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L - now % 60_000L)
            now = app.lody.android.runtime.StatusClock.now()
        }
    }
    return now
}

@Composable
private fun ageText(at: Long, now: Long): String = when (val age = ChatListModel.age(at, now)) {
    ChatListModel.Age.Now -> stringResource(R.string.home_age_now)
    is ChatListModel.Age.Minutes -> stringResource(R.string.home_age_minutes, age.value)
    is ChatListModel.Age.Hours -> stringResource(R.string.home_age_hours, age.value)
    is ChatListModel.Age.Days -> stringResource(R.string.home_age_days, age.value)
    is ChatListModel.Age.Date -> {
        val locale = LocalConfiguration.current.locales[0]
        remember(locale) { DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, "MMMd"), locale) }.format(age.date)
    }
}

@Composable
private fun SettingsRow(title: String, icon: ImageVector?, tint: Color, onClick: (() -> Unit)?, leading: (@Composable () -> Unit)? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.listRow)
            .let { if (onClick != null) it.clickable(role = Role.Button, onClick = onClick) else it }
            .padding(horizontal = LodyLayout.screenPaddingX),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodyLayout.listRowGap),
    ) {
        leading?.invoke()
        Text(title, style = LodyTheme.typography.body, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (icon != null) Glyph(icon, if (icon == LodyIcons.Check) LodyTheme.colors.accentFg else tint)
    }
}

@Composable
private fun EmptyText(text: String, padding: PaddingValues) {
    Box(Modifier.fillMaxSize().padding(padding).padding(horizontal = LodyLayout.screenPaddingX), contentAlignment = Alignment.Center) {
        Text(text, style = LodyTheme.typography.body, color = LodyTheme.colors.textSecondary)
    }
}

@Composable
private fun Glyph(icon: ImageVector, tint: Color, size: Dp = LodyIconSize.md, modifier: Modifier = Modifier) {
    Icon(icon, contentDescription = null, modifier = modifier.size(size), tint = tint)
}

/** Web `SessionRowStatusIndicator`: alert when failed, hand when waiting, working grid, unread dot. */
/** One folded count for TalkBack ("2 waiting"). */
@Composable
private fun foldedCount(attention: ChatAttention, count: Int): String = when (attention) {
    ChatAttention.Waiting -> pluralStringResource(R.plurals.status_folded_waiting, count, count)
    ChatAttention.Running -> pluralStringResource(R.plurals.status_folded_working, count, count)
    ChatAttention.Failed -> pluralStringResource(R.plurals.status_folded_failed, count, count)
    ChatAttention.Unread -> pluralStringResource(R.plurals.status_folded_unread, count, count)
}

@Composable
internal fun AttentionGlyph(attention: ChatAttention, size: Dp = LodyIconSize.sm) {
    val colors = LodyTheme.colors
    val compact = size < LodyIconSize.sm
    when (attention) {
        ChatAttention.Failed -> Glyph(LodyIcons.Alert, colors.dangerDefault, size)
        ChatAttention.Waiting -> Glyph(LodyIcons.Hand, colors.accentDefault, size)
        ChatAttention.Running -> if (compact) {
            Box(Modifier.size(size), contentAlignment = Alignment.Center) { LodyWorkingGrid(size = size * 3 / 4) }
        } else {
            LodyWorkingGrid()
        }
        ChatAttention.Unread -> if (compact) {
            Box(Modifier.size(size), contentAlignment = Alignment.Center) {
                Box(Modifier.size(size / 2).background(colors.accentDefault, CircleShape))
            }
        } else {
            Box(Modifier.size(LodySpacing.sm).background(colors.accentDefault, CircleShape))
        }
    }
}
