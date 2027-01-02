package app.lody.android.chat

import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem as DropdownMenuItem
import app.lody.android.designsystem.LodyIconButton as IconButton
import app.lody.android.designsystem.lodyFloatingCapsule

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import app.lody.android.designsystem.LodyRadius
import androidx.compose.foundation.clickable
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.ui.draw.dropShadow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.SegmentedButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.runtime.CodeCollabCoverage
import app.lody.android.runtime.CodeCollabPaging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import app.lody.android.runtime.StepBlock
import app.lody.android.runtime.StepDetail
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lody.android.runtime.isRetryableRead
import app.lody.android.R
import app.lody.android.designsystem.LodyElevations
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyHorizontalScrollbar
import app.lody.android.designsystem.lodyVerticalScrollbar
import app.lody.android.designsystem.shadow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.delay
import app.lody.android.runtime.TurnItem
import kotlin.math.roundToInt

internal data class ProposalRowActions(
    val meId: String? = null,
    val decide: ProposalDecider? = null,
    val inspect: ProposalInspector? = null,
    val openSchedule: ((String) -> Unit)? = null,
    val reads: Int = 0,
)

/**
 * Lazy rows for [blocks] of one agent turn, web-style: prose renders as pre-parsed Markdown blocks;
 * an activity group is a disclosure row ("Ran 3 commands · Read 2 files ›") whose steps follow
 * as sibling rows when open — never a nested scroller. Placement animations are intentionally
 * omitted on transcript rows (matching ChatKit / iOS) so fast flings and streaming growth never
 * slide overlapping placement layers across adjacent text.
 */
