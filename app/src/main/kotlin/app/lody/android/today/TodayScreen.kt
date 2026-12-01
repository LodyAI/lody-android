package app.lody.android.today

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lody.android.R
import app.lody.android.auth.WorkspaceMember
import app.lody.android.create.CreationService
import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyIconButton as IconButton
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyTheme
import app.lody.android.home.ChatListModel
import app.lody.android.home.StatusActions
import app.lody.android.home.StatusTarget
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.CreateRequest
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.StatusTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** A pushed focus level inside Today (single day or zoomed node subtree). */
sealed interface TodayFocusRoute {
    val date: String
    data class Day(override val date: String) : TodayFocusRoute
    data class Node(override val date: String, val rootNodeId: String) : TodayFocusRoute
}

/** External target request (from deep link or "Added to Today · Open"). */
data class TodayExternalTarget(
    val ownerUserId: String? = null,
    val anchorDate: String? = null,
    val token: Long = System.nanoTime(),
)

private data class EditingState(
    val date: String,
    val nodeId: String,
    val caretOffset: Int? = null,
    val toEnd: Boolean = false,
    val isHeroTitle: Boolean = false,
    val nonce: Int = 0,
)

private data class ConvertTaskState(
    val date: String,
    val row: TodayNodeRow,
    val breadcrumb: String,
    val plainPrompt: String,
    val promptWithAncestors: String?,
)

internal data class DragDropPlan(
    val parentId: String?,
    val index: Int,
    val depth: Int,
    val insertYRootPx: Float,
)

private data class ActiveDragState(
    val date: String,
    val row: TodayNodeRow,
    val draggedIds: List<String>,
    val pointerRootX: Float,
    val pointerRootY: Float,
    val plan: DragDropPlan?,
    val crossDayDenied: Boolean = false,
)

/**
 * Computes the insertion target (parentId, childIndex, depth) for dropping [draggedIds] at [pointerY] / [pointerX]
 * within a single day's visible rows. Pure geometry matching iOS TodayOutlineDragController.
 */
internal fun computeDragDropPlan(
    rows: List<TodayNodeRow>,
    rowBoundsRootY: Map<String, Pair<Float, Float>>, // nodeId -> (topY, bottomY)
    draggedIds: Set<String>,
    pointerXdp: Float,
    pointerY: Float,
): DragDropPlan? {
    val remaining = rows.filter { it.id !in draggedIds }
    if (remaining.isEmpty()) return DragDropPlan(null, 0, 0, pointerY)
    // Find insertion gap index among remaining visible rows.
    var insertIdx = remaining.size
    var insertLineY = rowBoundsRootY[remaining.last().id]?.second ?: pointerY
    for (i in remaining.indices) {
        val bounds = rowBoundsRootY[remaining[i].id] ?: continue
        val midY = (bounds.first + bounds.second) * 0.5f
        if (pointerY < midY) {
            insertIdx = i
            insertLineY = bounds.first
            break
        }
    }
    val above = if (insertIdx > 0) remaining[insertIdx - 1] else null
    val below = if (insertIdx < remaining.size) remaining[insertIdx] else null
    val maxDepth = if (above == null) 0 else (above.depth + 1)
    val minDepth = below?.depth ?: 0
    val desiredDepth = TodayIndentMetrics.depthForLeadingXDp(pointerXdp, maxDepth).coerceIn(minDepth.coerceAtMost(maxDepth), maxDepth)

    if (desiredDepth == 0) {
        // Count root-level items before insertIdx.
        val rootIndex = remaining.take(insertIdx).count { it.depth == 0 }
        return DragDropPlan(parentId = null, index = rootIndex, depth = 0, insertYRootPx = insertLineY)
    }

    // Walk backwards from above to find the nearest ancestor at depth = desiredDepth - 1.
    var parentRow: TodayNodeRow? = null
    for (i in (insertIdx - 1) downTo 0) {
        if (remaining[i].depth == desiredDepth - 1) {
            parentRow = remaining[i]
            break
        }
    }
    if (parentRow == null) {
        val rootIndex = remaining.take(insertIdx).count { it.depth == 0 }
        return DragDropPlan(parentId = null, index = rootIndex, depth = 0, insertYRootPx = insertLineY)
    }
    // Count direct children of parentRow appearing before insertIdx.
    val parentIdx = remaining.indexOf(parentRow)
    var childIndex = 0
    for (i in (parentIdx + 1) until insertIdx) {
        if (remaining[i].parentId == parentRow.id) childIndex += 1
    }
    return DragDropPlan(parentId = parentRow.id, index = childIndex, depth = desiredDepth, insertYRootPx = insertLineY)
}

@Composable
fun localizedTodayDateTitle(dateString: String, localToday: String): String {
    if (dateString == localToday) return stringResource(R.string.today_date_today)
    if (dateString == TodayDateHelper.offset(localToday, -1)) return stringResource(R.string.today_date_yesterday)
    if (dateString == TodayDateHelper.offset(localToday, 1)) return stringResource(R.string.today_date_tomorrow)
    return remember(dateString) { TodayDateHelper.formatDisplayDate(dateString) }
}

/**
 * Full Today tab host: owns TodayStore lifecycle for the active scope, Focus navigation stack,
 * edit/selection chrome state, sheets, and Convert to Task overlay.
 */
