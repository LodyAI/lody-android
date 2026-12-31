package app.lody.android.chat

import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.drawInlinePillRanges
import app.lody.android.designsystem.LodyDropdownMenuItem as DropdownMenuItem
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import app.lody.android.designsystem.LodyWorkingGrid
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lody.android.R
import app.lody.android.chat.genui.GenuiBlock
import app.lody.android.chat.genui.GenuiHtmlBlock
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodySize
import app.lody.android.home.AgentLogo
import app.lody.android.home.AgentLogoDrawables
import app.lody.android.home.Avatar
import app.lody.android.runtime.MessageAuthor
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import app.lody.android.runtime.TurnItem
import app.lody.android.runtime.StepDetail
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import com.mikepenz.markdown.compose.MarkdownSuccess
import com.mikepenz.markdown.model.ReferenceLinkHandlerImpl
import com.mikepenz.markdown.model.State as MarkdownRenderState
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyMenuIcon
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTextButton
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyTactilePress
import app.lody.android.designsystem.lodyVerticalScrollbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Who wrote a turn and when, for its header: avatar (or agent mark), name, time. */
data class TurnIdentity(
    val name: String,
    val image: String? = null,
    val time: String = "",
    val agent: MessageAuthor? = null,
)

internal sealed interface AgentAuthorVisual {
    data class Emoji(val emoji: String) : AgentAuthorVisual
    data class Logo(val name: String) : AgentAuthorVisual
    data object Terminal : AgentAuthorVisual
    data class Initial(val letter: String) : AgentAuthorVisual
}

internal fun resolveAgentAuthorVisual(author: MessageAuthor): AgentAuthorVisual {
    author.resolvedEmoji?.let { return AgentAuthorVisual.Emoji(it) }
    val initial = author.name.trim().take(1).uppercase().ifEmpty { "?" }
    author.brandId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { brand ->
        val brandMark = AgentLogo.mark("builtin", brand)
        if (brandMark is AgentLogo.Mark.Logo) return AgentAuthorVisual.Logo(brandMark.name)
    }
    val cliType = author.cliType?.trim().orEmpty()
    val agentType = author.agentType?.trim().orEmpty()
    if (cliType.isNotEmpty() && agentType.isNotEmpty()) {
        return when (val mark = AgentLogo.mark(cliType, agentType)) {
            is AgentLogo.Mark.Logo -> AgentAuthorVisual.Logo(mark.name)
            AgentLogo.Mark.Terminal -> AgentAuthorVisual.Terminal
            AgentLogo.Mark.Generic -> AgentAuthorVisual.Initial(initial)
        }
    }
    return AgentAuthorVisual.Initial(initial)
}

/** A user turn's delivery as web's `UserMessageSendStatus` shows it. */
enum class Delivery { Waiting, Sending, Sent, Queued, Seen, Failed, Unknown }

/** A transcript entry. Assistant replies render as Markdown blocks; user turns as plain text. */
sealed interface ChatEntry {
    val id: String

    /** A system entry: operation receipts, the Agent's Role / schedule proposals and web's other system rows. */
    data class Operations(
        override val id: String, val events: List<app.lody.android.runtime.OperationEvent>,
        val proposals: List<app.lody.android.runtime.ProposalCard> = emptyList(),
        val notices: List<app.lody.android.runtime.SystemNotice> = emptyList(),
    ) : ChatEntry

    /** Parent-side `session_settled` card grouping settled target conversations. */
    data class SettledCard(
        override val id: String,
        val targets: List<SettledRowItem>,
    ) : ChatEntry

    /** Child-side or self-settled `session_settled` divider notice. */
    data class SettledNotice(
        override val id: String,
        val sourceSessionId: String?,
        val sourceTitle: String?,
        val sourceActionable: Boolean,
    ) : ChatEntry

    data class User(
        override val id: String, val text: String, val who: TurnIdentity, val delivery: Delivery = Delivery.Sent,
        val attachments: List<app.lody.android.runtime.MessageAttachment> = emptyList(),
        val references: List<app.lody.android.runtime.MessageReference> = emptyList(),
        /** Quote blocks in [text], each shown as its snapshot. */
        val quotes: List<app.lody.android.runtime.MessageQuoteBlock> = emptyList(),
        val guideDelivery: String? = null,
    ) : ChatEntry
    /**
     * An agent turn laid out like web's: prose, thought / tool groups, and for a finished turn
     * the "Worked for …" fold above its answer ([TurnLayout]). [prose] holds each prose item's
     * Markdown blocks (answer text, thoughts, proposed plans) by item id. Web shows no
     * identity on an agent turn; [worked] ("Worked for 8s") labels the fold.
     */
    data class Assistant(
        override val id: String,
        val layout: TurnLayout.Layout,
        val prose: Map<String, MarkdownBlocks>,
        val who: TurnIdentity,
        val worked: String = "",
        val working: Boolean = false,
        val files: List<app.lody.android.runtime.FileChange> = emptyList(),
        /** The session's provider (cliType, agentType); the footer leads with its mark. */
        val agentCliType: String? = null,
        val agentType: String? = null,
        val startedAtMs: Long? = null,
        val permissionWaitMs: Long = 0L,
    ) : ChatEntry {
        companion object {
            /** A turn that is only prose (the stream probe, older projections). */
            fun prose(id: String, markdown: MarkdownBlocks, who: TurnIdentity, working: Boolean = false) = Assistant(
                id,
                TurnLayout.build(id, listOf(TurnItem.Text(id, "")), finished = !working),
                mapOf(id to markdown), who, working = working,
            )
        }
    }
}

/**
 * Creates a [LazyListState] configured with a ChatKit-style prefetch & retention window
 * (`LazyLayoutCacheWindow`: 1 viewport ahead prefetched during idle frame time, 0.75 viewport
 * behind retained composed/measured for instant scroll reversal).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberTranscriptListState(
    initialFirstVisibleItemIndex: Int = 0,
): LazyListState {
    val cacheWindow = remember {
        LazyLayoutCacheWindow(aheadFraction = 1.0f, behindFraction = 0.75f)
    }
    return rememberLazyListState(
        cacheWindow = cacheWindow,
        initialFirstVisibleItemIndex = initialFirstVisibleItemIndex,
    )
}

/**
 * Tracks pointers that began inside a selectable text surface ([QuotableSelection] or an inline
 * `SelectionContainer`) so [Modifier.dismissesKeyboardOnTap] skips them without consuming pointer
 * events needed by selection, links, or scrolling (iOS `!(touch.view is UITextView)`).
 */
@Stable
internal class TranscriptTapExclusion {
    private val excluded = HashSet<PointerId>()

    fun exclude(pointerId: PointerId) {
        if (excluded.size >= 16) excluded.clear()
        excluded.add(pointerId)
    }

    fun consumeExcluded(pointerId: PointerId): Boolean = excluded.remove(pointerId)
}

internal val LocalTranscriptTapExclusion = staticCompositionLocalOf<TranscriptTapExclusion?> { null }

@Composable
internal fun Modifier.excludesKeyboardTapDismiss(): Modifier {
    val exclusion = LocalTranscriptTapExclusion.current ?: return this
    return pointerInput(exclusion) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            exclusion.exclude(down.id)
        }
    }
}

/**
 * Invokes [onDismiss] on an unconsumed short tap inside this area so interactive children (links,
 * buttons, disclosures, selection menus) keep priority and never shift under a closing keyboard,
 * matching iOS `LodyChatView.handleCollectionTap` / `gestureRecognizer(_:shouldReceive:)`.
 */
internal fun Modifier.dismissesKeyboardOnTap(
    onDismiss: () -> Unit,
    exclusion: TranscriptTapExclusion? = null,
): Modifier =
    pointerInput(onDismiss, exclusion) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
            if (exclusion?.consumeExcluded(down.id) == true || down.isConsumed) return@awaitEachGesture
            var tapped = false
            withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Final).changes
                        .firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed) break
                    if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                    if (!change.pressed) {
                        tapped = true
                        break
                    }
                }
            }
            if (tapped) onDismiss()
        }
    }

/**
 * The chat transcript, modeled on ChatKitCore / iOS LodyKit:
 * - Bottom-anchored (`reverseLayout = true`, `Arrangement.Top` for short conversations): when
 *   following at index `0` (`transcript-end`), streaming prose growth above trailing cards
 *   (proposals, notices, tasks/files, live status) expands upward on the same layout pass so
 *   cards never drop behind the composer or oscillate up and down.
 * - Every top-level Markdown block renders synchronously from [ChatMarkdownStore] (zero
 *   `State.Loading` pop-in, zero `animateContentSize()`, zero overlapping `animateItem()` layers).
 * - One memoized [LodyMarkdownStyleBundle] is hoisted above the list so individual blocks avoid
 *   re-allocating colors, typography, annotators, and CompositionLocalProviders during scroll.
 * - [TranscriptFollowState] + [BottomAnchoredTranscriptGeometry] keep tail-following explicit
 *   without hijacking user drags or fighting IME/composer resizes.
 * - [TranscriptStreamDeferral] freezes offscreen streaming prose when the reader scrolls up.
 * - [HistoryPrependDetector] holds older-page prepends until scroll settles and restores the
 *   reader's exact [TranscriptScrollAnchor] offset.
 * - A finished answer's blocks share one row and one selection surface, so its text selects
 *   across paragraphs; a streaming reply keeps one row per block so only its tail re-renders.
 */