internal fun LazyListScope.turnBlocks(
    entry: ChatEntry.Assistant,
    blocks: List<TurnLayout.Block>,
    open: Map<String, Boolean>,
    toggle: (String, Boolean) -> Unit,
    details: StepDetails,
    respond: PermissionResponder? = null,
    quotableEnabled: Boolean = true,
    proposalActions: ProposalRowActions? = null,
    codexPlanDecision: CodexPlanDecisionActions? = null,
) {
    val active = entry.layout.activeActivityKey(entry.working)
    for (block in blocks) {
        when (block) {
            is TurnLayout.Content -> content(entry, block, open, toggle, details, respond, quotableEnabled, proposalActions, codexPlanDecision)
            is TurnLayout.Activity -> {
                // A step waiting on the reader's answer is never hidden inside a closed group (web).
                val expanded = block.attention || (open[block.key] ?: false)
                val running = block.key == active
                item(key = block.key, contentType = "disclosure") {
                    Disclosure(activityLabel(block, running), expanded, shimmer = running) { toggle(block.key, it) }
                }
                if (expanded) {
                    for (step in block.items) {
                        val key = "${block.key}:${step.id}"
                        when (step) {
                            is TurnItem.Thought -> prose(key, entry.prose[step.id], secondary = true)
                            is TurnItem.Tool -> step(entry, step, key, running && step == block.items.last(), open, toggle, details, respond)
                            else -> Unit
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.content(
    entry: ChatEntry.Assistant,
    block: TurnLayout.Content,
    open: Map<String, Boolean>,
    toggle: (String, Boolean) -> Unit,
    details: StepDetails,
    respond: PermissionResponder?,
    quotableEnabled: Boolean,
    proposalActions: ProposalRowActions?,
    codexPlanDecision: CodexPlanDecisionActions?,
) {
    when (val value = block.item) {
        is TurnItem.Text -> prose(block.key, entry.prose[value.id], secondary = false, quotable = quotableEnabled)
        is TurnItem.ProposedPlan -> proposedPlan(entry, value, block.key, open, toggle, codexPlanDecision)
        is TurnItem.Checklist -> item(key = block.key, contentType = "checklist") { Checklist(value) }
        is TurnItem.Notice -> item(key = block.key, contentType = "notice") { Notice(value) }
        is TurnItem.Proposal -> item(key = block.key, contentType = "proposals") {
            ProposalCards(
                proposals = listOf(value.proposal),
                meId = proposalActions?.meId,
                decide = proposalActions?.decide,
                modifier = Modifier.padding(bottom = LodySpacing.md),
                inspect = proposalActions?.inspect,
                openSchedule = proposalActions?.openSchedule,
                reads = proposalActions?.reads ?: 0,
            )
        }
        is TurnItem.Images -> item(key = block.key, contentType = "images") { TurnImages(value) }
        is TurnItem.File -> item(key = block.key, contentType = "file") { AgentFileCard(value) }
        // A plan approval renders as the plan and its decision; a bare mode switch stays a step.
        is TurnItem.Tool ->
            if (value.kind == "switch_mode" && (value.plan != null || value.permission != null)) planExit(entry, value, block.key, open, toggle, details, respond)
            else step(entry, value, block.key, entry.working && value.status == "in_progress", open, toggle, details, respond)
        is TurnItem.Thought -> prose(block.key, entry.prose[value.id], secondary = true)
        is TurnItem.Compaction -> item(key = block.key, contentType = "compaction") { Compaction(value, entry.working && value.active) }
        is TurnItem.Task,
        is TurnItem.BotMessage,
        is TurnItem.BotReaction,
        is TurnItem.BotStatus -> Unit
        is TurnItem.BotNotice -> item(key = block.key, contentType = "bot-notice") {
            BotNoticeCardView(
                notice = value.notice,
                relatedSessions = emptyList(),
                navigateSession = {},
                modifier = Modifier.padding(horizontal = TranscriptMargin, vertical = LodySpacing.xs),
            )
        }
    }
}

/** Web `ToolCallBlock` compaction status: a spinner and pulse while it runs, then its outcome, no warning tone. */
@Composable
private fun Compaction(item: TurnItem.Compaction, live: Boolean, modifier: Modifier = Modifier) {
    val colors = LodyTheme.colors
    val label = when {
        live -> R.string.chat_compacting
        item.status == "failed" -> R.string.chat_compaction_failed
        else -> R.string.chat_compacted
    }
    Row(
        modifier.fillMaxWidth().padding(horizontal = TranscriptMargin, vertical = LodySpacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        if (live) androidx.compose.material3.CircularProgressIndicator(Modifier.size(LodyIconSize.xs), color = colors.textSecondary, strokeWidth = 1.5.dp)
        Text(
            stringResource(label),
            style = LodyTheme.typography.footnote,
            color = colors.textSecondary,
            maxLines = 1,
            modifier = if (live) Modifier.shimmer() else Modifier,
        )
    }
}

/**
 * A step row, and when it is open its detail card as the next sibling row (web's ONE
 * `ToolDetailSheet`): the step's sentence is the disclosure, the card loads on first open. A
 * step with a permission request is followed by it ([stepPermission]).
 */
private fun LazyListScope.step(
    entry: ChatEntry.Assistant,
    tool: TurnItem.Tool,
    key: String,
    running: Boolean,
    open: Map<String, Boolean>,
    toggle: (String, Boolean) -> Unit,
    details: StepDetails,
    respond: PermissionResponder?,
) {
    val detailKey = "$key#detail"
    val expandable = tool.hasDetail && details.available
    val expanded = expandable && open[detailKey] == true
    item(key = key, contentType = "step") {
        ToolStep(
            tool, running,
            expanded = if (expandable) expanded else null,
            onToggle = { toggle(detailKey, it) },
        )
    }
    if (expanded) {
        item(key = detailKey, contentType = "step-detail") { StepDetailCard(entry.id, tool, details) }
    }
    stepPermission(entry, tool, key, details, respond)
}

/**
 * Each top-level Markdown block is its own lazy row keyed by message and block index, using a
 * granular per-kind `contentType` so Compose reuses matching subcompositions (paragraphs with
 * paragraphs, code cards with code cards) and passes the pre-parsed [ParsedMarkdownBlock]
 * synchronously with zero `State.Loading` flash.
 *
 * A finished answer's blocks share one row and one selection surface, so a passage selects across
 * its paragraphs (iOS shares one selection group between adjacent Markdown rows); a streaming
 * answer keeps one row per block so only its growing tail re-renders.
 */
private fun LazyListScope.prose(key: String, markdown: MarkdownBlocks?, secondary: Boolean, quotable: Boolean = false) {
    if (markdown == null || markdown.blocks.isEmpty()) return
    val parsedBlocks = markdown.resolvedParsedBlocks()
    val genuiOrdinals = IntArray(parsedBlocks.size) { -1 }.also { out ->
        var ordinal = 0
        for (i in parsedBlocks.indices) {
            if (parsedBlocks[i].genuiFence != null) out[i] = ordinal++
        }
    }
    val genuiHtmlOrdinals = IntArray(parsedBlocks.size) { -1 }.also { out ->
        var ordinal = 0
        for (i in parsedBlocks.indices) {
            if (parsedBlocks[i].genuiHtmlFence != null) out[i] = ordinal++
        }
    }
    if (quotable && !markdown.streaming && parsedBlocks.size > 1) {
        val runKey = "$key#0"
        item(key = runKey, contentType = "markdown-run") {
            val colors = LodyTheme.colors
            val activeHighlight = LocalQuoteHighlightKey.current
            val bounds = LocalQuoteSubBlockBounds.current
            val findState = LocalTranscriptFindState.current
            val findRowAnchor = if (findState?.activeMatch?.scrollRowKey == runKey) remember(runKey) { FindRowAnchor() } else null
            val runHighlighted = activeHighlight == key
            val runHighlightTint by animateColorAsState(
                targetValue = if (runHighlighted) colors.accentSubtle else Color.Transparent,
                animationSpec = tween(durationMillis = if (runHighlighted) 180 else 500),
                label = "quoteHighlightRun",
            )
            val runBody: @Composable () -> Unit = {
                QuotableSelection(
                    Modifier
                        .then(if (findRowAnchor != null) Modifier.onGloballyPositioned { findRowAnchor.coords = it } else Modifier)
                        .padding(horizontal = TranscriptMargin)
                        .background(runHighlightTint, RoundedCornerShape(LodyRadius.sm)),
                ) {
                    Column {
                        parsedBlocks.forEachIndexed { index, parsed ->
                            val spacing = markdownBlockSpacing(parsedBlocks, index, trailingBottomDp = 12)
                            val blockKey = "$key#$index"
                            val blockHighlighted = activeHighlight == blockKey
                            val blockHighlightTint by animateColorAsState(
                                targetValue = if (blockHighlighted) colors.accentSubtle else Color.Transparent,
                                animationSpec = tween(durationMillis = if (blockHighlighted) 180 else 500),
                                label = "quoteHighlightBlock",
                            )
                            val trackBounds = if (blockHighlighted && bounds != null) {
                                Modifier.onGloballyPositioned { coords ->
                                    bounds.record(
                                        blockKey = blockKey,
                                        topInRowPx = coords.positionInParent().y.roundToInt(),
                                        heightPx = coords.size.height,
                                    )
                                }
                            } else {
                                Modifier
                            }
                            val genuiOrd = genuiOrdinals[index]
                            val genuiHtmlOrd = genuiHtmlOrdinals[index]
                            MarkdownBlock(
                                parsed,
                                Modifier
                                    .fillMaxWidth()
                                    .then(trackBounds)
                                    .padding(top = spacing.topDp.dp, bottom = spacing.bottomDp.dp)
                                    .background(blockHighlightTint, RoundedCornerShape(LodyRadius.sm)),
                                secondary = secondary,
                                findBlockKey = blockKey,
                                genuiSurfaceId = when {
                                    genuiOrd >= 0 -> "$key#genui.$genuiOrd"
                                    genuiHtmlOrd >= 0 -> "$key#genui-html.$genuiHtmlOrd"
                                    else -> null
                                },
                                genuiStreaming = false,
                            )
                        }
                    }
                }
            }
            if (findRowAnchor != null) {
                CompositionLocalProvider(LocalFindRowAnchor provides findRowAnchor, content = runBody)
            } else {
                runBody()
            }
        }
        return
    }
    parsedBlocks.forEachIndexed { index, parsed ->
        val spacing = markdownBlockSpacing(parsedBlocks, index, trailingBottomDp = 12)
        val type = if (secondary) "${parsed.contentType}-sec" else parsed.contentType
        val rowKey = "$key#$index"
        item(key = rowKey, contentType = type) {
            val colors = LodyTheme.colors
            val activeHighlight = LocalQuoteHighlightKey.current
            val findState = LocalTranscriptFindState.current
            val findRowAnchor = if (findState?.activeMatch?.scrollRowKey == rowKey) remember(rowKey) { FindRowAnchor() } else null
            val highlighted = activeHighlight == rowKey || activeHighlight == key
            val highlightTint by animateColorAsState(
                targetValue = if (highlighted) colors.accentSubtle else Color.Transparent,
                animationSpec = tween(durationMillis = if (highlighted) 180 else 500),
                label = "quoteHighlight",
            )
            val modifier = Modifier
                .then(if (findRowAnchor != null) Modifier.onGloballyPositioned { findRowAnchor.coords = it } else Modifier)
                .padding(horizontal = TranscriptMargin)
                .padding(top = spacing.topDp.dp, bottom = spacing.bottomDp.dp)
                .background(highlightTint, RoundedCornerShape(LodyRadius.sm))
            val genuiOrd = genuiOrdinals[index]
            val genuiHtmlOrd = genuiHtmlOrdinals[index]
            val genuiSurfaceId = when {
                genuiOrd >= 0 -> "$key#genui.$genuiOrd"
                genuiHtmlOrd >= 0 -> "$key#genui-html.$genuiHtmlOrd"
                else -> null
            }
            val genuiStreaming = markdown.streaming && (
                parsed.isStreamingTail ||
                    parsed.genuiFence?.closed == false ||
                    parsed.genuiHtmlFence?.closed == false
                )
            val rowBody: @Composable () -> Unit = {
                if (quotable) QuotableSelection(modifier) {
                    MarkdownBlock(
                        parsed,
                        secondary = secondary,
                        findBlockKey = rowKey,
                        genuiSurfaceId = genuiSurfaceId,
                        genuiStreaming = genuiStreaming,
                    )
                }
                else MarkdownBlock(
                    parsed,
                    modifier,
                    secondary = secondary,
                    findBlockKey = rowKey,
                    genuiSurfaceId = genuiSurfaceId,
                    genuiStreaming = genuiStreaming,
                )
            }
            if (findRowAnchor != null) {
                CompositionLocalProvider(LocalFindRowAnchor provides findRowAnchor, content = rowBody)
            } else {
                rowBody()
            }
        }
    }
}

/**
 * Web's process disclosure: the label leads, the chevron trails and turns down when open. Compact
 * secondary type, no fill; the whole row is the target and announces its state.
 */
@Composable
internal fun Disclosure(label: String, expanded: Boolean, modifier: Modifier = Modifier, shimmer: Boolean = false, onToggle: (Boolean) -> Unit) {
    val colors = LodyTheme.colors
    val state = stringResource(if (expanded) R.string.home_tree_expanded else R.string.home_tree_collapsed)
    val angle by animateFloatAsState(if (expanded) 0f else -90f, label = "chevron")
    Row(
        modifier
            .fillMaxWidth()
            // Compact, as iOS process summaries (32 pt): runs of them stack between paragraphs.
            .heightIn(min = 32.dp)
            .clickable(role = Role.Button) { onToggle(!expanded) }
            .semantics { stateDescription = state }
            .padding(horizontal = TranscriptMargin),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        Text(
            label,
            style = LodyTheme.typography.footnote,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).then(if (shimmer) Modifier.shimmer() else Modifier),
        )
        Icon(LodyIcons.Expand, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.xs).rotate(angle))
    }
}

internal data class LiveStatusDisplay(
    val primaryText: String,
    val primaryTabularNumbers: Boolean,
    val primaryShimmer: Boolean,
    val secondaryText: String? = null,
    val secondaryShimmer: Boolean = false,
)

internal fun resolveLiveStatusDisplay(
    durationText: String?,
    statusLabel: String?,
    fallbackText: String,
): LiveStatusDisplay {
    val stage = statusLabel?.takeIf { it.isNotBlank() }
    return when {
        durationText != null && stage != null -> LiveStatusDisplay(
            primaryText = durationText,
            primaryTabularNumbers = true,
            primaryShimmer = false,
            secondaryText = stage,
            secondaryShimmer = false,
        )
        durationText != null -> LiveStatusDisplay(
            primaryText = durationText,
            primaryTabularNumbers = true,
            primaryShimmer = false,
        )
        stage != null -> LiveStatusDisplay(
            primaryText = stage,
            primaryTabularNumbers = false,
            primaryShimmer = true,
        )
        else -> LiveStatusDisplay(
            primaryText = fallbackText,
            primaryTabularNumbers = false,
            primaryShimmer = true,
        )
    }
}

/** Text-only live status at the end of a running turn. */
@Composable
internal fun LiveStatus(
    thinking: Boolean,
    modifier: Modifier = Modifier,
    statusLabel: String? = null,
    startedAtMs: Long? = null,
    permissionWaitMs: Long = 0L,
) {
    val colors = LodyTheme.colors
    val lifecycleOwner = LocalLifecycleOwner.current
    var nowMs by remember(startedAtMs) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(startedAtMs, lifecycleOwner) {
        if (startedAtMs == null) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(1_000L)
            }
        }
    }
    val elapsedSeconds = liveWorkSeconds(startedAtMs, permissionWaitMs, nowMs)
    val durationText = elapsedSeconds?.let { seconds ->
        val span = formatWorkDuration(
            seconds = seconds,
            secondsFormat = stringResource(R.string.message_seconds),
            minutesFormat = stringResource(R.string.message_minutes_seconds),
            hoursFormat = stringResource(R.string.message_hours_minutes_seconds),
        )
        stringResource(R.string.chat_working_for, span)
    }
    val fallbackText = stringResource(if (thinking) R.string.chat_activity_thinking else R.string.chat_working)
    val display = resolveLiveStatusDisplay(durationText, statusLabel, fallbackText)
    val baseStyle = LodyTheme.typography.footnote
    val primaryStyle = if (display.primaryTabularNumbers) baseStyle.copy(fontFeatureSettings = "tnum") else baseStyle
    Column(
        modifier.fillMaxWidth().padding(horizontal = TranscriptMargin, vertical = LodySpacing.sm),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            display.primaryText,
            style = primaryStyle,
            color = colors.textTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = if (display.primaryShimmer) Modifier.shimmer() else Modifier,
        )
        display.secondaryText?.let { stage ->
            Text(
                stage,
                style = baseStyle,
                color = colors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (display.secondaryShimmer) Modifier.shimmer() else Modifier,
            )
        }
    }
}

private const val PROJECT_PREP_PREFIX = "lody-project-prep:"

/** Maps a structured remote `SessionLiveStatus` into a localized string resource or verbatim runtime detail. */
internal sealed interface LiveStatusCopy {
    data class Resource(val resId: Int, val args: List<Any> = emptyList()) : LiveStatusCopy
    data class Literal(val text: String) : LiveStatusCopy
}

internal fun resolveLiveStatusCopy(status: app.lody.android.runtime.LiveSessionStatus?): LiveStatusCopy? {
    if (status == null) return null
    return when (status.type) {
        "initializing" -> when (status.stage) {
            "git-clone" -> projectPrepCopy(status.detail) ?: when (status.detail) {
                "Preparing worktree" -> LiveStatusCopy.Resource(R.string.chat_live_status_preparing_worktree)
                "Running worktree setup" -> LiveStatusCopy.Resource(R.string.chat_live_status_worktree_setup)
                else -> LiveStatusCopy.Resource(R.string.chat_live_status_cloning_repo)
            }
            "managed-runtime" -> status.detail?.takeIf { it.isNotBlank() }?.let { LiveStatusCopy.Literal(it) }
                ?: LiveStatusCopy.Resource(R.string.chat_live_status_preparing_runtime)
            "resuming" -> if (status.detail == "Resolving agent runtime") {
                LiveStatusCopy.Resource(R.string.chat_live_status_preparing_runtime)
            } else {
                LiveStatusCopy.Resource(R.string.chat_live_status_resuming)
            }
            "acp" -> when (status.detail) {
                "Resolving agent runtime" -> LiveStatusCopy.Resource(R.string.chat_live_status_preparing_runtime)
                "Negotiating ACP capabilities" -> LiveStatusCopy.Resource(R.string.chat_live_status_connecting_agent)
                "Creating ACP session" -> LiveStatusCopy.Resource(R.string.chat_live_status_creating_agent_session)
                else -> LiveStatusCopy.Resource(R.string.chat_live_status_starting_agent)
            }
            else -> if (status.detail == "Resolving Git identity") {
                LiveStatusCopy.Resource(R.string.chat_live_status_git_identity)
            } else {
                LiveStatusCopy.Resource(R.string.chat_live_status_initializing)
            }
        }
        "running" -> when {
            status.phase == "finalizing" -> LiveStatusCopy.Resource(R.string.chat_live_status_finalizing)
            status.activity == "image_generation" -> LiveStatusCopy.Resource(R.string.chat_live_status_generating_image)
            else -> null
        }
        else -> null
    }
}

private fun projectPrepCopy(detail: String?): LiveStatusCopy? {
    if (detail == null || !detail.startsWith(PROJECT_PREP_PREFIX)) return null
    val parsed = runCatching { org.json.JSONObject(detail.removePrefix(PROJECT_PREP_PREFIX)) }.getOrNull() ?: return null
    return when (parsed.optString("step")) {
        "resolve" -> LiveStatusCopy.Resource(R.string.chat_live_status_project_prep_resolve)
        "member" -> LiveStatusCopy.Resource(
            R.string.chat_live_status_project_prep_member,
            listOf(parsed.optInt("done"), parsed.optInt("total"), parsed.optString("path")),
        )
        "submodules" -> LiveStatusCopy.Resource(R.string.chat_live_status_project_prep_submodules)
        "setup" -> LiveStatusCopy.Resource(
            R.string.chat_live_status_project_prep_setup,
            listOf(parsed.optString("path")),
        )
        else -> null
    }
}

@Composable
internal fun rememberLiveStatusLabel(status: app.lody.android.runtime.LiveSessionStatus?): String? =
    when (val copy = resolveLiveStatusCopy(status)) {
        null -> null
        is LiveStatusCopy.Literal -> copy.text
        is LiveStatusCopy.Resource -> if (copy.args.isEmpty()) stringResource(copy.resId) else stringResource(copy.resId, *copy.args.toTypedArray())
    }

/**
 * One tool step as a sentence: the verb in its tense ("Ran" / "Running"), then its target — a
 * file name for file steps, the command in code type for commands, else the agent's title. Edits
 * add their ±lines; a failure or a pending approval says so in its tone.
 */
@Composable
internal fun ToolStep(
    item: TurnItem.Tool,
    running: Boolean,
    modifier: Modifier = Modifier,
    /** Non-null when the step opens a detail card: whether it is open. */
    expanded: Boolean? = null,
    onToggle: (Boolean) -> Unit = {},
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val inProgress = running || item.status == "pending" || item.status == "in_progress"
    val verb = stepVerb(item.kind, inProgress)
    val file = item.path?.substringAfterLast('/')?.takeIf { it.isNotBlank() && item.kind in FileKinds }
    // A title already opening with a capitalized word is an authored label and keeps it (web).
    val authored = item.title.matches(Regex("^[A-Z][a-z]+[\\s:(].*", RegexOption.DOT_MATCHES_ALL))
    // A title relative to the working directory collapses its run of "../" into "…/" (iOS #152).
    val title = compactParentHops(item.title)
    val text = buildAnnotatedString {
        when {
            file != null -> {
                verb?.let { withStyle(SpanStyle(color = colors.textSecondary)) { append(it); append(' ') } }
                withStyle(SpanStyle(color = colors.textTertiary)) { append(file) }
            }
            verb != null && !authored && title.isNotBlank() -> {
                withStyle(SpanStyle(color = colors.textSecondary)) { append(verb); append(' ') }
                val command = item.kind == "execute" || item.kind == "bash"
                withStyle(SpanStyle(color = colors.textTertiary, fontFamily = if (command) type.code.fontFamily else null)) { append(title) }
            }
            else -> withStyle(SpanStyle(color = colors.textSecondary)) { append(title.ifBlank { verb.orEmpty() }) }
        }
    }
    val state = expanded?.let { stringResource(if (it) R.string.home_tree_expanded else R.string.home_tree_collapsed) }
    val angle by animateFloatAsState(if (expanded == true) 0f else -90f, label = "step-chevron")
    Row(
        modifier
            .fillMaxWidth()
            // Every step row keeps one height whether or not it opens a detail (iOS #152).
            .heightIn(min = 32.dp)
            .then(
                if (expanded != null) Modifier
                    .clickable(role = Role.Button) { onToggle(!expanded) }
                    .semantics { stateDescription = state.orEmpty() }
                else Modifier,
            )
            .padding(horizontal = TranscriptMargin, vertical = LodySpacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Text(
            text,
            style = type.footnote,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).then(if (inProgress) Modifier.shimmer() else Modifier),
        )
        val added = item.added ?: 0
        val removed = item.removed ?: 0
        if (added + removed > 0) {
            val digits = type.footnote.copy(fontFeatureSettings = "tnum")
            Text("+$added", style = digits, color = colors.diffAddedText)
            Text("−$removed", style = digits, color = colors.diffRemovedText)
        }
        // Only a step waiting on the person is called out; a failed command looks like any other
        // (iOS likewise: no warning UI for failures in a conversation).
        if (item.awaitingPermission) Text(stringResource(R.string.chat_step_awaiting), style = type.footnote, color = colors.textSecondary)
        // Disclosure label leads, chevron trails (web).
        if (expanded != null) Icon(LodyIcons.Expand, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.xs).rotate(angle))
    }
}

private val FileKinds = setOf("read", "edit", "write", "delete", "move")

private val ParentHops = Regex("(?:\\.\\./){2,}")

internal fun compactParentHops(text: String): String = text.replace(ParentHops, "…/")

@Composable
private fun stepVerb(kind: String, running: Boolean): String? {
    val (done, now) = when (kind) {
        "execute", "bash" -> R.string.chat_step_ran to R.string.chat_step_running
        "read" -> R.string.chat_step_read to R.string.chat_step_reading
        "edit", "write" -> R.string.chat_step_edited to R.string.chat_step_editing
        "delete" -> R.string.chat_step_deleted to R.string.chat_step_deleting
        "move" -> R.string.chat_step_moved to R.string.chat_step_moving
        "search" -> R.string.chat_step_searched to R.string.chat_step_searching
        "fetch" -> R.string.chat_step_fetched to R.string.chat_step_fetching
        else -> return null
    }
    return stringResource(if (running) now else done)
}

/** Web's group header copy; a thought-only group reads "Thought" / "Thinking…". */
@Composable
private fun activityLabel(block: TurnLayout.Activity, running: Boolean): String {
    val summary = block.summary
    val parts = buildList {
        if (summary.commands > 0) add(pluralStringResource(R.plurals.chat_activity_commands, summary.commands, summary.commands))
        if (summary.reads > 0) add(pluralStringResource(R.plurals.chat_activity_reads, summary.reads, summary.reads))
        if (summary.edits > 0) add(pluralStringResource(R.plurals.chat_activity_edits, summary.edits, summary.edits))
        if (summary.searches > 0) add(pluralStringResource(R.plurals.chat_activity_searches, summary.searches, summary.searches))
        if (summary.fetches > 0) add(pluralStringResource(R.plurals.chat_activity_fetches, summary.fetches, summary.fetches))
        if (summary.others > 0) add(pluralStringResource(R.plurals.chat_activity_tools, summary.others, summary.others))
    }
    if (parts.isNotEmpty()) return parts.joinToString(" · ")
    return stringResource(if (running) R.string.chat_activity_thinking else R.string.chat_activity_thought)
}

/** The agent's checklist: done items checked and dimmed, the current one emphasized. */
@Composable
private fun Checklist(item: TurnItem.Checklist, modifier: Modifier = Modifier) {
    val colors = LodyTheme.colors
    androidx.compose.foundation.layout.Column(
        modifier.fillMaxWidth().padding(horizontal = TranscriptMargin).padding(bottom = LodySpacing.md),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        for ((content, status) in item.entries) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                val done = status == "completed"
                Icon(
                    if (done) LodyIcons.Check else LodyIcons.StateWaiting,
                    contentDescription = null,
                    tint = if (done) colors.successDefault else colors.iconTertiary,
                    modifier = Modifier.padding(top = 2.dp).size(LodyIconSize.sm),
                )
                Text(
                    content,
                    style = LodyTheme.typography.subhead,
                    color = when {
                        done -> colors.textTertiary
                        status == "in_progress" -> colors.textPrimary
                        else -> colors.textSecondary
                    },
                )
            }
        }
    }
}

