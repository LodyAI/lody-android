// Regular-width adaptive shell aligned with iOS Duo (`HomeController.swift`,
// `PinnedTodaySplitController.swift`, `SchedulesController.inDetailColumn`,
// `LodyShell.presentNative`, and `LodyFoldHost.swift`).
package app.lody.android.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import app.lody.android.R
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.designsystem.LodyBarIconButton
import app.lody.android.designsystem.LodyElevations
import app.lody.android.designsystem.LodyIconButton
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyMotion
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodyRoundGlassButton
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.lodyBackdropSource
import app.lody.android.designsystem.lodyFloatingCapsule
import app.lody.android.designsystem.rememberLodyBackdrop
import app.lody.android.runtime.RuntimeScope
import app.lody.android.schedules.SchedulesList
import app.lody.android.schedules.SchedulesState
import kotlinx.coroutines.launch

// MARK: - Shared header & chrome primitives

/** Leading floating sidebar toggle button built on [LodyRoundGlassButton]. */
@Composable
fun SidebarToggleButton(
    action: SidebarToggleAction,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(if (action.sidebarShown) R.string.ipad_sidebar_hide else R.string.ipad_sidebar_show)
    LodyRoundGlassButton(
        icon = LodyIcons.PanelLeft,
        contentDescription = label,
        onClick = action.onToggle,
        modifier = modifier,
    )
}

/** Shared trailing Filter + Search floating glass capsule used by both `HomeTopBar` and `SchedulesDetailPane`. */
@Composable
internal fun HomeBarActionCapsule(
    onOpenMenu: () -> Unit,
    onSearch: () -> Unit,
    menu: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    filterActive: Boolean = false,
) {
    val colors = LodyTheme.colors
    val viewLabel = stringResource(R.string.home_view)
    val searchLabel = stringResource(R.string.home_search)
    // Material 3 TopAppBar adds 4 dp trailing padding inside actions; subtract it so both screen edges sit at 16 dp.
    Box(modifier.padding(end = LodyLayout.screenPaddingX - LodySpacing.xs)) {
        Box {
            Row(
                modifier = Modifier
                    .height(LodySize.touchTarget)
                    .lodyFloatingCapsule()
                    .padding(horizontal = LodySpacing.xxs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                LodyBarIconButton(
                    onClick = onOpenMenu,
                    modifier = Modifier.semantics { contentDescription = viewLabel },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            LodyIcons.Filter,
                            contentDescription = null,
                            tint = if (filterActive) colors.accentFg else colors.iconPrimary,
                            modifier = Modifier.size(LodyIconSize.lg),
                        )
                        if (filterActive) {
                            Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 3.dp, y = (-2).dp)
                                    .size(9.dp)
                                    .background(colors.bgBase, CircleShape)
                                    .padding(1.5.dp)
                                    .background(colors.accentDefault, CircleShape),
                            )
                        }
                    }
                }
                LodyBarIconButton(
                    onClick = onSearch,
                    modifier = Modifier.semantics { contentDescription = searchLabel },
                ) {
                    Icon(LodyIcons.Search, contentDescription = null, tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.lg))
                }
            }
            menu()
        }
    }
}

/** Shared non-plaintext / unknown workspace placeholder with Retry button. */
@Composable
internal fun WorkspaceUnavailablePlaceholder(
    placeholder: String,
    workspace: Workspace?,
    onRetry: (Workspace) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            placeholder,
            style = LodyTheme.typography.body,
            color = LodyTheme.colors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = LodySpacing.lg),
        )
        if (workspace?.contentMode == WorkspaceContentMode.UNKNOWN) {
            TextButton(onClick = { onRetry(workspace) }) {
                Text(stringResource(R.string.workspace_mode_retry))
            }
        }
    }
}

// MARK: - Inspector column & adaptive detail sheets

private class PanelToken

