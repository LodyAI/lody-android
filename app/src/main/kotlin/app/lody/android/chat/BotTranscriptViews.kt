package app.lody.android.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LodyDropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTheme
import app.lody.android.home.BotAvatar
import app.lody.android.runtime.BotActionItem
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.SystemNotice
import app.lody.android.runtime.TurnItem

private val BotStreamAvatarSize = 28.dp

/** Centered empty-state header for a Bot conversation with avatar, name, and role description. */
@Composable
internal fun BotEmptyConversationState(
    bot: ChatBotContext,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    Column(
        modifier = modifier
            .padding(horizontal = LodySpacing.xl)
            .widthIn(max = 320.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        BotAvatar(
            avatarDataUrl = bot.avatarDataUrl,
            size = 56.dp,
            active = true,
        )
        Text(
            text = bot.name,
            style = LodyTheme.typography.headline,
            color = colors.textPrimary,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (!bot.description.isNullOrBlank()) {
            Text(
                text = bot.description,
                style = LodyTheme.typography.subhead,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = stringResource(R.string.bot_stream_empty, bot.name),
            style = LodyTheme.typography.footnote,
            color = colors.textTertiary,
            textAlign = TextAlign.Center,
        )
    }
}

/** Compact emoji reaction badge rendered below a human user bubble in Bot conversations. */
@Composable
internal fun BotReactionBadge(emoji: String, modifier: Modifier = Modifier) {
    val colors = LodyTheme.colors
    val description = stringResource(R.string.bot_reaction_content_description, emoji)
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(colors.bgRaised)
            .border(LodyStroke.hairline, colors.borderSubtle, CircleShape)
            .semantics { contentDescription = description }
            .padding(horizontal = LodySpacing.sm, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = emoji,
            style = LodyTheme.typography.footnote,
            color = colors.textPrimary,
            maxLines = 1,
        )
    }
}

/**
 * One user-facing Bot bubble (`bot_message`): avatar gutter on run start, optional reply quote,
 * Markdown body, images/files, linked session chips, and long-press copy menu.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun BotBubbleRow(
    entry: ChatEntry.BotBubble,
    relatedSessions: List<CatalogSession>,
    navigateSession: (String) -> Unit,
    onPlainTap: (() -> Unit)? = null,
) {
    val colors = LodyTheme.colors
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    var menuOpen by remember(entry.id) { mutableStateOf(false) }

    val parsedBlocks = remember(entry.markdown) { entry.markdown.resolvedParsedBlocks() }
    val sessionMap = remember(relatedSessions) { relatedSessions.associateBy { it.id } }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = TranscriptMargin)
            .padding(
                top = if (entry.showAvatar) LodySpacing.md else LodySpacing.xs,
                bottom = LodySpacing.xs,
            ),
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        verticalAlignment = Alignment.Top,
    ) {
        if (entry.showAvatar) {
            BotAvatar(
                avatarDataUrl = entry.botAvatarDataUrl,
                size = BotStreamAvatarSize,
                modifier = Modifier.padding(top = 2.dp),
            )
        } else {
            Spacer(Modifier.width(BotStreamAvatarSize))
        }

        Column(
            modifier = Modifier.weight(1f).widthIn(max = LodyLayout.readableMaxWidth),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            if (entry.showAvatar && (entry.botName.isNotBlank() || entry.time.isNotBlank())) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    if (entry.botName.isNotBlank()) {
                        Text(
                            text = entry.botName,
                            style = LodyTheme.typography.footnote,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (entry.time.isNotBlank()) {
                        Text(
                            text = entry.time,
                            style = LodyTheme.typography.footnote,
                            color = colors.textTertiary,
                            maxLines = 1,
                        )
                    }
                }
            }

            if (entry.replyTo != null && !entry.replyPreview.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(LodyRadius.md))
                        .background(colors.fillTertiary)
                        .padding(horizontal = LodySpacing.sm, vertical = LodySpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    Icon(
                        imageVector = LodyIcons.CornerLeftUp,
                        contentDescription = stringResource(R.string.bot_replying_to),
                        tint = colors.iconTertiary,
                        modifier = Modifier.size(LodyIconSize.xs),
                    )
                    Text(
                        text = entry.replyPreview,
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (parsedBlocks.isNotEmpty()) {
                val bubbleShape = RoundedCornerShape(LodyRadius.lg)
                Box {
                    Column(
                        modifier = Modifier
                            .clip(bubbleShape)
                            .background(colors.bgRaised)
                            .border(LodyStroke.hairline, colors.borderSubtle, bubbleShape)
                            .combinedClickable(
                                onClick = { onPlainTap?.invoke() },
                                onLongClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    menuOpen = true
                                },
                            )
                            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm + LodySpacing.xxs),
                    ) {
                        parsedBlocks.forEachIndexed { index, parsed ->
                            val spacing = markdownBlockSpacing(parsedBlocks, index, trailingBottomDp = 0)
                            MarkdownBlock(
                                parsed,
                                Modifier
                                    .fillMaxWidth()
                                    .padding(top = spacing.topDp.dp, bottom = spacing.bottomDp.dp),
                                secondary = false,
                                findBlockKey = "${entry.id}#$index",
                            )
                        }
                    }
                    LodyDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        LodyDropdownMenuItem(
                            text = { Text(stringResource(R.string.message_copy)) },
                            leadingIcon = { Icon(LodyIcons.Copy, contentDescription = null) },
                            enabled = entry.body.isNotBlank(),
                            onClick = {
                                clipboard.setText(AnnotatedString(entry.body))
                                menuOpen = false
                            },
                        )
                    }
                }
            }

            if (entry.images.isNotEmpty()) {
                TurnImages(
                    item = TurnItem.Images(id = "${entry.id}:images", images = entry.images),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (entry.files.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.xs)) {
                    entry.files.forEach { file ->
                        AgentFileCard(item = file)
                    }
                }
            }

            if (entry.linkedSessionIds.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    entry.linkedSessionIds.distinct().forEach { sid ->
                        val target = sessionMap[sid]
                        val label = target?.title?.trim()?.takeIf { it.isNotEmpty() } ?: sid.take(8)
                        val clickable = target != null
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(LodyRadius.full))
                                .background(colors.fillSecondary)
                                .then(
                                    if (clickable) Modifier.clickable(role = Role.Button) { navigateSession(sid) }
                                    else Modifier,
                                )
                                .padding(horizontal = LodySpacing.sm, vertical = LodySpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                        ) {
                            Icon(
                                imageVector = LodyIcons.Session,
                                contentDescription = stringResource(R.string.bot_linked_sessions),
                                tint = if (clickable) colors.accentFg else colors.iconTertiary,
                                modifier = Modifier.size(LodyIconSize.xs),
                            )
                            Text(
                                text = label,
                                style = LodyTheme.typography.footnote,
                                color = if (clickable) colors.textPrimary else colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Proactive card emitted by a `bot_message` with actionable chips and resolution state. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BotProactiveCardView(
    entry: ChatEntry.BotCard,
    onPromptAction: ((String) -> Unit)?,
    onOpenSession: (String) -> Unit,
    onDesktopOnlyAction: () -> Unit,
) {
    val colors = LodyTheme.colors
    val card = entry.card
    val cardState = remember(card, entry.resolutions) {
        BotStreamModel.resolveCardState(card, entry.resolutions)
    }
    var expanded by remember(entry.id, cardState.isResolved) { mutableStateOf(!cardState.isResolved) }
    val shape = RoundedCornerShape(LodyRadius.lg)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = TranscriptMargin)
            .padding(start = BotStreamAvatarSize + LodySpacing.sm, top = LodySpacing.xs, bottom = LodySpacing.sm)
            .widthIn(max = LodyLayout.readableMaxWidth)
            .clip(shape)
            .background(colors.bgRaised)
            .border(LodyStroke.hairline, colors.borderSubtle, shape)
            .padding(LodySpacing.md),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (cardState.isResolved) {
                        Modifier.clickable(role = Role.Button) { expanded = !expanded }
                    } else {
                        Modifier
                    },
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            when {
                cardState.chosenAction != null || cardState.chosenResolution != null -> {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(LodyRadius.full))
                            .background(colors.successSubtle)
                            .padding(horizontal = LodySpacing.sm, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
                    ) {
                        Icon(
                            imageVector = LodyIcons.Check,
                            contentDescription = null,
                            tint = colors.successDefault,
                            modifier = Modifier.size(LodyIconSize.xs),
                        )
                        Text(
                            text = stringResource(R.string.bot_card_status_selected),
                            style = LodyTheme.typography.caption,
                            color = colors.successDefault,
                            maxLines = 1,
                        )
                    }
                }
                cardState.customFeedbackSummary != null -> {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(LodyRadius.full))
                            .background(colors.successSubtle)
                            .padding(horizontal = LodySpacing.sm, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
                    ) {
                        Icon(
                            imageVector = LodyIcons.Check,
                            contentDescription = null,
                            tint = colors.successDefault,
                            modifier = Modifier.size(LodyIconSize.xs),
                        )
                        Text(
                            text = stringResource(R.string.bot_card_status_replied),
                            style = LodyTheme.typography.caption,
                            color = colors.successDefault,
                            maxLines = 1,
                        )
                    }
                }
                cardState.isDismissed -> {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(LodyRadius.full))
                            .background(colors.fillTertiary)
                            .padding(horizontal = LodySpacing.sm, vertical = 2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.bot_card_status_skipped),
                            style = LodyTheme.typography.caption,
                            color = colors.textTertiary,
                            maxLines = 1,
                        )
                    }
                }
                else -> {
                    card.kind?.takeIf { it.isNotBlank() }?.let { kind ->
                        val kindLabel = when (kind) {
                            "next_step" -> stringResource(R.string.bot_card_kind_next_step)
                            "decision" -> stringResource(R.string.bot_card_kind_decision)
                            "review_ready" -> stringResource(R.string.bot_card_kind_review_ready)
                            "handoff" -> stringResource(R.string.bot_card_kind_handoff)
                            else -> kind
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(LodyRadius.full))
                                .background(colors.accentSubtle)
                                .padding(horizontal = LodySpacing.sm, vertical = 2.dp),
                        ) {
                            Text(
                                text = kindLabel,
                                style = LodyTheme.typography.caption,
                                color = colors.accentFg,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            if (entry.time.isNotBlank()) {
                Text(
                    text = entry.time,
                    style = LodyTheme.typography.footnote,
                    color = colors.textTertiary,
                    maxLines = 1,
                )
            }
            if (cardState.isResolved) {
                Icon(
                    imageVector = if (expanded) LodyIcons.ChevronDown else LodyIcons.Forward,
                    contentDescription = null,
                    tint = colors.iconTertiary,
                    modifier = Modifier.size(LodyIconSize.xs),
                )
            }
        }

        if (card.title.isNotBlank()) {
            Text(
                text = card.title,
                style = LodyTheme.typography.bodyEmphasis,
                color = if (cardState.isResolved && !expanded) colors.textSecondary else colors.textPrimary,
                modifier = Modifier.then(
                    if (cardState.isResolved) Modifier.clickable(role = Role.Button) { expanded = !expanded }
                    else Modifier,
                ),
            )
        }

        if (cardState.isResolved && !expanded) {
            val chosenLabel = cardState.chosenResolution?.summary?.trim()?.takeIf { it.isNotEmpty() }
                ?: cardState.chosenAction?.label
                ?: cardState.customFeedbackSummary
            if (!chosenLabel.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(LodyRadius.full))
                        .background(colors.fillTertiary)
                        .clickable(role = Role.Button) { expanded = true }
                        .padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs + 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    Icon(
                        imageVector = LodyIcons.Check,
                        contentDescription = stringResource(R.string.bot_card_action_done),
                        tint = colors.successDefault,
                        modifier = Modifier.size(LodyIconSize.xs),
                    )
                    Text(
                        text = chosenLabel,
                        style = LodyTheme.typography.subhead,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        } else {
            if (!card.summary.isNullOrBlank()) {
                MarkdownBlock(
                    text = card.summary,
                    modifier = Modifier.fillMaxWidth(),
                    secondary = true,
                )
            }

            if (card.actions.isNotEmpty()) {
                BotCardActionsRow(
                    actions = card.actions,
                    resolutions = entry.resolutions,
                    cardResolved = cardState.isResolved,
                    onPromptAction = onPromptAction,
                    onOpenSession = onOpenSession,
                    onDesktopOnlyAction = onDesktopOnlyAction,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BotCardActionsRow(
    actions: List<BotActionItem>,
    resolutions: Map<String, app.lody.android.runtime.BotActionResolution>,
    cardResolved: Boolean = false,
    onPromptAction: ((String) -> Unit)?,
    onOpenSession: (String) -> Unit,
    onDesktopOnlyAction: (() -> Unit)?,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        actions.forEach { action ->
            val resolution = resolutions[action.id]
            val chosen = resolution?.status == "executed"
            val muted = cardResolved || resolution != null
            BotCardActionChip(
                action = action,
                chosen = chosen,
                muted = muted,
                enabled = !muted && (onPromptAction != null || !action.sessionId.isNullOrBlank() || onDesktopOnlyAction != null),
                onClick = {
                    when {
                        action.intentKind == "bot_prompt" && !action.prompt.isNullOrBlank() ->
                            onPromptAction?.invoke(action.prompt)
                        !action.sessionId.isNullOrBlank() ->
                            onOpenSession(action.sessionId)
                        else ->
                            onDesktopOnlyAction?.invoke()
                    }
                },
            )
        }
    }
}

@Composable
private fun BotCardActionChip(
    action: BotActionItem,
    chosen: Boolean,
    muted: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    val primary = action.tone == "primary" && !muted
    val danger = action.tone == "danger" && !muted
    val bg = when {
        chosen -> colors.successSubtle
        muted -> colors.fillTertiary
        danger -> colors.dangerSubtle
        primary -> colors.accentSubtle
        else -> colors.fillSecondary
    }
    val fg = when {
        chosen -> colors.successDefault
        muted -> colors.textTertiary
        danger -> colors.dangerDefault
        primary -> colors.accentFg
        else -> colors.textPrimary
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(LodyRadius.full))
            .background(bg)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs + 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        if (chosen) {
            Icon(
                imageVector = LodyIcons.Check,
                contentDescription = stringResource(R.string.bot_card_action_done),
                tint = colors.successDefault,
                modifier = Modifier.size(LodyIconSize.xs),
            )
        }
        Text(
            text = action.label,
            style = LodyTheme.typography.subhead,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Renders `bot_collab_request` and `bot_trigger_receipt` notices in a clean native card. */
@Composable
internal fun BotNoticeCardView(
    notice: SystemNotice,
    relatedSessions: List<CatalogSession>,
    navigateSession: (String) -> Unit,
    modifier: Modifier = Modifier,
    onPromptAction: ((String) -> Unit)? = null,
    onDesktopOnlyAction: (() -> Unit)? = null,
) {
    val colors = LodyTheme.colors
    val shape = RoundedCornerShape(LodyRadius.lg)
    when (notice) {
        is SystemNotice.BotCollabRequest -> {
            val title = when {
                !notice.fromUserName.isNullOrBlank() && notice.toBotName.isNotBlank() ->
                    stringResource(R.string.bot_collab_from_to, notice.fromUserName, notice.toBotName)
                notice.toBotName.isNotBlank() -> notice.toBotName
                else -> stringResource(R.string.bot_collab_title)
            }
            val (statusLabel, statusTint) = when (notice.status) {
                "completed" -> stringResource(R.string.bot_collab_status_completed) to colors.successDefault
                "rejected" -> stringResource(R.string.bot_collab_status_rejected) to colors.warningDefault
                "failed" -> stringResource(R.string.bot_collab_status_failed) to colors.dangerDefault
                "cancelled" -> stringResource(R.string.bot_collab_status_cancelled) to colors.textTertiary
                "timed_out" -> stringResource(R.string.bot_collab_status_timed_out) to colors.warningDefault
                "running" -> stringResource(R.string.bot_collab_status_running) to colors.accentFg
                else -> stringResource(R.string.bot_collab_status_pending) to colors.textSecondary
            }
            val bodyText = notice.replyText?.takeIf { it.isNotBlank() }
                ?: notice.rejectionReason?.takeIf { it.isNotBlank() }
                ?: notice.error?.takeIf { it.isNotBlank() }
                ?: notice.prompt.takeIf { it.isNotBlank() }
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(colors.bgRaised)
                    .border(LodyStroke.hairline, colors.borderSubtle, shape)
                    .padding(LodySpacing.md),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    Icon(LodyIcons.Users, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
                    Text(
                        text = title,
                        style = LodyTheme.typography.subhead,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = statusLabel,
                        style = LodyTheme.typography.caption,
                        color = statusTint,
                        maxLines = 1,
                    )
                }
                if (bodyText != null) {
                    MarkdownBlock(
                        text = bodyText,
                        modifier = Modifier.fillMaxWidth(),
                        secondary = true,
                    )
                }
            }
        }
        is SystemNotice.BotTriggerReceipt -> {
            val title = notice.triggerTitle.takeIf { it.isNotBlank() }
                ?: notice.pluginId?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.bot_trigger_title)
            val receiptCard = notice.card
            val receiptCardState = remember(receiptCard, notice.actionResolutions) {
                receiptCard?.let { BotStreamModel.resolveCardState(it, notice.actionResolutions) }
            }
            val (statusLabel, statusTint) = when (notice.outcome) {
                "completed" -> stringResource(R.string.bot_trigger_status_completed) to colors.successDefault
                "failed" -> stringResource(R.string.bot_trigger_status_failed) to colors.dangerDefault
                "needs_decision" -> when {
                    receiptCardState?.isDismissed == true ->
                        stringResource(R.string.bot_card_status_skipped) to colors.textTertiary
                    receiptCardState?.isResolved == true ->
                        stringResource(R.string.bot_card_status_selected) to colors.successDefault
                    else ->
                        stringResource(R.string.bot_card_kind_decision) to colors.warningDefault
                }
                else -> stringResource(R.string.bot_trigger_status_running) to colors.accentFg
            }
            val targetId = notice.contextSessionId?.takeIf { id -> relatedSessions.any { it.id == id } }
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(colors.bgRaised)
                    .border(LodyStroke.hairline, colors.borderSubtle, shape)
                    .padding(LodySpacing.md),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    Icon(LodyIcons.Sparkles, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
                    Text(
                        text = title,
                        style = LodyTheme.typography.subhead,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = statusLabel,
                        style = LodyTheme.typography.caption,
                        color = statusTint,
                        maxLines = 1,
                    )
                }
                if (receiptCard != null && receiptCard.title.isNotBlank() && receiptCard.title != title && receiptCard.title != notice.summary) {
                    Text(
                        text = receiptCard.title,
                        style = LodyTheme.typography.bodyEmphasis,
                        color = colors.textPrimary,
                    )
                }
                val summaryMarkdown = notice.summary.takeIf { it.isNotBlank() }
                if (summaryMarkdown != null) {
                    MarkdownBlock(
                        text = summaryMarkdown,
                        modifier = Modifier.fillMaxWidth(),
                        secondary = true,
                    )
                } else if (!notice.deliveryError.isNullOrBlank()) {
                    Text(
                        text = notice.deliveryError,
                        style = LodyTheme.typography.footnote,
                        color = colors.dangerDefault,
                    )
                }
                val cardSummary = receiptCard?.summary?.takeIf { it.isNotBlank() && it != summaryMarkdown }
                if (cardSummary != null) {
                    MarkdownBlock(
                        text = cardSummary,
                        modifier = Modifier.fillMaxWidth(),
                        secondary = true,
                    )
                }
                if (receiptCard != null && receiptCard.actions.isNotEmpty()) {
                    BotCardActionsRow(
                        actions = receiptCard.actions,
                        resolutions = notice.actionResolutions,
                        cardResolved = receiptCardState?.isResolved == true,
                        onPromptAction = onPromptAction,
                        onOpenSession = navigateSession,
                        onDesktopOnlyAction = onDesktopOnlyAction,
                    )
                }
                if (targetId != null) {
                    Text(
                        text = stringResource(R.string.bot_trigger_open_session),
                        style = LodyTheme.typography.footnote,
                        color = colors.accentFg,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(LodyRadius.sm))
                            .clickable(role = Role.Button) { navigateSession(targetId) }
                            .padding(vertical = 2.dp),
                    )
                }
            }
        }
        else -> Unit
    }
}