@Composable
fun ChatTranscript(
    entries: List<ChatEntry>,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    state: LazyListState = rememberTranscriptListState(),
    scrollToLatest: Int = 0,
    historyHasMore: Boolean = false,
    historyLoading: Boolean = false,
    loadEarlier: (suspend () -> Unit)? = null,
    onForgetPending: ((String) -> Unit)? = null,
    onRetryPending: ((String) -> Unit)? = null,
    retryablePendingIds: Set<String> = emptySet(),
    recoveringPendingIds: Set<String> = emptySet(),
    actions: MessageActionState = MessageActionState(),
    currentSessionId: String = "",
    relatedSessions: List<app.lody.android.runtime.CatalogSession> = emptyList(),
    navigateSession: (String) -> Unit = {},
    /** Opens a step's detail; null where there is no runtime (previews, the stream probe). */
    loadDetail: (suspend (entryId: String, itemId: String) -> StepDetail)? = null,
    /** Opens a changed file's diff for a turn; null where there is no runtime. */
    loadDiff: (suspend (entryId: String, path: String, cursor: String?) -> app.lody.android.runtime.FileDiff)? = null,
    /** The signed-in user, who alone decides the Role proposals they asked for. */
    meId: String? = null,
    /** Decides an Agent's proposal; null where there is no runtime. */
    decideProposal: ProposalDecider? = null,
    /** Reads an edit proposal's live schedule; null where there is no runtime. */
    inspectProposal: ProposalInspector? = null,
    /** Opens a schedule's editor from a proposal card; null where the host has none. */
    openSchedule: ((String) -> Unit)? = null,
    /** Bumped when the conversation returns to the screen, so edit proposals read their schedule again. */
    proposalReads: Int = 0,
    /** Retry and sign-in for failure rows; null where there is no runtime. */
    failureActions: FailureActions? = null,
    /** Answers a permission request; null where there is no runtime or the session cannot take an answer. */
    respondPermission: PermissionResponder? = null,
    /** Codex idle `proposed_plan` execution / discussion decision actions. */
    codexPlanDecision: CodexPlanDecisionActions? = null,
    /** Multi-turn selection mode for Share as image; null during ordinary reading. */
    shareSelection: TranscriptShareSelection? = null,
    /** Fine-grained remote execution phase (cloning, resuming, starting agent, finalizing). */
    liveStatusLabel: String? = null,
    /** Local start timestamp for an accepted send before the server emits its first reply row. */
    pendingReplyStartMs: Long? = null,
    /** True when the reader opened an unread conversation and should land at the last user bubble. */
    initialUnreadAnchor: Boolean = false,
    /** True once the transcript entries came from a live-synchronized feed snapshot. */
    entriesSynchronized: Boolean = true,
    /** Trailing in-conversation automation status notes (Auto delivery and continuation waits). */
    automationNotes: List<AutomationNoteItem> = emptyList(),
    automationBusy: Boolean = false,
    automationClockMs: kotlinx.coroutines.flow.StateFlow<Long>? = null,
    onAutomationNoteClick: (AutomationNoteItem) -> Unit = {},
    onAutomationNoteResume: ((AutomationNoteItem) -> Unit)? = null,
    onAutomationNoteSecondaryAction: ((AutomationNoteItem) -> Unit)? = null,
    /** Whether the reader left the tail: not following and more than the resume distance above it (iOS `scrollVisible`). */
    onAwayFromLatest: (Boolean) -> Unit = {},
    /** Invoked when a plain non-actionable user turn body is tapped, to dismiss an open keyboard. */
    onPlainTap: (() -> Unit)? = null,
    /** Invoked on an unconsumed short tap outside selectable text surfaces, to dismiss an open keyboard. */
    onBlankTap: (() -> Unit)? = null,
    /** Optional in-conversation full-text search controller (iOS `LodyChatView+Find`). */
    findController: ChatFindController? = null,
    /** Optional in-conversation round outline controller (right-edge glass rail + sheet). */
    outlineController: ConversationOutlineController? = null,
    /** Whether the transient right-edge outline rail replaces the vertical scrollbar when active. */
    outlineRailEnabled: Boolean = true,
) {
    val density = LocalDensity.current
    val freezeMarginPx = with(density) { TranscriptStreamDeferral.FREEZE_MARGIN_DP.dp.roundToPx() }
    val resumeMarginPx = with(density) { TranscriptStreamDeferral.RESUME_MARGIN_DP.dp.roundToPx() }
    val endAnchorHeightPx = with(density) { LodySpacing.xxs.roundToPx() }

    // ChatKitCore follow state machine: only an explicit drag, toggle, unread open, or permission jump
    // leaves follow mode; settling back at bottom (<= 1 px) or Jump-to-Latest resumes it.
    val followState = remember(state, initialUnreadAnchor) {
        TranscriptFollowState(initialFollows = !initialUnreadAnchor)
    }
    val unreadAnchor = remember(state, initialUnreadAnchor) {
        UnreadEntryAnchorTracker(initiallyUnread = initialUnreadAnchor)
    }
    var following by remember(state) { mutableStateOf(followState.follows) }
    var animatingToLatest by remember(state) { mutableStateOf(false) }
    val findOpen = findController?.open == true
    val quotableEnabled = LocalMessageQuoter.current != null
    val canLoadEarlier by rememberUpdatedState(historyHasMore && !historyLoading)
    val requestEarlier by rememberUpdatedState(loadEarlier)
    val historyScope = rememberCoroutineScope()

    // Scroll-idle history prepend gate: holds older-page prepends until active scrolling settles,
    // then restores the first visible content row's exact offset (CKHistoryWindow + CKScrollAnchor).
    // Resolved synchronously during composition so normal streaming appends commit in ONE pass
    // instead of triggering a second LaunchedEffect recomposition on every tick.
    val prependGate = remember(state) { PrependGate() }
    val view = LocalView.current
    val anchorRestorer = remember(state) { TranscriptAnchorRestorer() }

    // Offscreen streaming deferral (CKStreamDeferral): freezes prose rows of offscreen streaming
    // turns while the reader scrolls history, avoiding wasted layout churn.
    val streamDeferral = remember(state) { TranscriptStreamDeferral() }
    var deferredEntryIds by remember(state) { mutableStateOf<Set<String>>(emptySet()) }
    val frozenStreamingSnapshots = remember(state) { HashMap<String, ChatEntry.Assistant>() }
    var frozenVersion by remember(state) { mutableIntStateOf(0) }

    // The list's row keys in order, recorded as its content is built, so toggled rows,
    // prepended history anchors, and offscreen streaming bounds resolve accurately.
    val keys = remember { KeyOrder() }

    val gatedEntries: List<ChatEntry> = run {
        // Subscribe to scroll-idle prepend release without triggering extra recompositions otherwise.
        @Suppress("UNUSED_EXPRESSION")
        prependGate.releaseSerial
        val current = prependGate.shown
        if (HistoryPrependDetector.isPrepend(current, entries)) {
            if (state.isScrollInProgress) {
                prependGate.held = entries
                current
            } else {
                val anchorRow = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key != "history-earlier" }
                if (anchorRow != null) {
                    prependGate.pendingAnchor = BottomAnchoredRowAnchor(anchorRow.key, anchorRow.offset, anchorRow.size)
                }
                prependGate.held = null
                prependGate.shown = entries
                entries
            }
        } else {
            prependGate.held = null
            prependGate.shown = entries
            entries
        }
    }

    SideEffect {
        val captured = prependGate.pendingAnchor
        if (captured != null) {
            prependGate.pendingAnchor = null
            anchorRestorer.arm(captured, keys.generation, expectListRebuild = true) { view.requestLayout() }
        }
    }

    // Commit any deferred history prepend as soon as scrolling settles.
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                if (!scrolling) {
                    val queued = prependGate.held
                    if (queued != null) {
                        val anchorRow = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key != "history-earlier" }
                        if (anchorRow != null) {
                            anchorRestorer.arm(
                                BottomAnchoredRowAnchor(anchorRow.key, anchorRow.offset, anchorRow.size),
                                keys.generation,
                                expectListRebuild = true,
                            ) { view.requestLayout() }
                        }
                        prependGate.held = null
                        prependGate.shown = queued
                        prependGate.releaseSerial++
                    }
                    val layout = state.layoutInfo
                    val distanceFromBottom = BottomAnchoredTranscriptGeometry.distanceFromBottomPx(
                        canScrollBackward = state.canScrollBackward,
                        totalItemsCount = layout.totalItemsCount,
                        firstVisibleItemIndex = state.firstVisibleItemIndex,
                        firstVisibleItemScrollOffset = state.firstVisibleItemScrollOffset,
                        tailItemOffset = layout.visibleItemsInfo.firstOrNull { it.index == 0 }?.offset,
                        endAnchorHeightPx = endAnchorHeightPx,
                    )
                    followState.handle(TranscriptFollowState.Event.ScrollEnded(distanceFromBottom))
                    following = followState.follows
                }
            }
    }

    // Streaming growth and follow convergence never count as leaving the tail; only a reader who
    // stopped following and sits beyond the resume distance does.
    val resumeDistancePx = with(density) { TranscriptScrollMotion.RESUME_DISTANCE_DP.dp.toPx() }
    val reportAway by rememberUpdatedState(onAwayFromLatest)
    LaunchedEffect(state, resumeDistancePx, endAnchorHeightPx) {
        snapshotFlow {
            if (following || !state.canScrollBackward) return@snapshotFlow false
            val layout = state.layoutInfo
            BottomAnchoredTranscriptGeometry.distanceFromBottomPx(
                canScrollBackward = true,
                totalItemsCount = layout.totalItemsCount,
                firstVisibleItemIndex = state.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = state.firstVisibleItemScrollOffset,
                tailItemOffset = layout.visibleItemsInfo.firstOrNull { it.index == 0 }?.offset,
                endAnchorHeightPx = endAnchorHeightPx,
            ) > resumeDistancePx
        }.distinctUntilChanged().collect { reportAway(it) }
    }

    LaunchedEffect(state) {
        state.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                unreadAnchor.cancel()
                followState.handle(TranscriptFollowState.Event.Pause)
                following = followState.follows
            }
        }
    }

    LaunchedEffect(state, findController) {
        snapshotFlow {
            if (following || findController?.open == true || !canLoadEarlier) return@snapshotFlow false
            val layout = state.layoutInfo
            BottomAnchoredTranscriptGeometry.nearOlderHistoryEdge(
                totalItemsCount = layout.totalItemsCount,
                topmostVisibleIndex = layout.visibleItemsInfo.lastOrNull()?.index,
            )
        }
            .distinctUntilChanged()
            .collect { shouldLoad ->
                if (shouldLoad) try { requestEarlier?.invoke() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { }
            }
    }

    LaunchedEffect(state, scrollToLatest) {
        if (scrollToLatest == 0) return@LaunchedEffect
        unreadAnchor.cancel()
        followState.handle(TranscriptFollowState.Event.JumpToBottom)
        following = followState.follows
        streamDeferral.clear()
        if (deferredEntryIds.isNotEmpty()) {
            deferredEntryIds = emptySet()
            frozenStreamingSnapshots.clear()
            frozenVersion++
        }
        animatingToLatest = true
        try {
            if (state.layoutInfo.totalItemsCount > 0) state.animateScrollToItem(0)
        } finally {
            animatingToLatest = false
        }
    }

    // Update offscreen streaming deferral as the reader scrolls or streaming turns change.
    val latestGated by rememberUpdatedState(gatedEntries)
    LaunchedEffect(state, findController) {
        snapshotFlow {
            // While following at the tail or searching nothing can be deferred: skip reading
            // `state.layoutInfo` so smooth streaming auto-scroll does not wake this collector.
            if (following || findController?.open == true) {
                return@snapshotFlow null
            }
            val layout = state.layoutInfo
            val streamingIds = latestGated.mapNotNullTo(LinkedHashSet()) { entry ->
                (entry as? ChatEntry.Assistant)?.takeIf { it.working }?.id
            }
            if (streamingIds.isEmpty() && streamDeferral.deferred.isEmpty()) {
                null
            } else {
                val visibleDeferrable = layout.visibleItemsInfo.mapNotNull { info ->
                    val entryId = keys.deferrableEntryOf(info.key) ?: return@mapNotNull null
                    TranscriptStreamDeferral.RowBounds(
                        groupId = entryId,
                        topPx = info.offset,
                        bottomPx = info.offset + info.size,
                        deferrable = true,
                    )
                }
                DeferralSnapshot(
                    streamingIds = streamingIds,
                    visibleRows = visibleDeferrable,
                    viewportTop = layout.viewportStartOffset,
                    viewportBottom = layout.viewportEndOffset - layout.afterContentPadding,
                    following = false,
                )
            }
        }.conflate().collect { snap ->
            if (snap == null) {
                if (deferredEntryIds.isNotEmpty()) {
                    streamDeferral.clear()
                    deferredEntryIds = emptySet()
                    frozenStreamingSnapshots.clear()
                    frozenVersion++
                }
                return@collect
            }
            val update = streamDeferral.update(
                streamingGroups = snap.streamingIds,
                visibleDeferrableRows = snap.visibleRows,
                viewportTopPx = snap.viewportTop,
                viewportBottomPx = snap.viewportBottom,
                freezeMarginPx = freezeMarginPx,
                resumeMarginPx = resumeMarginPx,
                following = snap.following,
            )
            if (update.newlyFrozen.isNotEmpty()) {
                for (id in update.newlyFrozen) {
                    val assistant = latestGated.firstOrNull { it.id == id } as? ChatEntry.Assistant
                    if (assistant != null) frozenStreamingSnapshots[id] = assistant
                }
            }
            if (update.newlyResumed.isNotEmpty()) {
                for (id in update.newlyResumed) frozenStreamingSnapshots.remove(id)
            }
            frozenStreamingSnapshots.keys.retainAll(update.deferred)
            if (update.deferred != deferredEntryIds || update.newlyFrozen.isNotEmpty() || update.newlyResumed.isNotEmpty()) {
                deferredEntryIds = update.deferred
                frozenVersion++
            }
        }
    }

    val displayedEntries = remember(gatedEntries, deferredEntryIds, frozenVersion) {
        TranscriptStreamDeferral.applyDeferral(gatedEntries, deferredEntryIds, frozenStreamingSnapshots)
    }

    // Unread entry positioning: align the last non-queued user bubble to contentPadding.top
    // (below the floating header). Retargets once if a cached snapshot upgrades to live with
    // a newer user turn before the reader interacts.
    LaunchedEffect(state, displayedEntries, entriesSynchronized) {
        when (val action = unreadAnchor.resolve(displayedEntries, entriesSynchronized)) {
            UnreadEntryAnchorTracker.Action.None -> Unit
            UnreadEntryAnchorTracker.Action.FallbackToBottom -> {
                followState.handle(TranscriptFollowState.Event.JumpToBottom)
                following = followState.follows
            }
            is UnreadEntryAnchorTracker.Action.AnchorToUser -> {
                var index = keys.indexOf(action.entryId)
                if (index < 0) {
                    withFrameNanos { }
                    index = keys.indexOf(action.entryId)
                }
                if (index >= 0 && !unreadAnchor.cancelled) {
                    if (state.layoutInfo.visibleItemsInfo.none { it.key == action.entryId }) {
                        state.scrollToItem(index, 0)
                    }
                    var layout = state.layoutInfo
                    var row = layout.visibleItemsInfo.firstOrNull { it.key == action.entryId }
                    if (row == null || layout.viewportEndOffset <= layout.afterContentPadding) {
                        withFrameNanos { }
                        if (unreadAnchor.cancelled) return@LaunchedEffect
                        layout = state.layoutInfo
                        row = layout.visibleItemsInfo.firstOrNull { it.key == action.entryId }
                    }
                    if (row != null && layout.viewportEndOffset > layout.afterContentPadding) {
                        val visibleHeight = layout.viewportEndOffset - layout.afterContentPadding
                        val delta = BottomAnchoredTranscriptGeometry.alignTopScrollDeltaPx(
                            rowOffsetPx = row.offset,
                            rowSizePx = row.size,
                            visibleHeightPx = visibleHeight,
                        )
                        if (delta != 0f) state.scrollBy(delta)
                    }
                }
            }
        }
    }

    // Bottom-anchored layout (`reverseLayout = true`) pins index 0 (`transcript-end`) to the
    // bottom content edge synchronously on the same layout pass during streaming prose growth,
    // trailing cards, and IME/composer resizes. This follower only snaps back to index 0 when
    // following resumes while scrolled away (e.g. `FallbackToBottom` or an externally positioned
    // `LazyListState`).
    LaunchedEffect(state) {
        snapshotFlow {
            following && !animatingToLatest && !state.isScrollInProgress && state.canScrollBackward && state.layoutInfo.totalItemsCount > 0
        }.distinctUntilChanged().collect { needsSnap ->
            if (needsSnap) state.scrollToItem(0, 0)
        }
    }

    // Disclosure state for the screen's life: worked folds and activity groups, by key.
    val open = remember { mutableStateMapOf<String, Boolean>() }
    val haptics = LocalHapticFeedback.current
    // A toggled disclosure keeps its top edge pinned on screen before the updated frame draws
    // (avoiding the 1-frame jump/snap-back in `reverseLayout = true` and keeping `ChatTranscript`
    // out of recomposition).
    DisposableEffect(view, state, anchorRestorer) {
        val listener = ViewTreeObserver.OnPreDrawListener {
            anchorRestorer.onPreDraw(
                currentGeneration = keys.generation,
                indexOf = { keys.indexOf(it) },
                visibleRow = { key ->
                    state.layoutInfo.visibleItemsInfo
                        .firstOrNull { it.key == key }
                        ?.let { TranscriptAnchorRestorer.RowMetrics(it.offset, it.size) }
                },
                dispatchRawDelta = { delta -> state.dispatchRawDelta(delta) },
                requestScrollToItem = { index, offset -> state.requestScrollToItem(index, offset) },
                requestLayout = { view.requestLayout() },
            )
        }
        view.viewTreeObserver.addOnPreDrawListener(listener)
        onDispose {
            anchorRestorer.clear()
            val observer = view.viewTreeObserver
            if (observer.isAlive) observer.removeOnPreDrawListener(listener)
        }
    }
    val toggle: (String, Boolean) -> Unit = remember(state, open, followState, unreadAnchor, anchorRestorer, keys, haptics, view) {
        { key, value ->
            unreadAnchor.cancel()
            followState.handle(TranscriptFollowState.Event.Pause)
            following = followState.follows
            haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
            val anchorKey = if (key.endsWith("#detail")) key.removeSuffix("#detail") else key
            val row = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key || it.key == anchorKey }
            if (row != null) {
                val expectListRebuild = key.endsWith("#worked") || key.endsWith("#detail") || ":activity:" in key
                anchorRestorer.arm(
                    anchor = BottomAnchoredRowAnchor(row.key, row.offset, row.size),
                    currentGeneration = keys.generation,
                    expectListRebuild = expectListRebuild,
                    requestLayout = { view.requestLayout() },
                )
            }
            open[key] = value
        }
    }

    // A permission request that newly waits on the reader is brought into view once, when it is
    // not already fully on screen, and the list then stops following so it stays there.
    val announced = remember { HashSet<Any>() }
    val pendingSignal = remember(displayedEntries) {
        displayedEntries.asSequence()
            .filterIsInstance<ChatEntry.Assistant>()
            .flatMap { entry -> entry.layout.blocks.asSequence() }
            .filter { block ->
                (block is TurnLayout.Activity && block.attention) ||
                    (block is TurnLayout.Content && block.item is TurnItem.Tool && block.item.permission?.pending == true)
            }
            .map { it.key }
            .toList()
    }
    val hasInlinePlanApproval = remember(displayedEntries) {
        PendingPermissionExtractor.hasInlinePlanApproval(displayedEntries)
    }
    LaunchedEffect(pendingSignal, hasInlinePlanApproval) {
        if (pendingSignal.isEmpty()) return@LaunchedEffect
        withFrameNanos { }
        val fresh = keys.pending.firstOrNull { it !in announced } ?: return@LaunchedEffect
        announced.addAll(keys.pending)
        if (unreadAnchor.consumeInitialPermissionSuppression(hasInlinePlanApproval)) return@LaunchedEffect
        val index = keys.indexOf(fresh)
        if (index < 0) return@LaunchedEffect
        val layout = state.layoutInfo
        val row = layout.visibleItemsInfo.firstOrNull { it.key == fresh }
        val shown = row != null && BottomAnchoredTranscriptGeometry.isFullyVisible(
            rowOffsetPx = row.offset,
            rowSizePx = row.size,
            visibleHeightPx = layout.viewportEndOffset - layout.afterContentPadding,
        )
        if (!shown) {
            followState.handle(TranscriptFollowState.Event.Pause)
            following = followState.follows
            state.animateScrollToItem(index)
        }
    }

    val details = remember(loadDetail != null) { StepDetails(loadDetail) }
    // The turn whose tasks / files a sheet shows, by id, so running tasks keep updating inside it.
    var shownTasks by remember { mutableStateOf<String?>(null) }
    val openTasks: (String) -> Unit = { shownTasks = it }
    // The turn whose changed files the sheet shows.
    var shownFiles by remember { mutableStateOf<String?>(null) }
    val openFiles: (String) -> Unit = { shownFiles = it }
    shownFiles?.let { id ->
        val files = (entries.firstOrNull { it.id == id } as? ChatEntry.Assistant)?.files.orEmpty()
        if (files.isNotEmpty()) FilesSheet(id, files, loadDiff, onDismiss = { shownFiles = null }, sessionKey = currentSessionId ?: "")
    }
    shownTasks?.let { id ->
        val tasks = entries.firstOrNull { it.id == id }.let { it as? ChatEntry.Assistant }?.layout?.tasks.orEmpty()
        // Tasks that left the transcript just leave the sheet closed.
        if (tasks.isNotEmpty()) TasksSheet(id, tasks, details) { shownTasks = null }
    }

    // Transient jump-to-source highlight when tapping a quote inside a user bubble.
    var quoteHighlightKey by remember(state) { mutableStateOf<String?>(null) }
    var quoteHighlightSerial by remember(state) { mutableIntStateOf(0) }
    var quoteJumpSerial by remember(state) { mutableIntStateOf(0) }
    var quoteExpandTarget by remember(state) { mutableStateOf<Pair<String, Int>?>(null) }
    var fallbackQuote by remember(state) { mutableStateOf<String?>(null) }
    val quoteSubBlockBounds = remember(state) { QuoteSubBlockBounds() }
    LaunchedEffect(state, quoteHighlightSerial) {
        if (quoteHighlightSerial == 0) return@LaunchedEffect
        delay(2_200)
        quoteHighlightKey = null
        quoteExpandTarget = null
        quoteSubBlockBounds.clear()
    }
    fallbackQuote?.let { snapshot -> QuoteSnapshotSheet(snapshot) { fallbackQuote = null } }
    val latestDisplayedEntries by rememberUpdatedState(displayedEntries)
    val onQuoteClick: (String, String) -> Unit = remember(
        state,
        open,
        followState,
        unreadAnchor,
        anchorRestorer,
        keys,
        historyScope,
        quoteSubBlockBounds,
    ) {
        { fromEntryId, snapshot ->
            val serial = quoteJumpSerial + 1
            quoteJumpSerial = serial
            val entriesSnapshot = latestDisplayedEntries
            val target = MessageQuotes.findSource(entriesSnapshot, fromEntryId, snapshot)
            if (target == null) {
                fallbackQuote = snapshot
            } else {
                unreadAnchor.cancel()
                anchorRestorer.clear()
                followState.handle(TranscriptFollowState.Event.Pause)
                following = followState.follows
                val workedKey = target.expandWorkedKey
                val needsExpandWorked = workedKey != null && open[workedKey] != true
                if (needsExpandWorked) open[workedKey] = true
                val planKey = target.expandPlanKey
                val needsExpandPlan = planKey != null && open[planKey] != true
                if (needsExpandPlan) open[planKey] = true
                val isUserTarget = target.expandWorkedKey == null && target.expandPlanKey == null && entriesSnapshot.any { it is ChatEntry.User && it.id == target.rowKey }
                if (isUserTarget) quoteExpandTarget = target.rowKey to serial
                // Apply quoteHighlightKey in the same snapshot pass as open[planKey] = true so a
                // composed PlanCard uses snap() before animateContentSize can launch a spring().
                quoteSubBlockBounds.clear()
                quoteHighlightKey = target.rowKey
                quoteHighlightSerial += 1
                historyScope.launch {
                    if (needsExpandWorked || needsExpandPlan || isUserTarget) withFrameNanos { }
                    if (quoteJumpSerial != serial) return@launch
                    fun resolveScrollRow(): Pair<Any, Int> {
                        val direct = keys.indexOf(target.rowKey)
                        if (direct >= 0) return target.rowKey to direct
                        if (target.scrollRowKey != target.rowKey) {
                            val fallback = keys.indexOf(target.scrollRowKey)
                            if (fallback >= 0) return target.scrollRowKey to fallback
                        }
                        return target.rowKey to -1
                    }
                    var (resolvedKey, index) = resolveScrollRow()
                    if (index < 0 && needsExpandWorked) {
                        withFrameNanos { }
                        if (quoteJumpSerial != serial) return@launch
                        val retried = resolveScrollRow()
                        resolvedKey = retried.first
                        index = retried.second
                    }
                    if (index >= 0) {
                        val expectsSubBlock = target.rowKey != resolvedKey || target.rowKey.endsWith("#0")
                        var layout = state.layoutInfo
                        var row = layout.visibleItemsInfo.firstOrNull { it.key == resolvedKey }
                        if (row == null) {
                            state.scrollToItem(index, 0)
                            if (quoteJumpSerial != serial) return@launch
                            withFrameNanos { }
                            if (quoteJumpSerial != serial) return@launch
                            if (isUserTarget || needsExpandPlan) {
                                withFrameNanos { }
                                if (quoteJumpSerial != serial) return@launch
                            }
                            layout = state.layoutInfo
                            row = layout.visibleItemsInfo.firstOrNull { it.key == resolvedKey }
                        } else if ((expectsSubBlock && quoteSubBlockBounds.read(target.rowKey) == null) || isUserTarget || needsExpandPlan) {
                            withFrameNanos { }
                            if (quoteJumpSerial != serial) return@launch
                            layout = state.layoutInfo
                            row = layout.visibleItemsInfo.firstOrNull { it.key == resolvedKey }
                        }
                        if (row != null && layout.viewportEndOffset > layout.afterContentPadding) {
                            val visibleHeight = layout.viewportEndOffset - layout.afterContentPadding
                            val sub = quoteSubBlockBounds.read(target.rowKey)
                            val targetOffsetPx = if (sub != null) row.offset + row.size - sub.first - sub.second else row.offset
                            val targetSizePx = sub?.second ?: row.size
                            val alreadyVisible = BottomAnchoredTranscriptGeometry.isFullyVisible(
                                rowOffsetPx = targetOffsetPx,
                                rowSizePx = targetSizePx,
                                visibleHeightPx = visibleHeight,
                            )
                            if (!alreadyVisible) {
                                val topInset = minOf(visibleHeight / 5, maxOf(0, visibleHeight - targetSizePx))
                                val desiredOffset = visibleHeight - topInset - targetSizePx
                                val delta = (targetOffsetPx - desiredOffset).toFloat()
                                if (delta != 0f) state.scrollBy(delta)
                            }
                        }
                        if (quoteJumpSerial != serial) return@launch
                        quoteHighlightSerial += 1
                    } else {
                        quoteHighlightKey = null
                        quoteExpandTarget = null
                        quoteSubBlockBounds.clear()
                        fallbackQuote = snapshot
                    }
                }
            }
        }
    }

    val findActiveMatchBounds = remember(state) { FindActiveMatchBounds() }
    var findExpandUserTarget by remember(state) { mutableStateOf<Pair<String, Int>?>(null) }
    var findExpandPlanKey by remember(state) { mutableStateOf<String?>(null) }

    LaunchedEffect(findController, historyHasMore) {
        if (findController != null) findController.partial = historyHasMore
    }
    LaunchedEffect(findOpen) {
        if (findOpen) {
            unreadAnchor.cancel()
            followState.handle(TranscriptFollowState.Event.Pause)
            following = followState.follows
        } else {
            findExpandUserTarget = null
            findExpandPlanKey = null
            findActiveMatchBounds.clear()
        }
    }
    LaunchedEffect(findController, findOpen, displayedEntries, quotableEnabled) {
        if (findController == null || !findOpen) return@LaunchedEffect
        snapshotFlow { findController.trimmedQuery to open.toMap() }
            .collect { (query, openSnapshot) ->
                val nextIndex = ChatFind.buildIndex(displayedEntries, openSnapshot, query, quotableEnabled)
                findController.applyIndex(nextIndex, displayedEntries.isNotEmpty())
            }
    }
    val findJumpSerial = findController?.jumpSerial ?: 0
    LaunchedEffect(state, findController, findJumpSerial) {
        if (findController == null || !findController.open || findJumpSerial == 0) return@LaunchedEffect
        val match = findController.selection ?: return@LaunchedEffect
        unreadAnchor.cancel()
        anchorRestorer.clear()
        followState.handle(TranscriptFollowState.Event.Pause)
        following = followState.follows
        findActiveMatchBounds.clear()
        val planKey = match.expandPlanKey
        val needsExpandPlan = planKey != null && open[planKey] != true
        findExpandPlanKey = planKey
        if (needsExpandPlan && planKey != null) open[planKey] = true
        val userEntryId = match.expandUserEntryId
        if (userEntryId != null) findExpandUserTarget = userEntryId to findJumpSerial
        if (needsExpandPlan || userEntryId != null) withFrameNanos { }
        var index = keys.indexOf(match.scrollRowKey)
        if (index < 0) {
            withFrameNanos { }
            index = keys.indexOf(match.scrollRowKey)
        }
        if (index >= 0) {
            var layout = state.layoutInfo
            var row = layout.visibleItemsInfo.firstOrNull { it.key == match.scrollRowKey }
            if (row == null) {
                state.scrollToItem(index, 0)
                withFrameNanos { }
                if (needsExpandPlan || userEntryId != null) withFrameNanos { }
                layout = state.layoutInfo
                row = layout.visibleItemsInfo.firstOrNull { it.key == match.scrollRowKey }
            } else if (findActiveMatchBounds.read(match) == null || needsExpandPlan || userEntryId != null) {
                withFrameNanos { }
                layout = state.layoutInfo
                row = layout.visibleItemsInfo.firstOrNull { it.key == match.scrollRowKey }
            }
            if (row != null && layout.viewportEndOffset > layout.afterContentPadding) {
                val visibleHeight = layout.viewportEndOffset - layout.afterContentPadding
                val sub = findActiveMatchBounds.read(match)
                val targetOffsetPx = if (sub != null) row.offset + row.size - sub.first - sub.second else row.offset
                val targetSizePx = sub?.second ?: row.size
                val desiredOffset = if (targetSizePx >= visibleHeight) {
                    visibleHeight - targetSizePx
                } else {
                    (visibleHeight - targetSizePx) / 2
                }
                val delta = (targetOffsetPx - desiredOffset).toFloat()
                if (abs(delta) > 1f) state.scrollBy(delta)
            }
        }
    }

    val outlineBuilder = remember(outlineController) { ConversationOutlineBuilder() }
    LaunchedEffect(outlineController, displayedEntries) {
        if (outlineController == null) return@LaunchedEffect
        outlineController.updateEntries(outlineBuilder.build(displayedEntries))
    }
    LaunchedEffect(state, outlineController, displayedEntries) {
        if (outlineController == null) return@LaunchedEffect
        snapshotFlow {
            val currentEntries = outlineController.entries
            if (currentEntries.isEmpty()) return@snapshotFlow -1
            val layout = state.layoutInfo
            val visibleHeight = layout.viewportEndOffset - layout.afterContentPadding
            if (visibleHeight <= 0 || layout.totalItemsCount <= 0) return@snapshotFlow -1
            val anchors = ArrayList<ConversationOutlineAnchor>(currentEntries.size)
            for (i in currentEntries.indices) {
                val rowIdx = keys.indexOfEntryStart(currentEntries[i].entryId)
                if (rowIdx >= 0) anchors += ConversationOutlineAnchor(i, rowIdx)
            }
            if (anchors.isEmpty()) return@snapshotFlow -1
            val visibleRows = layout.visibleItemsInfo.map {
                OutlineVisibleRow(index = it.index, offsetPx = it.offset, sizePx = it.size)
            }
            val distFromBottom = BottomAnchoredTranscriptGeometry.distanceFromBottomPx(
                canScrollBackward = state.canScrollBackward,
                totalItemsCount = layout.totalItemsCount,
                firstVisibleItemIndex = state.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = state.firstVisibleItemScrollOffset,
                tailItemOffset = layout.visibleItemsInfo.firstOrNull { it.index == 0 }?.offset,
                endAnchorHeightPx = endAnchorHeightPx,
            )
            val isAtBottom = !state.canScrollBackward || distFromBottom <= 2f
            ConversationOutline.resolveActiveIndex(
                anchors = anchors,
                visibleRows = visibleRows,
                visibleHeightPx = visibleHeight,
                isAtBottom = isAtBottom,
            )
        }.distinctUntilChanged().collect { active ->
            outlineController.updateActiveIndex(active)
        }
    }
    val outlineJumpSerial = outlineController?.jumpSerial ?: 0
    LaunchedEffect(state, outlineController, outlineJumpSerial) {
        if (outlineController == null || outlineJumpSerial == 0) return@LaunchedEffect
        val targetEntryId = outlineController.jumpTargetEntryId ?: return@LaunchedEffect
        unreadAnchor.cancel()
        anchorRestorer.clear()
        followState.handle(TranscriptFollowState.Event.Pause)
        following = followState.follows
        var index = keys.indexOfEntryStart(targetEntryId)
        if (index < 0) {
            withFrameNanos { }
            index = keys.indexOfEntryStart(targetEntryId)
        }
        if (index >= 0) {
            if (state.layoutInfo.visibleItemsInfo.none { it.index == index }) {
                state.scrollToItem(index, 0)
            }
            var layout = state.layoutInfo
            var row = layout.visibleItemsInfo.firstOrNull { it.index == index }
            if (row == null || layout.viewportEndOffset <= layout.afterContentPadding) {
                withFrameNanos { }
                layout = state.layoutInfo
                row = layout.visibleItemsInfo.firstOrNull { it.index == index }
            }
            if (row != null && layout.viewportEndOffset > layout.afterContentPadding) {
                val visibleHeight = layout.viewportEndOffset - layout.afterContentPadding
                val delta = BottomAnchoredTranscriptGeometry.alignTopScrollDeltaPx(
                    rowOffsetPx = row.offset,
                    rowSizePx = row.size,
                    visibleHeightPx = visibleHeight,
                )
                if (abs(delta) > 1f) state.scrollBy(delta)
            }
            val distFromBottom = BottomAnchoredTranscriptGeometry.distanceFromBottomPx(
                canScrollBackward = state.canScrollBackward,
                totalItemsCount = state.layoutInfo.totalItemsCount,
                firstVisibleItemIndex = state.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = state.firstVisibleItemScrollOffset,
                tailItemOffset = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == 0 }?.offset,
                endAnchorHeightPx = endAnchorHeightPx,
            )
            if (distFromBottom <= 1f) {
                followState.handle(TranscriptFollowState.Event.ScrollEnded(distFromBottom))
                following = followState.follows
            }
        }
    }

    // Hoist Markdown theme/component locals ONCE above the LazyColumn so individual Markdown
    // blocks never allocate styles or CompositionLocalProviders during fast scrolling.
    val primaryMarkdown = rememberLodyMarkdownStyleBundle(secondary = false)
    val secondaryMarkdown = rememberLodyMarkdownStyleBundle(secondary = true)
    val transcriptFindState = if (findController != null && findController.open && findController.trimmedQuery.isNotEmpty()) {
        TranscriptFindState(
            index = findController.index,
            activeMatch = findController.selection,
            jumpSerial = findController.jumpSerial,
        )
    } else {
        null
    }
    val tapExclusion = remember { TranscriptTapExclusion() }
    CompositionLocalProvider(
        LocalLodyMarkdownBundlePrimary provides primaryMarkdown,
        LocalLodyMarkdownBundleSecondary provides secondaryMarkdown,
        LocalTranscriptTapExclusion provides tapExclusion,
        LocalQuoteHighlightKey provides quoteHighlightKey,
        LocalQuoteExpandTarget provides quoteExpandTarget,
        LocalQuoteSubBlockBounds provides quoteSubBlockBounds,
        LocalTranscriptFindState provides transcriptFindState,
        LocalFindExpandUserTarget provides findExpandUserTarget,
        LocalFindExpandPlanKey provides findExpandPlanKey,
        LocalFindActiveMatchBounds provides findActiveMatchBounds,
    ) {
        ProvideLodyMarkdownLocals(primaryMarkdown) {
            val hideScrollbarForOutline = outlineRailEnabled && outlineController?.available == true
            LazyColumn(
                modifier = (if (onBlankTap != null) modifier.dismissesKeyboardOnTap(onBlankTap, tapExclusion) else modifier).lodyVerticalScrollbar(
                    state,
                    topPadding = contentPadding.calculateTopPadding(),
                    bottomPadding = contentPadding.calculateBottomPadding(),
                    enabled = !hideScrollbarForOutline,
                ),
                state = state,
                contentPadding = contentPadding,
                reverseLayout = true,
                verticalArrangement = Arrangement.Top,
            ) content@{
                keys.reset()
                val recorder = KeyRecorder(this@content, keys)
                with(recorder) {
                    if (historyHasMore || historyLoading) {
                        item(key = "history-earlier", contentType = "history") {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                if (historyLoading) CircularProgressIndicator(Modifier.size(LodyIconSize.md))
                                else TextButton(onClick = { historyScope.launch {
                                    try { requestEarlier?.invoke() }
                                    catch (cancelled: CancellationException) { throw cancelled }
                                    catch (_: Exception) { }
                                } }) {
                                    Text(stringResource(R.string.chat_load_earlier))
                                }
                            }
                        }
                    }
                    transcriptRows(
                        displayedEntries, open, toggle, details, openTasks, openFiles, actions, currentSessionId,
                        relatedSessions, navigateSession, onForgetPending, onRetryPending, retryablePendingIds, recoveringPendingIds, meId, decideProposal,
                        inspectProposal, openSchedule, proposalReads, failureActions, respondPermission, codexPlanDecision, shareSelection, liveStatusLabel,
                        quotableEnabled, onPlainTap, onQuoteClick,
                    )
                    if ((liveStatusLabel != null || pendingReplyStartMs != null) && displayedEntries.isNotEmpty() && displayedEntries.none { it is ChatEntry.Assistant && it.working }) {
                        item(key = "session#live-status", contentType = "live") {
                            LiveStatus(
                                thinking = false,
                                statusLabel = liveStatusLabel,
                                startedAtMs = pendingReplyStartMs,
                            )
                        }
                    }
                    if (automationNotes.isNotEmpty()) {
                        for (note in automationNotes) {
                            item(
                                key = "automation#${note.id}",
                                contentType = if (note.isStoppedNudge) "automation-nudge" else "automation-note",
                            ) {
                                AutomationNoteChip(
                                    note = note,
                                    onClick = { onAutomationNoteClick(note) },
                                    busy = automationBusy,
                                    clockMs = automationClockMs,
                                    onResume = onAutomationNoteResume?.let { handler -> ({ handler(note) }) },
                                    onSecondaryAction = onAutomationNoteSecondaryAction?.let { handler -> ({ handler(note) }) },
                                )
                            }
                        }
                    }
                    // Stable bottom-most anchor (index 0 in the bottom-anchored LazyColumn): pins
                    // trailing cards and live status to the bottom edge without downward push or bounce.
                    item(key = "transcript-end", contentType = "end") { Spacer(Modifier.height(LodySpacing.xxs)) }
                }
                recorder.emitReversed()
            }
        }
    }
}

