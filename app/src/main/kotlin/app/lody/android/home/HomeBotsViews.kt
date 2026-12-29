package app.lody.android.home

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.auth.WorkspaceMember
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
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
 * [HomeList]'s `LazyColumn`, kept strictly outside session `ReorderableItem` slots.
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
) {
    if (bots.isEmpty) return
    var emittedAny = false

    bots.primary?.let { primary ->
        item(key = "bot:primary:${primary.id}", contentType = "bot-row") {
            BotListRow(
                bot = primary,
                now = now,
                owner = null,
                selected = selectedSessionId != null && primary.sessionId == selectedSessionId,
                onClick = { onOpenBot(primary) },
                modifier = Modifier.padding(top = LodySpacing.xs),
            )
        }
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
                item(key = "bot:my:${bot.id}", contentType = "bot-row") {
                    BotListRow(
                        bot = bot,
                        now = now,
                        owner = null,
                        selected = selectedSessionId != null && bot.sessionId == selectedSessionId,
                        onClick = { onOpenBot(bot) },
                    )
                }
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
                item(key = "bot:team:${bot.id}", contentType = "bot-row") {
                    BotListRow(
                        bot = bot,
                        now = now,
                        owner = bot.ownerId?.let { owners?.get(it) },
                        selected = selectedSessionId != null && bot.sessionId == selectedSessionId,
                        onClick = { onOpenBot(bot) },
                    )
                }
            }
        }
    }
}

@Composable
private fun BotListRow(
    bot: HomeBotRow,
    now: Long,
    owner: WorkspaceMember?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val subtitle = when {
        !bot.isOwner && owner != null -> owner.name.trim().substringBefore(' ').ifEmpty { owner.name }
        !bot.description.isNullOrBlank() -> bot.description
        else -> null
    }
    val twoLine = subtitle != null
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (selected) Modifier.background(colors.fillSelected) else Modifier)
            .heightIn(min = LodySize.listRow)
            .clickable(role = Role.Button, onClick = onClick)
            .then(if (selected) Modifier.semantics { this.selected = true } else Modifier)
            .padding(horizontal = LodyLayout.screenPaddingX)
            .padding(vertical = if (twoLine) LodySpacing.sm else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BotAvatar(
            avatarDataUrl = bot.avatarDataUrl,
            size = LodySize.avatarSm + 4.dp,
            active = selected || bot.attention == ChatAttention.Running,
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
                    style = if (bot.unread) type.bodyEmphasis else type.body,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (bot.isPrimary) {
                    BotBadgePill(stringResource(R.string.home_bot_badge))
                } else if (bot.isShared && bot.isOwner) {
                    Icon(
                        imageVector = LodyIcons.Users,
                        contentDescription = stringResource(R.string.home_bot_shared_description),
                        tint = colors.iconTertiary,
                        modifier = Modifier.size(LodyIconSize.xs),
                    )
                }
            }
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = type.footnote,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (bot.needsYouCount > 0) {
            Box(
                modifier = Modifier
                    .padding(start = LodySpacing.sm)
                    .clip(RoundedCornerShape(LodyRadius.full))
                    .background(colors.warningSubtle)
                    .padding(horizontal = LodySpacing.sm, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = bot.needsYouCount.toString(),
                    style = type.caption.copy(fontFeatureSettings = "tnum"),
                    color = colors.warningDefault,
                    maxLines = 1,
                )
            }
        }
        if (bot.attention != null) {
            Box(
                modifier = Modifier.padding(start = LodySpacing.sm).size(LodyIconSize.sm),
                contentAlignment = Alignment.Center,
            ) {
                AttentionGlyph(bot.attention)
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
