package app.lody.android.home

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.auth.WorkspaceMember
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyBackdropSource
import app.lody.android.designsystem.lodyVerticalScrollbar
import java.time.format.DateTimeFormatter

/**
 * Decodes a validated `data:image/...;base64,...` Bot avatar into an [ImageBitmap], returning
 * `null` safely on malformed or oversized input so the jellyfish icon fallback is always available.
 */
internal fun decodeBotAvatarDataUrl(dataUrl: String?): ImageBitmap? {
    if (dataUrl.isNullOrBlank() || !dataUrl.startsWith("data:image/")) return null
    val comma = dataUrl.indexOf(',')
    if (comma <= 0 || !dataUrl.substring(0, comma).contains(";base64", ignoreCase = true)) return null
    return runCatching {
        val bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT)
        if (bytes.isEmpty()) return null
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }.getOrNull()
}

/**
 * Reusable Bot avatar used in the Home Bots section, Bot conversation header, and Bot transcript
 * bubbles. Renders the Bot's custom data-URL image when available, otherwise the official Lody
 * jellyfish emblem inside a clean circular badge.
 */
@Composable
fun BotAvatar(
    avatarDataUrl: String?,
    size: Dp,
    modifier: Modifier = Modifier,
    active: Boolean = false,
) {
    val colors = LodyTheme.colors
    val bitmap = remember(avatarDataUrl) { decodeBotAvatarDataUrl(avatarDataUrl) }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.size(size).clip(CircleShape),
        )
    } else {
        Box(
            modifier = modifier
                .size(size)
                .clip(CircleShape)
                .background(if (active) colors.accentSubtle else colors.fillSecondary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = LodyIcons.LodyBot,
                contentDescription = null,
                tint = if (active) colors.accentFg else colors.iconPrimary,
                modifier = Modifier.size(size * 0.64f),
            )
        }
    }
}

/**
 * Exact LazyColumn item count emitted by [homeBotsItems] for the current collapse state.
 * Passed as `leadingItemOffset` to [ProjectIndexList] so section jumps stay aligned.
 */
internal fun homeBotsItemCount(
    bots: HomeBotsSection,
    myBotsCollapsed: Boolean,
    teamBotsCollapsed: Boolean,
): Int {
    if (bots.isEmpty) return 0
    var count = 0
    if (bots.primary != null) count += 1
    if (bots.myBots.isNotEmpty()) {
        count += 1
        if (!myBotsCollapsed) count += bots.myBots.size
    }
    if (bots.teamBots.isNotEmpty()) {
        count += 1
        if (!teamBotsCollapsed) count += bots.teamBots.size
    }
    return count
}

/**
 * Prepends the Home Bots section (Primary Bot + collapsible My Bots / Team Bots groups) into
 * [LazyColumn], with optional collapsible Bot-hosted session rows directly under each Bot
 * (mirroring Desktop `BotNavigationList`).
 */