private data class DeferralSnapshot(
    val streamingIds: Set<String>,
    val visibleRows: List<TranscriptStreamDeferral.RowBounds>,
    val viewportTop: Int,
    val viewportBottom: Int,
    val following: Boolean,
)

/** Synchronous scroll-idle prepend gate; avoids a second recomposition on ordinary streaming ticks. */
private class PrependGate {
    var shown: List<ChatEntry> = emptyList()
    var held: List<ChatEntry>? = null
    var pendingAnchor: BottomAnchoredRowAnchor? = null
    var releaseSerial by mutableIntStateOf(0)
}

/** Row keys in list order; rebuilt whenever the list content is. */
private class KeyOrder {
    private val keys = ArrayList<Any>()
    private var index = HashMap<Any, Int>()
    private var entryFirstKey = HashMap<String, Any>()
    private var deferrableEntry = HashMap<Any, String>()
    /** Rows whose permission request waits on the reader, in list order. */
    val pending = ArrayList<Any>()
    /** Incremented each time [KeyRecorder.emitReversed] commits a rebuilt row order. */
    var generation: Int = 0
        private set

    fun reset() {
        keys.clear()
        index = HashMap()
        entryFirstKey = HashMap()
        deferrableEntry = HashMap()
        pending.clear()
    }

