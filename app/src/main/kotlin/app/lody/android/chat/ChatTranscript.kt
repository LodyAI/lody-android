package app.lody.android.chat

import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lody.android.R
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodySize
import app.lody.android.home.AgentLogo
import app.lody.android.home.AgentLogoDrawables
import app.lody.android.home.Avatar
import app.lody.android.runtime.MessageAuthor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.platform.LocalHapticFeedback
import app.lody.android.runtime.TurnItem
import app.lody.android.runtime.StepDetail
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.model.rememberMarkdownState
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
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

    data class User(
        override val id: String, val text: String, val who: TurnIdentity, val delivery: Delivery = Delivery.Sent,
        val attachments: List<app.lody.android.runtime.MessageAttachment> = emptyList(),
        val references: List<app.lody.android.runtime.MessageReference> = emptyList(),
        /** Quote blocks in [text], each shown as its snapshot. */
        val quotes: List<app.lody.android.runtime.MessageQuoteBlock> = emptyList(),
    ) : ChatEntry
    /**
     * An agent turn laid out like web's: prose, thought / tool groups, and for a finished turn
     * the "Worked for …" fold above its answer ([TurnLayout]). [prose] holds each prose item's
     * Markdown blocks (answer text, DSH thoughts, proposed plans) by item id. Web shows no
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
    ) : ChatEntry {
        companion object {
            /** A turn that is only prose (the stream probe, older projections). */
            fun prose(id: String, markdown: MarkdownBlocks, who: TurnIdentity, working: Boolean = false) = Assistant(
                id,
                TurnLayout.build(id, listOf(TurnItem.Text(id, "")), finished = !working, showThoughts = false),
                mapOf(id to markdown), who, working = working,
            )
        }
    }
}

/**
 * The chat transcript. Every Markdown block is its own lazy item keyed by message and
 * block index, so a streaming reply only re-renders its tail block. The list follows new
 * content while the reader is at the bottom and stops when they scroll up.
 */