/** One active conversation detail panel hosted inside the regular-width Inspector column. */
@Stable
internal class InspectorPanelEntry(
    val token: Any,
    val onDismiss: () -> Unit,
    providesOwnCloseButton: Boolean,
    val content: @Composable () -> Unit,
) {
    var providesOwnCloseButton by mutableStateOf(providesOwnCloseButton)
}

/**
 * Coordinates the right-hand Inspector column for [LodyHomeLayout.Regular.Wide] and
 * [LodyHomeLayout.Regular.Book]. Availability is expressed by whether [LocalLodyInspector]
 * supplies this controller (non-null only when an Inspector column is allowed and a conversation
 * is open), eliminating mutable `enabled` lag across layout transitions.
 */
@Stable
class LodyInspectorController {
    private val entries = mutableStateListOf<InspectorPanelEntry>()

    internal val activePanel: InspectorPanelEntry?
        get() = entries.lastOrNull()

    val panelOpen: Boolean
        get() = entries.isNotEmpty()

    internal fun attach(entry: InspectorPanelEntry) {
        val index = entries.indexOfFirst { it.token === entry.token }
        if (index >= 0) entries[index] = entry else entries.add(entry)
    }

    internal fun detach(token: Any) {
        entries.removeAll { it.token === token }
    }

    /** Asks every registered panel to dismiss; callers unmount cleanly through `DisposableEffect`. */
    fun closeAll() {
        entries.toList().asReversed().forEach { it.onDismiss() }
    }
}

/** Non-null only when the active layout supports a side-by-side Inspector column for the open chat. */
val LocalLodyInspector = compositionLocalOf<LodyInspectorController?> { null }

/**
 * Hosts a conversation detail surface in the side-by-side Inspector column when
 * [LocalLodyInspector] is provided (`Wide` / `Book`), falling back to [sheetContent] on
 * `Compact`.
 *
 * Invariants:
 * - Never mutate `LodyInspectorController` during composition (`attach`/`detach` live in
 *   `DisposableEffect` using an opaque per-invocation token so two panels can never collide).
 * - Callers must host `LodyDetailPanel` outside `SubcomposeLayout` (e.g. `ChatScreen`, never
 *   `ChatActionBar`'s `FirstThatFits`), and place any nested `BackHandler` inside `inspectorContent`
 *   so it registers after `InspectorPaneHost`'s `BackHandler`.
 */
@Composable
fun LodyDetailPanel(
    onDismiss: () -> Unit,
    providesOwnCloseButton: Boolean = false,
    sheetContent: @Composable () -> Unit,
    inspectorContent: @Composable () -> Unit,
) {
    val controller = LocalLodyInspector.current
    val latestDismiss by rememberUpdatedState(onDismiss)
    val latestContent by rememberUpdatedState(inspectorContent)
    if (controller != null) {
        val token = remember { PanelToken() }
        val entry = remember(token) {
            InspectorPanelEntry(
                token = token,
                onDismiss = { latestDismiss() },
                providesOwnCloseButton = providesOwnCloseButton,
                content = { latestContent() },
            )
        }
        SideEffect {
            entry.providesOwnCloseButton = providesOwnCloseButton
        }
        DisposableEffect(controller, entry) {
            controller.attach(entry)
            onDispose { controller.detach(entry.token) }
        }
    } else {
        sheetContent()
    }
}

/** Sheet presentation chrome used when [LodyAdaptiveSheet] falls back to a modal bottom sheet. */
sealed interface LodySheetStyle {
    /** Standard 92%-height sheet (`ProjectFilesSheet`, `TasksSheet`, `SessionFileAttachmentSheet`). */
    data class Standard(val skipPartiallyExpanded: Boolean = true) : LodySheetStyle
    /** Full-width edge-to-edge sheet with custom grabber and landscape height cap (`FilesSheet`, `WorkspaceChangesSheet`). */
    data object EdgeToEdge : LodySheetStyle
    /** Content-height bottom sheet that scrolls vertically when hosted in the Inspector (`PullRequestSheet`). */
    data object WrapContent : LodySheetStyle
}