internal fun LazyListScope.homeBotsItems(
    bots: HomeBotsSection,
    myBotsTitle: String,
    teamBotsTitle: String,
    collapsible: Boolean,
    myBotsCollapsed: Boolean,
    teamBotsCollapsed: Boolean,
    onToggleMyBots: () -> Unit,
    onToggleTeamBots: () -> Unit,
    now: Long,
    owners: Map<String, WorkspaceMember>?,
    selectedSessionId: String?,
    onOpenBot: (HomeBotRow) -> Unit,
    collapsedHostedBots: Set<String> = emptySet(),
    expandedHostedBots: Set<String> = emptySet(),
    onToggleHostedCollapsed: ((String) -> Unit)? = null,
    onToggleHostedExpanded: ((String) -> Unit)? = null,
    onOpenHostedSession: ((HomeBotRow, HomeBotHostedSession) -> Unit)? = null,
) {
    if (bots.isEmpty) return
    var emittedAny = false

    fun emitBot(
        prefix: String,
        bot: HomeBotRow,
        owner: WorkspaceMember?,
        rowModifier: Modifier = Modifier,
    ) {
        val hasHosted = bot.hostedSessions.isNotEmpty() && onOpenHostedSession != null
        val selectedInHosted = selectedSessionId != null && bot.hostedSessions.any { it.id == selectedSessionId }
        val hostedCollapsed = collapsible &&
            hasHosted &&
            !selectedInHosted &&
            HomeBotsModel.hostedCollapseKey(bot.id) in collapsedHostedBots

        item(key = "$prefix:${bot.id}", contentType = "bot-row") {
            BotListRow(
                bot = bot,
                now = now,
                owner = owner,
                selected = selectedSessionId != null && bot.sessionId == selectedSessionId,
                hostedCount = if (hasHosted) bot.hostedSessions.size else 0,
                hostedCollapsed = hostedCollapsed,
                onToggleHosted = if (hasHosted && collapsible && onToggleHostedCollapsed != null) {
                    { onToggleHostedCollapsed(bot.id) }
                } else null,
                onClick = { onOpenBot(bot) },
                modifier = rowModifier,
            )
        }

        if (hasHosted && !hostedCollapsed) {
            val showAll = !collapsible ||
                bot.id in expandedHostedBots ||
                bot.hostedSessions.size <= HomeBotsModel.VISIBLE_HOSTED_SESSIONS
            val visibleHosted = if (showAll) {
                bot.hostedSessions
            } else {
                val head = bot.hostedSessions.take(HomeBotsModel.VISIBLE_HOSTED_SESSIONS)
                val selectedExtra = selectedSessionId?.let { sid ->
                    bot.hostedSessions.firstOrNull { it.id == sid && head.none { h -> h.id == sid } }
                }
                if (selectedExtra != null) head + selectedExtra else head
            }
            visibleHosted.forEach { hosted ->
                item(key = "$prefix:hosted:${bot.id}:${hosted.id}", contentType = "bot-hosted-row") {
                    BotHostedSessionRow(
                        hosted = hosted,
                        now = now,
                        selected = selectedSessionId != null && hosted.id == selectedSessionId,
                        onClick = { onOpenHostedSession.invoke(bot, hosted) },
                    )
                }
            }
            val hiddenCount = (bot.hostedSessions.size - visibleHosted.size).coerceAtLeast(0)
            if (hiddenCount > 0 && onToggleHostedExpanded != null) {
                item(key = "$prefix:hosted:more:${bot.id}", contentType = "bot-hosted-toggle") {
                    BotHostedOverflowRow(
                        text = stringResource(R.string.home_bot_hosted_show_more, hiddenCount),
                        onClick = { onToggleHostedExpanded(bot.id) },
                    )
                }
            } else if (
                collapsible &&
                bot.id in expandedHostedBots &&
                bot.hostedSessions.size > HomeBotsModel.VISIBLE_HOSTED_SESSIONS &&
                onToggleHostedExpanded != null
            ) {
                item(key = "$prefix:hosted:less:${bot.id}", contentType = "bot-hosted-toggle") {
                    BotHostedOverflowRow(
                        text = stringResource(R.string.home_bot_hosted_show_less),
                        onClick = { onToggleHostedExpanded(bot.id) },
                    )
                }
            }
        }
    }

    bots.primary?.let { primary ->
        emitBot(
            prefix = "bot:primary",
            bot = primary,
            owner = null,
            rowModifier = Modifier.padding(top = LodySpacing.xs),
        )
        emittedAny = true
    }

    if (bots.myBots.isNotEmpty()) {
        item(key = "bot:header:my", contentType = "bot-header") {
            SectionTitle(
                text = myBotsTitle,
                collapsed = if (collapsible) myBotsCollapsed else null,
                onToggle = onToggleMyBots,
                count = bots.myBots.size.takeIf { collapsible && myBotsCollapsed },
                first = !emittedAny,
            )
        }
        emittedAny = true
        if (!collapsible || !myBotsCollapsed) {
            bots.myBots.forEach { bot ->
                emitBot(prefix = "bot:my", bot = bot, owner = null)
            }
        }
    }

    if (bots.teamBots.isNotEmpty()) {
        item(key = "bot:header:team", contentType = "bot-header") {
            SectionTitle(
                text = teamBotsTitle,
                collapsed = if (collapsible) teamBotsCollapsed else null,
                onToggle = onToggleTeamBots,
                count = bots.teamBots.size.takeIf { collapsible && teamBotsCollapsed },
                first = !emittedAny,
            )
        }
        if (!collapsible || !teamBotsCollapsed) {
            bots.teamBots.forEach { bot ->
                emitBot(
                    prefix = "bot:team",
                    bot = bot,
                    owner = bot.ownerId?.let { owners?.get(it) },
                )
            }
        }
    }
}