    fun finishBuild() {
        generation++
    }

    fun recordEntryFirstKey(entryId: String, key: Any) {
        entryFirstKey.putIfAbsent(entryId, key)
    }

    /** Returns true if [key] is unique (or null) and was recorded; false if already present. */
    fun add(key: Any?, deferrableEntryId: String? = null): Boolean {
        if (key != null && key in index) return false
        if (key != null) {
            index[key] = keys.size
            if (deferrableEntryId != null) deferrableEntry[key] = deferrableEntryId
        }
        keys += key ?: Unit
        return true
    }

    fun indexOf(key: Any): Int = index[key] ?: -1
    fun indexOfEntryStart(entryId: String): Int = entryFirstKey[entryId]?.let { index[it] } ?: (index[entryId] ?: -1)
    fun deferrableEntryOf(key: Any): String? = deferrableEntry[key]
}

private class BufferedRow(
    val key: Any?,
    val contentType: Any?,
    val deferrableEntryId: String?,
    val content: @Composable LazyItemScope.() -> Unit,
)

/**
 * Buffers chronological transcript rows, guards against duplicate keys, records pending
 * permissions in chronological order, and emits them reversed into the bottom-anchored
 * `LazyColumn` so index `0` is always the tail (`transcript-end`).
 */
private class KeyRecorder(private val scope: LazyListScope, private val keys: KeyOrder) : LazyListScope by scope {
    var activeStreamingEntryId: String? = null
    var currentEntryId: String? = null
    private val seenKeys = HashSet<Any>()
    private val buffered = ArrayList<BufferedRow>()