/** A failure the turn ended with, in the danger tone; other notices stay quiet. */
@Composable
private fun Notice(item: TurnItem.Notice, modifier: Modifier = Modifier) {
    val colors = LodyTheme.colors
    Row(
        modifier.fillMaxWidth().padding(horizontal = TranscriptMargin).padding(bottom = LodySpacing.md),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Icon(LodyIcons.Alert, contentDescription = null, tint = if (item.failure) colors.dangerDefault else colors.iconTertiary, modifier = Modifier.padding(top = 2.dp).size(LodyIconSize.sm))
        Text(item.text, style = LodyTheme.typography.subhead, color = if (item.failure) colors.dangerDefault else colors.textSecondary)
    }
}

/** Web's agent shimmer, as a soft pulse: only text that is still happening moves. */
@Composable
private fun Modifier.shimmer(): Modifier {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val alpha = transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.45f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
        label = "shimmer-alpha",
    )
    return graphicsLayer { this.alpha = alpha.value }
}

/**
 * Loads and keeps step details for the transcript's life, keyed by step and status (a running
 * step's detail is fetched again once it settles). [available] is false where the screen has no
 * runtime to ask (previews, the stream probe).
 */
class StepDetails(private val load: (suspend (entryId: String, itemId: String) -> StepDetail)?) {
    val available: Boolean get() = load != null
    internal val cache = androidx.compose.runtime.mutableStateMapOf<String, StepDetail>()
    internal suspend fun fetch(entryId: String, itemId: String): StepDetail = load!!(entryId, itemId)
}

/**
 * Web's `ToolDetailSheet`: ONE raised card under the step, sections in content order — the
 * command in code type, its output, a diff's removed and added lines — with native text
 * selection, no header restating the step.
 */
@Composable
private fun StepDetailCard(entryId: String, tool: TurnItem.Tool, details: StepDetails, modifier: Modifier = Modifier) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val key = "${tool.id}:${tool.status}"
    val loaded = rememberAutoRefresh(
        key,
        initial = details.cache[key],
        onError = { AutoRefreshOutcome.Failed(Unit, retryable = it.isRetryableRead()) },
    ) {
        val fetched = details.fetch(entryId, tool.id)
        details.cache[key] = fetched
        AutoRefreshOutcome.Ready(fetched)
    }
    val detail = details.cache[key] ?: (loaded.state as? AutoRefreshState.Ready)?.value
    val failed = loaded.state is AutoRefreshState.Failed && detail == null
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(LodySpacing.md)
    androidx.compose.foundation.layout.Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = TranscriptMargin)
            .padding(top = LodySpacing.xxs, bottom = LodySpacing.sm)
            .shadow(LodySpacing.xxs, shape, clip = false)
            .background(colors.bgRaised, shape)
            .border(0.5.dp, colors.borderSubtle, shape)
            .padding(LodySpacing.md),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        when {
            failed -> Text(stringResource(R.string.chat_step_detail_failed), style = type.footnote, color = colors.textTertiary)
            detail == null -> app.lody.android.designsystem.LodyLoadingIndicator(Modifier.size(LodyIconSize.lg))
            detail.blocks.isEmpty() && detail.rawInput.isNullOrBlank() -> Text(stringResource(R.string.chat_step_detail_empty), style = type.footnote, color = colors.textTertiary)
            else -> androidx.compose.foundation.text.selection.SelectionContainer(Modifier.excludesKeyboardTapDismiss()) {
                androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                    detail.blocks.forEachIndexed { index, block ->
                        DetailBlock(block, keyPrefix = "${entryId}:${tool.id}:$index")
                    }
                    if (detail.blocks.isEmpty() && !detail.rawInput.isNullOrBlank()) {
                        DetailBlock(StepBlock.Code(detail.rawInput), keyPrefix = "${entryId}:${tool.id}:rawInput")
                    }
                    if (detail.truncated) Text(stringResource(R.string.chat_step_detail_truncated), style = type.caption, color = colors.textTertiary)
                }
            }
        }
    }
}

@Composable
private fun DetailBlock(block: StepBlock, keyPrefix: String = "") {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val code = type.footnote.copy(fontFamily = type.code.fontFamily)
    when (block) {
        is StepBlock.Command -> Text("$ ${block.command}", style = code, color = colors.textPrimary)
        is StepBlock.Code -> {
            val hScroll = rememberScrollState()
            Box(Modifier.fillMaxWidth().lodyHorizontalScrollbar(hScroll).horizontalScroll(hScroll)) {
                Text(block.code, style = code, color = colors.textPrimary)
            }
        }
        is StepBlock.Output -> {
            // Long output keeps its tail, where the result usually is.
            val lines = block.text.trimEnd().lines()
            val shown = if (lines.size > OutputLines) listOf("…") + lines.takeLast(OutputLines) else lines
            Text(shown.joinToString("\n"), style = code, color = colors.textSecondary)
            block.exitCode?.takeIf { it != 0 }?.let {
                Text(stringResource(R.string.chat_step_exit_code, it), style = type.caption, color = colors.dangerDefault)
            }
        }
        is StepBlock.Diff -> androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            if (block.path.isNotBlank()) Text(block.path.substringAfterLast('/'), style = type.caption, color = colors.textTertiary)
            val removed = block.oldText.lines().filter { it.isNotEmpty() }.take(DiffLines)
            val added = block.newText.lines().filter { it.isNotEmpty() }.take(DiffLines)
            for (line in removed) DiffLine("− $line", colors.diffRemovedText, colors.diffRemovedBg, code)
            for (line in added) DiffLine("+ $line", colors.diffAddedText, colors.diffAddedBg, code)
        }
        is StepBlock.Text -> Text(block.text, style = type.footnote, color = colors.textSecondary)
        is StepBlock.Image -> androidx.compose.foundation.text.selection.DisableSelection {
            InlineBytesImage(
                id = keyPrefix.ifEmpty { block.fileName },
                fileName = block.fileName,
                mimeType = block.mimeType,
                bytes = block.bytes,
            )
        }
    }
}

@Composable
private fun DiffLine(text: String, color: androidx.compose.ui.graphics.Color, background: androidx.compose.ui.graphics.Color, style: androidx.compose.ui.text.TextStyle) {
    Text(
        text, style = style, color = color, maxLines = 3, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().background(background).padding(horizontal = LodySpacing.xs),
    )
}

private const val OutputLines = 40
private const val DiffLines = 60

/**
 * The turn's output card: one raised card with a row per kind of output, both drawn by the same
 * [OutputRow] so the card reads as one component — its background tasks and sub-agents and its
 * changed files. Each row opens its own near full-screen sheet ([TasksSheet], [FilesSheet]),
 * where an item slides to its detail. Neutral tones; iOS draws the same card.
 */
internal fun LazyListScope.turnOutput(entry: ChatEntry.Assistant, onOpenTasks: (String) -> Unit, onOpenFiles: (String) -> Unit) {
    val tasks = entry.layout.tasks
    val files = if (entry.working) emptyList() else entry.files
    if (tasks.isEmpty() && files.isEmpty()) return
    val key = "${entry.id}#output"
    if (tasks.isNotEmpty()) {
        item(key = "$key:tasks", contentType = "output-row") {
            TaskCard(tasks, Modifier.cardSegment(if (files.isEmpty()) Segment.Only else Segment.First)) { onOpenTasks(entry.id) }
        }
    }
    if (files.isNotEmpty()) {
        item(key = "$key:files", contentType = "output-row") {
            FilesRow(files, Modifier.cardSegment(if (tasks.isEmpty()) Segment.Only else Segment.Last)) { onOpenFiles(entry.id) }
        }
    }
    item(key = "$key:end", contentType = "output-end") { androidx.compose.foundation.layout.Spacer(Modifier.padding(bottom = LodySpacing.md)) }
}

/**
 * One row of the output card: a leading mark, the title with an optional second line, an
 * optional trailing detail and the disclosure chevron. The second line and the mark animate in
 * and out with the row's size.
 */
@Composable
private fun OutputRow(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    leading: @Composable () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
    onOpen: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        // A 24 dp live mark sets the slot for every output row, so the task card's text keeps
        // its alignment when the mark settles back to the 16 dp glyph.
        androidx.compose.foundation.layout.Box(Modifier.size(LodyIconSize.lg), contentAlignment = Alignment.Center) { leading() }
        androidx.compose.foundation.layout.Column(Modifier.weight(1f).animateContentSize()) {
            Text(title, style = type.subhead, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            detail?.let { Text(it, style = type.caption, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.shimmer()) }
        }
        trailing?.invoke()
        Icon(LodyIcons.Forward, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.sm))
    }
}

/**
 * The line that closes a finished turn, always last, as iOS `ChatMessageActionsCell`: Copy, Info
 * and Fork packed tightly at the message edge (48 dp touch targets overlapping), then the finish
 * time beside them; no model line.
 */
internal fun LazyListScope.turnFooter(entry: ChatEntry.Assistant, actions: MessageActionState) {
    if (entry.working) return
    item(key = "${entry.id}#footer", contentType = "footer") {
        val inset = (app.lody.android.designsystem.LodySize.controlLg - LodyIconSize.sm) / 2
        Row(
            Modifier.fillMaxWidth().padding(horizontal = TranscriptMargin).offset(x = -inset),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(-LodySpacing.lg),
        ) {
            MessageCopyButton(entry.layout.visible.filterIsInstance<TurnLayout.Content>().mapNotNull { (it.item as? app.lody.android.runtime.TurnItem.Text)?.text }.joinToString("\n\n"))
            MessageActionButton(LodyIcons.Info, stringResource(R.string.message_info)) { actions.info(entry.id) }
            MessageActionButton(LodyIcons.Branch, stringResource(R.string.message_fork)) { actions.fork(entry.id) }
            if (entry.who.time.isNotBlank()) {
                Text(entry.who.time, style = LodyTheme.typography.footnote, color = LodyTheme.colors.textTertiary, maxLines = 1,
                    modifier = Modifier.padding(start = LodySpacing.md))
            }
        }
    }
}

@Composable
private fun FilesRow(files: List<app.lody.android.runtime.FileChange>, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val colors = LodyTheme.colors
    val digits = LodyTheme.typography.footnote.copy(fontFeatureSettings = "tnum")
    OutputRow(
        pluralStringResource(R.plurals.chat_files_count, files.size, files.size),
        modifier,
        leading = { Icon(LodyIcons.FileDiff, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm)) },
        trailing = {
            Text("+${files.sumOf { it.added }}", style = digits, color = colors.diffAddedText)
            Text("−${files.sumOf { it.removed }}", style = digits, color = colors.diffRemovedText)
        },
        onOpen = onOpen,
    )
}

/** A changed file as a sheet row; null counts mean the computer reported no numbers for it. */
private data class ChangedFile(val path: String, val added: Int? = null, val removed: Int? = null)

/**
 * A turn's changed files in a near full-screen native sheet (or side Inspector on wide/book
 * postures), the same shape as [TasksSheet]: the title and totals, then the files as one card of
 * ruled rows (name in code type, folder, +/−); a row slides to that file's [DiffPage] inside the
 * panel and the back arrow or system Back slides back.
 */
@Composable
internal fun FilesSheet(
    entryId: String,
    files: List<app.lody.android.runtime.FileChange>,
    loadDiff: (suspend (entryId: String, path: String, cursor: String?) -> app.lody.android.runtime.FileDiff)?,
    onDismiss: () -> Unit,
    sessionKey: String = "",
) {
    val mapped = files.map { ChangedFile(it.path, it.added, it.removed) }
    val diffLoader: (suspend (String, String?) -> app.lody.android.runtime.FileDiff)? =
        loadDiff?.let { loader -> { path: String, cursor: String? -> loader(entryId, path, cursor) } }
    app.lody.android.home.LodyAdaptiveSheet(
        onDismiss = onDismiss,
        style = app.lody.android.home.LodySheetStyle.EdgeToEdge,
    ) { contentModifier ->
        ChangedFilesContent(
            files = mapped,
            loadDiff = diffLoader,
            modifier = contentModifier,
            sessionKey = "$sessionKey:turn:$entryId",
        )
    }
}

/**
 * The working tree's changed files, the same sheet as [FilesSheet], loaded from the session's
 * computer when it opens; an unavailable list says why instead of showing an empty one, and the
 * top-right refresh retries it without closing the sheet.
 */