/**
 * High-level detail panel wrapper shared by conversation sheets: renders inside the side-by-side
 * Inspector column on `Wide`/`Book` (with `Modifier.fillMaxSize()`), or inside a styled
 * `ModalBottomSheet` on `Compact`.
 *
 * @param shouldDismissOnBackPress Controls only the `Compact` `ModalBottomSheet`'s built-in
 *   back-to-dismiss behavior (`ModalBottomSheetProperties.shouldDismissOnBackPress`) so inner
 *   `BackHandler`s inside `content` can intercept Back first. On `Wide`/`Book`, `InspectorPaneHost`
 *   relies on nested `BackHandler` LIFO priority inside `content` per `docs/rules/home.md`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LodyAdaptiveSheet(
    onDismiss: () -> Unit,
    style: LodySheetStyle = LodySheetStyle.Standard(),
    shouldDismissOnBackPress: Boolean = true,
    content: @Composable (Modifier) -> Unit,
) {
    val colors = LodyTheme.colors
    val sheetProperties = ModalBottomSheetProperties(shouldDismissOnBackPress = shouldDismissOnBackPress)
    LodyDetailPanel(
        onDismiss = onDismiss,
        sheetContent = {
            when (style) {
                is LodySheetStyle.Standard -> {
                    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = style.skipPartiallyExpanded)
                    ModalBottomSheet(
                        onDismissRequest = onDismiss,
                        sheetState = sheet,
                        containerColor = colors.bgBase,
                        properties = sheetProperties,
                        // Rows scroll beneath the navigation bar; each list ends with a
                        // NavigationBarSpacer so its last row can still clear the gesture bar.
                        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
                    ) {
                        content(Modifier.fillMaxWidth().fillMaxHeight(0.92f))
                    }
                }
                LodySheetStyle.EdgeToEdge -> {
                    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                    val containerSize = LocalWindowInfo.current.containerDpSize
                    val heightFraction = if (containerSize.height < 600.dp && containerSize.width > containerSize.height) 0.86f else 0.92f
                    ModalBottomSheet(
                        onDismissRequest = onDismiss,
                        sheetState = sheet,
                        containerColor = colors.bgBase,
                        properties = sheetProperties,
                        // The 640 dp default would leave side margins on a landscape phone.
                        sheetMaxWidth = Dp.Infinity,
                        dragHandle = { AdaptiveSheetGrabber() },
                        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
                    ) {
                        content(Modifier.fillMaxWidth().fillMaxHeight(heightFraction))
                    }
                }
                LodySheetStyle.WrapContent -> {
                    ModalBottomSheet(
                        onDismissRequest = onDismiss,
                        containerColor = colors.bgBase,
                        properties = sheetProperties,
                    ) {
                        content(Modifier.fillMaxWidth())
                    }
                }
            }
        },
        inspectorContent = {
            when (style) {
                LodySheetStyle.WrapContent -> Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = LodySpacing.sm),
                ) {
                    content(Modifier.fillMaxWidth())
                }
                is LodySheetStyle.Standard, LodySheetStyle.EdgeToEdge -> content(Modifier.fillMaxSize())
            }
        },
    )
}

@Composable
private fun AdaptiveSheetGrabber() {
    Box(
        Modifier.padding(top = LodySpacing.xl, bottom = LodySpacing.sm),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(width = LodySize.controlSm, height = LodySpacing.xs)
                .clip(CircleShape)
                .background(LodyTheme.colors.borderStrong),
        )
    }
}

/** Right-hand Inspector column chrome with hairline start divider, close control, safe bottom insets, and Back handling. */
@Composable
internal fun InspectorPaneHost(
    entry: InspectorPanelEntry,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    BackHandler(enabled = true) { entry.onDismiss() }
    Row(modifier.fillMaxHeight().background(colors.bgBase)) {
        Box(
            Modifier
                .fillMaxHeight()
                .width(1.dp)
                .background(colors.borderSubtle),
        )
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.End + WindowInsetsSides.Bottom)),
        ) {
            if (!entry.providesOwnCloseButton) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = LodySpacing.sm, vertical = LodySpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LodyRoundGlassButton(
                        icon = LodyIcons.Close,
                        contentDescription = stringResource(R.string.accessibility_close_panel),
                        onClick = entry.onDismiss,
                    )
                    Spacer(Modifier.weight(1f))
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                entry.content()
            }
        }
    }
}