    override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        if (key != null && !seenKeys.add(key)) return
        if (key != null) currentEntryId?.let { keys.recordEntryFirstKey(it, key) }
        val deferrableId = activeStreamingEntryId?.takeIf {
            val type = contentType as? String
            type != null && type.startsWith("md-")
        }
        if (contentType == PendingPermissionRow && key != null) keys.pending += key
        buffered += BufferedRow(key, contentType, deferrableId, content)
    }

    override fun items(
        count: Int,
        key: ((index: Int) -> Any)?,
        contentType: (index: Int) -> Any?,
        itemContent: @Composable LazyItemScope.(index: Int) -> Unit,
    ) {
        for (index in 0 until count) {
            item(key?.invoke(index), contentType(index)) { itemContent(index) }
        }
    }

    fun emitReversed() {
        for (i in buffered.lastIndex downTo 0) {
            val row = buffered[i]
            keys.add(row.key, row.deferrableEntryId)
            scope.item(row.key, row.contentType, row.content)
        }
        keys.finishBuild()
    }
}

private fun KeyRecorder.transcriptRows(
    entries: List<ChatEntry>,
    open: Map<String, Boolean>,
    toggle: (String, Boolean) -> Unit,
    details: StepDetails,
    onOpenTasks: (String) -> Unit,
    onOpenFiles: (String) -> Unit,
    actions: MessageActionState,
    currentSessionId: String,
    relatedSessions: List<app.lody.android.runtime.CatalogSession>,
    navigateSession: (String) -> Unit,
    onForgetPending: ((String) -> Unit)?,
    onRetryPending: ((String) -> Unit)?,
    retryablePendingIds: Set<String>,
    recoveringPendingIds: Set<String>,
    meId: String?,
    decideProposal: ProposalDecider?,
    inspectProposal: ProposalInspector?,
    openSchedule: ((String) -> Unit)?,
    proposalReads: Int,
    failureActions: FailureActions?,
    respondPermission: PermissionResponder?,
    codexPlanDecision: CodexPlanDecisionActions?,
    shareSelection: TranscriptShareSelection?,
    liveStatusLabel: String?,
    quotableEnabled: Boolean,
    onPlainTap: (() -> Unit)? = null,
    onQuoteClick: (String, String) -> Unit = { _, _ -> },
) {
        entries.forEach { entry ->
            currentEntryId = entry.id
            activeStreamingEntryId = (entry as? ChatEntry.Assistant)?.takeIf { it.working }?.id
            val rowScope: LazyListScope = if (shareSelection != null) {
                val selectable = entry.id in shareSelection.selectableIds
                val isSelected = selectable && entry.id in shareSelection.selectedIds
                SelectionEntryScope(this, entry.id, selectable, isSelected, shareSelection.onToggle)
            } else {
                this
            }
            with(rowScope) {
                when (entry) {
                    is ChatEntry.Operations -> {
                        if (entry.events.isNotEmpty()) item(key = entry.id, contentType = "operations") { OperationCards(entry.events, relatedSessions, navigateSession) }
                        if (entry.proposals.isNotEmpty()) item(key = "${entry.id}#proposals", contentType = "proposals") {
                            ProposalCards(entry.proposals, meId, decideProposal, Modifier.padding(bottom = LodySpacing.md), inspectProposal, openSchedule, proposalReads)
                        }
                        if (entry.notices.isNotEmpty()) item(key = "${entry.id}#notices", contentType = "notices") {
                            SystemNoticeCards(entry.notices, navigateSession, Modifier.padding(top = LodySpacing.sm, bottom = LodySpacing.md), failureActions)
                        }
                    }
                    is ChatEntry.SettledCard -> item(key = entry.id, contentType = "settledCard") {
                        ChatSettledCard(
                            entry = entry,
                            expanded = open[entry.id] == true,
                            onToggle = { toggle(entry.id, !(open[entry.id] == true)) },
                            navigateSession = navigateSession,
                        )
                    }
                    is ChatEntry.SettledNotice -> item(key = entry.id, contentType = "settledNotice") {
                        ChatSettledNotice(entry = entry, navigateSession = navigateSession)
                    }
                    is ChatEntry.User -> item(key = entry.id, contentType = "user") {
                        UserTurn(
                            entry,
                            actions,
                            onForgetPending,
                            onRetryPending?.takeIf { entry.id in retryablePendingIds },
                            isRecovering = entry.id in recoveringPendingIds,
                            currentSessionId = currentSessionId,
                            relatedSessions = relatedSessions,
                            navigateSession = navigateSession,
                            onPlainTap = onPlainTap,
                            onQuoteClick = onQuoteClick,
                        )
                    }
                    is ChatEntry.Assistant -> {
                        val proposalActions = ProposalRowActions(
                            meId = meId,
                            decide = decideProposal,
                            inspect = inspectProposal,
                            openSchedule = openSchedule,
                            reads = proposalReads,
                        )
                        val layout = entry.layout
                        if (layout.folded) {
                            val key = "${entry.id}#worked"
                            val expanded = open[key] ?: false
                            item(key = key, contentType = "disclosure") {
                                Disclosure(
                                    entry.worked.ifEmpty { stringResource(R.string.chat_finished_working) },
                                    expanded,
                                    // Clear of the user's message above, close to the reply below (iOS `durationLead`).
                                    Modifier.padding(top = LodySpacing.xs),
                                ) { toggle(key, it) }
                            }
                            if (expanded) turnBlocks(entry, layout.folding, open, toggle, details, respondPermission, quotableEnabled, proposalActions, codexPlanDecision)
                        }
                        turnBlocks(entry, layout.visible, open, toggle, details, respondPermission, quotableEnabled, proposalActions, codexPlanDecision)
                        if (entry.working) {
                            val last = layout.blocks.lastOrNull()
                            val thinking = last is TurnLayout.Activity && last.items.lastOrNull() is TurnItem.Thought
                            item(key = "${entry.id}#live", contentType = "live") {
                                LiveStatus(
                                    thinking = thinking,
                                    statusLabel = liveStatusLabel,
                                    startedAtMs = entry.startedAtMs,
                                    permissionWaitMs = entry.permissionWaitMs,
                                )
                            }
                        }
                        turnOutput(entry, onOpenTasks, onOpenFiles)
                        turnFooter(entry, actions)
                        item(key = "${entry.id}#end", contentType = "turn-end") { Spacer(Modifier.height(assistantTurnEndSpacing(entry.working))) }
                    }
                }
            }
            activeStreamingEntryId = null
            currentEntryId = null
        }
}

internal fun assistantTurnEndSpacing(working: Boolean): Dp =
    if (working) LodySpacing.md else LodySpacing.none

/** Web's mobile conversation inset. */
val TranscriptMargin = LodySpacing.lg

/** Maps a projected or optimistic guide delivery state to its localized label and emphasis. */
internal data class GuideDeliveryStatus(val labelRes: Int, val attention: Boolean)

internal fun guideDeliveryStatus(delivery: String?): GuideDeliveryStatus? = when (delivery) {
    "confirming" -> GuideDeliveryStatus(R.string.chat_guide_confirming, attention = false)
    "waiting" -> GuideDeliveryStatus(R.string.chat_guide_waiting, attention = false)
    "rejected" -> GuideDeliveryStatus(R.string.chat_guide_rejected, attention = true)
    "unknown" -> GuideDeliveryStatus(R.string.chat_guide_unknown, attention = true)
    else -> null
}

/**
 * Web's mobile user turn: the delivery mark, time and sender name right-aligned above a large
 * rounded bubble, with the sender's avatar beside the bubble's top.
 */
