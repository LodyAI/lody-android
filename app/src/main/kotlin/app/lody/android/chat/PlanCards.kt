package app.lody.android.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LodyButton
import app.lody.android.designsystem.LodyIconButton
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.TurnItem
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** A history plan clamps to this height; the header opens it in full. */
private val PlanClampHeight = 240.dp

data class CodexPlanDecisionActions(
    val state: CodexPlanDecisionUiState?,
    val onExecute: () -> Unit,
    val onDiscuss: () -> Unit,
)

/**
 * A `proposed_plan` row (Codex): web `ProposedPlanBlock`, the plan panel on its own. It opens in
 * full while the turn's plan approval waits, while the plan is still being written, or while its
 * idle execution decision is offered.
 */
internal fun LazyListScope.proposedPlan(
    entry: ChatEntry.Assistant,
    plan: TurnItem.ProposedPlan,
    key: String,
    open: Map<String, Boolean>,
    toggle: (String, Boolean) -> Unit,
    codexDecision: CodexPlanDecisionActions? = null,
) {
    val activeDecision = codexDecision?.state?.takeIf { it.entryId == entry.id && it.itemId == plan.id }
    item(key = key, contentType = "plan") {
        PlanCard(
            plan.markdown, entry.prose[plan.id], key, open, toggle,
            defaultOpen = entry.layout.planAwaiting || (plan.streaming && entry.working) || activeDecision != null,
            footer = activeDecision?.let { decision ->
                {
                    CodexPlanDecisionFooter(
                        state = decision,
                        onExecute = codexDecision.onExecute,
                        onDiscuss = codexDecision.onDiscuss,
                    )
                }
            },
        )
    }
}

@Composable
private fun CodexPlanDecisionFooter(
    state: CodexPlanDecisionUiState,
    onExecute: () -> Unit,
    onDiscuss: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val executeLabel = stringResource(if (state.pending) R.string.chat_proposed_plan_sending else R.string.chat_proposed_plan_execute_compact)
    val executeDescription = stringResource(R.string.chat_proposed_plan_execute)
    val discussLabel = stringResource(R.string.chat_proposed_plan_discuss)
    val primaryColors = if (state.pending) {
        // Keep the primary pill dark while sending so "Sending…" and the spinner stay legible.
        ButtonDefaults.buttonColors(
            containerColor = colors.bgInverse,
            contentColor = colors.textInverse,
            disabledContainerColor = colors.bgInverse,
            disabledContentColor = colors.textInverse,
        )
    } else {
        ButtonDefaults.buttonColors(containerColor = colors.bgInverse, contentColor = colors.textInverse)
    }
    val buttonPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LodyButton(
                onClick = onExecute,
                enabled = state.enabled && !state.pending,
                shape = CircleShape,
                modifier = Modifier.semantics { contentDescription = executeDescription },
                colors = primaryColors,
                elevation = null,
                contentPadding = buttonPadding,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    if (state.pending) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(LodyIconSize.sm),
                            color = colors.textInverse,
                            strokeWidth = 2.dp,
                        )
                    }
                    Text(
                        executeLabel,
                        style = type.footnote.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            LodyButton(
                onClick = onDiscuss,
                enabled = state.discussEnabled && !state.pending,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = colors.fillTertiary, contentColor = colors.textPrimary),
                elevation = null,
                contentPadding = buttonPadding,
            ) {
                Text(
                    discussLabel,
                    style = type.footnote,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        val statusMessage = when (state.phase) {
            "failed" -> stringResource(R.string.chat_proposed_plan_failed)
            "unknown" -> stringResource(R.string.chat_proposed_plan_unknown)
            else -> null
        }
        statusMessage?.let { message ->
            Text(
                message,
                style = type.footnote,
                color = if (state.phase == "failed") colors.dangerDefault else colors.textSecondary,
            )
        }
    }
}

/**
 * A plan-approval (`switch_mode`) step: web `PlanExitBlock`. The plan it carries (Claude, Kimi)
 * shows in the plan card unless the turn shows it as its own `proposed_plan` row (Codex); the
 * decision follows: the provider's options while it waits, the chosen option once answered,
 * nothing once withdrawn.
 */