/**
 * Computes the height cap for [RegularModalContainer] inside the safe-drawing viewport.
 * When the soft keyboard is visible, allow the modal card to use the full unobstructed height
 * between the status bar and IME so modal headers and bottom composers stay visible.
 */
internal fun resolveRegularModalMaxHeight(
    availableHeight: Dp,
    maxHeightFraction: Float,
    imeVisible: Boolean,
): Dp {
    val ceiling = 860.dp
    val target = if (imeVisible) availableHeight else availableHeight * maxHeightFraction
    return target.coerceAtMost(ceiling).coerceAtLeast(0.dp)
}

/**
 * Centered rounded modal form-sheet container for regular-width Settings, New Chat, and Schedule
 * Editor presentations (matching iOS `LodyShell.presentNative` `.formSheet` with 600–720 dp cap).
 */
@Composable
internal fun RegularModalContainer(
    onDismiss: () -> Unit,
    maxWidth: Dp = 600.dp,
    maxHeightFraction: Float = 0.88f,
    dismissible: Boolean = true,
    secure: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = LodyTheme.colors
    Dialog(
        onDismissRequest = { if (dismissible) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = dismissible,
            dismissOnClickOutside = dismissible,
            securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit,
        ),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Separate backdrop scrim behind the card so the card itself carries no click-swallowing semantics.
            Box(
                Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = dismissible,
                        onClick = onDismiss,
                    ),
            )
            val density = LocalDensity.current
            val imeInsets = WindowInsets.ime
            val imeVisible by remember(imeInsets, density) {
                derivedStateOf { imeInsets.getBottom(density) > 0 }
            }
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing),
                contentAlignment = Alignment.Center,
            ) {
                val shape = RoundedCornerShape(LodyRadius.xl)
                val verticalPadding = if (imeVisible) LodySpacing.sm else LodySpacing.xl
                val cardMaxHeight = resolveRegularModalMaxHeight(
                    availableHeight = maxHeight,
                    maxHeightFraction = maxHeightFraction,
                    imeVisible = imeVisible,
                )
                Surface(
                    modifier = Modifier
                        .padding(horizontal = LodySpacing.xxl, vertical = verticalPadding)
                        .widthIn(max = maxWidth)
                        .fillMaxWidth()
                        .heightIn(max = cardMaxHeight)
                        .clip(shape)
                        .border(1.dp, colors.borderSubtle, shape),
                    shape = shape,
                    color = colors.bgBase,
                    shadowElevation = LodyElevations.lg.y,
                ) {
                    content()
                }
            }
        }
    }
}

// MARK: - Detail placeholders, Schedules detail pane, Settings modal