/**
 * Standalone Bots list screen for the dedicated `HomeTab.Bots` tab and regular-width sidebar
 * Bots view (Desktop #5477 `BotNavigationList`). Marks itself as the floating glass backdrop source.
 */
@Composable
internal fun BotsTabList(
    bots: HomeBotsSection,
    padding: PaddingValues,
    empty: String? = null,
    listState: LazyListState = rememberLazyListState(),
    collapsible: Boolean = true,
    owners: Map<String, WorkspaceMember>? = null,
    selectedSessionId: String? = null,
    onOpenBot: (HomeBotRow) -> Unit,
    onOpenHostedSession: ((HomeBotRow, HomeBotHostedSession) -> Unit)? = null,
) {
    val backdrop = LocalLodyBackdrop.current
    if (bots.isEmpty) {
        Box(Modifier.fillMaxSize().lodyBackdropSource(backdrop)) {
            EmptyText(empty.orEmpty(), padding)
        }
        return
    }
    val now = rememberNow()
    val myBotsTitle = stringResource(R.string.home_bots_my)
    val teamBotsTitle = stringResource(R.string.home_bots_team)
    val context = LocalContext.current
    var collapsedGroups by remember { mutableStateOf(CollapsedGroups.load(context)) }
    var expandedHostedBots by remember { mutableStateOf(emptySet<String>()) }
    val toggleGroup = { key: String ->
        collapsedGroups = if (key in collapsedGroups) collapsedGroups - key else collapsedGroups + key
        CollapsedGroups.save(context, collapsedGroups)
    }
    val toggleHostedExpanded = { botId: String ->
        expandedHostedBots = if (botId in expandedHostedBots) expandedHostedBots - botId else expandedHostedBots + botId
    }
    val myBotsCollapsed = collapsible && HomeBotsModel.MY_BOTS_COLLAPSE_KEY in collapsedGroups
    val teamBotsCollapsed = collapsible && HomeBotsModel.TEAM_BOTS_COLLAPSE_KEY in collapsedGroups

    val direction = LocalLayoutDirection.current
    // Match HomeList's scroll geometry: top padding sits outside LazyColumn so firstVisibleItem
    // offsets and top clipping behave identically to Chats when collapsing HomeBottomBar.
    Box(
        Modifier
            .fillMaxSize()
            .padding(top = padding.calculateTopPadding())
            .lodyBackdropSource(backdrop),
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .lodyVerticalScrollbar(listState, bottomPadding = padding.calculateBottomPadding()),
            state = listState,
            contentPadding = PaddingValues(
                start = padding.calculateStartPadding(direction),
                end = padding.calculateEndPadding(direction),
                bottom = padding.calculateBottomPadding(),
            ),
        ) {
            homeBotsItems(
                bots = bots,
                myBotsTitle = myBotsTitle,
                teamBotsTitle = teamBotsTitle,
                collapsible = collapsible,
                myBotsCollapsed = myBotsCollapsed,
                teamBotsCollapsed = teamBotsCollapsed,
                onToggleMyBots = { toggleGroup(HomeBotsModel.MY_BOTS_COLLAPSE_KEY) },
                onToggleTeamBots = { toggleGroup(HomeBotsModel.TEAM_BOTS_COLLAPSE_KEY) },
                now = now,
                owners = owners,
                selectedSessionId = selectedSessionId,
                onOpenBot = onOpenBot,
                collapsedHostedBots = collapsedGroups,
                expandedHostedBots = expandedHostedBots,
                onToggleHostedCollapsed = { botId -> toggleGroup(HomeBotsModel.hostedCollapseKey(botId)) },
                onToggleHostedExpanded = toggleHostedExpanded,
                onOpenHostedSession = onOpenHostedSession,
            )
        }
    }
}