@Composable
fun TodayTabHost(
    scope: RuntimeScope,
    service: TodayService,
    snapshot: CatalogSnapshot?,
    members: Map<String, WorkspaceMember>,
    creation: CreationService?,
    statusActions: StatusActions?,
    onToggleSessionRead: (sessionId: String, markAsRead: Boolean) -> Unit,
    onOpenSession: (String) -> Unit,
    onSubmitConvertedTask: (CreateRequest) -> Unit,
    externalTarget: TodayExternalTarget?,
    onConsumedExternalTarget: () -> Unit,
    bottomBarPadding: PaddingValues,
    onChromeOccupancyChanged: (hideHomeBottomBar: Boolean) -> Unit,
) {
    val colors = TodayPalette.current()
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val haptics = LocalHapticFeedback.current

    val store = remember(scope, service) {
        TodayStore(
            scope = scope,
            initialOwnerUserId = scope.accountId,
            initialAnchorDate = TodayDateHelper.localToday(),
            service = service,
            coroutineScope = coroutineScope,
        )
    }
    DisposableEffect(store) {
        store.start()
        onDispose { store.dispose() }
    }

    // Midnight / timezone rollover detection.
    DisposableEffect(context, store) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                store.checkDayRollover()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        context.registerReceiver(receiver, filter)
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    val state by store.state.collectAsState()

    // Focus navigation stack: empty = day stream; non-empty = Focus view(s) pushed linearly.
    val focusStack = remember(scope) { mutableStateListOf<TodayFocusRoute>() }
    val currentFocus = focusStack.lastOrNull()

    var editing by remember(scope) { mutableStateOf<EditingState?>(null) }
    val editorController = remember { TodayActiveEditorController() }
    var selectedMentionInEditor by remember { mutableStateOf<TodayMentionRef?>(null) }
    var activeMentionTrigger by remember { mutableStateOf<TodayRichTextCodec.MentionTrigger?>(null) }

    var batchDate by remember(scope) { mutableStateOf<String?>(null) }
    var batchIds by remember(scope) { mutableStateOf<List<String>>(emptyList()) }

    var calendarOpen by remember { mutableStateOf(false) }
    var memberSheetOpen by remember { mutableStateOf(false) }
    var sessionPopoverId by remember { mutableStateOf<String?>(null) }
    var nodeMenuTarget by remember { mutableStateOf<Pair<String, TodayNodeRow>?>(null) }
    var ancestorSheetItems by remember { mutableStateOf<List<Pair<String, String?>>?>(null) }
    var convertTask by remember { mutableStateOf<ConvertTaskState?>(null) }

    // Subtree state for active Focus Node route.
    var activeSubtree by remember { mutableStateOf<TodaySubtreeModel?>(null) }
    val activeFocusRevision = currentFocus?.let { state.pages[it.date]?.revision }
    LaunchedEffect(currentFocus, activeFocusRevision) {
        val focus = currentFocus
        if (focus is TodayFocusRoute.Node) {
            activeSubtree = store.getSubtree(focus.date, focus.rootNodeId)
        } else {
            activeSubtree = null
        }
    }

    fun exitEditing() {
        editing?.let { prev ->
            editorController.flushPendingEditNow()
            store.pinDate(prev.date, false)
        }
        editing = null
        selectedMentionInEditor = null
        activeMentionTrigger = null
        focusManager.clearFocus(force = true)
        keyboard?.hide()
    }

    fun exitBatch() {
        batchDate?.let { store.pinDate(it, false) }
        batchDate = null
        batchIds = emptyList()
    }

    fun exitEditAndBatch() {
        exitEditing()
        exitBatch()
    }

    // Hide Home bottom bar while editing, batch selecting, in Focus view, or Convert to Task.
    val hideBottomBar = editing != null || batchIds.isNotEmpty() || currentFocus != null || convertTask != null
    LaunchedEffect(hideBottomBar) { onChromeOccupancyChanged(hideBottomBar) }
    DisposableEffect(Unit) { onDispose { onChromeOccupancyChanged(false) } }

    // Apply external target (deep link / "Added to Today · Open").
    LaunchedEffect(externalTarget?.token) {
        val target = externalTarget ?: return@LaunchedEffect
        exitEditAndBatch()
        focusStack.clear()
        val targetOwner = target.ownerUserId?.takeIf { it.isNotBlank() } ?: state.ownerUserId
        store.switchOwner(targetOwner, target.anchorDate)
        onConsumedExternalTarget()
    }

    // Apply focus intents emitted by runtime commands (split, merge, insertFirst, undo, redo, insertMention).
    LaunchedEffect(store) {
        store.focusEvents.collect { event ->
            when (val target = event.target) {
                is TodayFocusTarget.Caret -> {
                    exitBatch()
                    store.pinDate(event.date, true)
                    val isHero = (currentFocus as? TodayFocusRoute.Node)?.rootNodeId == target.nodeId
                    editing = EditingState(
                        date = event.date,
                        nodeId = target.nodeId,
                        caretOffset = target.offset,
                        toEnd = target.toEnd,
                        isHeroTitle = isHero,
                        nonce = (editing?.nonce ?: 0) + 1,
                    )
                }
                is TodayFocusTarget.BlockSelect -> {
                    exitEditing()
                    batchDate = event.date
                    batchIds = target.nodeIds
                    store.pinDate(event.date, true)
                }
            }
        }
    }

    // Ordered workspace members (current account first).
    val orderedMembers = remember(members, scope.accountId) {
        members.values.sortedWith(
            compareBy<WorkspaceMember> { it.id != scope.accountId }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name.ifBlank { it.id } },
        )
    }

    val ownerName = remember(members, state.ownerUserId) {
        members[state.ownerUserId]?.name?.ifBlank { null } ?: state.ownerUserId
    }

    val toastCopied = stringResource(R.string.today_toast_copied)
    val toastLinkCopied = stringResource(R.string.today_toast_link_copied)
    val toastConverted = stringResource(R.string.today_toast_converted_to_task)
    val toastOpen = stringResource(R.string.today_toast_open)
    val toastE2eeBlocked = stringResource(R.string.today_e2ee_blocked_toast)
    val toastMissing = stringResource(R.string.today_mention_session_missing)
    val toastCrossDay = stringResource(R.string.today_drag_cross_day_denied)
    val todayTitleStr = stringResource(R.string.today_title)

    fun copyToClipboard(label: String, text: String, toastMessage: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        coroutineScope.launch { snackbar.showSnackbar(toastMessage) }
    }

    fun openConversationChecked(sessionId: String) {
        if (snapshot?.sessions?.any { it.id == sessionId } != true) {
            coroutineScope.launch { snackbar.showSnackbar(toastMissing) }
            return
        }
        exitEditAndBatch()
        onOpenSession(sessionId)
    }

    fun startConvertToTask(date: String, row: TodayNodeRow) {
        if (!state.isPlaintext) {
            coroutineScope.launch { snackbar.showSnackbar(toastE2eeBlocked) }
            return
        }
        exitEditAndBatch()
        coroutineScope.launch {
            val extracted = store.extract(date, listOf(row.id), includeAncestors = true) ?: return@launch
            convertTask = ConvertTaskState(
                date = date,
                row = row,
                breadcrumb = "$todayTitleStr › $date",
                plainPrompt = extracted.markdown,
                promptWithAncestors = extracted.markdownWithAncestors,
            )
        }
    }

    fun toggleBatchNode(date: String, nodeId: String) {
        if (batchDate != date) {
            exitEditing()
            batchDate?.let { store.pinDate(it, false) }
            batchDate = date
            batchIds = listOf(nodeId)
            store.pinDate(date, true)
            return
        }
        val next = if (nodeId in batchIds) batchIds - nodeId else batchIds + nodeId
        if (next.isEmpty()) exitBatch() else batchIds = next
    }

    fun enterBatch(date: String, ids: List<String>) {
        exitEditing()
        batchDate?.let { store.pinDate(it, false) }
        batchDate = date
        batchIds = ids
        store.pinDate(date, true)
    }

    fun isRowOrAncestorSelected(date: String, row: TodayNodeRow): Boolean {
        if (batchDate != date || batchIds.isEmpty()) return false
        if (row.id in batchIds) return true
        val byId = state.pages[date]?.visible?.associateBy { it.id }.orEmpty()
        var pid = row.parentId
        while (pid != null) {
            if (pid in batchIds) return true
            pid = byId[pid]?.parentId
        }
        return false
    }

    fun runCommandAsync(date: String, command: TodayCommandInput) {
        coroutineScope.launch { store.runCommand(date, command) }
    }

    fun handleToolbarAction(action: TodayToolbarAction) {
        val current = editing ?: return
        val within = (currentFocus as? TodayFocusRoute.Node)?.rootNodeId
        val rows = if (currentFocus is TodayFocusRoute.Node) activeSubtree?.visible.orEmpty() else state.pages[current.date]?.visible.orEmpty()
        val row = rows.firstOrNull { it.id == current.nodeId }
            ?: (activeSubtree?.root?.takeIf { it.id == current.nodeId })
        when (action) {
            TodayToolbarAction.OpenSelectedMention -> {
                val m = editorController.selectedMention ?: selectedMentionInEditor
                if (m?.kind == "session") openConversationChecked(m.id)
            }
            TodayToolbarAction.StatusSelectedMention -> {
                val m = editorController.selectedMention ?: selectedMentionInEditor
                if (m?.kind == "session") sessionPopoverId = m.id
            }
            TodayToolbarAction.Indent -> {
                if (current.isHeroTitle) return
                editorController.flushPendingEditNow()
                runCommandAsync(current.date, TodayCommandInput.Indent(listOf(current.nodeId)))
            }
            TodayToolbarAction.Outdent -> {
                if (current.isHeroTitle) return
                editorController.flushPendingEditNow()
                runCommandAsync(current.date, TodayCommandInput.Outdent(listOf(current.nodeId), within = within))
            }
            TodayToolbarAction.CycleTodo -> {
                editorController.flushPendingEditNow()
                runCommandAsync(current.date, TodayCommandInput.CycleTodo(listOf(current.nodeId)))
            }
            TodayToolbarAction.TriggerMention -> editorController.insertAtTrigger()
            TodayToolbarAction.MoveUp -> {
                if (current.isHeroTitle) return
                editorController.flushPendingEditNow()
                runCommandAsync(current.date, TodayCommandInput.MoveUp(listOf(current.nodeId)))
            }
            TodayToolbarAction.MoveDown -> {
                if (current.isHeroTitle) return
                editorController.flushPendingEditNow()
                runCommandAsync(current.date, TodayCommandInput.MoveDown(listOf(current.nodeId)))
            }
            TodayToolbarAction.Newline -> editorController.insertInlineNewline()
            TodayToolbarAction.FocusNode -> {
                if (current.isHeroTitle) return
                exitEditAndBatch()
                focusStack.add(TodayFocusRoute.Node(current.date, current.nodeId))
            }
            TodayToolbarAction.ToggleFold -> {
                if (row == null || !row.hasChildren) return
                runCommandAsync(current.date, TodayCommandInput.SetCollapsed(row.id, !row.collapsed))
            }
            TodayToolbarAction.ConvertToTask -> {
                if (row != null) startConvertToTask(current.date, row)
            }
            TodayToolbarAction.MultiSelect -> {
                if (!current.isHeroTitle) enterBatch(current.date, listOf(current.nodeId))
            }
            TodayToolbarAction.NodeMenu -> {
                editorController.flushPendingEditNow()
                if (row != null) nodeMenuTarget = current.date to row
            }
        }
    }

    fun handleBatchAction(action: TodayBatchAction) {
        val date = batchDate ?: return
        val ids = batchIds
        if (ids.isEmpty()) { exitBatch(); return }
        val within = (currentFocus as? TodayFocusRoute.Node)?.rootNodeId
        when (action) {
            TodayBatchAction.Done -> exitBatch()
            TodayBatchAction.CycleTodo -> runCommandAsync(date, TodayCommandInput.CycleTodo(ids))
            TodayBatchAction.Indent -> runCommandAsync(date, TodayCommandInput.Indent(ids))
            TodayBatchAction.Outdent -> runCommandAsync(date, TodayCommandInput.Outdent(ids, within = within))
            TodayBatchAction.MoveUp -> runCommandAsync(date, TodayCommandInput.MoveUp(ids))
            TodayBatchAction.MoveDown -> runCommandAsync(date, TodayCommandInput.MoveDown(ids))
            TodayBatchAction.ConvertToTask -> {
                if (ids.size != 1) return
                val row = (state.pages[date]?.visible.orEmpty() + listOfNotNull(activeSubtree?.root) + activeSubtree?.visible.orEmpty())
                    .firstOrNull { it.id == ids[0] } ?: return
                startConvertToTask(date, row)
            }
            TodayBatchAction.Copy -> coroutineScope.launch {
                val extracted = store.extract(date, ids) ?: return@launch
                copyToClipboard("today", extracted.markdown, toastCopied)
                exitBatch()
            }
            TodayBatchAction.Delete -> coroutineScope.launch {
                store.runCommand(date, TodayCommandInput.DeleteNodes(ids, within = within))
                exitBatch()
            }
        }
    }

    // Back handler priority: Convert overlay -> Batch selection -> Active editing -> Focus stack pop.
    BackHandler(enabled = convertTask != null || batchIds.isNotEmpty() || editing != null || focusStack.isNotEmpty()) {
        when {
            convertTask != null -> convertTask = null
            batchIds.isNotEmpty() -> exitBatch()
            editing != null -> exitEditing()
            focusStack.isNotEmpty() -> focusStack.removeAt(focusStack.lastIndex)
        }
    }

    // If Convert to Task overlay is open, render full-screen on top.
    val activeConvert = convertTask
    if (activeConvert != null && creation != null) {
        TodayConvertToTaskOverlay(
            breadcrumb = activeConvert.breadcrumb,
            plainPrompt = activeConvert.plainPrompt,
            promptWithAncestors = activeConvert.promptWithAncestors,
            snapshot = snapshot,
            creation = creation,
            runtimeScope = scope,
            colors = colors,
            onSubmit = { req ->
                convertTask = null
                onSubmitConvertedTask(req)
                coroutineScope.launch {
                    store.runCommand(
                        activeConvert.date,
                        TodayCommandInput.ConvertToMention(
                            nodeId = activeConvert.row.id,
                            kind = "session",
                            id = req.sessionId,
                            expectedText = activeConvert.row.text,
                            expectedMentions = activeConvert.row.mentions,
                        ),
                    )
                    val res = snackbar.showSnackbar(
                        message = toastConverted,
                        actionLabel = toastOpen,
                        duration = SnackbarDuration.Short,
                    )
                    if (res == SnackbarResult.ActionPerformed) {
                        openConversationChecked(req.sessionId)
                    }
                }
            },
            onDismiss = { convertTask = null },
        )
        return
    }

    val activeEditingDate = editing?.date ?: currentFocus?.date ?: state.anchorDate
    val activeEditingPage = state.pages[activeEditingDate]

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top App Bar (stream or focus; edit mode swaps trailing items to Undo / Redo / Done).
            TodayTopBar(
                focusRoute = currentFocus,
                parentLabel = if (focusStack.size > 1) {
                    val prev = focusStack[focusStack.lastIndex - 1]
                    if (prev is TodayFocusRoute.Day) localizedTodayDateTitle(prev.date, state.localToday)
                    else todayTitleStr
                } else todayTitleStr,
                isPlaintext = state.isPlaintext,
                isEditing = editing != null,
                canUndo = activeEditingPage?.canUndo == true,
                canRedo = activeEditingPage?.canRedo == true,
                hasMultipleMembers = orderedMembers.size > 1,
                colors = colors,
                onBack = {
                    exitEditAndBatch()
                    if (focusStack.isNotEmpty()) focusStack.removeAt(focusStack.lastIndex)
                },
                onUndo = {
                    editorController.flushPendingEditNow()
                    runCommandAsync(activeEditingDate, TodayCommandInput.Undo)
                },
                onRedo = {
                    editorController.flushPendingEditNow()
                    runCommandAsync(activeEditingDate, TodayCommandInput.Redo)
                },
                onDoneEditing = { exitEditing() },
                onOpenCalendar = { exitEditAndBatch(); calendarOpen = true },
                onViewMember = { exitEditAndBatch(); memberSheetOpen = true },
                onCopyLink = {
                    val dateForLink = currentFocus?.date ?: state.anchorDate
                    copyToClipboard(
                        "today-link",
                        TodayDateHelper.buildLink(scope.workspaceId, state.ownerUserId, dateForLink),
                        toastLinkCopied,
                    )
                },
                onCopyMarkdown = {
                    val dateForCopy = currentFocus?.date ?: state.anchorDate
                    val topIds = state.pages[dateForCopy]?.visible?.filter { it.depth == 0 }?.map { it.id }.orEmpty()
                    if (topIds.isNotEmpty()) {
                        coroutineScope.launch {
                            val extracted = store.extract(dateForCopy, topIds) ?: return@launch
                            copyToClipboard("today-md", extracted.markdown, toastCopied)
                        }
                    }
                },
            )

            // Main content area: E2EE lock, Focus view, or Day stream.
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (!state.isPlaintext) {
                    TodayE2eeLockScreen(colors)
                } else if (currentFocus != null) {
                    TodayFocusContent(
                        focus = currentFocus,
                        state = state,
                        subtree = activeSubtree,
                        editing = editing,
                        batchDate = batchDate,
                        batchIds = batchIds,
                        editorController = editorController,
                        snapshot = snapshot,
                        members = members,
                        colors = colors,
                        onJumpStream = { exitEditAndBatch(); focusStack.clear() },
                        onJumpDay = { d ->
                            exitEditAndBatch()
                            focusStack.clear()
                            focusStack.add(TodayFocusRoute.Day(d))
                        },
                        onJumpNode = { d, id ->
                            exitEditAndBatch()
                            val idx = focusStack.indexOfFirst { it is TodayFocusRoute.Node && it.rootNodeId == id }
                            if (idx >= 0) {
                                while (focusStack.size > idx + 1) focusStack.removeAt(focusStack.lastIndex)
                            } else {
                                focusStack.add(TodayFocusRoute.Node(d, id))
                            }
                        },
                        onOpenAncestors = { items -> ancestorSheetItems = items },
                        onBeginEdit = { date, nodeId, offset, isHero ->
                            exitBatch()
                            store.pinDate(date, true)
                            editing = EditingState(date, nodeId, caretOffset = offset, isHeroTitle = isHero, nonce = (editing?.nonce ?: 0) + 1)
                        },
                        onToggleBatch = ::toggleBatchNode,
                        onTapTreeSlot = { date, row ->
                            if (batchIds.isNotEmpty()) {
                                toggleBatchNode(date, row.id)
                            } else if (row.hasChildren) {
                                runCommandAsync(date, TodayCommandInput.SetCollapsed(row.id, !row.collapsed))
                            } else {
                                exitEditAndBatch()
                                focusStack.add(TodayFocusRoute.Node(date, row.id))
                            }
                        },
                        onTapTodo = { date, row ->
                            if (batchIds.isNotEmpty()) {
                                toggleBatchNode(date, row.id)
                            } else {
                                val next = if (row.todo == TodayTodo.Done) "todo" else "done"
                                runCommandAsync(date, TodayCommandInput.SetTodo(listOf(row.id), next))
                            }
                        },
                        onTapSessionMention = { sessionPopoverId = it },
                        onTapMemberMention = { uid ->
                            exitEditAndBatch()
                            focusStack.clear()
                            store.switchOwner(uid)
                        },
                        onOpenNodeMenu = { date, row -> nodeMenuTarget = date to row },
                        onAddChild = { date, parentId ->
                            exitBatch()
                            runCommandAsync(date, TodayCommandInput.InsertFirst(text = "", parentId = parentId))
                        },
                        onCommitEdit = { date, nodeId, text, mentions, caret ->
                            runCommandAsync(date, TodayCommandInput.EditText(nodeId, text, mentions, caret))
                        },
                        onSplit = { date, nodeId, offset, intoChildren ->
                            runCommandAsync(date, TodayCommandInput.Split(nodeId, offset, intoChildren = intoChildren))
                        },
                        onEnterOnEmpty = { date, nodeId, within ->
                            runCommandAsync(date, TodayCommandInput.EnterOnEmpty(nodeId, within = within))
                        },
                        onMergeWithPrevious = { date, nodeId, within ->
                            runCommandAsync(date, TodayCommandInput.MergeWithPrevious(nodeId, within = within))
                        },
                        onPasteText = { date, nodeId, offset, pasted ->
                            runCommandAsync(date, TodayCommandInput.PasteText(TodayPasteKind.Text, nodeId, offset, pasted))
                        },
                        onSelectedMentionChanged = { selectedMentionInEditor = it },
                        onMentionTriggerChanged = { activeMentionTrigger = it },
                        onBackFromDeleted = {
                            exitEditAndBatch()
                            if (focusStack.isNotEmpty()) focusStack.removeAt(focusStack.lastIndex)
                        },
                    )
                } else {
                    TodayStreamContent(
                        state = state,
                        ownerDisplayName = ownerName,
                        editing = editing,
                        batchDate = batchDate,
                        batchIds = batchIds,
                        isRowOrAncestorSelected = ::isRowOrAncestorSelected,
                        editorController = editorController,
                        snapshot = snapshot,
                        members = members,
                        colors = colors,
                        bottomPadding = if (hideBottomBar) 12.dp else bottomBarPadding.calculateBottomPadding() + 12.dp,
                        onBackToMine = { exitEditAndBatch(); store.switchOwner(scope.accountId) },
                        onBackToToday = { exitEditAndBatch(); store.backToToday() },
                        onVisibleDatesChanged = { store.updateVisibleWindow(it) },
                        onTapDayHeader = { d ->
                            exitEditAndBatch()
                            focusStack.add(TodayFocusRoute.Day(d))
                        },
                        onTapTreeSlot = { date, row ->
                            if (batchIds.isNotEmpty()) {
                                toggleBatchNode(date, row.id)
                            } else if (row.hasChildren) {
                                runCommandAsync(date, TodayCommandInput.SetCollapsed(row.id, !row.collapsed))
                            } else {
                                exitEditAndBatch()
                                focusStack.add(TodayFocusRoute.Node(date, row.id))
                            }
                        },
                        onTapTodo = { date, row ->
                            if (batchIds.isNotEmpty()) {
                                toggleBatchNode(date, row.id)
                            } else {
                                val next = if (row.todo == TodayTodo.Done) "todo" else "done"
                                runCommandAsync(date, TodayCommandInput.SetTodo(listOf(row.id), next))
                            }
                        },
                        onTapProse = { date, row, offset ->
                            if (batchIds.isNotEmpty()) {
                                toggleBatchNode(date, row.id)
                            } else {
                                store.pinDate(date, true)
                                editing = EditingState(date, row.id, caretOffset = offset, nonce = (editing?.nonce ?: 0) + 1)
                            }
                        },
                        onTapSessionMention = { date, rowId, sessionId ->
                            if (batchIds.isNotEmpty()) toggleBatchNode(date, rowId)
                            else sessionPopoverId = sessionId
                        },
                        onTapMemberMention = { userId ->
                            exitEditAndBatch()
                            store.switchOwner(userId)
                        },
                        onTapAppend = { date ->
                            exitBatch()
                            runCommandAsync(date, TodayCommandInput.InsertFirst(text = ""))
                        },
                        onOpenNodeMenu = { date, row ->
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            nodeMenuTarget = date to row
                        },
                        onCommitMove = { date, ids, parentId, index ->
                            runCommandAsync(date, TodayCommandInput.MoveTo(ids, parentId, index))
                        },
                        onCrossDayDenied = {
                            coroutineScope.launch { snackbar.showSnackbar(toastCrossDay) }
                        },
                        onCommitEdit = { date, nodeId, text, mentions, caret ->
                            runCommandAsync(date, TodayCommandInput.EditText(nodeId, text, mentions, caret))
                        },
                        onSplit = { date, nodeId, offset ->
                            runCommandAsync(date, TodayCommandInput.Split(nodeId, offset))
                        },
                        onEnterOnEmpty = { date, nodeId ->
                            runCommandAsync(date, TodayCommandInput.EnterOnEmpty(nodeId))
                        },
                        onMergeWithPrevious = { date, nodeId ->
                            runCommandAsync(date, TodayCommandInput.MergeWithPrevious(nodeId))
                        },
                        onPasteText = { date, nodeId, offset, pasted ->
                            runCommandAsync(date, TodayCommandInput.PasteText(TodayPasteKind.Text, nodeId, offset, pasted))
                        },
                        onSelectedMentionChanged = { selectedMentionInEditor = it },
                        onMentionTriggerChanged = { activeMentionTrigger = it },
                    )
                }

                // Snackbar host above bottom bars.
                SnackbarHost(
                    hostState = snackbar,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = if (hideBottomBar) 12.dp else bottomBarPadding.calculateBottomPadding() + 12.dp),
                )
            }

            // Docked bottom overlays: Mention bar + Keyboard toolbar (edit mode) OR Batch bar (multi-select).
            if (editing != null) {
                Column(modifier = Modifier.fillMaxWidth().imePadding()) {
                    activeMentionTrigger?.let { trigger ->
                        TodayMentionBar(
                            query = trigger.query,
                            members = orderedMembers,
                            snapshot = snapshot,
                            accountUserId = scope.accountId,
                            colors = colors,
                            onSelect = { kind, id ->
                                val target = editing ?: return@TodayMentionBar
                                activeMentionTrigger = null
                                editorController.flushPendingEditNow()
                                runCommandAsync(
                                    target.date,
                                    TodayCommandInput.InsertMention(
                                        nodeId = target.nodeId,
                                        offset = trigger.startOffset,
                                        deleteCount = trigger.length,
                                        kind = kind,
                                        id = id,
                                    ),
                                )
                            },
                        )
                    }
                    val editRow = editing?.let { ed ->
                        (state.pages[ed.date]?.visible.orEmpty() + activeSubtree?.visible.orEmpty())
                            .firstOrNull { it.id == ed.nodeId }
                    }
                    TodayKeyboardToolbar(
                        selectedSessionMention = selectedMentionInEditor?.kind == "session",
                        canFold = editRow?.hasChildren == true && editing?.isHeroTitle != true,
                        canFocus = editing?.isHeroTitle != true,
                        colors = colors,
                        onAction = ::handleToolbarAction,
                    )
                }
            } else if (batchIds.isNotEmpty()) {
                TodayBatchBar(
                    selectedCount = batchIds.size,
                    colors = colors,
                    onAction = ::handleBatchAction,
                )
            }
        }
    }

    // Sheets
    if (calendarOpen) {
        TodayCalendarSheet(
            selectedDate = state.anchorDate,
            localToday = state.localToday,
            registeredDates = state.registeredDates,
            colors = colors,
            onSelect = { picked ->
                calendarOpen = false
                store.jumpToDate(picked)
            },
            onDismiss = { calendarOpen = false },
        )
    }

    if (memberSheetOpen) {
        TodayMemberSheet(
            members = orderedMembers,
            selectedUserId = state.ownerUserId,
            accountUserId = scope.accountId,
            colors = colors,
            onSelect = { nextOwner ->
                memberSheetOpen = false
                store.switchOwner(nextOwner)
            },
            onDismiss = { memberSheetOpen = false },
        )
    }

    sessionPopoverId?.let { sid ->
        val resolved = TodaySessionStatusResolver.resolve(sid, snapshot, toastMissing)
        TodaySessionSheet(
            resolved = resolved,
            canManageStatus = statusActions != null,
            colors = colors,
            onToggleRead = { onToggleSessionRead(sid, resolved.isUnread) },
            onLater = {
                val tier = resolved.statusRow?.tier
                val tree = snapshot?.let { ChatListModel.openedTree(it, sid) }.orEmpty()
                statusActions?.later(StatusTarget(sid, tier, tree.map { it.id }))
            },
            onSettleOrFocus = {
                val tier = resolved.statusRow?.tier
                val tree = snapshot?.let { ChatListModel.openedTree(it, sid) }.orEmpty()
                val target = StatusTarget(sid, tier, tree.map { it.id })
                if (tier == StatusTier.Settled) statusActions?.focus(target)
                else statusActions?.settle(target)
            },
            onOpenConversation = { openConversationChecked(sid) },
            onCopyLink = {
                copyToClipboard("session-link", TodayDateHelper.buildSessionLink(scope.workspaceId, sid), toastLinkCopied)
            },
            onDismiss = { sessionPopoverId = null },
        )
    }

    nodeMenuTarget?.let { (date, row) ->
        TodayNodeMenuSheet(
            colors = colors,
            onAction = { action ->
                val within = (currentFocus as? TodayFocusRoute.Node)?.rootNodeId
                when (action) {
                    TodayNodeMenuAction.Focus -> {
                        exitEditAndBatch()
                        focusStack.add(TodayFocusRoute.Node(date, row.id))
                    }
                    TodayNodeMenuAction.CycleTodo -> runCommandAsync(date, TodayCommandInput.CycleTodo(listOf(row.id)))
                    TodayNodeMenuAction.ConvertToTask -> startConvertToTask(date, row)
                    TodayNodeMenuAction.Select -> enterBatch(date, listOf(row.id))
                    TodayNodeMenuAction.Copy -> coroutineScope.launch {
                        val extracted = store.extract(date, listOf(row.id)) ?: return@launch
                        copyToClipboard("today", extracted.markdown, toastCopied)
                    }
                    TodayNodeMenuAction.Delete -> runCommandAsync(date, TodayCommandInput.DeleteNodes(listOf(row.id), within = within))
                }
            },
            onDismiss = { nodeMenuTarget = null },
        )
    }

    ancestorSheetItems?.let { items ->
        val focusDate = currentFocus?.date ?: state.anchorDate
        TodayAncestorSheet(
            items = items,
            colors = colors,
            onSelect = { idx ->
                val targetNodeId = items.getOrNull(idx)?.second
                exitEditAndBatch()
                if (idx == 0) {
                    focusStack.clear()
                } else if (targetNodeId == null) {
                    focusStack.clear()
                    focusStack.add(TodayFocusRoute.Day(focusDate))
                } else {
                    focusStack.clear()
                    focusStack.add(TodayFocusRoute.Day(focusDate))
                    focusStack.add(TodayFocusRoute.Node(focusDate, targetNodeId))
                }
            },
            onDismiss = { ancestorSheetItems = null },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TodayTopBar(
    focusRoute: TodayFocusRoute?,
    parentLabel: String,
    isPlaintext: Boolean,
    isEditing: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    hasMultipleMembers: Boolean,
    colors: TodayColors,
    onBack: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onDoneEditing: () -> Unit,
    onOpenCalendar: () -> Unit,
    onViewMember: () -> Unit,
    onCopyLink: () -> Unit,
    onCopyMarkdown: () -> Unit,
) {
    var moreOpen by remember { mutableStateOf(false) }
    TopAppBar(
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        navigationIcon = {
            if (focusRoute != null) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onBack)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(LodyIcons.Back, contentDescription = stringResource(R.string.chat_back), tint = colors.accent, modifier = Modifier.size(22.dp))
                    Text(parentLabel, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = colors.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        },
        title = {
            if (focusRoute == null) {
                Text(
                    stringResource(R.string.today_title),
                    style = LodyTheme.typography.headline,
                    color = colors.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        actions = {
            if (!isPlaintext) return@TopAppBar
            if (isEditing) {
                IconButton(onClick = onUndo, enabled = canUndo) {
                    Icon(
                        LodyIcons.Undo,
                        contentDescription = stringResource(R.string.today_action_undo),
                        tint = if (canUndo) colors.label else colors.tertiaryLabel,
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(onClick = onRedo, enabled = canRedo) {
                    Icon(
                        LodyIcons.Redo,
                        contentDescription = stringResource(R.string.today_action_redo),
                        tint = if (canRedo) colors.label else colors.tertiaryLabel,
                        modifier = Modifier.size(20.dp),
                    )
                }
                TextButton(onClick = onDoneEditing) {
                    Text(
                        stringResource(R.string.today_done),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.accent,
                    )
                }
            } else {
                if (focusRoute == null) {
                    IconButton(onClick = onOpenCalendar) {
                        Icon(
                            LodyIcons.CalendarDays,
                            contentDescription = stringResource(R.string.today_calendar_title),
                            tint = colors.label,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
                Box {
                    IconButton(onClick = { moreOpen = true }) {
                        Icon(
                            LodyIcons.More,
                            contentDescription = stringResource(R.string.bar_more),
                            tint = colors.label,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                    DropdownMenu(expanded = moreOpen, onDismissRequest = { moreOpen = false }) {
                        if (focusRoute == null && hasMultipleMembers) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.today_menu_view_member)) },
                                leadingIcon = { Icon(LodyIcons.Users, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                onClick = { moreOpen = false; onViewMember() },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.today_action_copy_link)) },
                            leadingIcon = { Icon(LodyIcons.Link, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            onClick = { moreOpen = false; onCopyLink() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.today_action_copy_markdown)) },
                            leadingIcon = { Icon(LodyIcons.Copy, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            onClick = { moreOpen = false; onCopyMarkdown() },
                        )
                    }
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = colors.background,
            scrolledContainerColor = colors.background,
        ),
    )
}

@Composable
fun TodayE2eeLockScreen(colors: TodayColors = TodayPalette.current()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(LodyIcons.Lock, contentDescription = null, tint = colors.secondaryLabel, modifier = Modifier.size(40.dp))
        Spacer(Modifier.height(14.dp))
        Text(
            stringResource(R.string.today_e2ee_title),
            style = LodyTheme.typography.headline,
            color = colors.label,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.today_e2ee_message),
            style = LodyTheme.typography.body,
            color = colors.secondaryLabel,
            textAlign = TextAlign.Center,
        )
    }
}

private sealed interface StreamListItem {
    val key: String
    val date: String
    data class DayHeader(override val date: String) : StreamListItem { override val key = "hdr:$date" }
    data class RowItem(override val date: String, val row: TodayNodeRow) : StreamListItem { override val key = "row:$date:${row.id}" }
    data class AppendArea(override val date: String, val isEmpty: Boolean) : StreamListItem { override val key = "add:$date" }
}

@Composable
private fun TodayStreamContent(
    state: TodayStoreState,
    ownerDisplayName: String,
    editing: EditingState?,
    batchDate: String?,
    batchIds: List<String>,
    isRowOrAncestorSelected: (String, TodayNodeRow) -> Boolean,
    editorController: TodayActiveEditorController,
    snapshot: CatalogSnapshot?,
    members: Map<String, WorkspaceMember>,
    colors: TodayColors,
    bottomPadding: androidx.compose.ui.unit.Dp,
    onBackToMine: () -> Unit,
    onBackToToday: () -> Unit,
    onVisibleDatesChanged: (Set<String>) -> Unit,
    onTapDayHeader: (String) -> Unit,
    onTapTreeSlot: (String, TodayNodeRow) -> Unit,
    onTapTodo: (String, TodayNodeRow) -> Unit,
    onTapProse: (String, TodayNodeRow, Int) -> Unit,
    onTapSessionMention: (String, String, String) -> Unit,
    onTapMemberMention: (String) -> Unit,
    onTapAppend: (String) -> Unit,
    onOpenNodeMenu: (String, TodayNodeRow) -> Unit,
    onCommitMove: (String, List<String>, String?, Int) -> Unit,
    onCrossDayDenied: () -> Unit,
    onCommitEdit: (String, String, String, List<TodayMentionRef>, Int) -> Unit,
    onSplit: (String, String, Int) -> Unit,
    onEnterOnEmpty: (String, String) -> Unit,
    onMergeWithPrevious: (String, String) -> Unit,
    onPasteText: (String, String, Int, String) -> Unit,
    onSelectedMentionChanged: (TodayMentionRef?) -> Unit,
    onMentionTriggerChanged: (TodayRichTextCodec.MentionTrigger?) -> Unit,
) {
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()

    val flatItems = remember(state.streamDates, state.pages, state.anchorDate) {
        buildList {
            for (date in state.streamDates) {
                add(StreamListItem.DayHeader(date))
                val rows = state.pages[date]?.visible.orEmpty()
                rows.forEach { add(StreamListItem.RowItem(date, it)) }
                if (date == state.anchorDate) {
                    add(StreamListItem.AppendArea(date, rows.isEmpty()))
                }
            }
        }
    }

    // Track visible dates for lazy load / distant page eviction.
    LaunchedEffect(listState, flatItems) {
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                flatItems.getOrNull(info.index)?.date
            }.toSet()
        }.collect { dates ->
            if (dates.isNotEmpty()) onVisibleDatesChanged(dates)
        }
    }

    // Track screen-root Y bounds per row & per date section for browse-mode same-day drag reorder.
    val rowBoundsRootY = remember { HashMap<String, Pair<Float, Float>>() }
    val dateBoundsRootY = remember { HashMap<String, Pair<Float, Float>>() }
    var containerRootTopY by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var activeDrag by remember { mutableStateOf<ActiveDragState?>(null) }
    var lastHapticDepth by remember { mutableIntStateOf(-1) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords -> containerRootTopY = coords.positionInRoot().y },
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Other-member banner
            if (state.isViewingOtherMember) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .background(colors.memberBannerFill)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(R.string.today_member_viewing_banner, ownerDisplayName),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.accent)
                            .clickable(role = Role.Button, onClick = onBackToMine)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            stringResource(R.string.today_member_back_to_mine),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onAccent,
                        )
                    }
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = bottomPadding + 72.dp),
            ) {
                items(flatItems, key = { it.key }) { item ->
                    when (item) {
                        is StreamListItem.DayHeader -> {
                            val syncState = state.pages[item.date]?.syncState ?: TodaySyncStatus.Idle
                            TodayDayHeader(
                                date = item.date,
                                localToday = state.localToday,
                                syncState = syncState,
                                colors = colors,
                                modifier = Modifier.onGloballyPositioned { coords ->
                                    val top = coords.positionInRoot().y
                                    val bottom = top + coords.size.height
                                    val prev = dateBoundsRootY[item.date]
                                    dateBoundsRootY[item.date] = if (prev == null) top to bottom else minOf(prev.first, top) to maxOf(prev.second, bottom)
                                },
                                onClick = { onTapDayHeader(item.date) },
                            )
                        }
                        is StreamListItem.RowItem -> {
                            val row = item.row
                            val isEditingRow = editing?.date == item.date && editing.nodeId == row.id && !editing.isHeroTitle
                            val isSelected = isRowOrAncestorSelected(item.date, row)
                            val highlightDepth = activeDrag?.takeIf { it.date == item.date && !it.crossDayDenied }?.plan?.depth
                            val dragModifier = if (editing == null) {
                                Modifier.pointerInput(item.date, row.id, batchIds) {
                                    var moved = false
                                    var originRootX = 0f
                                    var originRootY = 0f
                                    var currentRootX = 0f
                                    var currentRootY = 0f
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { localOffset ->
                                            moved = false
                                            val bounds = rowBoundsRootY["${item.date}:${row.id}"]
                                            originRootX = localOffset.x
                                            originRootY = (bounds?.first ?: containerRootTopY) + localOffset.y
                                            currentRootX = originRootX
                                            currentRootY = originRootY
                                            lastHapticDepth = row.depth
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            val draggedIds = if (batchDate == item.date && row.id in batchIds) batchIds else listOf(row.id)
                                            activeDrag = ActiveDragState(item.date, row, draggedIds, currentRootX, currentRootY, null)
                                        },
                                        onDrag = { change, dragAmount ->
                                            change.consume()
                                            currentRootX += dragAmount.x
                                            currentRootY += dragAmount.y
                                            val distSq = (currentRootX - originRootX) * (currentRootX - originRootX) +
                                                (currentRootY - originRootY) * (currentRootY - originRootY)
                                            if (!moved && distSq > with(density) { 10.dp.toPx() * 10.dp.toPx() }) {
                                                moved = true
                                            }
                                            if (moved) {
                                                val dayRows = state.pages[item.date]?.visible.orEmpty()
                                                val dayRowBounds = dayRows.mapNotNull { r ->
                                                    rowBoundsRootY["${item.date}:${r.id}"]?.let { r.id to it }
                                                }.toMap()
                                                val minDayY = dayRowBounds.values.minOfOrNull { it.first } ?: Float.MIN_VALUE
                                                val maxDayY = dayRowBounds.values.maxOfOrNull { it.second } ?: Float.MAX_VALUE
                                                val crossDay = currentRootY < minDayY - 48f || currentRootY > maxDayY + 64f
                                                val plan = if (crossDay) null else computeDragDropPlan(
                                                    rows = dayRows,
                                                    rowBoundsRootY = dayRowBounds,
                                                    draggedIds = (activeDrag?.draggedIds ?: listOf(row.id)).toSet(),
                                                    pointerXdp = with(density) { currentRootX.toDp().value },
                                                    pointerY = currentRootY,
                                                )
                                                if (plan != null && plan.depth != lastHapticDepth) {
                                                    lastHapticDepth = plan.depth
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                }
                                                activeDrag = activeDrag?.copy(
                                                    pointerRootX = currentRootX,
                                                    pointerRootY = currentRootY,
                                                    plan = plan,
                                                    crossDayDenied = crossDay,
                                                )
                                            }
                                        },
                                        onDragEnd = {
                                            val finished = activeDrag
                                            activeDrag = null
                                            if (!moved) {
                                                onOpenNodeMenu(item.date, row)
                                            } else if (finished != null) {
                                                if (finished.crossDayDenied) {
                                                    onCrossDayDenied()
                                                } else if (finished.plan != null) {
                                                    onCommitMove(finished.date, finished.draggedIds, finished.plan.parentId, finished.plan.index)
                                                }
                                            }
                                        },
                                        onDragCancel = { activeDrag = null },
                                    )
                                }
                            } else Modifier

                            TodayOutlineRow(
                                row = row,
                                isEditing = isEditingRow,
                                isBlockSelected = isSelected,
                                isMultiSelecting = batchIds.isNotEmpty(),
                                highlightedGuideDepth = highlightDepth,
                                editorController = editorController,
                                initialCaretOffset = if (isEditingRow) editing?.caretOffset else null,
                                caretToEnd = if (isEditingRow) editing?.toEnd == true else false,
                                snapshot = snapshot,
                                members = members,
                                colors = colors,
                                modifier = Modifier
                                    .onGloballyPositioned { coords ->
                                        val top = coords.positionInRoot().y
                                        rowBoundsRootY["${item.date}:${row.id}"] = top to (top + coords.size.height)
                                    }
                                    .then(dragModifier)
                                    .alpha(if (activeDrag?.row?.id == row.id && activeDrag?.plan != null) 0.35f else 1f),
                                onTapTreeSlot = { onTapTreeSlot(item.date, row) },
                                onTapTodo = { onTapTodo(item.date, row) },
                                onTapProse = { offset -> onTapProse(item.date, row, offset) },
                                onTapSessionMention = { sid -> onTapSessionMention(item.date, row.id, sid) },
                                onTapMemberMention = onTapMemberMention,
                                onLongPress = null, // Handled by unified long-press/drag detector above.
                                onCommitEdit = { text, mentions, caret -> onCommitEdit(item.date, row.id, text, mentions, caret) },
                                onSplit = { offset -> onSplit(item.date, row.id, offset) },
                                onEnterOnEmpty = { onEnterOnEmpty(item.date, row.id) },
                                onMergeWithPrevious = { onMergeWithPrevious(item.date, row.id) },
                                onPasteText = { offset, pasted -> onPasteText(item.date, row.id, offset, pasted) },
                                onSelectedMentionChanged = onSelectedMentionChanged,
                                onMentionTriggerChanged = onMentionTriggerChanged,
                            )
                        }
                        is StreamListItem.AppendArea -> {
                            val placeholder = stringResource(
                                if (item.isEmpty) R.string.today_placeholder_add_note else R.string.today_placeholder_append_note,
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable { onTapAppend(item.date) }
                                    .padding(horizontal = 36.dp, vertical = 12.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(placeholder, style = LodyTheme.typography.body, color = colors.tertiaryLabel)
                            }
                        }
                    }
                }
            }
        }

        // Drag insertion line + floating compact card overlay
        activeDrag?.let { drag ->
            drag.plan?.let { plan ->
                val lineLocalY = (plan.insertYRootPx - containerRootTopY).coerceAtLeast(0f)
                val lineStartPx = with(density) { TodayIndentMetrics.rowOriginXDp(plan.depth).dp.toPx() }
                Canvas(Modifier.fillMaxSize()) {
                    drawLine(
                        color = colors.accent,
                        start = Offset(lineStartPx, lineLocalY),
                        end = Offset(size.width - 16.dp.toPx(), lineLocalY),
                        strokeWidth = 2.dp.toPx(),
                    )
                    drawCircle(
                        color = colors.accent,
                        radius = 4.dp.toPx(),
                        center = Offset(lineStartPx, lineLocalY),
                    )
                }
            }
            if (drag.plan != null || drag.crossDayDenied) {
                val cardY = (drag.pointerRootY - containerRootTopY - with(density) { 44.dp.toPx() }).roundToInt()
                Row(
                    modifier = Modifier
                        .offset { IntOffset(with(density) { 24.dp.toPx() }.roundToInt(), cardY) }
                        .shadow(8.dp, RoundedCornerShape(12.dp))
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (drag.crossDayDenied) colors.dangerFill else colors.elevatedSurface)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        if (drag.crossDayDenied) stringResource(R.string.today_drag_cross_day_denied)
                        else drag.row.text.replace(TodayRichTextCodec.MENTION_CHAR, '•').ifBlank { stringResource(R.string.today_node_untitled) },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (drag.crossDayDenied) colors.danger else colors.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!drag.crossDayDenied && drag.row.descendantCount > 0) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colors.accent.copy(alpha = 0.16f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                "+${drag.row.descendantCount}",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.accent,
                            )
                        }
                    }
                }
            }
        }

        // Floating "Back to Today" pill when anchored away from today
        AnimatedVisibility(
            visible = !state.isAnchoredAtToday && editing == null && batchIds.isEmpty(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = bottomPadding + 12.dp),
        ) {
            Row(
                modifier = Modifier
                    .shadow(6.dp, CircleShape)
                    .clip(CircleShape)
                    .background(colors.accent)
                    .clickable(role = Role.Button) {
                        onBackToToday()
                        coroutineScope.launch { listState.animateScrollToItem(0) }
                    }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(LodyIcons.Undo, contentDescription = null, tint = colors.onAccent, modifier = Modifier.size(15.dp))
                Text(
                    stringResource(R.string.today_action_back_to_today),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onAccent,
                )
            }
        }
    }
}