@Composable
internal fun WorkspaceChangesSheet(
    loadChanges: suspend (cursor: String?, limit: Int?) -> app.lody.android.runtime.WorkspaceChanges,
    loadDiff: suspend (path: String, cursor: String?) -> app.lody.android.runtime.FileDiff,
    onDismiss: () -> Unit,
    /** The HEAD-against-worktree comparison (`仅未提交`), whose empty list is a real answer. */
    uncommitted: Boolean = false,
    /** A list the caller already loaded for this scope; reused instead of a second request. */
    initial: app.lody.android.runtime.WorkspaceChanges.Ready? = null,
    sessionKey: String = "",
) {
    val colors = LodyTheme.colors
    val scopeKey = "$sessionKey:${if (uncommitted) "uncommitted" else "branch"}"
    val coroutineScope = rememberCoroutineScope()
    var diffOpen by androidx.compose.runtime.remember(scopeKey) { androidx.compose.runtime.mutableStateOf(false) }
    var pageGeneration by remember(scopeKey) { mutableIntStateOf(if (initial != null) 1 else 0) }
    var pagedState by remember(scopeKey) {
        mutableStateOf(
            initial?.let { changes ->
                PagedListReducer.initial(
                    scopeKey = scopeKey,
                    generation = 1,
                    items = changes.files.map { ChangedFile(it.path, it.added, it.removed) },
                    nextCursor = changes.nextCursor,
                    coverage = changes.coverage,
                    truncated = changes.truncated,
                )
            },
        )
    }
    var loadMoreJob by remember(scopeKey) { mutableStateOf<Job?>(null) }
    DisposableEffect(scopeKey) {
        onDispose { loadMoreJob?.cancel(); loadMoreJob = null }
    }
    val loaded = rememberAutoRefresh<PagedListState<ChangedFile>, String?>(
        scopeKey,
        initial = pagedState,
        onError = { failure ->
            when {
                isPermissionDeniedCodeCollabFailure(failure) ->
                    AutoRefreshOutcome.Failed("permission_denied", retryable = false)
                isSessionArchivedCodeCollabFailure(failure) ->
                    AutoRefreshOutcome.Failed("session_archived", retryable = false)
                isStaleCodeCollabFailure(failure) ->
                    AutoRefreshOutcome.Failed("stale", retryable = false)
                else -> AutoRefreshOutcome.Failed(null, retryable = failure.isRetryableRead())
            }
        },
    ) {
        loadMoreJob?.cancel()
        loadMoreJob = null
        when (val changes = loadChanges(null, CodeCollabPaging.DEFAULT_LIMIT)) {
            is app.lody.android.runtime.WorkspaceChanges.Ready -> {
                pageGeneration += 1
                val fresh = PagedListReducer.initial(
                    scopeKey = scopeKey,
                    generation = pageGeneration,
                    items = changes.files.map { ChangedFile(it.path, it.added, it.removed) },
                    nextCursor = changes.nextCursor,
                    coverage = changes.coverage,
                    truncated = changes.truncated,
                )
                pagedState = fresh
                AutoRefreshOutcome.Ready(fresh)
            }
            is app.lody.android.runtime.WorkspaceChanges.Unavailable ->
                AutoRefreshOutcome.Failed(changes.reason, retryable = workspaceUnavailableRetryable(changes.reason))
        }
    }
    fun loadMore() {
        val current = pagedState ?: return
        val generation = current.generation
        val (started, cursor) = PagedListReducer.beginLoadMore(current, scopeKey, generation)
        if (cursor == null) return
        pagedState = started
        loadMoreJob?.cancel()
        loadMoreJob = coroutineScope.launch {
            try {
                when (val next = loadChanges(cursor, CodeCollabPaging.DEFAULT_LIMIT)) {
                    is app.lody.android.runtime.WorkspaceChanges.Ready -> {
                        pagedState = pagedState?.let { latest ->
                            PagedListReducer.applyNextPage(
                                state = latest,
                                expectedScopeKey = scopeKey,
                                expectedGeneration = generation,
                                requestedCursor = cursor,
                                pageItems = next.files.map { ChangedFile(it.path, it.added, it.removed) },
                                nextCursor = next.nextCursor,
                                coverage = next.coverage,
                                truncated = next.truncated,
                                keySelector = { it.path },
                            )
                        }
                    }
                    is app.lody.android.runtime.WorkspaceChanges.Unavailable -> {
                        val loadError = when {
                            isPermissionDeniedCodeCollabReason(next.reason) -> LoadMoreError.PermissionDenied
                            isStaleCodeCollabReason(next.reason) -> LoadMoreError.Stale
                            else -> LoadMoreError.Failed(
                                workspaceUnavailableMessage(next.reason),
                                retryable = workspaceUnavailableRetryable(next.reason),
                            )
                        }
                        pagedState = pagedState?.let { latest ->
                            PagedListReducer.failLoadMore(latest, scopeKey, generation, cursor, loadError)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                val loadError = when {
                    isPermissionDeniedCodeCollabFailure(error) -> LoadMoreError.PermissionDenied
                    isSessionArchivedCodeCollabFailure(error) -> LoadMoreError.Failed(
                        R.string.chat_error_session_archived,
                        retryable = false,
                    )
                    isStaleCodeCollabFailure(error) -> LoadMoreError.Stale
                    else -> LoadMoreError.Failed(
                        R.string.code_collab_load_more_failed,
                        retryable = error.isRetryableRead(),
                    )
                }
                pagedState = pagedState?.let { latest ->
                    PagedListReducer.failLoadMore(latest, scopeKey, generation, cursor, loadError)
                }
            }
        }
    }
    app.lody.android.home.LodyAdaptiveSheet(
        onDismiss = onDismiss,
        style = app.lody.android.home.LodySheetStyle.EdgeToEdge,
    ) { bodyModifier ->
        Box(bodyModifier) {
            when (val current = loaded.state) {
                AutoRefreshState.Loading -> Box(
                    Modifier.fillMaxSize().padding(top = SheetHeaderRowHeight),
                    contentAlignment = Alignment.Center,
                ) { app.lody.android.designsystem.LodyLoadingIndicator(Modifier.size(LodySize.controlLg)) }
                is AutoRefreshState.Failed -> Column(
                    Modifier.fillMaxSize().padding(top = SheetHeaderRowHeight)
                        .padding(horizontal = TranscriptMargin, vertical = LodySpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Text(
                        stringResource(workspaceUnavailableMessage(current.error)),
                        style = LodyTheme.typography.subhead, color = colors.textSecondary,
                    )
                }
                is AutoRefreshState.Ready -> {
                    val active = pagedState?.takeIf { it.scopeKey == scopeKey } ?: current.value
                    if (active.loadMoreError is LoadMoreError.PermissionDenied) {
                        Text(
                            stringResource(R.string.chat_diff_permission_denied),
                            style = LodyTheme.typography.subhead, color = colors.textSecondary,
                            modifier = Modifier.fillMaxSize().padding(top = SheetHeaderRowHeight)
                                .padding(horizontal = TranscriptMargin, vertical = LodySpacing.lg),
                        )
                    } else if (uncommitted && active.items.isEmpty() && !active.hasMore) {
                        Text(
                            stringResource(R.string.chat_diff_no_uncommitted_changes),
                            style = LodyTheme.typography.subhead, color = colors.textSecondary,
                            modifier = Modifier.fillMaxSize().padding(top = SheetHeaderRowHeight)
                                .padding(horizontal = TranscriptMargin, vertical = LodySpacing.lg),
                        )
                    } else ChangedFilesContent(
                        files = active.items,
                        loadDiff = loadDiff,
                        modifier = Modifier.fillMaxSize(),
                        listTopPadding = SheetHeaderRowHeight,
                        totalsComplete = !active.isPartial,
                        sessionKey = scopeKey,
                        pagingFooter = {
                            CodeCollabPagingFooter(
                                hasMore = active.hasMore,
                                loadingMore = active.loadingMore,
                                loadMoreError = active.loadMoreError,
                                statusCaption = if (active.isLimited) R.string.code_collab_list_limited else null,
                                staleMessage = R.string.code_collab_list_stale,
                                onLoadMore = ::loadMore,
                                onReload = {
                                    loadMoreJob?.cancel()
                                    loadMoreJob = null
                                    diffOpen = false
                                    loaded.refresh()
                                },
                            )
                        },
                    ) { diffOpen = it }
                }
            }
            if (!diffOpen) WorkspaceSheetHeader(
                title = stringResource(if (uncommitted) R.string.workspace_changes_title_uncommitted else R.string.workspace_changes_title),
                refreshEnabled = loaded.state !is AutoRefreshState.Loading,
                onRefresh = {
                    loadMoreJob?.cancel()
                    loadMoreJob = null
                    diffOpen = false
                    loaded.refresh()
                },
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }
}

/** One control-height title row plus the gap below it, which the floating headers reserve. */
private val SheetHeaderRowHeight = LodySize.controlLg + LodySpacing.sm

/**
 * The floating sheet title over the scrolling list, on the same fading page-colour backdrop as
 * the conversation header, so rows read beneath it.
 */
@Composable
private fun WorkspaceSheetHeader(
    title: String,
    refreshEnabled: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Row(
        modifier.fillMaxWidth().pageHeaderFade()
            .padding(horizontal = TranscriptMargin).padding(bottom = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.weight(1f).padding(start = LodySize.controlLg),
            contentAlignment = Alignment.Center,
        ) {
            Text(title, style = type.headline, color = colors.textPrimary)
        }
        WorkspaceRefreshButton(enabled = refreshEnabled, onClick = onRefresh)
    }
}

/** iOS's navigation-bar refresh: a round raised button, disabled while the list loads. */
@Composable
private fun WorkspaceRefreshButton(enabled: Boolean, onClick: () -> Unit) {
    val colors = LodyTheme.colors
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(LodySize.controlLg)) {
        Box(
            Modifier.size(LodySize.controlMd)
                .lodyFloatingCapsule(),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                LodyIcons.Refresh,
                contentDescription = stringResource(R.string.workspace_changes_refresh),
                tint = if (enabled) colors.iconPrimary else colors.iconTertiary,
                modifier = Modifier.size(LodyIconSize.md),
            )
        }
    }
}

/** The file list and the slide to one file's diff, shared by the turn and working-tree sheets. */
@Composable
private fun ChangedFilesContent(
    files: List<ChangedFile>,
    loadDiff: (suspend (path: String, cursor: String?) -> app.lody.android.runtime.FileDiff)?,
    modifier: Modifier = Modifier,
    /** What the sheet's floating title covers; 0 when the sheet has no title over the list. */
    listTopPadding: Dp = 0.dp,
    totalsComplete: Boolean = true,
    sessionKey: String = "",
    pagingFooter: (@Composable () -> Unit)? = null,
    onDiffShown: (Boolean) -> Unit = {},
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    var shown by androidx.compose.runtime.saveable.rememberSaveable(sessionKey) { androidx.compose.runtime.mutableStateOf<String?>(null) }
    androidx.activity.compose.BackHandler(enabled = shown != null) { shown = null }
    val showingDiff = loadDiff != null && shown?.let { path -> files.any { it.path == path } } == true
    androidx.compose.runtime.LaunchedEffect(showingDiff) { onDiffShown(showingDiff) }
    androidx.compose.animation.AnimatedContent(
        targetState = shown,
        modifier = modifier,
        transitionSpec = {
            val forward = targetState != null
            (androidx.compose.animation.slideInHorizontally { width -> if (forward) width / 3 else -width / 3 } + androidx.compose.animation.fadeIn())
                .togetherWith(androidx.compose.animation.slideOutHorizontally { width -> if (forward) -width / 3 else width / 3 } + androidx.compose.animation.fadeOut())
        },
        label = "files-sheet",
    ) { path ->
        val file = path?.let { wanted -> files.firstOrNull { it.path == wanted } }
        if (file != null && loadDiff != null) {
            DiffPage(file.path, file.added, file.removed, loadDiff, sessionKey) { shown = null }
            return@AnimatedContent
        }
        val totalsKnown = totalsComplete && files.isNotEmpty() && files.all { it.added != null && it.removed != null }
        val filesListState = rememberLazyListState()
        androidx.compose.foundation.lazy.LazyColumn(
            Modifier.fillMaxSize().lodyVerticalScrollbar(filesListState, topPadding = listTopPadding),
            state = filesListState,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(top = listTopPadding),
        ) {
            item(key = "title") {
                Row(
                    Modifier.padding(horizontal = TranscriptMargin).padding(bottom = LodySpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Text(pluralStringResource(R.plurals.chat_files_count, files.size, files.size), style = type.headline, color = colors.textPrimary, modifier = Modifier.weight(1f))
                    if (totalsKnown) {
                        val digits = type.subhead.copy(fontFeatureSettings = "tnum")
                        Text("+${files.sumOf { it.added ?: 0 }}", style = digits, color = colors.diffAddedText)
                        Text("−${files.sumOf { it.removed ?: 0 }}", style = digits, color = colors.diffRemovedText)
                    }
                }
            }
            files.forEachIndexed { index, file ->
                item(key = "file:$index:${file.path}") {
                    val segment = when {
                        files.size == 1 -> Segment.Only
                        index == 0 -> Segment.First
                        index == files.lastIndex -> Segment.Last
                        else -> Segment.Middle
                    }
                    Row(
                        Modifier.animateItem().cardSegment(segment).fillMaxWidth().heightIn(min = 52.dp)
                            .then(if (loadDiff != null) Modifier.clickable(role = Role.Button) { shown = file.path } else Modifier)
                            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                            Text(file.path.substringAfterLast('/'), style = type.subhead.copy(fontFamily = type.code.fontFamily), color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                            val folder = file.path.substringBeforeLast('/', "")
                            if (folder.isNotEmpty()) Text(folder, style = type.caption, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.StartEllipsis)
                        }
                        val digits = type.footnote.copy(fontFeatureSettings = "tnum")
                        if (file.added != null && file.removed != null) {
                            Text("+${file.added}", style = digits, color = colors.diffAddedText)
                            Text("−${file.removed}", style = digits, color = colors.diffRemovedText)
                        }
                        if (loadDiff != null) Icon(LodyIcons.Forward, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.xs))
                    }
                }
            }
            if (pagingFooter != null) {
                item(key = "paging-footer") { pagingFooter() }
            }
            item(key = "nav-inset") { NavigationBarSpacer() }
        }    }
}

/** Rows scroll beneath the navigation bar; this keeps the last row's bottom clear of it. */
@Composable
internal fun NavigationBarSpacer() {
    Spacer(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = LodySpacing.lg))
}

/**
 * One file's diff for the turn, shaped like iOS `FileDiffController`: the floating file header
 * with the More menu, hunks of changed lines with three lines of context, and a floating
 * Unified / Split and wrap / source-width switch. Old / new line numbers sit in the gutter,
 * removed and added lines on their diff tints, folded unchanged runs read "⋯ N unchanged lines",
 * and text stays selectable. The diff is computed off the main thread; layout choices persist
 * like iOS.
 */
@Composable
private fun DiffPage(
    path: String,
    added: Int?,
    removed: Int?,
    loadDiff: suspend (path: String, cursor: String?) -> app.lody.android.runtime.FileDiff,
    sessionKey: String = "",
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val code = type.footnote.copy(fontFamily = type.code.fontFamily)
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val diffScopeKey = "$sessionKey:$path"
    var pageGeneration by remember(diffScopeKey) { mutableIntStateOf(0) }
    var pagedDiff by remember(diffScopeKey) { mutableStateOf<PagedDiffState?>(null) }
    var computedResult by remember(diffScopeKey) { mutableStateOf<LineDiff.Result?>(null) }
    var loadMoreJob by remember(diffScopeKey) { mutableStateOf<Job?>(null) }
    DisposableEffect(diffScopeKey) {
        onDispose { loadMoreJob?.cancel(); loadMoreJob = null }
    }
    val loaded = rememberAutoRefresh<DiffContent, String?>(
        diffScopeKey,
        onError = { failure ->
            when {
                isPermissionDeniedCodeCollabFailure(failure) ->
                    AutoRefreshOutcome.Failed("permission_denied", retryable = false)
                isSessionArchivedCodeCollabFailure(failure) ->
                    AutoRefreshOutcome.Failed("session_archived", retryable = false)
                isStaleCodeCollabFailure(failure) ->
                    AutoRefreshOutcome.Failed("stale", retryable = false)
                else -> AutoRefreshOutcome.Failed(null, retryable = failure.isRetryableRead())
            }
        },
    ) {
        loadMoreJob?.cancel()
        loadMoreJob = null
        val diff = loadDiff(path, null)
        val counts = if (diff.added != null && diff.removed != null) diff.added to diff.removed else null
        val before = diff.oldText
        val after = diff.newText
        when {
            diff.unavailable != null ->
                AutoRefreshOutcome.Failed(diff.unavailable, retryable = diffUnavailableRetryable(diff.unavailable))
            diff.tooLarge -> AutoRefreshOutcome.Ready(DiffContent.TooLarge(counts))
            before == null || after == null -> AutoRefreshOutcome.Ready(DiffContent.Binary(counts))
            else -> {
                val result = withContext(Dispatchers.Default) { LineDiff.compute(before, after) }
                if (result.tooLarge) {
                    pagedDiff = null
                    computedResult = null
                    AutoRefreshOutcome.Ready(DiffContent.TooLarge(counts))
                } else {
                    pageGeneration += 1
                    val initialState = PagedDiffReducer.initial(diffScopeKey, pageGeneration, diff)
                    pagedDiff = initialState
                    computedResult = result
                    AutoRefreshOutcome.Ready(DiffContent.Ready(initialState.diff, result, counts))
                }
            }
        }
    }
    fun loadMoreWindow() {
        val current = pagedDiff ?: return
        val generation = current.generation
        val (started, cursor) = PagedDiffReducer.beginLoadMore(current, diffScopeKey, generation)
        if (cursor == null) return
        pagedDiff = started
        loadMoreJob?.cancel()
        loadMoreJob = scope.launch {
            try {
                val nextWindow = loadDiff(path, cursor)
                val updated = pagedDiff?.let { latest ->
                    PagedDiffReducer.applyNextWindow(latest, diffScopeKey, generation, cursor, nextWindow)
                } ?: return@launch
                if (updated.loadMoreError == null && updated.diff.oldText != null && updated.diff.newText != null) {
                    val recomputed = withContext(Dispatchers.Default) {
                        LineDiff.compute(updated.diff.oldText, updated.diff.newText)
                    }
                    if (pagedDiff?.scopeKey == diffScopeKey && pagedDiff?.generation == generation) {
                        if (recomputed.tooLarge) {
                            pagedDiff = updated.copy(
                                diff = updated.diff.copy(
                                    nextCursor = null,
                                    coverage = CodeCollabCoverage.Limited,
                                    truncated = true,
                                ),
                                loadMoreError = LoadMoreError.Failed(R.string.chat_diff_too_large, retryable = false),
                            )
                        } else {
                            pagedDiff = updated
                            computedResult = recomputed
                        }
                    }
                } else {
                    if (updated.loadMoreError is LoadMoreError.PermissionDenied) {
                        computedResult = null
                    }
                    pagedDiff = updated
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                val loadError = when {
                    isPermissionDeniedCodeCollabFailure(error) -> LoadMoreError.PermissionDenied
                    isSessionArchivedCodeCollabFailure(error) -> LoadMoreError.Failed(
                        R.string.chat_error_session_archived,
                        retryable = false,
                    )
                    isStaleCodeCollabFailure(error) -> LoadMoreError.Stale
                    else -> LoadMoreError.Failed(
                        R.string.code_collab_diff_load_more_failed,
                        retryable = error.isRetryableRead(),
                    )
                }
                if (loadError is LoadMoreError.PermissionDenied) {
                    computedResult = null
                }
                pagedDiff = pagedDiff?.let { latest ->
                    PagedDiffReducer.failLoadMore(latest, diffScopeKey, generation, cursor, loadError)
                }
            }
        }
    }
    var style by remember { mutableStateOf(DiffPreferences.style(context)) }
    var wrap by remember { mutableStateOf(DiffPreferences.wrap(context)) }
    var menuOpen by remember { mutableStateOf(false) }
    var previewing by rememberSaveable(diffScopeKey) { mutableStateOf(false) }
    BackHandler(enabled = previewing) { previewing = false }
    val loadedContent = (loaded.state as? AutoRefreshState.Ready)?.value
    val ready = loadedContent as? DiffContent.Ready
    val activePaged = pagedDiff?.takeIf { it.scopeKey == diffScopeKey }
    val revoked = activePaged?.loadMoreError is LoadMoreError.PermissionDenied
    val activeDiff = if (revoked) null else (activePaged?.diff ?: ready?.diff)
    val activeResult = if (revoked) null else (computedResult?.takeIf { activePaged != null } ?: ready?.result)
    val loadedCounts = if (revoked) null else (activeDiff?.let { d ->
        if (d.added != null && d.removed != null) d.added to d.removed else null
    } ?: loadedContent?.counts)
    val canUseFullDiff = isCompleteDiffForFullActions(
        diff = activeDiff,
        loadMoreError = activePaged?.loadMoreError,
        loadingMore = activePaged?.loadingMore == true,
    )
    LaunchedEffect(canUseFullDiff) {
        if (!canUseFullDiff && previewing) previewing = false
    }
    val previewText = if (canUseFullDiff) activeDiff?.newText else null
    val patchOldText = if (canUseFullDiff) activeDiff?.oldText else null
    if (previewing && previewText != null) {
        FilePreviewPage(path, previewText) { previewing = false }
        return
    }
    fun copy(value: String) {
        if (clipboardTextTooLarge(value)) {
            android.widget.Toast.makeText(context, R.string.chat_diff_copy_too_large, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        clipboard.setText(AnnotatedString(value))
        android.widget.Toast.makeText(context, R.string.chat_diff_copied, android.widget.Toast.LENGTH_SHORT).show()
    }
    val base = when (activeDiff?.base) {
        "turn" -> stringResource(R.string.chat_diff_base_turn)
        "current" -> stringResource(R.string.chat_diff_base_current)
        else -> null
    }
    Box(Modifier.fillMaxSize()) {
        androidx.compose.animation.Crossfade(loaded.state, label = "diff-state", modifier = Modifier.fillMaxSize()) { current ->
            when (current) {
                AutoRefreshState.Loading -> Box(
                    Modifier.fillMaxWidth().padding(top = SheetHeaderRowHeight).padding(LodySpacing.xl),
                    contentAlignment = Alignment.Center,
                ) {
                    app.lody.android.designsystem.LodyLoadingIndicator(Modifier.size(LodySize.controlLg))
                }
                is AutoRefreshState.Failed -> Column(
                    Modifier.padding(top = SheetHeaderRowHeight).padding(horizontal = TranscriptMargin, vertical = LodySpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Text(
                        stringResource(diffUnavailableMessage(current.error)),
                        style = type.subhead, color = colors.textSecondary,
                    )
                    if (isStaleCodeCollabReason(current.error)) {
                        LodyGlassCapsuleButton(
                            text = stringResource(R.string.code_collab_reload),
                            onClick = { loaded.refresh() },
                        )
                    }
                }
                is AutoRefreshState.Ready -> when (val content = current.value) {
                    is DiffContent.Binary, is DiffContent.TooLarge -> Text(
                        stringResource(if (content is DiffContent.Binary) R.string.chat_diff_binary else R.string.chat_diff_too_large),
                        style = type.subhead, color = colors.textSecondary,
                        modifier = Modifier.padding(top = SheetHeaderRowHeight).padding(horizontal = TranscriptMargin, vertical = LodySpacing.lg),
                    )
                    is DiffContent.Ready -> if (revoked) {
                        Text(
                            stringResource(R.string.chat_diff_permission_denied),
                            style = type.subhead, color = colors.textSecondary,
                            modifier = Modifier.padding(top = SheetHeaderRowHeight).padding(horizontal = TranscriptMargin, vertical = LodySpacing.lg),
                        )
                    } else {
                        val diffStatusCaption = when {
                            activePaged?.isLimited == true -> R.string.code_collab_diff_limited
                            activePaged?.isPartial == true -> R.string.code_collab_diff_partial
                            else -> null
                        }
                        val diffFooter: (androidx.compose.foundation.lazy.LazyListScope.() -> Unit)? =
                            if (activePaged != null && (activePaged.hasMore || activePaged.loadingMore || activePaged.loadMoreError != null || diffStatusCaption != null)) {
                                {
                                    item(key = "diff-paging-footer") {
                                        CodeCollabPagingFooter(
                                            hasMore = activePaged.hasMore,
                                            loadingMore = activePaged.loadingMore,
                                            loadMoreError = activePaged.loadMoreError,
                                            statusCaption = diffStatusCaption,
                                            staleMessage = R.string.code_collab_diff_stale,
                                            onLoadMore = ::loadMoreWindow,
                                            onReload = {
                                                loadMoreJob?.cancel()
                                                loadMoreJob = null
                                                loaded.refresh()
                                            },
                                        )
                                    }
                                }
                            } else null
                        ReadyDiff(activeResult ?: content.result, style, wrap, code, SheetHeaderRowHeight, diffFooter)
                    }
                }
            }
        }
        if (ready != null && !revoked) {
            // Fade the code out under the floating controls, as iOS `LodyEdgeFade` does.
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(DiffControlsInset)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, colors.bgBase))),
            )
            DiffControls(
                style, wrap,
                onStyle = { style = it; DiffPreferences.setStyle(context, it) },
                onWrap = { wrap = it; DiffPreferences.setWrap(context, it) },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = LodySpacing.lg),
            )
        }
        DiffPageHeader(
            path = path,
            added = added,
            removed = removed,
            loadedCounts = loadedCounts,
            base = base,
            canCopy = canUseFullDiff,
            canCopyPatch = canUseFullDiff,
            onCopy = ::copy,
            onCopyContents = { previewText?.let(::copy) },
            onCopyPatch = {
                val oldText = patchOldText
                val newText = previewText
                if (oldText != null && newText != null) scope.launch {
                    val patch = withContext(Dispatchers.Default) { UnifiedPatch.make(path, oldText, newText) }
                    copy(patch)
                }
            },
            onPreview = { if (canUseFullDiff) previewing = true },
            onBack = onBack,
            menuOpen = menuOpen,
            onMenuOpenChange = { menuOpen = it },
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

/** One-line text that can be dragged sideways; each edge fades only while more text waits there. */
@Composable
private fun FadingScrollingText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val scroll = remember(text) { ScrollState(0) }
    Box(modifier.clipToBounds()) {
        // Wrap a short line so it does not claim the row's leftover width; a long line still
        // stops at the viewport and scrolls under the fixed fade.
        Box(Modifier.horizontalScroll(scroll)) {
            Text(text, style = style, color = color, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
        }
        // The overlay matches the text height without feeding its own height back into the header.
        Box(Modifier.matchParentSize()) {
            if (scroll.value > 0) {
                Box(
                    Modifier.align(Alignment.CenterStart).width(HeaderFadeWidth).fillMaxHeight()
                        .background(Brush.horizontalGradient(listOf(colors.bgBase, Color.Transparent))),
                )
            }
            if (scroll.value < scroll.maxValue) {
                Box(
                    Modifier.align(Alignment.CenterEnd).width(HeaderFadeWidth).fillMaxHeight()
                        .background(Brush.horizontalGradient(listOf(Color.Transparent, colors.bgBase))),
                )
            }
        }
    }
}

/** The selected layout and line-wrapping, floating at the bottom as iOS `LodyDiffToolbar`. */
@Composable
private fun DiffControls(
    style: DiffStyle,
    wrap: Boolean,
    onStyle: (DiffStyle) -> Unit,
    onWrap: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val type = LodyTheme.typography
    val colors = LodyTheme.colors
    val haptics = LocalHapticFeedback.current
    fun tick() = haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    Row(modifier.height(LodySize.controlMd), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
        // Both groups use the same segment width, so the two pills read as one control family.
        SegmentGroup {
            listOf(DiffStyle.Unified to R.string.chat_diff_unified, DiffStyle.Split to R.string.chat_diff_split).forEach { (value, label) ->
                Segment(selected = style == value, onClick = { if (style != value) { tick(); onStyle(value) } }) {
                    Text(stringResource(label), style = type.label, color = if (style == value) colors.textPrimary else colors.textSecondary)
                }
            }
        }
        SegmentGroup {
            listOf(true to R.string.chat_diff_wrap, false to R.string.chat_diff_no_wrap).forEach { (value, label) ->
                Segment(selected = wrap == value, onClick = { if (wrap != value) { tick(); onWrap(value) } }) {
                    Icon(
                        if (value) LodyIcons.TextWrap else LodyIcons.MoveHorizontal,
                        contentDescription = stringResource(label),
                        tint = if (wrap == value) colors.textPrimary else colors.textSecondary,
                        modifier = Modifier.size(LodyIconSize.sm),
                    )
                }
            }
        }
    }
}

/** Back, the scrolling file name, totals and More menu over the diff, on the sheet's fading backdrop. */
@Composable
private fun DiffPageHeader(
    path: String,
    added: Int?,
    removed: Int?,
    loadedCounts: Pair<Int, Int>?,
    base: String?,
    canCopy: Boolean,
    canCopyPatch: Boolean,
    onCopy: (String) -> Unit,
    onCopyContents: () -> Unit,
    onCopyPatch: () -> Unit,
    onPreview: () -> Unit,
    onBack: () -> Unit,
    menuOpen: Boolean,
    onMenuOpenChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Row(
        modifier.fillMaxWidth().pageHeaderFade()
            .padding(end = TranscriptMargin).padding(bottom = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(LodyIcons.Back, contentDescription = stringResource(R.string.chat_files_back), tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.md))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // The name scrolls when long; the counts keep their full width after it and
                // sit 16 dp behind a short name, which only claims the width it needs.
                FadingScrollingText(
                    text = path.substringAfterLast('/'),
                    style = type.headline.copy(fontFamily = type.code.fontFamily),
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f, fill = false),
                )
                val counts = diffCounts(added, removed, loadedCounts?.first, loadedCounts?.second)
                val digits = type.subhead.copy(fontFeatureSettings = "tnum")
                Row(
                    Modifier.padding(start = LodySpacing.lg),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    if (base != null) Text(base, style = type.footnote, color = colors.textTertiary)
                    if (counts != null) {
                        Text("+${counts.first}", style = digits, color = colors.diffAddedText)
                        Text("−${counts.second}", style = digits, color = colors.diffRemovedText)
                    }
                }
            }
            val folder = path.substringBeforeLast('/', "")
            if (folder.isNotEmpty()) {
                FadingScrollingText(
                    text = folder,
                    style = type.caption,
                    color = colors.textTertiary,
                    modifier = Modifier.fillMaxWidth().padding(top = LodySpacing.xxs),
                )
            }
        }
        Box {
            IconButton(onClick = { onMenuOpenChange(true) }) {
                Icon(LodyIcons.More, contentDescription = stringResource(R.string.chat_diff_more), tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.md))
            }
            DropdownMenu(menuOpen, onDismissRequest = { onMenuOpenChange(false) }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chat_diff_copy_file_name), style = type.body) },
                    leadingIcon = { Icon(LodyIcons.Copy, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm)) },
                    onClick = { onMenuOpenChange(false); onCopy(path.substringAfterLast('/')) },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chat_diff_copy_path), style = type.body) },
                    leadingIcon = { Icon(LodyIcons.Folder, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm)) },
                    onClick = { onMenuOpenChange(false); onCopy(path) },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chat_diff_copy_contents), style = type.body) },
                    leadingIcon = { Icon(LodyIcons.File, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm)) },
                    enabled = canCopy,
                    onClick = { onMenuOpenChange(false); onCopyContents() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chat_diff_copy_patch), style = type.body) },
                    leadingIcon = { Icon(LodyIcons.WorkspaceChanges, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm)) },
                    enabled = canCopyPatch,
                    onClick = { onMenuOpenChange(false); onCopyPatch() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chat_diff_preview_file), style = type.body) },
                    leadingIcon = { Icon(LodyIcons.Eye, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm)) },
                    enabled = canCopy,
                    onClick = { onMenuOpenChange(false); onPreview() },
                )
            }
        }
    }
}