/** Empty detail placeholder when no conversation, Today, or Schedules view is open (iOS `HomeController.placeholder`). */
@Composable
internal fun DetailPlaceholder(
    sidebarToggle: SidebarToggleAction?,
    modifier: Modifier = Modifier,
    insetsSides: WindowInsetsSides = WindowInsetsSides.Top + WindowInsetsSides.End,
    /** The first-run guide, while the workspace has no computer. */
    guide: (@Composable (PaddingValues) -> Unit)? = null,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Box(modifier.fillMaxSize().background(colors.bgBase)) {
        guide?.invoke(WindowInsets.safeDrawing.asPaddingValues())
        if (sidebarToggle != null) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(insetsSides))
                    .padding(horizontal = LodySpacing.sm, vertical = LodySpacing.sm),
            ) {
                SidebarToggleButton(sidebarToggle)
            }
        }
        if (guide == null) Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = LodySpacing.xxxl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            Icon(
                imageVector = LodyIcons.Sessions,
                contentDescription = null,
                tint = colors.iconTertiary,
                modifier = Modifier.size(LodySize.avatarLg),
            )
            Spacer(Modifier.height(LodySpacing.xs))
            Text(
                text = stringResource(R.string.ipad_detail_title),
                style = type.headline,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.ipad_detail_message),
                style = type.subhead,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Regular-width Schedules detail column (matching iOS `SchedulesController.inDetailColumn`):
 * plain "Schedules" title, optional sidebar toggle, trailing search & view menu ("Show finished"),
 * without the workspace capsule or bottom bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SchedulesDetailPane(
    state: ChatListUiState,
    scheduleList: SchedulesState?,
    sidebarToggle: SidebarToggleAction?,
    horizontalInsetsSides: WindowInsetsSides,
    onSelectWorkspace: (Workspace) -> Unit,
    onOpenScheduleEditor: (ScheduleEditorTarget) -> Unit,
    onOpenSession: (String) -> Unit,
    e2eeWorkspaceState: app.lody.android.e2ee.E2eeWorkspaceState? = null,
    e2eeRuntimeAvailable: Boolean = true,
    onE2eeUnlockRecovery: () -> Unit = {},
    onE2eePairDevice: (app.lody.android.e2ee.pairing.E2eePairingRole) -> Unit = {},
    onE2eeReplaceCheckpoint: () -> Unit = {},
    onE2eeRetry: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var showFinished by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val notices = rememberCoroutineScope()
    val notice = { text: String -> notices.launch { snackbar.showSnackbar(text) }; Unit }
    val closeSearch = { searching = false; query = "" }

    LaunchedEffect(scheduleList, state.sync) {
        scheduleList?.refresh()
    }
    BackHandler(enabled = searching) { closeSearch() }

    val selectedWorkspace = state.workspaces.firstOrNull { it.id == state.workspaceId }
    val pageColor = colors.bgBase
    val backdrop = rememberLodyBackdrop(pageColor)
    val topBarInsets = WindowInsetsSides.Top + horizontalInsetsSides

    CompositionLocalProvider(LocalLodyBackdrop provides backdrop, LocalLodyGlassPage provides pageColor) {
        Scaffold(
            modifier = modifier.fillMaxSize(),
            containerColor = pageColor,
            contentWindowInsets = WindowInsets.systemBars.only(horizontalInsetsSides + WindowInsetsSides.Bottom),
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                CompositionLocalProvider(LocalLodyBackdrop provides null) {
                    if (searching) {
                        SearchTopBar(
                            query = query,
                            onQueryChange = { query = it },
                            onClose = closeSearch,
                            insetsSides = topBarInsets,
                        )
                    } else {
                        TopAppBar(
                            expandedHeight = LodySize.touchTarget + LodySpacing.sm,
                            windowInsets = WindowInsets.safeDrawing.only(topBarInsets),
                            navigationIcon = {
                                if (sidebarToggle != null) {
                                    Box(Modifier.padding(start = LodySpacing.xs)) {
                                        SidebarToggleButton(sidebarToggle)
                                    }
                                }
                            },
                            title = {
                                Text(
                                    text = stringResource(R.string.home_tab_schedules),
                                    style = LodyTheme.typography.headline,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            actions = {
                                HomeBarActionCapsule(
                                    onOpenMenu = { menuOpen = true },
                                    onSearch = { searching = true },
                                    menu = { ScheduleViewMenu(menuOpen, { menuOpen = false }, showFinished) { showFinished = it } },
                                )
                            },
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = pageColor, scrolledContainerColor = pageColor),
                        )
                    }
                }
            },
        ) { padding ->
            if (selectedWorkspace?.contentMode == WorkspaceContentMode.E2EE && !e2eeRuntimeAvailable) {
                WorkspaceUnavailablePlaceholder(
                    placeholder = state.placeholder,
                    workspace = selectedWorkspace,
                    onRetry = onSelectWorkspace,
                    modifier = Modifier.padding(padding).lodyBackdropSource(backdrop),
                )
            } else if (selectedWorkspace?.contentMode == WorkspaceContentMode.E2EE &&
                e2eeWorkspaceState?.kind != app.lody.android.e2ee.E2eeWorkspaceStateKind.READY
            ) {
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
            } else if (selectedWorkspace?.contentMode != WorkspaceContentMode.PLAINTEXT &&
                selectedWorkspace?.contentMode != WorkspaceContentMode.E2EE
            ) {
                WorkspaceUnavailablePlaceholder(
                    placeholder = state.placeholder,
                    workspace = selectedWorkspace,
                    onRetry = onSelectWorkspace,
                    modifier = Modifier.padding(padding).lodyBackdropSource(backdrop),
                )
            } else {
                Box(Modifier.fillMaxSize().lodyBackdropSource(backdrop)) {
                    SchedulesList(
                        state = scheduleList,
                        query = if (searching) query else "",
                        showFinished = showFinished,
                        onShowFinished = { showFinished = true },
                        padding = padding,
                        onOpen = { onOpenScheduleEditor(ScheduleEditorTarget.Existing(it.scheduleId)) },
                        onNew = { onOpenScheduleEditor(ScheduleEditorTarget.New) },
                        onOpenSession = onOpenSession,
                        onNotice = notice,
                        snapshot = state.snapshot,
                    )
                }
            }
        }
    }
}