@Composable
fun ChatTranscript(
    entries: List<ChatEntry>,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    state: LazyListState = rememberLazyListState(initialFirstVisibleItemIndex = Int.MAX_VALUE),
    scrollToLatest: Int = 0,
    historyHasMore: Boolean = false,
    historyLoading: Boolean = false,
    loadEarlier: (suspend () -> Unit)? = null,
    onForgetPending: ((String) -> Unit)? = null,
    onRetryPending: ((String) -> Unit)? = null,
    retryablePendingIds: Set<String> = emptySet(),
    actions: MessageActionState = MessageActionState(),
    currentSessionId: String = "",
    relatedSessions: List<app.lody.android.runtime.CatalogSession> = emptyList(),
    navigateSession: (String) -> Unit = {},
    /** Opens a step's detail; null where there is no runtime (previews, the stream probe). */
    loadDetail: (suspend (entryId: String, itemId: String) -> StepDetail)? = null,
    /** Opens a changed file's diff for a turn; null where there is no runtime. */
    loadDiff: (suspend (entryId: String, path: String) -> app.lody.android.runtime.FileDiff)? = null,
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
    /** Multi-turn selection mode for Share as image; null during ordinary reading. */
    shareSelection: TranscriptShareSelection? = null,
    /** Fine-grained remote execution phase (cloning, resuming, starting agent, finalizing). */
    liveStatusLabel: String? = null,
) {
    // Only an actual drag leaves follow mode. Programmatic positioning and IME layout
    // changes must not look like the reader scrolled away from the end.
    var following by remember(state) { mutableStateOf(true) }
    val canLoadEarlier by rememberUpdatedState(historyHasMore && !historyLoading)
    val requestEarlier by rememberUpdatedState(loadEarlier)
    val historyScope = rememberCoroutineScope()
    LaunchedEffect(state) {
        state.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) following = false
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { !following && canLoadEarlier && state.firstVisibleItemIndex <= 2 }
            .collect { shouldLoad ->
                if (shouldLoad) try { requestEarlier?.invoke() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { }
            }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress to state.canScrollForward }
            .collect { (scrolling, more) -> if (scrolling && !more) following = true }
    }
    LaunchedEffect(state, scrollToLatest) {
        if (scrollToLatest == 0) return@LaunchedEffect
        following = true
        val last = state.layoutInfo.totalItemsCount - 1
        if (last >= 0) state.animateScrollToItem(last)
    }
    LaunchedEffect(state) {
        // Observe measured geometry, not the previous frame's item count. This also
        // follows growing text and each IME/composer resize while staying at the end.
        snapshotFlow {
            val layout = state.layoutInfo
            val tail = layout.visibleItemsInfo.lastOrNull()
            FollowLayout(following, state.isScrollInProgress, state.canScrollForward,
                layout.totalItemsCount, layout.viewportEndOffset, layout.afterContentPadding,
                tail?.index, tail?.offset, tail?.size)
        }.collect { layout ->
            if (layout.follow && !layout.scrolling && layout.more && layout.count > 0)
                state.scrollToItem(layout.count - 1)
        }
    }
    // Disclosure state for the screen's life: worked folds and activity groups, by key.
    val open = remember { mutableStateMapOf<String, Boolean>() }
    val haptics = LocalHapticFeedback.current
    // The list's row keys in order, recorded as its content is built, so a toggled row can be
    // found by index even after the rows around it change.
    val keys = remember { KeyOrder() }
    // A toggled disclosure keeps its place on screen: content opens and closes below it. The
    // list only pins its FIRST visible row by key; when a fold removes that row (reading inside
    // an open group, then closing it) it falls back to an index and the page jumps.
    var anchor by remember { mutableStateOf<Anchor?>(null) }
    val toggle: (String, Boolean) -> Unit = { key, value ->
        following = false
        haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
        val row = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
        if (row != null) anchor = Anchor(key, row.offset, (anchor?.serial ?: 0) + 1)
        open[key] = value
    }
    LaunchedEffect(anchor) {
        val target = anchor ?: return@LaunchedEffect
        // Wait for the layout that applies the toggle, then put the row back where it was.
        withFrameNanos { }
        val index = keys.indexOf(target.key)
        if (index < 0) return@LaunchedEffect
        val now = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == target.key }
        if (now != null) {
            if (now.offset != target.offset) state.scrollBy((now.offset - target.offset).toFloat())
        } else {
            state.scrollToItem(index)
            state.scrollBy(-target.offset.toFloat())
        }
    }
    // A permission request that newly waits on the reader is brought into view once, when it is
    // not already fully on screen, and the list then stops following so it stays there.
    val announced = remember { HashSet<Any>() }
    LaunchedEffect(entries) {
        withFrameNanos { }
        val fresh = keys.pending.firstOrNull { it !in announced } ?: return@LaunchedEffect
        announced.addAll(keys.pending)
        val index = keys.indexOf(fresh)
        if (index < 0) return@LaunchedEffect
        val layout = state.layoutInfo
        val row = layout.visibleItemsInfo.firstOrNull { it.key == fresh }
        val shown = row != null && row.offset >= 0 && row.offset + row.size <= layout.viewportEndOffset - layout.afterContentPadding
        if (!shown) {
            following = false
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
        if (files.isNotEmpty()) FilesSheet(id, files, loadDiff) { shownFiles = null }
    }
    shownTasks?.let { id ->
        val tasks = entries.firstOrNull { it.id == id }.let { it as? ChatEntry.Assistant }?.layout?.tasks.orEmpty()
        // Tasks that left the transcript just leave the sheet closed.
        if (tasks.isNotEmpty()) TasksSheet(tasks) { shownTasks = null }
    }
    LazyColumn(modifier, state = state, contentPadding = contentPadding) content@{
        keys.reset()
        if (historyHasMore || historyLoading) {
            keys.add("history-earlier")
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
        with(KeyRecorder(this@content, keys)) {
            transcriptRows(
                entries, open, toggle, details, openTasks, openFiles, actions, currentSessionId,
                relatedSessions, navigateSession, onForgetPending, onRetryPending, retryablePendingIds, meId, decideProposal,
                inspectProposal, openSchedule, proposalReads, failureActions, respondPermission, shareSelection, liveStatusLabel,
            )
            if (liveStatusLabel != null && entries.isNotEmpty() && entries.none { it is ChatEntry.Assistant && it.working }) {
                item(key = "session#live-status", contentType = "live") {
                    LiveStatus(thinking = false, modifier = Modifier.animateItem(), statusLabel = liveStatusLabel)
                }
            }
        }
        // A small stable end anchor avoids enormous scroll offsets and measuring the
        // whole final Markdown block merely to discover its bottom.
        item(key = "transcript-end", contentType = "end") { Spacer(Modifier.height(LodySpacing.xxs)) }
    }
}

private data class FollowLayout(
    val follow: Boolean, val scrolling: Boolean, val more: Boolean, val count: Int,
    val viewportEnd: Int, val afterContentPadding: Int,
    val tailIndex: Int?, val tailOffset: Int?, val tailSize: Int?,
)

/** A toggled row and its offset from the list's top before the toggle; [serial] re-runs equal toggles. */
private data class Anchor(val key: Any, val offset: Int, val serial: Int)

/** Row keys in list order; rebuilt whenever the list content is. */
private class KeyOrder {
    private val keys = ArrayList<Any>()
    private var index = HashMap<Any, Int>()
    /** Rows whose permission request waits on the reader, in list order. */
    val pending = ArrayList<Any>()
    fun reset() { keys.clear(); index = HashMap(); pending.clear() }
    fun add(key: Any?) { if (key != null) { index[key] = keys.size }; keys += key ?: Unit }
    fun indexOf(key: Any): Int = index[key] ?: -1
}

/** Records each row's key on its way into the real scope. */
private class KeyRecorder(private val scope: LazyListScope, private val keys: KeyOrder) : LazyListScope by scope {
    override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        keys.add(key)
        if (contentType == PendingPermissionRow && key != null) keys.pending += key
        scope.item(key, contentType, content)
    }

    override fun items(
        count: Int,
        key: ((index: Int) -> Any)?,
        contentType: (index: Int) -> Any?,
        itemContent: @Composable LazyItemScope.(index: Int) -> Unit,
    ) {
        repeat(count) { keys.add(key?.invoke(it)) }
        scope.items(count, key, contentType, itemContent)
    }
}