/** One pill: an opaque tinted track with the selected segment as a white capsule (iOS). */
@Composable
private fun SegmentGroup(content: @Composable RowScope.() -> Unit) {
    val colors = LodyTheme.colors
    Row(
        Modifier.height(LodySize.controlSm).clip(CircleShape)
            // Compose the translucent tint over an opaque base, so code behind the floating
            // controls never shows through the toolbar.
            .background(colors.bgBase)
            .background(colors.fillTertiary)
            .padding(DiffSegmentInset),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun RowScope.Segment(
    selected: Boolean,
    onClick: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = LodyTheme.colors
    Row(
        Modifier.fillMaxHeight().clip(CircleShape)
            .background(if (selected) colors.bgOverlay else Color.Transparent)
            .then(
                if (selected) Modifier.border(0.5.dp, colors.borderSubtle.copy(alpha = 0.5f), CircleShape)
                else Modifier,
            )
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .widthIn(min = DiffSegmentWidth)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        content = content,
    )
}

/** Wrapped rows fill the viewport; source-width rows scroll horizontally (iOS `DiffDocumentView`). */
@Composable
private fun ReadyDiff(
    result: LineDiff.Result,
    style: DiffStyle,
    wrap: Boolean,
    code: TextStyle,
    topInset: Dp = 0.dp,
    footer: (androidx.compose.foundation.lazy.LazyListScope.() -> Unit)? = null,
) {
    val longLineHint = stringResource(R.string.chat_diff_line_too_long)
    if (wrap) {
        val listState = rememberLazyListState()
        SelectionContainer {
            LazyColumn(
                Modifier.fillMaxSize().lodyVerticalScrollbar(listState, topPadding = topInset, bottomPadding = DiffControlsInset),
                state = listState,
                contentPadding = PaddingValues(top = topInset, bottom = DiffControlsInset),
            ) {
                diffRows(result, style, code, wrap = true)
                footer?.invoke(this)
            }
        }
        return
    }
    if (style == DiffStyle.Split) {
        // Split keeps both panes on screen; one offset moves both so a wide line stays comparable.
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val density = LocalDensity.current
            val measurer = rememberTextMeasurer()
            val textWidth = remember(result, density) {
                with(density) { measureMaxCodeWidth(measurer, result, code, longLineHint).toDp() + LodySpacing.lg }
            }
            // One pane's text viewport: half the row, less the fixed line number and paddings.
            val paneText = maxWidth / 2 - LodySpacing.sm - LodySpacing.xs * 2 - 32.dp
            val maxOffset = with(density) { (textWidth - paneText).toPx().coerceAtLeast(0f) }
            val offset = remember { mutableFloatStateOf(0f) }
            val currentMax = rememberUpdatedState(maxOffset)
            // A new file starts at the source's first column, never at the previous file's offset.
            LaunchedEffect(result, maxOffset) { offset.floatValue = 0f }
            val scroll = remember {
                ScrollableState { delta ->
                    val before = offset.floatValue
                    val next = (before + delta).coerceIn(0f, currentMax.value)
                    offset.floatValue = next
                    next - before
                }
            }
            // The scrollable fills the content area, so empty space below a short diff drags too.
            val splitListState = rememberLazyListState()
            Box(Modifier.fillMaxSize().scrollable(scroll, Orientation.Horizontal, reverseDirection = true)) {
                SelectionContainer {
                    LazyColumn(
                        Modifier.fillMaxSize().lodyVerticalScrollbar(splitListState, topPadding = topInset, bottomPadding = DiffControlsInset),
                        state = splitListState,
                        contentPadding = PaddingValues(top = topInset, bottom = DiffControlsInset),
                    ) {
                        diffRows(result, style, code, wrap = false, split = SplitScroll(offset))
                        footer?.invoke(this)
                    }
                }
                // The split runs the full height, so the empty space below a one-line diff still scrolls.
                Box(
                    Modifier.align(Alignment.Center).fillMaxHeight().padding(bottom = DiffControlsTop)
                        .width(1.dp).background(LodyTheme.colors.borderSubtle),
                )
            }
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val viewport = maxWidth
        val contentWidth = remember(result, viewport, density) {
            val text = with(density) { measureMaxCodeWidth(measurer, result, code, longLineHint).toDp() }
            maxOf(viewport, DiffUnifiedGutter + text + LodySpacing.lg)
        }
        val hScroll = rememberScrollState()
        val vState = rememberLazyListState()
        Box(
            Modifier
                .fillMaxSize()
                .lodyVerticalScrollbar(vState, topPadding = topInset, bottomPadding = DiffControlsInset)
                .lodyHorizontalScrollbar(hScroll),
        ) {
            Box(Modifier.fillMaxSize().horizontalScroll(hScroll)) {
                SelectionContainer {
                    LazyColumn(
                        Modifier.width(contentWidth).fillMaxHeight(),
                        state = vState,
                        contentPadding = PaddingValues(top = topInset, bottom = DiffControlsInset),
                    ) {
                        diffRows(result, style, code, wrap = false)
                        footer?.invoke(this)
                    }
                }
            }
        }
    }
}

/** The widest shown line in pixels, capped so a pathological line cannot exceed layout limits. */
private fun measureMaxCodeWidth(measurer: TextMeasurer, result: LineDiff.Result, style: TextStyle, hint: String): Int {
    // Only the longest lines can set the width; measuring every shown line freezes a large diff.
    val widest = widestLines(result).maxOfOrNull { line ->
        measurer.measure(AnnotatedString(sourceLine(line, hint)), style, softWrap = false, maxLines = 1, skipCache = true).size.width
    } ?: 0
    return minOf(widest, MaxCodeWidthPx)
}

/** One source-width line; a single enormous line is cut so the page stays responsive. */
private fun sourceLine(text: String, hint: String): String =
    if (text.length <= MaxSourceLineChars) text else text.take(MaxSourceLineChars) + "… " + hint

private fun androidx.compose.foundation.lazy.LazyListScope.diffRows(
    result: LineDiff.Result,
    style: DiffStyle,
    code: TextStyle,
    wrap: Boolean,
    split: SplitScroll? = null,
) {
    result.hunks.forEachIndexed { hunkIndex, hunk ->
        if (hunk.skippedBefore > 0) item(key = "skip:$hunkIndex") { FoldedLines(hunk.skippedBefore) }
        when (style) {
            DiffStyle.Unified -> hunk.lines.forEachIndexed { lineIndex, line ->
                item(key = "$hunkIndex:$lineIndex") { UnifiedDiffLineRow(line, code, wrap) }
            }
            DiffStyle.Split -> LineDiff.pairs(hunk.lines).forEachIndexed { pairIndex, pair ->
                item(key = "$hunkIndex:$pairIndex") { SplitDiffLineRow(pair, code, wrap, split) }
            }
        }
    }
    if (result.skippedAfter > 0) item(key = "skip:end") { FoldedLines(result.skippedAfter) }
    if (result.hunks.isEmpty()) item(key = "same") {
        Text(
            stringResource(R.string.chat_diff_same), style = LodyTheme.typography.subhead, color = LodyTheme.colors.textSecondary,
            modifier = Modifier.padding(horizontal = TranscriptMargin, vertical = LodySpacing.lg),
        )
    }
}

/** Split source-width text: both panes read one offset, so they stay aligned while dragged. */
private data class SplitScroll(val offset: State<Float>)

private sealed interface DiffContent {
    val counts: Pair<Int, Int>?
    data class Binary(override val counts: Pair<Int, Int>?) : DiffContent
    data class TooLarge(override val counts: Pair<Int, Int>?) : DiffContent
    data class Ready(
        val diff: app.lody.android.runtime.FileDiff,
        val result: LineDiff.Result,
        override val counts: Pair<Int, Int>?,
    ) : DiffContent
}

@Composable
private fun FoldedLines(count: Int) {
    Text(
        pluralStringResource(R.plurals.chat_diff_unchanged, count, count),
        style = LodyTheme.typography.caption, color = LodyTheme.colors.textTertiary,
        modifier = Modifier.fillMaxWidth().background(LodyTheme.colors.fillTertiary).padding(horizontal = TranscriptMargin, vertical = LodySpacing.xs),
    )
}

@Composable
private fun UnifiedDiffLineRow(line: LineDiff.Line, style: TextStyle, wrap: Boolean) {
    val colors = LodyTheme.colors
    val longLineHint = stringResource(R.string.chat_diff_line_too_long)
    val (background, ink, mark) = when (line.kind) {
        LineDiff.Kind.Added -> Triple(colors.diffAddedBg, colors.diffAddedText, "+")
        LineDiff.Kind.Removed -> Triple(colors.diffRemovedBg, colors.diffRemovedText, "−")
        LineDiff.Kind.Context -> Triple(Color.Transparent, colors.textSecondary, " ")
    }
    val number = style.copy(color = colors.textTertiary, fontFeatureSettings = "tnum")
    Row(
        Modifier.fillMaxWidth().background(background).drawBehind {
            // A faint gutter behind both number columns, so rows scan by line number.
            drawRect(colors.fillTertiary, size = Size(UnifiedGutter.toPx(), size.height))
        }.padding(horizontal = LodySpacing.sm),
    ) {
        LineNumber(line.oldNumber, number, 32.dp)
        LineNumber(line.newNumber, number, 32.dp)
        Text(mark, style = style.copy(color = ink), modifier = Modifier.padding(horizontal = LodySpacing.xs))
        val textStyle = style.copy(color = if (line.kind == LineDiff.Kind.Context) colors.textPrimary else ink)
        if (wrap) {
            WrappedLine(
                text = line.text,
                style = textStyle,
                hint = stringResource(R.string.chat_diff_line_truncated),
                modifier = Modifier.weight(1f),
            )
        } else {
            Text(
                sourceLine(line.text, longLineHint),
                style = textStyle,
                softWrap = false,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SplitDiffLineRow(pair: LineDiff.Pair, style: TextStyle, wrap: Boolean, split: SplitScroll?) {
    val colors = LodyTheme.colors
    val leftBackground = splitTint(pair.left, colors)
    val rightBackground = splitTint(pair.right, colors)
    Row(
        Modifier.fillMaxWidth().drawBehind {
            val half = size.width / 2f
            drawRect(leftBackground, size = Size(half, size.height))
            drawRect(rightBackground, topLeft = Offset(half, 0f), size = Size(size.width - half, size.height))
            // Both panes get the same faint number gutter, drawn over the diff tint.
            val gutter = SplitGutter.toPx()
            drawRect(colors.fillTertiary, size = Size(gutter, size.height))
            drawRect(colors.fillTertiary, topLeft = Offset(half, 0f), size = Size(gutter, size.height))
        }.padding(horizontal = LodySpacing.sm),
    ) {
        if (!wrap && split != null) {
            SplitScrollSide(pair.left, pair.left?.oldNumber, style, split.offset, Modifier.weight(1f))
            SplitScrollSide(pair.right, pair.right?.newNumber, style, split.offset, Modifier.weight(1f))
        } else {
            SplitDiffSide(pair.left, pair.left?.oldNumber, style, Modifier.weight(1f))
            SplitDiffSide(pair.right, pair.right?.newNumber, style, Modifier.weight(1f))
        }
    }
}

private fun splitTint(line: LineDiff.Line?, colors: app.lody.android.designsystem.LodyColors): Color = when (line?.kind) {
    LineDiff.Kind.Added -> colors.diffAddedBg
    LineDiff.Kind.Removed -> colors.diffRemovedBg
    // The side with no line is the one the other side added or removed; a faint gray keeps the
    // two columns paired instead of leaving a hole in the comparison.
    null -> colors.fillTertiary
    else -> Color.Transparent
}

@Composable
private fun SplitDiffSide(line: LineDiff.Line?, number: Int?, style: TextStyle, modifier: Modifier) {
    val colors = LodyTheme.colors
    val ink = when (line?.kind) {
        LineDiff.Kind.Added -> colors.diffAddedText
        LineDiff.Kind.Removed -> colors.diffRemovedText
        else -> colors.textPrimary
    }
    val numberStyle = style.copy(color = colors.textTertiary, fontFeatureSettings = "tnum")
    Row(modifier.padding(horizontal = LodySpacing.xs).clipToBounds()) {
        LineNumber(number, numberStyle, 32.dp)
        WrappedLine(
            text = line?.text.orEmpty(),
            style = style.copy(color = ink),
            hint = stringResource(R.string.chat_diff_line_truncated),
            modifier = Modifier.weight(1f).padding(start = LodySpacing.xs),
        )
    }
}

/**
 * A diff line number. Its column stays [width] wide, so a five-digit number shrinks with
 * [TextAutoSize] instead of wrapping onto a second row and breaking the row's rhythm.
 */
@Composable
private fun LineNumber(number: Int?, style: TextStyle, width: Dp) {
    Text(
        number?.toString().orEmpty(),
        style = style,
        textAlign = TextAlign.End,
        maxLines = 1,
        softWrap = false,
        autoSize = TextAutoSize.StepBased(
            minFontSize = LineNumberMinFontSize,
            maxFontSize = style.fontSize,
            stepSize = LineNumberFontStep,
        ),
        modifier = Modifier.width(width),
    )
}

/**
 * One diff line with wrapping. A minified or generated line can be hundreds of kilobytes; a single
 * `Text` builds one enormous layout on the main thread, so the line is drawn as bounded runs that
 * begin on line breaks of the full layout, which keeps the wrap seamless. Past [MaxWrappedLineChars]
 * — about [MaxWrapChunks] runs — the tail is replaced by [hint].
 */
@Composable
private fun WrappedLine(text: String, style: TextStyle, hint: String, modifier: Modifier = Modifier) {
    val shown = remember(text, hint) { cappedWrappedLine(text, hint) }
    if (shown.length <= MaxWrapChunkChars) {
        Text(shown, style = style, modifier = modifier, softWrap = true, maxLines = Int.MAX_VALUE)
        return
    }
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier) {
        val chunks = remember(shown, constraints.maxWidth, style) {
            lineBoundaryChunks(shown, constraints.maxWidth, style, measurer)
        }
        Column {
            chunks.forEach { chunk ->
                Text(chunk, style = style, softWrap = true, maxLines = Int.MAX_VALUE)
            }
        }
    }
}

/** One split pane without wrapping: the number stays put while the source-width text scrolls. */
@Composable
private fun SplitScrollSide(
    line: LineDiff.Line?,
    number: Int?,
    style: TextStyle,
    scroll: State<Float>,
    modifier: Modifier,
) {
    val colors = LodyTheme.colors
    val ink = when (line?.kind) {
        LineDiff.Kind.Added -> colors.diffAddedText
        LineDiff.Kind.Removed -> colors.diffRemovedText
        else -> colors.textPrimary
    }
    val numberStyle = style.copy(color = colors.textTertiary, fontFeatureSettings = "tnum")
    val longLineHint = stringResource(R.string.chat_diff_line_too_long)
    Row(modifier.padding(horizontal = LodySpacing.xs)) {
        LineNumber(number, numberStyle, 32.dp)
        // Measure the line at source width, then slide it under the fixed line number and clip.
        Layout(
            content = {
                Text(
                    sourceLine(line?.text.orEmpty(), longLineHint),
                    style = style.copy(color = ink),
                    modifier = Modifier.padding(start = LodySpacing.xs),
                    softWrap = false,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                )
            },
            modifier = Modifier.weight(1f).clipToBounds(),
        ) { measurables, constraints ->
            val text = measurables.first().measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
            layout(constraints.maxWidth, text.height) {
                text.placeRelative(-scroll.value.roundToInt(), 0)
            }
        }
    }
}

/** The post-turn file as read-only, line-numbered source, opened from More → Preview file. */
@Composable
private fun FilePreviewPage(path: String, text: String, onBack: () -> Unit) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val code = type.footnote.copy(fontFamily = type.code.fontFamily)
    val number = code.copy(color = colors.textTertiary, fontFeatureSettings = "tnum")
    val lines = remember(text) {
        if (text.isEmpty()) emptyList() else text.removeSuffix("\n").split("\n")
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(end = TranscriptMargin), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(LodyIcons.Back, contentDescription = stringResource(R.string.chat_diff_preview_back), tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.md))
            }
            Column(Modifier.weight(1f)) {
                Text(path.substringAfterLast('/'), style = type.headline.copy(fontFamily = type.code.fontFamily), color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                val folder = path.substringBeforeLast('/', "")
                if (folder.isNotEmpty()) Text(folder, style = type.caption, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.StartEllipsis)
            }
        }
        val previewListState = rememberLazyListState()
        SelectionContainer(Modifier.fillMaxWidth().weight(1f)) {
            LazyColumn(
                Modifier.fillMaxSize().lodyVerticalScrollbar(previewListState, bottomPadding = LodySpacing.xl),
                state = previewListState,
                contentPadding = PaddingValues(bottom = LodySpacing.xl),
            ) {
                itemsIndexed(lines) { index, line ->
                    Row(
                        Modifier.fillMaxWidth().drawBehind {
                            drawRect(colors.fillTertiary, size = Size(PreviewGutter.toPx(), size.height))
                        }.padding(horizontal = LodySpacing.sm),
                    ) {
                        LineNumber(index + 1, number, 40.dp)
                        WrappedLine(
                            text = line,
                            style = code.copy(color = colors.textPrimary),
                            hint = stringResource(R.string.chat_diff_line_truncated),
                            modifier = Modifier.weight(1f).padding(start = LodySpacing.xs),
                        )
                    }
                }
            }
        }
    }
}

/** Height of the fade under the floating controls; [DiffControlsTop] is where the pill starts. */
private val DiffControlsInset = 72.dp
private val DiffControlsTop = 56.dp
private val HeaderFadeWidth = 24.dp
private val DiffUnifiedGutter = 104.dp

/** Both toolbar segments share one width, so the layout and wrap pills line up. */
private val DiffSegmentWidth = 72.dp
private val DiffSegmentInset = 2.dp

/** Faint number gutters, measured from the row's leading edge including its padding. */
private val UnifiedGutter = LodySpacing.sm + 64.dp
private val SplitGutter = LodySpacing.sm + LodySpacing.xs + 32.dp
private val PreviewGutter = LodySpacing.sm + 40.dp

/** A wide line number shrinks to this floor before it is allowed to clip. */
private val LineNumberMinFontSize = 8.sp
private val LineNumberFontStep = 0.5.sp

/**
 * Longest slice of one source line drawn in source-width mode. The platform cannot draw a single
 * glyph run much wider than 32k px, so a generated or minified line past this is cut, with an
 * ellipsis and a hint to switch to wrap mode (which lays the line out across many rows) instead
 * of silently rendering blank.
 */
private const val MaxSourceLineChars = 1500

/** Compose layout widths stop being meaningful above this; longer source-width text is clipped. */
private const val MaxCodeWidthPx = 200_000

internal enum class Segment { Only, First, Middle, Last }

/** One row's slice of the task card: rounded only where the card starts or ends, ruled between rows. */
@Composable
internal fun Modifier.cardSegment(segment: Segment): Modifier {
    val colors = LodyTheme.colors
    val radius = LodySpacing.md
    val shape = when (segment) {
        Segment.Only -> androidx.compose.foundation.shape.RoundedCornerShape(radius)
        Segment.First -> androidx.compose.foundation.shape.RoundedCornerShape(topStart = radius, topEnd = radius)
        Segment.Middle -> androidx.compose.ui.graphics.RectangleShape
        Segment.Last -> androidx.compose.foundation.shape.RoundedCornerShape(bottomStart = radius, bottomEnd = radius)
    }
    val rule = colors.borderSubtle
    return this
        .padding(horizontal = TranscriptMargin)
        .background(colors.fillTertiary, shape)
        .then(
            if (segment == Segment.Middle || segment == Segment.Last) Modifier.drawBehind {
                drawLine(rule, androidx.compose.ui.geometry.Offset(LodySpacing.md.toPx(), 0f), androidx.compose.ui.geometry.Offset(size.width - LodySpacing.md.toPx(), 0f), 0.5.dp.toPx())
            } else Modifier,
        )
        .clip(shape)
}

@Composable
private fun TaskCard(tasks: List<TurnItem.Task>, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val colors = LodyTheme.colors
    val running = tasks.count { it.running }
    OutputRow(
        tasksLabel(tasks),
        modifier,
        detail = tasks.lastOrNull { it.running && it.latest.isNotBlank() }?.latest,
        leading = {
            // The mark cross-fades as tasks start and settle. Both branches take the same slot,
            // so the settled glyph stays centred instead of snapping when the fade ends.
            androidx.compose.animation.Crossfade(running > 0, label = "tasks-mark") { live ->
                androidx.compose.foundation.layout.Box(Modifier.size(LodyIconSize.lg), contentAlignment = Alignment.Center) {
                    if (live) app.lody.android.designsystem.LodyLoadingIndicator(Modifier.size(LodyIconSize.lg))
                    else Icon(LodyIcons.Sessions, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
                }
            }
        },
        onOpen = onOpen,
    )
}

@Composable
private fun tasksLabel(tasks: List<TurnItem.Task>): String {
    val running = tasks.count { it.running }
    val background = tasks.all { it.background }
    return when {
        running > 0 && background -> pluralStringResource(R.plurals.chat_tasks_waiting_background, running, running)
        running > 0 -> pluralStringResource(R.plurals.chat_tasks_waiting, running, running)
        background -> pluralStringResource(R.plurals.chat_tasks_count_background, tasks.size, tasks.size)
        else -> pluralStringResource(R.plurals.chat_tasks_count, tasks.size, tasks.size)
    }
}

internal fun subagentElapsedSeconds(task: TurnItem.Task, nowEpochSeconds: Double): Long? {
    val start = task.startedAtEpochSeconds ?: return null
    if (!start.isFinite() || start < 0.0) return null
    val end = if (task.running) nowEpochSeconds else (task.endedAtEpochSeconds ?: return null)
    if (!end.isFinite() || end < 0.0) return null
    return ((end - start).coerceAtLeast(0.0)).toLong()
}

internal fun formatSubagentDuration(seconds: Long, secondsFormat: String, minutesFormat: String): String {
    val clamped = seconds.coerceAtLeast(0L)
    return if (clamped < 60L) {
        String.format(secondsFormat, clamped)
    } else {
        String.format(minutesFormat, clamped / 60L, clamped % 60L)
    }
}

internal fun formatCompactTaskCount(value: Long): String = when {
    value >= 1_000_000L -> String.format(java.util.Locale.US, "%.1fM", value / 1_000_000.0)
    value >= 1_000L -> String.format(java.util.Locale.US, "%.1fK", value / 1_000.0)
    else -> value.toString()
}

@Composable
private fun taskStateLabel(state: String): String = when (state) {
    "pending" -> stringResource(R.string.chat_task_pending)
    "running", "in_progress" -> stringResource(R.string.chat_task_running)
    "completed" -> stringResource(R.string.chat_task_completed)
    "failed" -> stringResource(R.string.chat_step_failed)
    "cancelled" -> stringResource(R.string.chat_task_cancelled)
    "unknown" -> stringResource(R.string.chat_task_unknown)
    else -> ""
}

@Composable
private fun taskConfigurationLabel(task: TurnItem.Task): String {
    val labels = app.lody.android.runtime.rememberRunConfigLabels()
    val parts = buildList {
        task.modelId?.trim()?.takeIf { it.isNotEmpty() }?.let { add(stringResource(R.string.chat_task_model, it)) }
        task.reasoningEffort?.trim()?.takeIf { it.isNotEmpty() }?.let { add(stringResource(R.string.chat_task_reasoning_effort, labels.effort(it))) }
    }
    return parts.joinToString(" · ")
}

@Composable
private fun taskUsageLabel(task: TurnItem.Task): String {
    val parts = buildList {
        task.totalTokens?.takeIf { it >= 0L }?.let { add(stringResource(R.string.chat_task_tokens, formatCompactTaskCount(it))) }
        task.toolCallCount?.takeIf { it >= 0 }?.let { add(pluralStringResource(R.plurals.chat_task_tool_calls, it, it)) }
    }
    return parts.joinToString(" · ")
}

@Composable
private fun TaskRow(
    task: TurnItem.Task,
    nowEpochSeconds: Double,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val actor = task.actor.ifBlank { stringResource(R.string.chat_task_actor) }
    val secondsFormat = stringResource(R.string.message_seconds)
    val minutesFormat = stringResource(R.string.message_minutes_seconds)
    val elapsed = subagentElapsedSeconds(task, nowEpochSeconds)?.let { formatSubagentDuration(it, secondsFormat, minutesFormat) }
    val (meta, danger) = when {
        task.running -> (elapsed.orEmpty()) to false
        task.state == "failed" -> stringResource(R.string.chat_step_failed) to true
        task.state == "cancelled" -> stringResource(R.string.chat_task_cancelled) to false
        task.state == "unknown" -> stringResource(R.string.chat_task_unknown) to false
        else -> (elapsed.orEmpty()) to false
    }
    val configuration = taskConfigurationLabel(task)
    androidx.compose.foundation.layout.Column(
        modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
            TaskMark(task.state)
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = colors.textPrimary)) { append(actor) }
                    if (task.description.isNotBlank() && task.description != actor) {
                        withStyle(SpanStyle(color = colors.textSecondary)) { append(" · ") ; append(task.description) }
                    }
                },
                style = type.footnote, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            if (meta.isNotEmpty()) {
                Text(
                    meta,
                    style = type.footnote.copy(fontFeatureSettings = "tnum"),
                    color = if (danger) colors.dangerDefault else colors.textTertiary,
                )
            }
            Icon(LodyIcons.Forward, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.xs))
        }
        if (configuration.isNotEmpty()) {
            Text(
                configuration,
                style = type.caption,
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = LodyIconSize.lg + LodySpacing.sm),
            )
        }
        if (task.running && task.latest.isNotBlank()) {
            Text(
                task.latest, style = type.caption, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = LodyIconSize.lg + LodySpacing.sm).shimmer(),
            )
        }
    }
}