/**
 * Regular-width Settings modal host presented inside [RegularModalContainer] (matching iOS
 * `InboxPadBar` opening Settings as a centered sheet over the split layout), reusing the shared
 * [SettingsNavigator] from `SettingsHome.kt`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsModalHost(
    page: SettingsPage,
    onPageChange: (SettingsPage) -> Unit,
    state: ChatListUiState,
    deps: SettingsDependencies,
    scope: RuntimeScope?,
    onSignOut: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LodyTheme.colors
    var blockBackSwipe by remember { mutableStateOf(false) }
    val isSecurePage = page == SettingsPage.RecoveryVault ||
        page == SettingsPage.CreateEncryptedWorkspace ||
        page == SettingsPage.MachineOffers ||
        page == SettingsPage.Security
    val dismissEnabled = !blockBackSwipe

    RegularModalContainer(
        onDismiss = { if (dismissEnabled) onDismiss() },
        maxWidth = 600.dp,
        dismissible = dismissEnabled,
        secure = isSecurePage,
    ) {
        SettingsNavigator(
            page = page,
            onPageChange = onPageChange,
            state = state,
            deps = deps,
            scope = scope,
            onBackBlockedChange = { blockBackSwipe = it },
            modifier = Modifier.fillMaxSize(),
            label = "modal-settings-navigation",
        ) {
            Scaffold(
                containerColor = colors.bgBase,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                topBar = {
                    TopAppBar(
                        windowInsets = WindowInsets(0, 0, 0, 0),
                        title = {
                            Text(
                                stringResource(R.string.home_tab_settings),
                                style = LodyTheme.typography.headline,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        actions = {
                            LodyIconButton(
                                onClick = { if (dismissEnabled) onDismiss() },
                                enabled = dismissEnabled,
                            ) {
                                Icon(
                                    imageVector = LodyIcons.Close,
                                    contentDescription = stringResource(R.string.accessibility_close_panel),
                                    tint = colors.iconPrimary,
                                    modifier = Modifier.size(LodyIconSize.md),
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.bgBase, scrolledContainerColor = colors.bgBase),
                    )
                },
            ) { padding ->
                SettingsHome(
                    state = state,
                    padding = padding,
                    onSignOut = { onDismiss(); onSignOut() },
                    onAgents = { onPageChange(SettingsPage.Agents) },
                    onPreferences = { onPageChange(SettingsPage.Preferences) },
                    onRoles = { onPageChange(SettingsPage.Roles) },
                    onShortcuts = { onPageChange(SettingsPage.Shortcuts) },
                    onGitIntegrations = { onPageChange(SettingsPage.GitIntegrations) },
                    onProjects = { onPageChange(SettingsPage.Projects) },
                    onMembers = { onPageChange(SettingsPage.Members) },
                    onMachines = { onPageChange(SettingsPage.Machines) },
                    onUsage = { onPageChange(SettingsPage.Usage) },
                    onAbout = { onPageChange(SettingsPage.About) },
                    onDiagnostics = { onPageChange(SettingsPage.Diagnostics) },
                    onGeneral = { onPageChange(SettingsPage.General) },
                )
            }
        }
    }
}

// MARK: - Pinned Today secondary split & top-level AdaptiveSplitLayout

/**
 * Secondary split host driven synchronously by [PinnedTodayState] (`Chats | Today | Main` or
 * `Today | Main`), matching iOS `PinnedTodaySplitController.swift`.
 */