private fun LazyListScope.transcriptRows(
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
    meId: String?,
    decideProposal: ProposalDecider?,
    inspectProposal: ProposalInspector?,
    openSchedule: ((String) -> Unit)?,
    proposalReads: Int,
    failureActions: FailureActions?,
    respondPermission: PermissionResponder?,
    shareSelection: TranscriptShareSelection?,
    liveStatusLabel: String?,
) {
        entries.forEach { entry ->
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
                            ProposalCards(entry.proposals, meId, decideProposal, Modifier.animateItem().padding(bottom = LodySpacing.md), inspectProposal, openSchedule, proposalReads)
                        }
                        if (entry.notices.isNotEmpty()) item(key = "${entry.id}#notices", contentType = "notices") {
                            SystemNoticeCards(entry.notices, navigateSession, Modifier.animateItem().padding(bottom = LodySpacing.md), failureActions)
                        }
                    }
                    is ChatEntry.User -> item(key = entry.id, contentType = "user") {
                        UserTurn(
                            entry,
                            actions,
                            onForgetPending,
                            onRetryPending?.takeIf { entry.id in retryablePendingIds },
                            currentSessionId = currentSessionId,
                            relatedSessions = relatedSessions,
                            navigateSession = navigateSession,
                        )
                    }
                    is ChatEntry.Assistant -> {
                        val layout = entry.layout
                        if (layout.folded) {
                            val key = "${entry.id}#worked"
                            val expanded = open[key] ?: false
                            item(key = key, contentType = "disclosure") {
                                Disclosure(
                                    entry.worked.ifEmpty { stringResource(R.string.chat_finished_working) },
                                    expanded,
                                    // Clear of the user's message above, close to the reply below (iOS `durationLead`).
                                    Modifier.animateItem().padding(top = LodySpacing.md),
                                ) { toggle(key, it) }
                            }
                            if (expanded) turnBlocks(entry, layout.folding, open, toggle, details, respondPermission)
                        }
                        turnBlocks(entry, layout.visible, open, toggle, details, respondPermission)
                        if (entry.working) {
                            val last = layout.blocks.lastOrNull()
                            val thinking = last is TurnLayout.Activity && last.items.lastOrNull() is TurnItem.Thought
                            item(key = "${entry.id}#live", contentType = "live") {
                                LiveStatus(thinking, Modifier.animateItem(), statusLabel = liveStatusLabel)
                            }
                        }
                        turnOutput(entry, onOpenTasks, onOpenFiles)
                        turnFooter(entry, actions)
                        item(key = "${entry.id}#end", contentType = "turn-end") { Spacer(Modifier.height(LodySpacing.lg)) }
                    }
                }
            }
        }
}