/** A task's state as a mark: live, done, failed, stopped, lost, or not started (web `TaskMark`). */
@Composable
private fun TaskMark(state: String, liveSize: Dp = LodyIconSize.sm) {
    val colors = LodyTheme.colors
    // The 24 dp slot stays fixed so a task finishing does not shift the row's text sideways.
    // The sheet's rows keep the 16 dp compact tier: many can be live at once, and the 24 dp
    // point-cloud tier redraws per row at 60 fps. The run header, with a single mark, asks for
    // the 24 dp live mark; the settled glyphs stay at 16 dp in either place.
    androidx.compose.foundation.layout.Box(Modifier.size(LodyIconSize.lg), contentAlignment = Alignment.Center) {
        when (state) {
            "running" -> app.lody.android.designsystem.LodyLoadingIndicator(Modifier.size(liveSize))
            "completed" -> Icon(LodyIcons.Check, contentDescription = null, tint = colors.successDefault, modifier = Modifier.size(LodyIconSize.sm))
            "failed" -> Icon(LodyIcons.Alert, contentDescription = null, tint = colors.dangerDefault, modifier = Modifier.size(LodyIconSize.sm))
            else -> Icon(LodyIcons.StateWaiting, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.sm))
        }
    }
}

/**
 * A turn's tasks in a near full-screen native sheet, split like web's tabs: a segmented control
 * between Subagents and Tasks when the turn has both, then the task list; a row slides to that
 * task's run inside the sheet and Back (or the arrow) slides back. Tasks are read live from
 * [tasks], so a running task keeps updating in either view.
 */