internal fun LazyListScope.planExit(
    entry: ChatEntry.Assistant,
    tool: TurnItem.Tool,
    key: String,
    open: Map<String, Boolean>,
    toggle: (String, Boolean) -> Unit,
    details: StepDetails,
    respond: PermissionResponder?,
) {
    val carried = tool.plan?.takeUnless { entry.layout.separatePlan }
    val permission = tool.permission
    item(key = key, contentType = if (permission?.pending == true) PendingPermissionRow else if (carried != null) "plan" else "plan-decision") {
        val decision: (@Composable () -> Unit)? = if (permission != null) ({ PermissionDecision(entry.id, tool, details, respond) }) else null
        if (carried != null) {
            PlanCard(
                carried, entry.prose[tool.id], key, open, toggle,
                defaultOpen = permission?.pending == true,
                footer = decision,
            )
        } else if (decision != null) {
            Box(Modifier.fillMaxWidth().padding(horizontal = TranscriptMargin).padding(bottom = LodySpacing.md)) { decision() }
        }
    }
}

/**
 * Web `PlanPanel`: a raised card headed "Proposed Plan" with a copy action, the plan as Markdown.
 * A plan that is history clamps, and the header opens it; [defaultOpen] (an unanswered approval,
 * a plan still being written) shows it in full. A reader's own toggle is kept by [stateKey].
 */