@Composable
internal fun UserTurn(
    entry: ChatEntry.User,
    actions: MessageActionState = MessageActionState(),
    onForgetPending: ((String) -> Unit)? = null,
    onRetryPending: ((String) -> Unit)? = null,
    isRecovering: Boolean = false,
    currentSessionId: String = "",
    relatedSessions: List<app.lody.android.runtime.CatalogSession> = emptyList(),
    navigateSession: (String) -> Unit = {},
    onPlainTap: (() -> Unit)? = null,
    onQuoteClick: (String, String) -> Unit = { _, _ -> },
) {
    val colors = LodyTheme.colors
    var expanded by rememberSaveable(entry.id) { mutableStateOf(false) }
    var lastQuoteExpandSerial by rememberSaveable(entry.id) { mutableIntStateOf(0) }
    val quoteExpandTarget = LocalQuoteExpandTarget.current
    LaunchedEffect(quoteExpandTarget) {
        if (quoteExpandTarget != null && quoteExpandTarget.first == entry.id && quoteExpandTarget.second != lastQuoteExpandSerial) {
            lastQuoteExpandSerial = quoteExpandTarget.second
            if (!expanded) expanded = true
        }
    }
    var lastFindExpandSerial by remember(entry.id) { mutableIntStateOf(0) }
    val findExpandTarget = LocalFindExpandUserTarget.current
    LaunchedEffect(findExpandTarget) {
        if (findExpandTarget != null && findExpandTarget.first == entry.id && findExpandTarget.second != lastFindExpandSerial) {
            lastFindExpandSerial = findExpandTarget.second
            if (!expanded) expanded = true
        }
    }
    val userFindContext = LocalTranscriptFindState.current?.blockContext(entry.id)
    val userFindRowAnchor = if (userFindContext?.activeMatch != null) remember(entry.id) { FindRowAnchor() } else null
    var overflowing by remember(entry.text) { mutableStateOf(false) }
    var menu by remember(entry.id) { mutableStateOf(false) }
    val highlighted = LocalQuoteHighlightKey.current == entry.id
    val highlightTint by animateColorAsState(
        targetValue = if (highlighted) colors.accentSubtle else Color.Transparent,
        animationSpec = tween(durationMillis = if (highlighted) 180 else 500),
        label = "quoteHighlight",
    )
    val agentAuthor = entry.who.agent
    val sourceSession = remember(agentAuthor?.sessionId, currentSessionId, relatedSessions) {
        agentAuthor?.sessionId?.takeIf { it.isNotBlank() && it != currentSessionId }?.let { SessionRelations.target(it, relatedSessions) }
    }
    // Pictures the server can address render as tiles; the viewer pages through them.
    val images = entry.attachments.mapNotNull { it.turnImage }
    var imageViewer by rememberSaveable(entry.id) { mutableStateOf<Int?>(null) }
    // Picked pictures whose upload has not finished keep their local bytes; one viewer pages through them.
    val localImages = remember(entry.attachments) {
        entry.attachments.filter { it.turnImage == null && it.image && it.localUri != null }
            .mapIndexedNotNull { index, attachment -> attachment.localPicture(index) }
    }
    var localViewer by rememberSaveable(entry.id) { mutableStateOf<Int?>(null) }
    val segments = remember(entry.text, entry.references, entry.quotes) { MessageQuotes.segments(entry.text, entry.references, entry.quotes) }
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    val hasBubble = entry.text.isNotBlank() || entry.quotes.isNotEmpty()
    val openMenu = {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        menu = true
    }
    val userMessageMenu: @Composable () -> Unit = {
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.message_copy)) },
                leadingIcon = { Icon(LodyIcons.Copy, contentDescription = null) },
                enabled = entry.text.isNotBlank(),
                onClick = { clipboard.setText(AnnotatedString(entry.text)); menu = false },
            )
            // Editing resends text alone, so a turn with quotes is not offered for it.
            if (entry.id == actions.editable && entry.quotes.isEmpty()) DropdownMenuItem(
                text = { Text(stringResource(R.string.message_edit)) },
                leadingIcon = { Icon(LodyIcons.Edit, contentDescription = null) },
                onClick = { menu = false; actions.edit(entry.id) },
            )
            if (entry.delivery == Delivery.Unknown && onForgetPending != null && !isRecovering) DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_forget_action), color = colors.dangerDefault) },
                leadingIcon = { LodyMenuIcon(LodyIcons.Trash, tint = colors.dangerDefault) },
                onClick = { menu = false; onForgetPending(entry.id) },
            )
        }
    }
    val userBody: @Composable () -> Unit = {
    BoxWithConstraints {
        // iOS measures the whole user label at the width the bubble actually gets; the row's
        // horizontal insets, the avatar and one gap come off the window width first, so a phone
        // bubble measures at roughly 320 dp rather than the tablet's 648 dp cap.
        val columnWidth = (maxWidth - LodySpacing.sm - LodySpacing.sm - LodySpacing.sm - UserAvatarSize)
            .coerceAtLeast(0.dp)
        val textWidthDp = (minOf(columnWidth, LodyLayout.readableMaxWidth) - LodySpacing.lg - LodySpacing.lg)
            .coerceAtLeast(0.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (userFindRowAnchor != null) Modifier.onGloballyPositioned { userFindRowAnchor.coords = it } else Modifier)
                .background(highlightTint, RoundedCornerShape(LodyRadius.md))
                .padding(horizontal = LodySpacing.sm)
                .padding(top = LodySpacing.md, bottom = LodySpacing.md),
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm, Alignment.End),
            verticalAlignment = Alignment.Top,
        ) {
            Column(Modifier.weight(1f, fill = false), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                Row(
                    Modifier.height(UserHeaderHeight).padding(end = LodySpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    DeliveryMark(entry.delivery)
                    if (entry.delivery == Delivery.Waiting) Text(stringResource(R.string.chat_delivery_waiting_connection), style = LodyTheme.typography.footnote, color = colors.textTertiary, maxLines = 1)
                    if (entry.who.time.isNotEmpty()) Text(entry.who.time, style = LodyTheme.typography.footnote, color = colors.textTertiary, maxLines = 1)
                    if (sourceSession != null) {
                        val openSourceLabel = stringResource(R.string.chat_message_author_source)
                        val sourceTitle = sourceSession.title.trim()
                        val displayLabel = sourceTitle.ifEmpty { openSourceLabel }
                        val accessibleLabel = if (sourceTitle.isEmpty()) openSourceLabel else "$openSourceLabel: $sourceTitle"
                        Row(
                            Modifier
                                .widthIn(max = 132.dp)
                                .clip(RoundedCornerShape(LodyRadius.sm))
                                .semantics { contentDescription = accessibleLabel }
                                .clickable(role = Role.Button) { navigateSession(sourceSession.id) }
                                .padding(horizontal = LodySpacing.xxs),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Icon(LodyIcons.CornerLeftUp, contentDescription = null, tint = colors.textTertiary, modifier = Modifier.size(12.dp))
                            Text(displayLabel, style = LodyTheme.typography.footnote, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text("\u00B7", style = LodyTheme.typography.footnote, color = colors.textTertiary, maxLines = 1)
                    }
                    Text(
                        entry.who.name,
                        style = LodyTheme.typography.footnote,
                        color = colors.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (sourceSession != null) Modifier.widthIn(max = 120.dp) else Modifier,
                    )
                }
                // Attachments sit above the bubble, trailing-aligned: a picture tile when its bytes
                // are addressable — or still held locally from the picker — otherwise a name + kind chip.
                if (entry.attachments.isNotEmpty()) {
                    val attachmentRow: @Composable () -> Unit = {
                        @OptIn(ExperimentalLayoutApi::class)
                        FlowRow(
                            Modifier.widthIn(max = LodyLayout.readableMaxWidth),
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                        ) {
                            val files = LocalSessionFiles.current
                            val localVideoPlayer = LocalVideoPlayer.current
                            val localContext = androidx.compose.ui.platform.LocalContext.current
                            val onEditMessage = if (entry.id == actions.editable && entry.quotes.isEmpty()) {
                                { actions.edit(entry.id) }
                            } else {
                                null
                            }
                            val fallbackChipModifier = if (!hasBubble) {
                                Modifier
                                    .clip(RoundedCornerShape(LodyRadius.md))
                                    .combinedClickable(
                                        onClick = { onPlainTap?.invoke() },
                                        onLongClick = openMenu,
                                    )
                            } else {
                                Modifier
                            }
                            var picture = 0
                            var localTile = 0
                            entry.attachments.forEach { attachment ->
                                val image = attachment.turnImage
                                val local = attachment.localUri
                                val isLocalVideo = local != null && !attachment.image &&
                                    SessionFiles.isVideo(SessionFileRef("", attachment.name, mimeType = attachment.mimeType))
                                if (image != null) {
                                    // Open by position: structurally equal images must not all page to the first.
                                    val index = picture++
                                    AttachmentImageTile(image, onClick = { imageViewer = index }, onEditMessage = onEditMessage)
                                } else if (local != null && attachment.image) {
                                    val index = localTile++
                                    LocalAttachmentImageTile(
                                        local, attachment.name,
                                        fallback = { AttachmentChip(attachment.name, attachment.image, fallbackChipModifier) },
                                        onClick = { localViewer = index },
                                        onEditMessage = onEditMessage,
                                    )
                                } else if (isLocalVideo) {
                                    val localUriString = local!!
                                    val parsedLocalUri = remember(localUriString) { android.net.Uri.parse(localUriString) }
                                    val openLocal = {
                                        localVideoPlayer?.invoke(
                                            VideoPlayerTarget.Local(
                                                uri = parsedLocalUri,
                                                fileName = attachment.name,
                                                mimeType = attachment.mimeType.orEmpty(),
                                            ),
                                        )
                                    }
                                    val cardModifier = when {
                                        localVideoPlayer != null && !hasBubble -> Modifier
                                            .clip(RoundedCornerShape(LodyRadius.lg))
                                            .combinedClickable(
                                                role = Role.Button,
                                                onClick = { openLocal() },
                                                onLongClick = openMenu,
                                            )
                                        localVideoPlayer != null -> Modifier
                                            .clip(RoundedCornerShape(LodyRadius.lg))
                                            .clickable(role = Role.Button) { openLocal() }
                                        else -> fallbackChipModifier
                                    }
                                    VideoAttachmentCard(
                                        fileName = attachment.name,
                                        sizeBytes = null,
                                        mimeType = attachment.mimeType,
                                        localUri = parsedLocalUri,
                                        isSending = entry.delivery == Delivery.Sending,
                                        modifier = cardModifier,
                                    )
                                } else {
                                    val file = attachment.file
                                    if (file != null && file.video) {
                                        val cardModifier = when {
                                            files != null && !hasBubble -> Modifier
                                                .clip(RoundedCornerShape(LodyRadius.lg))
                                                .combinedClickable(
                                                    role = Role.Button,
                                                    onClick = { files.open(file) },
                                                    onLongClick = openMenu,
                                                )
                                            files != null -> Modifier
                                                .clip(RoundedCornerShape(LodyRadius.lg))
                                                .clickable(role = Role.Button) { files.open(file) }
                                            else -> fallbackChipModifier
                                        }
                                        VideoAttachmentCard(
                                            fileName = file.fileName,
                                            sizeBytes = file.sizeBytes,
                                            mimeType = file.mimeType,
                                            remoteCoverKey = files?.videoCoverKey(file),
                                            modifier = cardModifier,
                                        )
                                    } else {
                                        val chipModifier = when {
                                            files != null && file != null && !hasBubble -> Modifier
                                                .clip(RoundedCornerShape(LodyRadius.md))
                                                .combinedClickable(
                                                    role = Role.Button,
                                                    onClick = { files.open(file) },
                                                    onLongClick = openMenu,
                                                )
                                            files != null && file != null -> Modifier
                                                .clip(RoundedCornerShape(LodyRadius.md))
                                                .clickable(role = Role.Button) { files.open(file) }
                                            else -> fallbackChipModifier
                                        }
                                        AttachmentChip(
                                            attachment.name, attachment.image,
                                            chipModifier,
                                            trailing = if (files != null && file != null && file.id in files.busy) ({ app.lody.android.designsystem.LodyLoadingIndicator(Modifier.size(LodyIconSize.sm)) }) else null,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (hasBubble) {
                        attachmentRow()
                    } else {
                        // Attachment-only turns have no text bubble, so anchor the message menu on
                        // the attachments block without capturing the header or overlapping chip/tile semantics.
                        Box {
                            attachmentRow()
                            userMessageMenu()
                        }
                    }
                }
                val bubbleShape = RoundedCornerShape(UserBubbleRadius)
                val bubble = Modifier
                    .widthIn(max = LodyLayout.readableMaxWidth)
                    .clip(bubbleShape)
                    .background(colors.bgUserBubble, bubbleShape)
                    .combinedClickable(
                        onClick = { onPlainTap?.invoke() },
                        onLongClick = openMenu,
                    )
                val lines = if (expanded) Int.MAX_VALUE else 6
                // A quoted turn is measured as one label, as iOS clips the whole user label: the quote
                // preview, the text and each comment share one six-line budget, so a long quote cannot
                // push the collapsed bubble past six lines without Show more.
                val density = LocalDensity.current
                val measurer = rememberTextMeasurer()
                val textWidth = with(density) { textWidthDp.roundToPx() }
                val quoteWidth = MessageQuotes.quoteTextWidth(textWidth, with(density) { (QuoteBarWidth + LodySpacing.sm).roundToPx() })
                val readingStyle = LodyTheme.typography.reading
                val lineCounts = if (entry.quotes.isEmpty() || expanded) emptyList() else remember(segments, textWidth, quoteWidth, density.fontScale, readingStyle) {
                    segments.map { segment ->
                        val (shown, width) = when (segment) {
                            // References render in Medium, which is wider; measure the same spans the
                            // label draws so the six-line split lands on the rendered line count.
                            is MessageQuotes.Segment.Plain -> referencedText(segment.text, segment.references) to textWidth
                            is MessageQuotes.Segment.Quote -> AnnotatedString(MessageQuotes.preview(segment.snapshot)) to quoteWidth
                        }
                        measurer.measure(shown, style = readingStyle, constraints = Constraints(maxWidth = width)).lineCount
                    }
                }
                val plainLines = if (expanded || entry.quotes.isNotEmpty() || entry.text.isBlank()) 0 else remember(entry.text, entry.references, textWidth, density.fontScale, readingStyle) {
                    measurer.measure(referencedText(entry.text, entry.references), style = readingStyle, constraints = Constraints(maxWidth = textWidth)).lineCount
                }
                val caps = if (lineCounts.isEmpty()) emptyList() else MessageQuotes.collapsedLineCaps(lineCounts)
                // Measured before layout, so the disclosure and the bubble's width are settled on the
                // first frame instead of snapping wider when `onTextLayout` reports overflow.
                val cut = if (entry.quotes.isEmpty()) !expanded && plainLines > lines else lineCounts.indices.any { (caps.getOrNull(it) ?: 0) < lineCounts[it] }
                val disclosureShown = overflowing || cut || expanded
                // iOS insets the text 10 pt from the bubble and lets the 44 pt disclosure row reach
                // the bubble's bottom edge, so the control hugs the gray background.
                val body = Modifier.padding(
                    start = LodySpacing.lg, end = LodySpacing.lg, top = LodySpacing.lg,
                    bottom = if (disclosureShown) 0.dp else LodySpacing.lg,
                )
                val disclosure: @Composable () -> Unit = {
                    if (disclosureShown) UserMessageDisclosure(expanded) { expanded = !expanded }
                }
                if (entry.quotes.isEmpty()) {
                    if (entry.text.isNotBlank()) {
                        Box {
                            Column(bubble) {
                                ReferenceText(entry.text, entry.references, lines, { if (!expanded) overflowing = it }, body, findLeafKey = 0L)
                                disclosure()
                            }
                            userMessageMenu()
                        }
                    }
                } else {
                    Box {
                        Column(bubble) {
                            // Quote blocks read as their snapshot (bar, secondary ink, iOS's preview), and a
                            // tap opens the whole snapshot in a sheet.
                            Column(body) {
                                segments.forEachIndexed { index, segment ->
                                    val cap = if (expanded) Int.MAX_VALUE else caps.getOrNull(index) ?: return@forEachIndexed
                                    val gap = Modifier.padding(top = when {
                                        index == 0 -> 0.dp
                                        segment is MessageQuotes.Segment.Plain && segment.comment -> LodySpacing.xs
                                        else -> LodySpacing.md
                                    })
                                    when (segment) {
                                        is MessageQuotes.Segment.Plain -> ReferenceText(segment.text, segment.references, cap, { if (!expanded && it) overflowing = true }, gap, findLeafKey = index.toLong())
                                        is MessageQuotes.Segment.Quote -> QuoteSnapshot(
                                            MessageQuotes.preview(segment.snapshot),
                                            gap.clip(RoundedCornerShape(LodyRadius.sm)).combinedClickable(onClick = { onQuoteClick(entry.id, segment.snapshot) }, onLongClick = openMenu),
                                            maxLines = cap,
                                            linked = true,
                                            onOverflow = { if (!expanded && it) overflowing = true },
                                            findLeafKey = index.toLong(),
                                        )
                                    }
                                }
                            }
                            disclosure()
                        }
                        userMessageMenu()
                    }
                }
                resolveUserDeliveryBanner(
                    delivery = entry.delivery,
                    guideDelivery = entry.guideDelivery,
                    canRetry = onRetryPending != null,
                    canForget = onForgetPending != null,
                    isRecovering = isRecovering,
                )?.let { banner ->
                    UserDeliveryBanner(
                        banner = banner,
                        onRetry = onRetryPending?.let { retry -> { retry(entry.id) } },
                        onForget = onForgetPending?.let { forget -> { forget(entry.id) } },
                    )
                }
                guideDeliveryStatus(entry.guideDelivery)?.let { status ->
                    Text(
                        stringResource(status.labelRes),
                        style = LodyTheme.typography.footnote,
                        color = if (status.attention) colors.textSecondary else colors.textTertiary,
                        modifier = Modifier.padding(end = LodySpacing.xs),
                    )
                }
            }
            // Beside the bubble's top: past the header line and the gap under it.
            if (agentAuthor != null) {
                AgentAuthorAvatar(
                    author = agentAuthor,
                    sourceSession = sourceSession,
                    onNavigateSession = navigateSession,
                    modifier = Modifier.padding(top = UserHeaderHeight + LodySpacing.xs),
                )
            } else {
                Avatar(entry.who.image, entry.who.name, UserAvatarSize, Modifier.padding(top = UserHeaderHeight + LodySpacing.xs))
            }
        }
    }
    }
    if (userFindContext != null) {
        CompositionLocalProvider(
            LocalBlockFindContext provides userFindContext,
            LocalFindRowAnchor provides userFindRowAnchor,
            content = userBody,
        )
    } else {
        userBody()
    }
    imageViewer?.takeIf { it in images.indices }?.let { start ->
        ImageViewer(images, start) { imageViewer = null }
    }
    localViewer?.takeIf { it in localImages.indices }?.let { start ->
        PendingImageViewer(localImages, start) { localViewer = null }
    }
}

@Composable
private fun AgentAuthorAvatar(
    author: MessageAuthor,
    sourceSession: app.lody.android.runtime.CatalogSession?,
    onNavigateSession: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    var detailsOpen by remember(author.sessionId, author.turnId) { mutableStateOf(false) }
    val detailsLabel = stringResource(R.string.chat_message_author_details, author.displayName)
    val visual = remember(author) { resolveAgentAuthorVisual(author) }

    Box(modifier) {
        Box(
            modifier = Modifier
                .size(UserAvatarSize)
                .clip(CircleShape)
                .background(colors.fillSecondary)
                .semantics { contentDescription = detailsLabel }
                .clickable(role = Role.Button) { detailsOpen = true },
            contentAlignment = Alignment.Center,
        ) {
            when (visual) {
                is AgentAuthorVisual.Emoji -> Text(visual.emoji, fontSize = 18.sp)
                is AgentAuthorVisual.Logo -> Icon(
                    painterResource(AgentLogoDrawables.getValue(visual.name)),
                    contentDescription = null,
                    tint = colors.iconPrimary,
                    modifier = Modifier.size(LodyIconSize.md),
                )
                AgentAuthorVisual.Terminal -> Icon(
                    LodyIcons.Terminal,
                    contentDescription = null,
                    tint = colors.iconPrimary,
                    modifier = Modifier.size(LodyIconSize.md),
                )
                is AgentAuthorVisual.Initial -> Text(
                    visual.letter,
                    style = LodyTheme.typography.subhead,
                    color = colors.textPrimary,
                )
            }
        }
        DropdownMenu(expanded = detailsOpen, onDismissRequest = { detailsOpen = false }) {
            Column(
                Modifier.widthIn(max = LodyLayout.readableMaxWidth).padding(LodySpacing.lg),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
            ) {
                Text(author.displayName, style = LodyTheme.typography.bodyEmphasis, color = colors.textPrimary)
                if (author.role != null) {
                    Text(author.name, style = LodyTheme.typography.footnote, color = colors.textSecondary)
                }
                author.model?.let { model ->
                    val modelLabel = if (model.source == "runtime") {
                        stringResource(R.string.chat_message_author_model, model.displayName)
                    } else {
                        stringResource(R.string.chat_message_author_configured_model, model.displayName)
                    }
                    Text(modelLabel, style = LodyTheme.typography.footnote, color = colors.textPrimary)
                }
                author.reasoningEffort?.takeIf { it.isNotBlank() }?.let { effort ->
                    Text(
                        stringResource(R.string.chat_message_author_reasoning, app.lody.android.runtime.rememberRunConfigLabels().effort(effort)),
                        style = LodyTheme.typography.footnote,
                        color = colors.textPrimary,
                    )
                }
                author.fastMode?.let { fast ->
                    val stateText = stringResource(if (fast) R.string.chat_message_author_on else R.string.chat_message_author_off)
                    Text(
                        stringResource(R.string.chat_message_author_fast, stateText),
                        style = LodyTheme.typography.footnote,
                        color = colors.textPrimary,
                    )
                }
                author.planMode?.let { plan ->
                    val stateText = stringResource(if (plan) R.string.chat_message_author_on else R.string.chat_message_author_off)
                    Text(
                        stringResource(R.string.chat_message_author_plan, stateText),
                        style = LodyTheme.typography.footnote,
                        color = colors.textPrimary,
                    )
                }
                if (sourceSession != null) {
                    Row(
                        Modifier
                            .padding(top = LodySpacing.xxs)
                            .clip(RoundedCornerShape(LodyRadius.sm))
                            .clickable(role = Role.Button) {
                                detailsOpen = false
                                onNavigateSession(sourceSession.id)
                            }
                            .padding(vertical = LodySpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                    ) {
                        Icon(LodyIcons.CornerLeftUp, contentDescription = null, tint = colors.accentFg, modifier = Modifier.size(LodyIconSize.sm))
                        Text(stringResource(R.string.chat_message_author_source), style = LodyTheme.typography.footnote, color = colors.accentFg)
                    }
                }
            }
        }
    }
}

/**
 * iOS's in-bubble disclosure for a folded user message: small secondary "Show more" / "Show less"
 * at the bubble's trailing edge, flush with the gray background's bottom edge. The text button
 * keeps the ripple on the label instead of across the whole row.
 */
@Composable
private fun UserMessageDisclosure(expanded: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = LodySpacing.sm).padding(horizontal = LodySpacing.lg),
        horizontalArrangement = Arrangement.End,
    ) {
        LodyTextButton(onClick = onToggle) {
            Text(
                stringResource(if (expanded) R.string.message_show_less else R.string.message_show_more),
                style = LodyTheme.typography.captionRegular,
                color = LodyTheme.colors.textSecondary,
            )
        }
    }
}

/** [text] with its references in Medium (and [color], when given), as the label draws it. */
private fun referencedText(
    text: String,
    references: List<app.lody.android.runtime.MessageReference>,
    color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
) = buildAnnotatedString {
    append(text)
    references.forEach { reference ->
        if (reference.start >= 0 && reference.end <= length && reference.end > reference.start)
            addStyle(SpanStyle(color = color, fontWeight = FontWeight.Medium), reference.start, reference.end)
    }
}

/** User text with its references read as the composer's chips: accent text on a rounded capsule behind each line's run. */
@Composable
private fun ReferenceText(
    text: String,
    references: List<app.lody.android.runtime.MessageReference>,
    maxLines: Int,
    onOverflow: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    findLeafKey: Long? = null,
) {
    val colors = LodyTheme.colors
    var layout by remember(text) { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    val annotated = remember(text, references, colors.accentOnSubtle) { referencedText(text, references, colors.accentOnSubtle) }
    val pillRanges = remember(references, colors.accentSubtle) {
        val style = app.lody.android.designsystem.LodyInlinePillStyles.reference(colors.accentSubtle)
        references.map { app.lody.android.designsystem.LodyInlinePillRange(it.start, it.end, style) }
    }
    val findHighlight = if (findLeafKey != null && LocalBlockFindContext.current != null) {
        rememberLeafFindHighlight(annotated, findLeafKey, layout)
    } else {
        LeafFindHighlight.None
    }
    Text(
        annotated,
        style = LodyTheme.typography.reading,
        color = colors.textPrimary,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layout = it; onOverflow(it.hasVisualOverflow) },
        modifier = modifier
            .then(findHighlight.trackModifier)
            .drawBehind {
                layout?.let { currentLayout ->
                    drawInlinePillRanges(currentLayout, pillRanges)
                    if (findHighlight.active) {
                        drawFindHighlights(currentLayout, findHighlight.matches, findHighlight.activeLocalIndex, findHighlight.accentColor)
                    }
                }
            },
    )
}

/** One attachment as a compact capsule: image or file glyph and the name (middle-truncated). */
@Composable
internal fun AttachmentChip(name: String, image: Boolean, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    val colors = LodyTheme.colors
    Row(
        modifier
            .heightIn(min = LodySize.controlSm)
            .widthIn(max = AttachmentChipMaxWidth)
            .background(colors.fillSecondary, RoundedCornerShape(LodyRadius.md))
            .padding(start = LodySpacing.sm, end = if (trailing == null) LodySpacing.md else LodySpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        Icon(if (image) LodyIcons.Image else LodyIcons.File, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
        Text(name, style = LodyTheme.typography.footnote, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.weight(1f, fill = false))
        trailing?.invoke()
    }
}

internal data class UserDeliveryPrimaryAction(
    val labelRes: Int,
)

internal data class UserDeliveryBannerState(
    val statusRes: Int,
    val primaryAction: UserDeliveryPrimaryAction?,
    val showMoreMenu: Boolean,
    val inProgress: Boolean = false,
)

/**
 * Resolves the integrated delivery banner beneath a user bubble for [Delivery.Unknown] and
 * [Delivery.Failed] when no guide-delivery status is shown.
 */
internal fun resolveUserDeliveryBanner(
    delivery: Delivery,
    guideDelivery: String?,
    canRetry: Boolean,
    canForget: Boolean,
    isRecovering: Boolean,
): UserDeliveryBannerState? {
    if (guideDelivery != null) return null
    val recovering = isRecovering && canRetry
    return when (delivery) {
        Delivery.Unknown -> if (recovering) {
            UserDeliveryBannerState(
                statusRes = R.string.chat_recover_checking,
                primaryAction = null,
                showMoreMenu = false,
                inProgress = true,
            )
        } else {
            UserDeliveryBannerState(
                statusRes = R.string.chat_delivery_unknown,
                primaryAction = if (canRetry) {
                    UserDeliveryPrimaryAction(labelRes = R.string.chat_recover_action)
                } else {
                    null
                },
                showMoreMenu = canForget,
                inProgress = false,
            )
        }
        Delivery.Failed -> if (recovering) {
            UserDeliveryBannerState(
                statusRes = R.string.chat_error_retrying,
                primaryAction = null,
                showMoreMenu = false,
                inProgress = true,
            )
        } else {
            UserDeliveryBannerState(
                statusRes = R.string.chat_delivery_failed,
                primaryAction = if (canRetry) {
                    UserDeliveryPrimaryAction(labelRes = R.string.chat_retry)
                } else {
                    null
                },
                showMoreMenu = false,
                inProgress = false,
            )
        }
        else -> null
    }
}

/**
 * Integrated delivery status and recovery banner anchored below a user bubble.
 * Keeps actions pinned to the trailing edge on one line; when horizontal room is tight, the
 * leading status copy wraps up to two lines without splitting the capsule.
 */
@Composable
private fun UserDeliveryBanner(
    banner: UserDeliveryBannerState,
    onRetry: (() -> Unit)?,
    onForget: (() -> Unit)?,
) {
    val colors = LodyTheme.colors
    val background = colors.fillTertiary
    val statusIconTint = colors.iconSecondary
    val statusTextColor = colors.textSecondary
    val actionColor = colors.accentFg
    val action = banner.primaryAction?.takeIf { onRetry != null }
    val showMore = banner.showMoreMenu && onForget != null
    var moreMenu by remember { mutableStateOf(false) }
    LaunchedEffect(showMore) {
        if (!showMore) moreMenu = false
    }
    val verticalPadding = if (banner.inProgress) LodySpacing.xs + LodySpacing.xxs else LodySpacing.xs

    Box(
        modifier = Modifier
            .widthIn(max = LodyLayout.readableMaxWidth)
            .clip(RoundedCornerShape(LodyRadius.lg))
            .background(background)
            .padding(
                start = LodySpacing.md,
                end = if (showMore) LodySpacing.xs else LodySpacing.md,
                top = verticalPadding,
                bottom = verticalPadding,
            ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            Row(
                modifier = Modifier.weight(1f, fill = false),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(
                    if (banner.inProgress) LodySpacing.xs + LodySpacing.xxs else LodySpacing.xs,
                ),
            ) {
                if (banner.inProgress) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(LodyIconSize.xs + LodySpacing.xxs),
                        color = actionColor,
                        strokeWidth = LodyStroke.strong,
                        trackColor = actionColor.copy(alpha = 0.18f),
                    )
                    Text(
                        stringResource(banner.statusRes),
                        style = LodyTheme.typography.caption,
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Icon(
                        LodyIcons.Alert,
                        contentDescription = null,
                        tint = statusIconTint,
                        modifier = Modifier.size(LodyIconSize.sm),
                    )
                    Text(
                        stringResource(banner.statusRes),
                        style = LodyTheme.typography.captionRegular,
                        color = statusTextColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!banner.inProgress && (action != null || showMore)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
                ) {
                    if (action != null && onRetry != null) {
                        val actionInteraction = remember { MutableInteractionSource() }
                        Text(
                            stringResource(action.labelRes),
                            style = LodyTheme.typography.caption,
                            color = actionColor,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .lodyTactilePress(actionInteraction, pressedScale = 0.96f)
                                .clip(RoundedCornerShape(LodyRadius.sm))
                                .clickable(
                                    interactionSource = actionInteraction,
                                    indication = LocalIndication.current,
                                    role = Role.Button,
                                    onClick = onRetry,
                                )
                                .padding(horizontal = LodySpacing.xs, vertical = LodySpacing.xxs),
                        )
                    }
                    if (showMore && onForget != null) {
                        Box {
                            val moreInteraction = remember { MutableInteractionSource() }
                            Box(
                                modifier = Modifier
                                    .lodyTactilePress(moreInteraction, pressedScale = 0.90f)
                                    .clip(CircleShape)
                                    .clickable(
                                        interactionSource = moreInteraction,
                                        indication = LocalIndication.current,
                                        role = Role.Button,
                                        onClick = { moreMenu = true },
                                    )
                                    .padding(LodySpacing.xs),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    LodyIcons.More,
                                    contentDescription = stringResource(R.string.bar_more),
                                    tint = colors.iconSecondary,
                                    modifier = Modifier.size(LodyIconSize.sm),
                                )
                            }
                            DropdownMenu(
                                expanded = moreMenu && showMore,
                                onDismissRequest = { moreMenu = false },
                                offset = DpOffset(-LodySpacing.xs, LodySpacing.xxs),
                                shape = RoundedCornerShape(LodyRadius.lg),
                                contentPadding = PaddingValues(LodySpacing.none),
                                minWidth = LodySpacing.none,
                                morphFromAnchor = false,
                            ) {
                                val itemInteraction = remember { MutableInteractionSource() }
                                Row(
                                    modifier = Modifier
                                        .lodyTactilePress(itemInteraction, pressedScale = 0.96f)
                                        .clip(RoundedCornerShape(LodyRadius.md))
                                        .clickable(
                                            interactionSource = itemInteraction,
                                            indication = LocalIndication.current,
                                            role = Role.Button,
                                            onClick = {
                                                moreMenu = false
                                                onForget()
                                            },
                                        )
                                        .padding(
                                            horizontal = LodySpacing.md,
                                            vertical = LodySpacing.xs + LodySpacing.xxs,
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs + LodySpacing.xxs),
                                ) {
                                    Icon(
                                        LodyIcons.Trash,
                                        contentDescription = null,
                                        tint = colors.dangerDefault,
                                        modifier = Modifier.size(LodyIconSize.sm),
                                    )
                                    Text(
                                        stringResource(R.string.chat_forget_action),
                                        style = LodyTheme.typography.label,
                                        color = colors.dangerDefault,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val AttachmentChipMaxWidth = LodySize.controlLg * 5
// The delivery mark's 24 dp live tier sets the header line; the avatar clears it by the same gap.
private val UserHeaderHeight = LodyIconSize.lg
private val UserAvatarSize = LodySize.avatarLg - LodySpacing.xs
private val UserBubbleRadius = LodySpacing.xl

/** Web's delivery mark: a check once the agent picked the turn up, an open circle before. */
@Composable
internal fun DeliveryMark(delivery: Delivery) {
    val colors = LodyTheme.colors
    val size = LodyIconSize.xs
    val liveSize = LodyIconSize.lg
    val label = stringResource(
        when (delivery) {
            Delivery.Waiting -> R.string.chat_delivery_waiting_connection
            Delivery.Sending -> R.string.chat_delivery_sending
            Delivery.Sent -> R.string.chat_delivery_sent
            Delivery.Queued -> R.string.chat_delivery_queued
            Delivery.Seen -> R.string.chat_delivery_seen
            Delivery.Failed -> R.string.chat_delivery_failed
            Delivery.Unknown -> R.string.chat_delivery_unknown
        },
    )
    val mark = Modifier.size(size).semantics { contentDescription = label }
    when (delivery) {
        Delivery.Waiting, Delivery.Sending -> app.lody.android.designsystem.LodyLoadingIndicator(
            Modifier.size(liveSize).semantics { contentDescription = label },
        )
        Delivery.Seen -> Icon(LodyIcons.StateDone, contentDescription = label, tint = colors.iconSecondary, modifier = Modifier.size(size))
        Delivery.Unknown -> Icon(LodyIcons.Alert, contentDescription = label, tint = colors.iconSecondary, modifier = Modifier.size(size))
        Delivery.Failed -> Icon(LodyIcons.Alert, contentDescription = label, tint = colors.iconSecondary, modifier = Modifier.size(size))
        Delivery.Queued -> Icon(LodyIcons.StateWaiting, contentDescription = label, tint = colors.iconSecondary, modifier = Modifier.size(size))
        Delivery.Sent -> Box(mark.padding(LodySpacing.xxs).border(LodyStroke.default, colors.iconSecondary, CircleShape))
    }
}

/**
 * One top-level Markdown block on design-system tokens, rendered synchronously from
 * [ChatMarkdownStore] so scroll-in never starts in `State.Loading` (0 dp height) and never
 * triggers `animateContentSize()` overlap.
 */
@Composable
fun MarkdownBlock(text: String, modifier: Modifier = Modifier, secondary: Boolean = false, findBlockKey: String? = null) {
    val parsed = remember(text) { ChatMarkdownStore.getOrParse(text) }
    MarkdownBlock(parsed, modifier, secondary, findBlockKey)
}

@Composable
internal fun MarkdownBlock(
    parsed: ParsedMarkdownBlock,
    modifier: Modifier = Modifier,
    secondary: Boolean = false,
    findBlockKey: String? = null,
    genuiSurfaceId: String? = null,
    genuiStreaming: Boolean = false,
) {
    val genui = parsed.genuiFence
    val genuiHtml = parsed.genuiHtmlFence
    val mermaid = parsed.mermaidSource
    when {
        genui != null -> {
            GenuiBlock(
                surfaceId = genuiSurfaceId ?: "code:${genui.source}",
                source = genui.source,
                streaming = genuiStreaming || !genui.closed,
                modifier = modifier,
            ) {
                MarkdownText(parsed, modifier, secondary)
            }
        }
        genuiHtml != null -> {
            GenuiHtmlBlock(
                surfaceId = genuiSurfaceId ?: "html:${genuiHtml.source.hashCode()}",
                source = genuiHtml.source,
                streaming = genuiStreaming || !genuiHtml.closed,
                modifier = modifier,
            ) {
                MarkdownText(parsed, modifier, secondary)
            }
        }
        mermaid != null -> {
            MermaidBlock(mermaid, modifier) { MarkdownText(parsed, modifier, secondary) }
        }
        else -> {
            val blockFind = if (findBlockKey != null) LocalTranscriptFindState.current?.blockContext(findBlockKey) else null
            if (blockFind != null) {
                CompositionLocalProvider(LocalBlockFindContext provides blockFind) {
                    MarkdownText(parsed, modifier, secondary)
                }
            } else {
                MarkdownText(parsed, modifier, secondary)
            }
        }
    }
}

private fun ParsedMarkdownBlock.toRenderState(): MarkdownRenderState.Success {
    (cachedRenderState as? MarkdownRenderState.Success)?.let { return it }
    return MarkdownRenderState.Success(
        node = node,
        content = text,
        linksLookedUp = false,
        referenceLinkHandler = ReferenceLinkHandlerImpl(),
    ).also { cachedRenderState = it }
}

@Composable
private fun MarkdownText(parsed: ParsedMarkdownBlock, modifier: Modifier, secondary: Boolean) {
    val renderState = parsed.toRenderState()
    val hoisted = if (secondary) LocalLodyMarkdownBundleSecondary.current else LocalLodyMarkdownBundlePrimary.current
    val body: @Composable () -> Unit = {
        if (hoisted != null) {
            if (secondary) {
                ProvideLodyMarkdownLocals(hoisted) {
                    MarkdownSuccess(
                        state = renderState,
                        components = hoisted.components,
                        modifier = modifier.fillMaxWidth(),
                    )
                }
            } else {
                // Primary transcript locals are already provided once at ChatTranscript root.
                MarkdownSuccess(
                    state = renderState,
                    components = hoisted.components,
                    modifier = modifier.fillMaxWidth(),
                )
            }
        } else {
            // Standalone callers (plans, file previews, operation reply sheets, probes).
            val bundle = rememberLodyMarkdownStyleBundle(secondary)
            ProvideLodyMarkdownLocals(bundle) {
                MarkdownSuccess(
                    state = renderState,
                    components = bundle.components,
                    modifier = modifier.fillMaxWidth(),
                )
            }
        }
    }
    if (parsed.isStreamingTail) {
        CompositionLocalProvider(LocalLodyActiveParsedBlock provides parsed, content = body)
    } else {
        body()
    }
}