@Composable
internal fun TasksSheet(
    entryId: String,
    tasks: List<TurnItem.Task>,
    details: StepDetails,
    onDismiss: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val both = tasks.any { it.group == "tasks" } && tasks.any { it.group != "tasks" }
    var group by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(if (tasks.all { it.group == "tasks" }) "tasks" else "subagents") }
    var shown by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val activeTask = shown?.let { wanted -> tasks.firstOrNull { it.id == wanted } }
    LaunchedEffect(shown, activeTask) {
        if (shown != null && activeTask == null) shown = null
    }
    val hasLiveTimer = tasks.any { it.needsLiveTimer }
    var nowEpochSeconds by remember { mutableStateOf(System.currentTimeMillis() / 1000.0) }
    LaunchedEffect(hasLiveTimer) {
        if (!hasLiveTimer) return@LaunchedEffect
        while (true) {
            nowEpochSeconds = System.currentTimeMillis() / 1000.0
            delay(1000L)
        }
    }
    app.lody.android.home.LodyAdaptiveSheet(
        onDismiss = onDismiss,
        style = app.lody.android.home.LodySheetStyle.Standard(skipPartiallyExpanded = true),
        // Disable ModalBottomSheet's own back-to-dismiss while a task detail is open so the
        // inner BackHandler pops back to the task list instead of closing the sheet.
        shouldDismissOnBackPress = activeTask == null,
    ) { listModifier ->
        // Register inside the panel body so nested Back pops a task run before InspectorPaneHost
        // dismisses the whole Inspector column.
        androidx.activity.compose.BackHandler(enabled = activeTask != null) { shown = null }
        androidx.compose.animation.AnimatedContent(
            targetState = activeTask?.id,
            transitionSpec = {
                val forward = targetState != null
                (androidx.compose.animation.slideInHorizontally { width -> if (forward) width / 3 else -width / 3 } + androidx.compose.animation.fadeIn())
                    .togetherWith(androidx.compose.animation.slideOutHorizontally { width -> if (forward) -width / 3 else width / 3 } + androidx.compose.animation.fadeOut())
            },
            label = "tasks-sheet",
        ) { id ->
            val task = id?.let { wanted -> tasks.firstOrNull { it.id == wanted } }
            if (task != null) {
                TaskRun(entryId, task, details, nowEpochSeconds, listModifier) { shown = null }
            } else androidx.compose.foundation.layout.Column(listModifier) {
                Text(
                    tasksLabel(tasks), style = type.headline, color = colors.textPrimary,
                    modifier = Modifier.padding(horizontal = TranscriptMargin).padding(bottom = LodySpacing.md),
                )
                if (both) {
                    androidx.compose.material3.SingleChoiceSegmentedButtonRow(
                        Modifier.fillMaxWidth().padding(horizontal = TranscriptMargin).padding(bottom = LodySpacing.sm),
                    ) {
                        listOf("subagents" to R.string.chat_tasks_subagents, "tasks" to R.string.chat_tasks_others).forEachIndexed { index, (value, label) ->
                            val live = tasks.any { (it.group == "tasks") == (value == "tasks") && it.running }
                            SegmentedButton(
                                selected = group == value,
                                onClick = {
                                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
                                    group = value
                                },
                                shape = androidx.compose.material3.SegmentedButtonDefaults.itemShape(index, 2),
                                icon = {
                                    // A live group carries a spinner, like web's tab; no count.
                                    if (live) app.lody.android.designsystem.LodyLoadingIndicator(Modifier.size(LodyIconSize.sm))
                                },
                            ) { Text(stringResource(label), style = type.subhead) }
                        }
                    }
                }
                val visible = tasks.filter { if (group == "tasks") it.group == "tasks" else it.group != "tasks" }
                val listState = rememberLazyListState()
                androidx.compose.foundation.lazy.LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .lodyVerticalScrollbar(listState, topPadding = LodySpacing.xs, bottomPadding = LodySpacing.xl),
                    state = listState,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(top = LodySpacing.xs, bottom = LodySpacing.xl),
                ) {
                    visible.forEachIndexed { index, task ->
                        item(key = "task:$index:${task.id}") {
                            TaskRow(
                                task,
                                nowEpochSeconds,
                                Modifier.animateItem().cardSegment(
                                    when {
                                        visible.size == 1 -> Segment.Only
                                        index == 0 -> Segment.First
                                        index == visible.lastIndex -> Segment.Last
                                        else -> Segment.Middle
                                    },
                                ),
                            ) { shown = task.id }
                        }
                    }
                    item(key = "nav-inset") { NavigationBarSpacer() }
                }
            }
        }
    }
}