@Composable
private fun TodayDayHeader(
    date: String,
    localToday: String,
    syncState: TodaySyncStatus,
    colors: TodayColors,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val title = localizedTodayDateTitle(date, localToday)
    val subtitle = remember(date) { TodayDateHelper.formatDisplaySubtitle(date) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { heading() }
            .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                title,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = colors.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (syncState == TodaySyncStatus.Syncing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 1.5.dp,
                    color = colors.tertiaryLabel,
                )
            } else if (syncState == TodaySyncStatus.Offline) {
                Box(Modifier.size(7.dp).background(colors.tertiaryLabel, CircleShape))
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            subtitle,
            fontSize = 12.sp,
            color = colors.tertiaryLabel,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TodayFocusContent(
    focus: TodayFocusRoute,
    state: TodayStoreState,
    subtree: TodaySubtreeModel?,
    editing: EditingState?,
    batchDate: String?,
    batchIds: List<String>,
    editorController: TodayActiveEditorController,
    snapshot: CatalogSnapshot?,
    members: Map<String, WorkspaceMember>,
    colors: TodayColors,
    onJumpStream: () -> Unit,
    onJumpDay: (String) -> Unit,
    onJumpNode: (String, String) -> Unit,
    onOpenAncestors: (List<Pair<String, String?>>) -> Unit,
    onBeginEdit: (String, String, Int, Boolean) -> Unit,
    onToggleBatch: (String, String) -> Unit,
    onTapTreeSlot: (String, TodayNodeRow) -> Unit,
    onTapTodo: (String, TodayNodeRow) -> Unit,
    onTapSessionMention: (String) -> Unit,
    onTapMemberMention: (String) -> Unit,
    onOpenNodeMenu: (String, TodayNodeRow) -> Unit,
    onAddChild: (String, String?) -> Unit,
    onCommitEdit: (String, String, String, List<TodayMentionRef>, Int) -> Unit,
    onSplit: (String, String, Int, Boolean) -> Unit,
    onEnterOnEmpty: (String, String, String?) -> Unit,
    onMergeWithPrevious: (String, String, String?) -> Unit,
    onPasteText: (String, String, Int, String) -> Unit,
    onSelectedMentionChanged: (TodayMentionRef?) -> Unit,
    onMentionTriggerChanged: (TodayRichTextCodec.MentionTrigger?) -> Unit,
    onBackFromDeleted: () -> Unit,
) {
    val todayLabel = stringResource(R.string.today_title)
    val untitled = stringResource(R.string.today_node_untitled)

    // Handle deleted focused node gracefully.
    if (focus is TodayFocusRoute.Node && subtree != null && !subtree.exists) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(stringResource(R.string.today_focus_deleted), style = LodyTheme.typography.headline, color = colors.label, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = onBackFromDeleted) {
                Text(stringResource(R.string.chat_back), color = colors.accent, fontWeight = FontWeight.SemiBold)
            }
        }
        return
    }

    val rows = when (focus) {
        is TodayFocusRoute.Day -> state.pages[focus.date]?.visible.orEmpty()
        is TodayFocusRoute.Node -> subtree?.visible.orEmpty()
    }
    val withinRootId = (focus as? TodayFocusRoute.Node)?.rootNodeId

    // Build breadcrumb list: Today › date › ancestors...
    val fullBreadcrumbs: List<Pair<String, String?>> = buildList {
        add(todayLabel to null)
        add(focus.date to null)
        if (focus is TodayFocusRoute.Node) {
            subtree?.breadcrumbs.orEmpty().forEach { crumb ->
                val text = crumb.text.replace(TodayRichTextCodec.MENTION_CHAR, '•').trim().ifEmpty { untitled }
                add(text to crumb.id)
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 96.dp),
    ) {
        // Scrollable breadcrumb strip inside canvas
        item(key = "breadcrumbs") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val collapsed = fullBreadcrumbs.size > 5
                val shown = if (collapsed) {
                    listOf(fullBreadcrumbs[0], fullBreadcrumbs[1], "…" to "__ellipsis__") + fullBreadcrumbs.takeLast(2)
                } else fullBreadcrumbs

                shown.forEachIndexed { idx, (label, id) ->
                    if (idx > 0) {
                        Text("›", fontSize = 13.sp, color = colors.tertiaryLabel)
                    }
                    val isLast = idx == shown.lastIndex
                    Text(
                        label,
                        fontSize = 13.sp,
                        fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isLast) colors.label else colors.secondaryLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = !isLast) {
                                when {
                                    idx == 0 -> onJumpStream()
                                    idx == 1 -> onJumpDay(focus.date)
                                    id == "__ellipsis__" -> onOpenAncestors(fullBreadcrumbs)
                                    id != null -> onJumpNode(focus.date, id)
                                }
                            }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
        }

        // Hero title (date title for Day focus, or editable node title without bullet for Node focus)
        item(key = "hero") {
            when (focus) {
                is TodayFocusRoute.Day -> {
                    TodayDayHeader(
                        date = focus.date,
                        localToday = state.localToday,
                        syncState = state.pages[focus.date]?.syncState ?: TodaySyncStatus.Idle,
                        colors = colors,
                        onClick = {},
                    )
                }
                is TodayFocusRoute.Node -> {
                    val root = subtree?.root
                    if (root != null) {
                        val isEditingHero = editing?.date == focus.date && editing.nodeId == root.id && editing.isHeroTitle
                        val heroStyle = LodyTheme.typography.headline.copy(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
                        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                            if (isEditingHero) {
                                TodayActiveEditor(
                                    row = root,
                                    initialCaretOffset = editing?.caretOffset,
                                    toEnd = editing?.toEnd == true,
                                    controller = editorController,
                                    snapshot = snapshot,
                                    members = members,
                                    colors = colors,
                                    textStyle = heroStyle,
                                    onCommitEdit = { text, mentions, caret -> onCommitEdit(focus.date, root.id, text, mentions, caret) },
                                    onSplit = { offset -> onSplit(focus.date, root.id, offset, true) },
                                    onEnterOnEmpty = { onAddChild(focus.date, root.id) },
                                    onMergeWithPrevious = {}, // Hero root never merges outside subtree
                                    onPasteText = { offset, pasted -> onPasteText(focus.date, root.id, offset, pasted) },
                                    onSelectedMentionChanged = onSelectedMentionChanged,
                                    onMentionTriggerChanged = onMentionTriggerChanged,
                                )
                            } else {
                                TodayBrowseRichText(
                                    text = root.text.ifEmpty { untitled },
                                    mentions = root.mentions,
                                    isDone = root.todo == TodayTodo.Done,
                                    snapshot = snapshot,
                                    members = members,
                                    colors = colors,
                                    textStyle = heroStyle,
                                    modifier = Modifier.fillMaxWidth(),
                                    onTapProse = { offset -> onBeginEdit(focus.date, root.id, if (root.text.isEmpty()) 0 else offset, true) },
                                    onTapSessionMention = onTapSessionMention,
                                    onTapMemberMention = onTapMemberMention,
                                )
                            }
                        }
                    }
                }
            }
            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp), thickness = 0.5.dp, color = colors.separator)
        }

        // Subtree rows
        items(rows, key = { it.id }) { row ->
            val isEditingRow = editing?.date == focus.date && editing.nodeId == row.id && !editing.isHeroTitle
            val isSelected = batchDate == focus.date && row.id in batchIds
            TodayOutlineRow(
                row = row,
                isEditing = isEditingRow,
                isBlockSelected = isSelected,
                isMultiSelecting = batchIds.isNotEmpty(),
                highlightedGuideDepth = null,
                editorController = editorController,
                initialCaretOffset = if (isEditingRow) editing?.caretOffset else null,
                caretToEnd = if (isEditingRow) editing?.toEnd == true else false,
                snapshot = snapshot,
                members = members,
                colors = colors,
                onTapTreeSlot = { onTapTreeSlot(focus.date, row) },
                onTapTodo = { onTapTodo(focus.date, row) },
                onTapProse = { offset ->
                    if (batchIds.isNotEmpty()) onToggleBatch(focus.date, row.id)
                    else onBeginEdit(focus.date, row.id, offset, false)
                },
                onTapSessionMention = { sid ->
                    if (batchIds.isNotEmpty()) onToggleBatch(focus.date, row.id)
                    else onTapSessionMention(sid)
                },
                onTapMemberMention = onTapMemberMention,
                onLongPress = { onOpenNodeMenu(focus.date, row) },
                onCommitEdit = { text, mentions, caret -> onCommitEdit(focus.date, row.id, text, mentions, caret) },
                onSplit = { offset -> onSplit(focus.date, row.id, offset, false) },
                onEnterOnEmpty = { onEnterOnEmpty(focus.date, row.id, withinRootId) },
                onMergeWithPrevious = { onMergeWithPrevious(focus.date, row.id, withinRootId) },
                onPasteText = { offset, pasted -> onPasteText(focus.date, row.id, offset, pasted) },
                onSelectedMentionChanged = onSelectedMentionChanged,
                onMentionTriggerChanged = onMentionTriggerChanged,
            )
        }

        // Add child / append surface
        item(key = "add-child") {
            val label = stringResource(
                if (focus is TodayFocusRoute.Node) R.string.today_placeholder_add_child else R.string.today_placeholder_append_note,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clickable { onAddChild(focus.date, withinRootId) }
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(LodyIcons.Plus, contentDescription = null, tint = colors.tertiaryLabel, modifier = Modifier.size(16.dp))
                Text(label, style = LodyTheme.typography.body, color = colors.tertiaryLabel)
            }
        }
    }
}