@Composable
private fun PlanCard(
    markdown: String,
    blocks: MarkdownBlocks?,
    stateKey: String,
    open: Map<String, Boolean>,
    toggle: (String, Boolean) -> Unit,
    defaultOpen: Boolean,
    modifier: Modifier = Modifier,
    footer: (@Composable () -> Unit)? = null,
) {
    val colors = LodyTheme.colors
    val shape = RoundedCornerShape(LodyRadius.xl)
    val activeHighlight = LocalQuoteHighlightKey.current
    val bounds = LocalQuoteSubBlockBounds.current
    val findState = LocalTranscriptFindState.current
    val findExpandPlanKey = LocalFindExpandPlanKey.current
    val isFindActiveRow = findState?.activeMatch?.scrollRowKey == stateKey
    val findSnap = findExpandPlanKey == stateKey || isFindActiveRow
    val findRowAnchor = if (isFindActiveRow) remember(stateKey) { FindRowAnchor() } else null
    val cardHighlighted = activeHighlight == stateKey
    val hasPartHighlight = activeHighlight?.startsWith("$stateKey#") == true
    val cardHighlightTint by animateColorAsState(
        targetValue = if (cardHighlighted) colors.accentSubtle else Color.Transparent,
        animationSpec = tween(durationMillis = if (cardHighlighted) 180 else 500),
        label = "quoteHighlightPlan",
    )
    var cardCoords by remember(stateKey, hasPartHighlight) { mutableStateOf<LayoutCoordinates?>(null) }
    val trackCard = if ((hasPartHighlight && bounds != null) || findRowAnchor != null) {
        Modifier.onGloballyPositioned { coords ->
            if (hasPartHighlight && bounds != null) cardCoords = coords
            findRowAnchor?.coords = coords
        }
    } else {
        Modifier
    }
    // Opened while the reader decided: it does not collapse under them once answered (web).
    var held by remember(stateKey) { mutableStateOf(false) }
    SideEffect { if (defaultOpen) held = true }
    val expanded = open[stateKey] ?: (defaultOpen || held)
    var overflows by remember(stateKey) { mutableStateOf(false) }
    val togglable = overflows || expanded
    val state = stringResource(if (expanded) R.string.home_tree_expanded else R.string.home_tree_collapsed)
    val angle by animateFloatAsState(if (expanded) 0f else -90f, label = "plan-chevron")
    val cardContent: @Composable () -> Unit = {
    Column(
        modifier
            .fillMaxWidth()
            .then(trackCard)
            .padding(horizontal = TranscriptMargin)
            .padding(bottom = LodySpacing.md)
            .background(colors.bgRaised, shape)
            .background(cardHighlightTint, shape)
            .border(LodyStroke.default, colors.borderSubtle, shape)
            .animateContentSize(animationSpec = if (cardHighlighted || hasPartHighlight || findSnap) snap() else spring()),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .then(
                    if (togglable) Modifier
                        .clickable(role = Role.Button) { toggle(stateKey, !expanded) }
                        .semantics { stateDescription = state }
                    else Modifier,
                )
                .padding(start = LodySpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            if (togglable) Icon(LodyIcons.Expand, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.xs).rotate(angle))
            else Icon(LodyIcons.PermissionPlan, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.xs))
            Text(
                stringResource(R.string.chat_plan_title), style = LodyTheme.typography.subhead, color = colors.textPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            PlanCopyButton(markdown)
        }
        Box(Modifier.fillMaxWidth().height(LodyStroke.default).background(colors.borderSubtle))
        Box {
            ClampedBody(expanded, onOverflow = { overflows = it }) {
                Column(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.md).padding(top = LodySpacing.md)) {
                    val parts = blocks?.blocks ?: listOf(markdown)
                    parts.forEachIndexed { index, text ->
                        val spacing = markdownBlockSpacing(parts, index, trailingBottomDp = 12)
                        val partKey = "$stateKey#$index"
                        val partHighlighted = activeHighlight == partKey
                        val partHighlightTint by animateColorAsState(
                            targetValue = if (partHighlighted) colors.accentSubtle else Color.Transparent,
                            animationSpec = tween(durationMillis = if (partHighlighted) 180 else 500),
                            label = "quoteHighlightPlanPart",
                        )
                        val trackPart = if (partHighlighted && bounds != null) {
                            Modifier.onGloballyPositioned { coords ->
                                val parent = cardCoords
                                if (parent != null && parent.isAttached && coords.isAttached) {
                                    bounds.record(
                                        blockKey = partKey,
                                        topInRowPx = parent.localPositionOf(coords, Offset.Zero).y.roundToInt(),
                                        heightPx = coords.size.height,
                                    )
                                }
                            }
                        } else {
                            Modifier
                        }
                        key(index) {
                            QuotableSelection(
                                Modifier
                                    .fillMaxWidth()
                                    .then(trackPart)
                                    .padding(top = spacing.topDp.dp, bottom = spacing.bottomDp.dp)
                                    .background(partHighlightTint, RoundedCornerShape(LodyRadius.sm)),
                            ) { MarkdownBlock(text, findBlockKey = partKey) }
                        }
                    }
                }
            }
            // A clamped plan fades into the card so it reads as continuing.
            if (!expanded && overflows) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(LodySpacing.xxxl)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, colors.bgRaised))),
                )
            }
        }
        footer?.let {
            Box(Modifier.fillMaxWidth().height(LodyStroke.default).background(colors.borderSubtle))
            Box(Modifier.fillMaxWidth().padding(LodySpacing.md)) { it() }
        }
    }
    }
    if (findRowAnchor != null) {
        CompositionLocalProvider(LocalFindRowAnchor provides findRowAnchor, content = cardContent)
    } else {
        cardContent()
    }
}

/** Measures its content in full; shows it all when [open], else at most [PlanClampHeight]. */
@Composable
private fun ClampedBody(open: Boolean, onOverflow: (Boolean) -> Unit, content: @Composable () -> Unit) {
    val limit = with(LocalDensity.current) { PlanClampHeight.roundToPx() }
    Layout(content, Modifier.clipToBounds()) { measurables, constraints ->
        val placeable = measurables.first().measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
        onOverflow(placeable.height > limit)
        val height = if (open) placeable.height else minOf(placeable.height, limit)
        layout(placeable.width, height) { placeable.place(0, 0) }
    }
}

@Composable
private fun PlanCopyButton(markdown: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(markdown) { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1600); copied = false } }
    LodyIconButton(onClick = { clipboard.setText(AnnotatedString(markdown)); copied = true }) {
        Icon(
            if (copied) LodyIcons.Check else LodyIcons.Copy,
            contentDescription = stringResource(if (copied) R.string.message_copied else R.string.chat_plan_copy),
            tint = LodyTheme.colors.iconSecondary,
            modifier = Modifier.size(LodyIconSize.sm),
        )
    }
}