/** Web's mobile conversation inset. */
val TranscriptMargin = LodySpacing.lg

/**
 * Web's mobile user turn: the delivery mark, time and sender name right-aligned above a large
 * rounded bubble, with the sender's avatar beside the bubble's top.
 */
@Composable
private fun UserTurn(
    entry: ChatEntry.User,
    actions: MessageActionState,
    onForgetPending: ((String) -> Unit)?,
    onRetryPending: ((String) -> Unit)?,
    currentSessionId: String = "",
    relatedSessions: List<app.lody.android.runtime.CatalogSession> = emptyList(),
    navigateSession: (String) -> Unit = {},
) {
    val colors = LodyTheme.colors
    var expanded by androidx.compose.runtime.saveable.rememberSaveable(entry.id) { mutableStateOf(false) }
    var overflowing by remember(entry.text) { mutableStateOf(false) }
    var menu by remember(entry.id) { mutableStateOf(false) }
    val agentAuthor = entry.who.agent
    val sourceSession = remember(agentAuthor?.sessionId, currentSessionId, relatedSessions) {
        agentAuthor?.sessionId?.takeIf { it.isNotBlank() && it != currentSessionId }?.let { SessionRelations.target(it, relatedSessions) }
    }
    // Pictures the server can address render as tiles; the viewer pages through them.
    val images = entry.attachments.mapNotNull { it.turnImage }
    var imageViewer by rememberSaveable(entry.id) { mutableStateOf<Int?>(null) }
    // One quote block's full snapshot in a sheet, selectable and copyable.
    var selecting by remember(entry.id) { mutableStateOf<String?>(null) }
    val segments = remember(entry.text, entry.references, entry.quotes) { MessageQuotes.segments(entry.text, entry.references, entry.quotes) }
    val clipboard = LocalClipboardManager.current
    selecting?.let { snapshot -> QuoteSnapshotSheet(snapshot) { selecting = null } }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = LodySpacing.sm)
            .padding(top = LodySpacing.lg, bottom = LodySpacing.xl),
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm, Alignment.End),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f, fill = false).combinedClickable(onClick = {}, onLongClick = { menu = true }), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
            Row(
                Modifier.height(UserHeaderHeight).padding(end = LodySpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
            ) {
                DeliveryMark(entry.delivery)
                if (entry.delivery == Delivery.Waiting) Text(stringResource(R.string.chat_delivery_waiting_connection), style = LodyTheme.typography.footnote, color = colors.textTertiary, maxLines = 1)
                if (entry.delivery == Delivery.Unknown) Text(stringResource(R.string.chat_delivery_unknown), style = LodyTheme.typography.footnote, color = colors.textTertiary, maxLines = 1)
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
            if (onRetryPending != null) {
                androidx.compose.material3.TextButton(onClick = { onRetryPending(entry.id) }) {
                    Text(
                        stringResource(if (entry.delivery == Delivery.Unknown) R.string.chat_recover_action else R.string.chat_retry),
                        style = LodyTheme.typography.footnote,
                    )
                }
            }
            if (entry.delivery == Delivery.Unknown && onForgetPending != null) {
                androidx.compose.material3.TextButton(onClick = { onForgetPending(entry.id) }) {
                    Text(stringResource(R.string.chat_forget_action), style = LodyTheme.typography.footnote)
                }
            }
            // Attachments sit above the bubble, trailing-aligned: a picture tile when its bytes
            // are addressable, otherwise a name + kind chip.
            if (entry.attachments.isNotEmpty()) {
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    Modifier.widthIn(max = LodyLayout.readableMaxWidth),
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    val files = LocalSessionFiles.current
                    var picture = 0
                    entry.attachments.forEach { attachment ->
                        val image = attachment.turnImage
                        if (image != null) {
                            // Open by position: structurally equal images must not all page to the first.
                            val index = picture++
                            AttachmentImageTile(image, onClick = { imageViewer = index })
                        } else {
                            val file = attachment.file
                            val opens = files != null && file != null
                            AttachmentChip(
                                attachment.name, attachment.image,
                                if (opens) Modifier.clip(RoundedCornerShape(LodyRadius.md)).clickable(role = Role.Button) { files!!.open(file!!) } else Modifier,
                                trailing = if (opens && file!!.id in files!!.busy) ({ app.lody.android.designsystem.LodyLoadingIndicator(Modifier.size(LodyIconSize.sm), color = LodyTheme.colors.iconTertiary) }) else null,
                            )
                        }
                    }
                }
            }
            val bubble = Modifier
                .widthIn(max = LodyLayout.readableMaxWidth)
                .background(colors.fillSecondary, RoundedCornerShape(UserBubbleRadius))
                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.lg)
            val lines = if (expanded) Int.MAX_VALUE else 6
            if (entry.quotes.isEmpty()) {
                if (entry.text.isNotBlank()) ReferenceText(entry.text, entry.references, lines, { if (!expanded) overflowing = it }, bubble)
            } else Column(bubble) {
                // Quote blocks read as their snapshot (bar, secondary ink, three lines); a tap opens it whole.
                segments.forEachIndexed { index, segment ->
                    val gap = Modifier.padding(top = when {
                        index == 0 -> 0.dp
                        segment is MessageQuotes.Segment.Plain && segment.comment -> LodySpacing.xs
                        else -> LodySpacing.md
                    })
                    when (segment) {
                        is MessageQuotes.Segment.Plain -> ReferenceText(segment.text, segment.references, lines, { if (!expanded && it) overflowing = true }, gap)
                        is MessageQuotes.Segment.Quote -> QuoteSnapshot(
                            segment.snapshot,
                            gap.clip(RoundedCornerShape(LodyRadius.sm)).combinedClickable(onClick = { selecting = segment.snapshot }, onLongClick = { menu = true }),
                            maxLines = 3,
                        )
                    }
                }
            }
            if (overflowing || expanded) app.lody.android.designsystem.LodyTextButton(onClick = { expanded = !expanded }) {
                Text(stringResource(if (expanded) R.string.message_show_less else R.string.message_show_more), color = colors.textSecondary)
            }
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
    imageViewer?.takeIf { it in images.indices }?.let { start ->
        ImageViewer(images, start) { imageViewer = null }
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
                        stringResource(R.string.chat_message_author_reasoning, effort),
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

/** User text with its references read as the composer's chips: accent text on a rounded capsule behind each line's run. */
@Composable
private fun ReferenceText(text: String, references: List<app.lody.android.runtime.MessageReference>, maxLines: Int, onOverflow: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val colors = LodyTheme.colors
    var layout by remember(text) { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    Text(
        androidx.compose.ui.text.buildAnnotatedString {
            append(text)
            references.forEach { reference ->
                if (reference.start >= 0 && reference.end <= length && reference.end > reference.start)
                    addStyle(androidx.compose.ui.text.SpanStyle(color = colors.accentOnSubtle, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), reference.start, reference.end)
            }
        },
        style = LodyTheme.typography.reading,
        color = colors.textPrimary,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layout = it; onOverflow(it.hasVisualOverflow) },
        modifier = modifier.drawBehind { layout?.let { drawReferenceChips(it, references, colors.accentSubtle) } },
    )
}

/** A rounded chip behind each line's run of every reference, as the composer shows them. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawReferenceChips(
    layout: androidx.compose.ui.text.TextLayoutResult,
    references: List<app.lody.android.runtime.MessageReference>,
    fill: androidx.compose.ui.graphics.Color,
) {
    val length = layout.layoutInput.text.length
    val pad = 3.dp.toPx()
    val inset = 1.dp.toPx()
    references.forEach { reference ->
        if (reference.start < 0 || reference.end > length || reference.end <= reference.start) return@forEach
        val first = layout.getLineForOffset(reference.start)
        val last = layout.getLineForOffset(reference.end - 1)
        for (line in first..last) {
            if (line >= layout.lineCount) break
            val start = maxOf(reference.start, layout.getLineStart(line))
            val end = minOf(reference.end, layout.getLineEnd(line, visibleEnd = true))
            if (end <= start) continue
            val left = layout.getBoundingBox(start).left
            val right = layout.getBoundingBox(end - 1).right
            val top = layout.getLineTop(line) + inset
            val bottom = layout.getLineBottom(line) - inset
            if (right <= left || bottom <= top) continue
            val radius = minOf(6.dp.toPx(), (bottom - top) / 2)
            drawRoundRect(
                fill,
                topLeft = androidx.compose.ui.geometry.Offset(left - pad, top),
                size = androidx.compose.ui.geometry.Size(right - left + pad * 2, bottom - top),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius, radius),
            )
        }
    }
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

private val AttachmentChipMaxWidth = LodySize.controlLg * 5
private val UserHeaderHeight = LodySpacing.xl
private val UserAvatarSize = LodySize.avatarLg - LodySpacing.xs
private val UserBubbleRadius = LodySpacing.xl

/** Web's delivery mark: a check once the agent picked the turn up, an open circle before. */
@Composable
private fun DeliveryMark(delivery: Delivery) {
    val colors = LodyTheme.colors
    val size = LodyIconSize.sm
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
        Delivery.Waiting, Delivery.Sending -> app.lody.android.designsystem.LodyLoadingIndicator(mark.padding(LodySpacing.xxs), color = colors.iconTertiary)
        Delivery.Seen -> Icon(LodyIcons.StateDone, contentDescription = label, tint = colors.accentDefault, modifier = Modifier.size(size))
        Delivery.Unknown -> Icon(LodyIcons.Alert, contentDescription = label, tint = colors.iconTertiary, modifier = Modifier.size(size))
        Delivery.Failed -> Icon(LodyIcons.Alert, contentDescription = label, tint = colors.dangerDefault, modifier = Modifier.size(size))
        Delivery.Queued -> Icon(LodyIcons.StateWaiting, contentDescription = label, tint = colors.iconTertiary, modifier = Modifier.size(size))
        Delivery.Sent -> Box(mark.padding(LodySpacing.xxs).border(1.dp, colors.iconTertiary, CircleShape))
    }
}