@Composable
internal fun PinnedTodaySplitHost(
    state: PinnedTodayState,
    onWidthChange: (Float) -> Unit,
    onWidthCommit: (Float) -> Unit,
    todayContent: @Composable () -> Unit,
    mainContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current

    if (state !is PinnedTodayState.Shown) {
        Box(modifier.fillMaxSize().background(colors.bgBase)) {
            mainContent()
        }
        return
    }

    var dragging by remember { mutableStateOf(false) }
    var dragWidthDp by remember(state.todayWidthDp) { mutableFloatStateOf(state.todayWidthDp) }
    val indicatorAlpha by animateFloatAsState(
        targetValue = if (dragging) 1f else 0f,
        animationSpec = tween(150),
        label = "pinned-today-sash-alpha",
    )
    val resizeLabel = stringResource(R.string.today_action_resize)

    Box(modifier.fillMaxSize().background(colors.bgBase)) {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(state.todayWidthDp.dp).fillMaxHeight()) {
                todayContent()
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(colors.borderSubtle))
            Box(Modifier.weight(1f).fillMaxHeight()) {
                mainContent()
            }
        }
        // Draggable 16 dp resize sash over the seam; double-tap resets to default 360 dp.
        Box(
            modifier = Modifier
                .offset(x = state.todayWidthDp.dp - 8.dp)
                .width(16.dp)
                .fillMaxHeight()
                .padding(top = 48.dp)
                .semantics { contentDescription = resizeLabel }
                .pointerInput(state.minWidthDp, state.maxWidthDp) {
                    detectTapGestures(
                        onDoubleTap = {
                            val reset = PinnedTodayLayout.DEFAULT_WIDTH_DP
                            dragWidthDp = reset
                            onWidthChange(reset)
                            onWidthCommit(reset)
                        },
                    )
                }
                .pointerInput(state.minWidthDp, state.maxWidthDp) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragging = true
                            dragWidthDp = state.todayWidthDp
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                        onDragEnd = {
                            dragging = false
                            onWidthCommit(dragWidthDp)
                        },
                        onDragCancel = {
                            dragging = false
                            onWidthCommit(dragWidthDp)
                        },
                        onHorizontalDrag = { _, dragAmount ->
                            val deltaDp = with(density) { dragAmount.toDp().value }
                            val next = (dragWidthDp + deltaDp).coerceIn(state.minWidthDp, state.maxWidthDp)
                            dragWidthDp = next
                            onWidthChange(next)
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .width(2.dp)
                    .fillMaxHeight()
                    .padding(vertical = LodySpacing.md)
                    .alpha(indicatorAlpha)
                    .clip(CircleShape)
                    .background(colors.accentDefault),
            )
        }
    }
}

/**
 * Top-level regular-width layout container driven directly by [RegularColumnPlan].
 * The sealed plan guarantees at compile time that `sidebar` is never mounted simultaneously
 * both inline and inside an exiting overlay animation (preventing duplicate `SaveableStateProvider`
 * keys).
 */