/** One task's own run: its brief, then its steps (expandable for tool details) and its text as prose; its result or error last. */
@Composable
private fun TaskRun(
    entryId: String,
    task: TurnItem.Task,
    details: StepDetails,
    nowEpochSeconds: Double,
    modifier: Modifier = Modifier,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val haptics = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    val open = remember(task.id) { mutableStateMapOf<String, Boolean>() }
    val secondsFormat = stringResource(R.string.message_seconds)
    val minutesFormat = stringResource(R.string.message_minutes_seconds)
    val stateText = taskStateLabel(task.state)
    val elapsed = subagentElapsedSeconds(task, nowEpochSeconds)?.let { formatSubagentDuration(it, secondsFormat, minutesFormat) }
    val usage = taskUsageLabel(task)
    val configuration = taskConfigurationLabel(task)
    val headerMeta = listOf(stateText, elapsed.orEmpty(), usage, configuration)
        .filter { it.isNotEmpty() }
        .joinToString(" · ")
    androidx.compose.foundation.lazy.LazyColumn(
        modifier
            .lodyVerticalScrollbar(listState, bottomPadding = LodySpacing.xl),
        state = listState,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = LodySpacing.xl),
    ) {
        item(key = "head") {
            androidx.compose.foundation.layout.Column(
                Modifier.padding(end = TranscriptMargin).padding(bottom = LodySpacing.md),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(LodyIcons.Back, contentDescription = stringResource(R.string.chat_tasks_back), tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.md))
                    }
                    TaskMark(task.state, liveSize = LodyIconSize.lg)
                    androidx.compose.foundation.layout.Spacer(Modifier.size(LodySpacing.sm))
                    Text(task.actor.ifBlank { stringResource(R.string.chat_task_actor) }, style = type.headline, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (headerMeta.isNotEmpty()) {
                    Text(
                        headerMeta,
                        style = type.footnote.copy(fontFeatureSettings = "tnum"),
                        color = colors.textSecondary,
                        modifier = Modifier.padding(start = TranscriptMargin),
                    )
                }
                if (task.description.isNotBlank()) Text(task.description, style = type.subhead, color = colors.textSecondary, modifier = Modifier.padding(start = TranscriptMargin))
            }
        }
        if (task.steps.isEmpty()) {
            item(key = "none") {
                Text(
                    stringResource(if (task.running) R.string.chat_task_waiting_first else R.string.chat_task_no_steps),
                    style = type.footnote, color = colors.textTertiary, modifier = Modifier.padding(horizontal = TranscriptMargin),
                )
            }
        }
        task.steps.forEachIndexed { index, step ->
            val stepKey = "step:$index:${step.id}"
            when (step) {
                is TurnItem.Tool -> {
                    val detailKey = "$stepKey#detail"
                    val expandable = step.hasDetail && details.available
                    val expanded = expandable && open[detailKey] == true
                    item(key = stepKey, contentType = "step") {
                        ToolStep(
                            step,
                            task.running && step == task.steps.last(),
                            Modifier.animateItem(),
                            expanded = if (expandable) expanded else null,
                            onToggle = { next ->
                                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                                open[detailKey] = next
                            },
                        )
                    }
                    if (expanded) {
                        item(key = detailKey, contentType = "step-detail") {
                            StepDetailCard(entryId, step, details, Modifier.animateItem())
                        }
                    }
                }
                is TurnItem.Text -> item(key = stepKey, contentType = "text") {
                    Text(step.text, style = type.subhead, color = colors.textPrimary, modifier = Modifier.animateItem().padding(horizontal = TranscriptMargin, vertical = LodySpacing.xs))
                }
                is TurnItem.Thought -> item(key = stepKey, contentType = "thought") {
                    Text(step.text, style = type.subhead, color = colors.textSecondary, modifier = Modifier.animateItem().padding(horizontal = TranscriptMargin, vertical = LodySpacing.xs))
                }
                else -> Unit
            }
        }
        if (!task.running && task.result.isNotBlank()) {
            item(key = "result") {
                Text(
                    task.result, style = type.subhead,
                    color = if (task.state == "failed") colors.dangerDefault else colors.textPrimary,
                    modifier = Modifier.animateItem().padding(horizontal = TranscriptMargin).padding(top = LodySpacing.md),
                )
            }
        }
        item(key = "nav-inset") { NavigationBarSpacer() }
    }
}