/**
 * One top-level Markdown block on design-system tokens. `retainState` keeps the previous
 * render while the renderer re-parses a growing block, so streaming text never flashes
 * back to the loading state.
 */
@Composable
fun MarkdownBlock(text: String, modifier: Modifier = Modifier, secondary: Boolean = false) {
    // A block that is one closed ```mermaid fence draws as its diagram, else stays code.
    val mermaid = remember(text) { mermaidSource(text) }
    if (mermaid != null) {
        MermaidBlock(mermaid, modifier) { MarkdownText(text, modifier, secondary) }
    } else {
        MarkdownText(text, modifier, secondary)
    }
}

@Composable
private fun MarkdownText(text: String, modifier: Modifier, secondary: Boolean) {
    val colors = LodyTheme.colors
    val state = rememberMarkdownState(content = text, flavour = TranscriptGfmFlavour, retainState = true)
    val (annotator, inlineContent) = rememberLodyMarkdownAnnotator()
    val extendedSpans = rememberLodyMarkdownExtendedSpans()
    Markdown(
        markdownState = state,
        modifier = modifier.fillMaxWidth(),
        colors = markdownColor(
            // DSH thought prose: answer typography in secondary ink.
            text = if (secondary) colors.textSecondary else colors.textPrimary,
            codeBackground = colors.codeBg,
            inlineCodeBackground = colors.codeInlineBg,
            dividerColor = colors.borderSubtle,
            tableBackground = colors.fillTertiary,
        ),
        typography = lodyMarkdownTypography(secondary),
        padding = lodyMarkdownPadding(),
        dimens = lodyMarkdownDimens(),
        components = remember(secondary) { lodyMarkdownComponents(secondary) },
        annotator = annotator,
        extendedSpans = extendedSpans,
        inlineContent = inlineContent,
    )
}