@Composable
private fun BotListRow(
    bot: HomeBotRow,
    now: Long,
    owner: WorkspaceMember?,
    selected: Boolean,
    hostedCount: Int = 0,
    hostedCollapsed: Boolean = false,
    onToggleHosted: (() -> Unit)? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val ownerShort = owner?.name?.trim()?.substringBefore(' ')?.ifEmpty { owner.name }
    val waitingText = if (bot.needsYouCount > 0) stringResource(R.string.home_bot_waiting_count, bot.needsYouCount) else null
    val workingText = if (bot.workingCount > 0) stringResource(R.string.home_bot_working_count, bot.workingCount) else null
    val hasLiveSummary = waitingText != null || workingText != null
    val idleFallback = bot.description ?: stringResource(R.string.home_bot_status_idle)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (selected) Modifier.background(colors.fillSelected) else Modifier)
            .heightIn(min = LodySize.listRow)
            .clickable(role = Role.Button, onClick = onClick)
            .then(if (selected) Modifier.semantics { this.selected = true } else Modifier)
            .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BotAvatar(
            avatarDataUrl = bot.avatarDataUrl,
            size = LodySize.avatarSm + 6.dp,
            active = selected || bot.attention == ChatAttention.Running || bot.workingCount > 0,
        )
        Spacer(Modifier.width(LodySpacing.md))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
            ) {
                Text(
                    text = bot.name,
                    style = if (bot.unread || bot.badgeCount > 0) type.bodyEmphasis else type.body,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (bot.isPrimary) {
                    BotBadgePill(stringResource(R.string.home_bot_badge))
                } else if (!bot.isOwner && !ownerShort.isNullOrBlank()) {
                    BotBadgePill(ownerShort)
                } else if (bot.isShared && bot.isOwner) {
                    Icon(
                        imageVector = LodyIcons.Users,
                        contentDescription = stringResource(R.string.home_bot_shared_description),
                        tint = colors.iconTertiary,
                        modifier = Modifier.size(LodyIconSize.xs),
                    )
                }
            }
            if (hasLiveSummary) {
                val summary = buildAnnotatedString {
                    if (waitingText != null) {
                        withStyle(SpanStyle(color = colors.warningDefault)) {
                            append(waitingText)
                        }
                    }
                    if (waitingText != null && workingText != null) {
                        withStyle(SpanStyle(color = colors.textTertiary)) {
                            append(" \u00B7 ")
                        }
                    }
                    if (workingText != null) {
                        withStyle(SpanStyle(color = colors.textSecondary)) {
                            append(workingText)
                        }
                    }
                }
                Text(
                    text = summary,
                    style = type.footnote,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Text(
                    text = idleFallback,
                    style = type.footnote,
                    color = if (bot.description != null) colors.textSecondary else colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (hostedCount > 0 && onToggleHosted != null) {
            val chevronAngle by animateFloatAsState(
                targetValue = if (hostedCollapsed) -90f else 0f,
                label = "bot-hosted-chevron",
            )
            val toggleDescription = stringResource(
                if (hostedCollapsed) R.string.home_bot_hosted_toggle_expand else R.string.home_bot_hosted_toggle_collapse,
                hostedCount,
            )
            Row(
                modifier = Modifier
                    .padding(start = LodySpacing.sm)
                    .clip(RoundedCornerShape(LodyRadius.full))
                    .background(colors.fillSecondary)
                    .clickable(role = Role.Button, onClick = onToggleHosted)
                    .semantics { contentDescription = toggleDescription }
                    .padding(horizontal = LodySpacing.sm, vertical = LodySpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = hostedCount.toString(),
                    style = type.caption.copy(fontFeatureSettings = "tnum"),
                    color = colors.textSecondary,
                    maxLines = 1,
                )
                Icon(
                    imageVector = LodyIcons.ChevronDown,
                    contentDescription = null,
                    tint = colors.iconSecondary,
                    modifier = Modifier.size(12.dp).rotate(chevronAngle),
                )
            }
        }
        if (bot.badgeCount > 0 && (bot.needsYouCount > 0 || bot.badgeCount > 1)) {
            Box(
                modifier = Modifier
                    .padding(start = LodySpacing.sm)
                    .clip(RoundedCornerShape(LodyRadius.full))
                    .background(colors.warningSubtle)
                    .padding(horizontal = LodySpacing.sm, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (bot.badgeCount > 99) "99+" else bot.badgeCount.toString(),
                    style = type.caption.copy(fontFeatureSettings = "tnum"),
                    color = colors.warningDefault,
                    maxLines = 1,
                )
            }
        }
        val trailingAttention = bot.attention
            ?: ChatAttention.Running.takeIf { bot.workingCount > 0 && bot.needsYouCount == 0 }
        if (trailingAttention != null) {
            Box(
                modifier = Modifier.padding(start = LodySpacing.sm).size(LodyIconSize.sm),
                contentAlignment = Alignment.Center,
            ) {
                AttentionGlyph(trailingAttention)
            }
        } else {
            bot.activityAt?.let { at ->
                Text(
                    text = botAgeText(at, now),
                    style = type.footnote.copy(fontFeatureSettings = "tnum"),
                    color = colors.textTertiary,
                    maxLines = 1,
                    modifier = Modifier.padding(start = LodySpacing.sm),
                )
            }
        }
        if (!bot.isOwner && owner != null) {
            Avatar(
                owner.image,
                owner.name.ifBlank { "?" },
                LodySize.avatarSm,
                Modifier.padding(start = LodySpacing.sm),
            )
        }
    }
}

private val BotHostedStartIndent: Dp = LodyLayout.screenPaddingX + LodySize.avatarSm + 6.dp + LodySpacing.md

@Composable
internal fun BotHostedBucketDot(bucket: HomeBotHostedBucket, modifier: Modifier = Modifier) {
    val colors = LodyTheme.colors
    val dotColor = when (bucket) {
        HomeBotHostedBucket.NeedsYou -> colors.warningDefault
        HomeBotHostedBucket.Working -> colors.accentDefault
        HomeBotHostedBucket.Review -> colors.successDefault
        HomeBotHostedBucket.Done -> colors.iconTertiary.copy(alpha = 0.55f)
    }
    Box(
        modifier = modifier
            .size(7.dp)
            .clip(CircleShape)
            .background(dotColor),
    )
}

@Composable
private fun BotHostedSessionRow(
    hosted: HomeBotHostedSession,
    now: Long,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val label = hosted.title.ifBlank { hosted.place }.ifBlank { stringResource(R.string.home_bot_hosted_untitled) }
    val active = selected || hosted.bucket != HomeBotHostedBucket.Done
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (selected) Modifier.background(colors.fillSelected) else Modifier)
            .heightIn(min = 38.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .then(if (selected) Modifier.semantics { this.selected = true } else Modifier)
            .padding(
                start = BotHostedStartIndent,
                end = LodyLayout.screenPaddingX,
                top = LodySpacing.xs,
                bottom = LodySpacing.xs,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        BotHostedBucketDot(hosted.bucket)
        Text(
            text = label,
            style = if (hosted.bucket == HomeBotHostedBucket.Review || hosted.bucket == HomeBotHostedBucket.NeedsYou) {
                type.subhead.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
            } else {
                type.subhead
            },
            color = if (active) colors.textPrimary else colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        val liveGlyph = hosted.attention?.takeIf {
            it == ChatAttention.Waiting || it == ChatAttention.Running || it == ChatAttention.Failed
        }
        if (liveGlyph != null) {
            Box(
                modifier = Modifier.size(LodyIconSize.sm),
                contentAlignment = Alignment.Center,
            ) {
                AttentionGlyph(liveGlyph)
            }
        } else {
            hosted.activityAt?.let { at ->
                Text(
                    text = botAgeText(at, now),
                    style = type.caption.copy(fontFeatureSettings = "tnum"),
                    color = colors.textTertiary,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun BotHostedOverflowRow(
    text: String,
    onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 34.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(
                start = BotHostedStartIndent,
                end = LodyLayout.screenPaddingX,
                top = LodySpacing.xs,
                bottom = LodySpacing.xs,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = LodyTheme.typography.footnote,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BotBadgePill(text: String) {
    val colors = LodyTheme.colors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(LodyRadius.full))
            .background(colors.fillSecondary)
            .padding(horizontal = LodySpacing.xs + 2.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = LodyTheme.typography.caption,
            color = colors.textSecondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun botAgeText(at: Long, now: Long): String = when (val age = ChatListModel.age(at, now)) {
    ChatListModel.Age.Now -> stringResource(R.string.home_age_now)
    is ChatListModel.Age.Minutes -> stringResource(R.string.home_age_minutes, age.value)
    is ChatListModel.Age.Hours -> stringResource(R.string.home_age_hours, age.value)
    is ChatListModel.Age.Days -> stringResource(R.string.home_age_days, age.value)
    is ChatListModel.Age.Date -> {
        val locale = LocalConfiguration.current.locales[0]
        remember(locale) {
            DateTimeFormatter.ofPattern(
                android.text.format.DateFormat.getBestDateTimePattern(locale, "MMMd"),
                locale,
            )
        }.format(age.date)
    }
}