@Composable
internal fun AdaptiveSplitLayout(
    metrics: LodyWindowMetrics,
    plan: RegularColumnPlan,
    activeInspector: InspectorPanelEntry?,
    onDismissOverlaySidebar: () -> Unit,
    sidebar: @Composable () -> Unit,
    detail: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors

    Box(modifier.fillMaxSize().background(colors.bgBase)) {
        when (plan) {
            is RegularColumnPlan.SidebarAndDetail -> Row(Modifier.fillMaxSize()) {
                Box(Modifier.width(plan.sidebarWidthDp.dp).fillMaxHeight()) {
                    sidebar()
                }
                ColumnDivider(plan.dividerGapDp)
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    detail()
                }
            }
            is RegularColumnPlan.DetailAndInspector -> Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    detail()
                }
                if (plan.dividerGapDp > 1f) Spacer(Modifier.width(plan.dividerGapDp.dp))
                if (activeInspector != null) {
                    InspectorPaneHost(
                        entry = activeInspector,
                        modifier = Modifier.width(plan.inspectorWidthDp.dp).fillMaxHeight(),
                    )
                }
            }
            is RegularColumnPlan.SingleDetail -> Box(Modifier.fillMaxSize()) {
                detail()
            }
        }

        // Overlay sidebar is only composed when `plan.overlaySidebar != null` (i.e. `!plan.inlineSidebar`).
        val overlay = plan.overlaySidebar
        BackHandler(enabled = overlay?.open == true) { onDismissOverlaySidebar() }
        if (overlay != null) {
            val bookPopover = overlay is OverlaySidebar.BookPopover
            AnimatedVisibility(
                visible = overlay.open,
                enter = fadeIn(tween(LodyMotion.menuEnterMillis)),
                exit = fadeOut(tween(LodyMotion.menuExitMillis)),
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = if (bookPopover) 0.18f else 0.32f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismissOverlaySidebar,
                        ),
                )
            }
            when (overlay) {
                is OverlaySidebar.BookPopover -> AnimatedVisibility(
                    visible = overlay.open,
                    enter = fadeIn(tween(LodyMotion.menuEnterMillis)),
                    exit = fadeOut(tween(LodyMotion.menuExitMillis)),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Start))
                        .padding(start = LodySpacing.lg, top = LodySpacing.huge + LodySpacing.xs),
                ) {
                    val shape = RoundedCornerShape(LodyRadius.xl)
                    Surface(
                        modifier = Modifier
                            .width(LodyHomeLayout.PREFERRED_SIDEBAR_DP.dp)
                            .heightIn(max = (metrics.heightDp * 0.80f).coerceAtMost(600f).dp)
                            .clip(shape)
                            .border(1.dp, colors.borderSubtle, shape),
                        shape = shape,
                        color = colors.bgBase,
                        shadowElevation = LodyElevations.lg.y,
                    ) {
                        sidebar()
                    }
                }
                is OverlaySidebar.Drawer -> AnimatedVisibility(
                    visible = overlay.open,
                    enter = slideInHorizontally(tween(LodyMotion.slowMillis, easing = LodyMotion.smoothOut)) { -it },
                    exit = slideOutHorizontally(tween(LodyMotion.menuExitMillis, easing = LodyMotion.softInOut)) { -it },
                    modifier = Modifier.align(Alignment.CenterStart),
                ) {
                    Row(Modifier.fillMaxHeight()) {
                        Surface(
                            modifier = Modifier.width(overlay.widthDp.dp).fillMaxHeight(),
                            color = colors.bgBase,
                            shadowElevation = LodyElevations.lg.y,
                        ) {
                            sidebar()
                        }
                        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.borderSubtle))
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnDivider(gapDp: Float) {
    val colors = LodyTheme.colors
    if (gapDp > 1f) {
        Spacer(Modifier.width(gapDp.dp))
    } else if (gapDp > 0f) {
        Box(Modifier.width(gapDp.dp).fillMaxHeight().background(colors.borderSubtle))
    }
}
