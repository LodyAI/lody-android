package app.lody.android.today

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lody.android.R
import app.lody.android.auth.WorkspaceMember
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyTheme
import app.lody.android.home.Avatar
import app.lody.android.home.ChatListModel
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot

enum class TodayToolbarAction {
    OpenSelectedMention,
    StatusSelectedMention,
    Indent,
    Outdent,
    CycleTodo,
    TriggerMention,
    MoveUp,
    MoveDown,
    Newline,
    FocusNode,
    ToggleFold,
    ConvertToTask,
    MultiSelect,
    NodeMenu,
}

/**
 * 48 dp keyboard accessory bar docked directly above the IME while editing.
 * Android omits the Dismiss Keyboard button (relies on system Back / IME dismiss per spec).
 * Surfaces contextual Open / Status pills at the leading edge when a session mention is selected.
 */
@Composable
fun TodayKeyboardToolbar(
    selectedSessionMention: Boolean,
    canFold: Boolean,
    canFocus: Boolean,
    colors: TodayColors,
    onAction: (TodayToolbarAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.elevatedSurface),
    ) {
        HorizontalDivider(thickness = 0.5.dp, color = colors.separator)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (selectedSessionMention) {
                ToolbarPill(
                    icon = LodyIcons.ExternalLink,
                    label = stringResource(R.string.today_mention_open),
                    colors = colors,
                    onClick = { onAction(TodayToolbarAction.OpenSelectedMention) },
                )
                Spacer(Modifier.width(4.dp))
                ToolbarPill(
                    icon = LodyIcons.StateIdle,
                    label = stringResource(R.string.today_mention_status),
                    colors = colors,
                    onClick = { onAction(TodayToolbarAction.StatusSelectedMention) },
                )
                ToolbarVerticalDivider(colors)
            }

            // Primary 6 outline actions: Indent, Outdent, To-do, @, Move Up, Move Down.
            ToolbarIconButton(LodyIcons.IndentIncrease, stringResource(R.string.today_toolbar_indent), colors) {
                onAction(TodayToolbarAction.Indent)
            }
            ToolbarIconButton(LodyIcons.IndentDecrease, stringResource(R.string.today_toolbar_outdent), colors) {
                onAction(TodayToolbarAction.Outdent)
            }
            ToolbarIconButton(LodyIcons.ListTodo, stringResource(R.string.today_toolbar_todo), colors) {
                onAction(TodayToolbarAction.CycleTodo)
            }
            ToolbarIconButton(LodyIcons.AtSign, stringResource(R.string.today_toolbar_mention), colors) {
                onAction(TodayToolbarAction.TriggerMention)
            }
            ToolbarIconButton(LodyIcons.ArrowUp, stringResource(R.string.today_toolbar_move_up), colors) {
                onAction(TodayToolbarAction.MoveUp)
            }
            ToolbarIconButton(LodyIcons.ArrowDown, stringResource(R.string.today_toolbar_move_down), colors) {
                onAction(TodayToolbarAction.MoveDown)
            }

            ToolbarVerticalDivider(colors)

            // Secondary scrollable actions: Line Break, Focus, Fold/Unfold, Convert to Task, Select, Node Menu.
            ToolbarIconButton(LodyIcons.CornerDownLeft, stringResource(R.string.today_toolbar_newline), colors) {
                onAction(TodayToolbarAction.Newline)
            }
            ToolbarIconButton(LodyIcons.Maximize2, stringResource(R.string.today_action_focus_node), colors, enabled = canFocus) {
                onAction(TodayToolbarAction.FocusNode)
            }
            ToolbarIconButton(LodyIcons.Expand, stringResource(R.string.today_toolbar_toggle_fold), colors, enabled = canFold) {
                onAction(TodayToolbarAction.ToggleFold)
            }
            ToolbarIconButton(LodyIcons.Sparkles, stringResource(R.string.today_action_convert_to_task), colors) {
                onAction(TodayToolbarAction.ConvertToTask)
            }
            ToolbarIconButton(LodyIcons.ListChecks, stringResource(R.string.today_action_multi_select), colors) {
                onAction(TodayToolbarAction.MultiSelect)
            }
            ToolbarIconButton(LodyIcons.More, stringResource(R.string.today_toolbar_more), colors) {
                onAction(TodayToolbarAction.NodeMenu)
            }
        }
    }
}

@Composable
private fun ToolbarPill(
    icon: ImageVector,
    label: String,
    colors: TodayColors,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(colors.toolbarChipFill)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, contentDescription = null, tint = colors.accent, modifier = Modifier.size(14.dp))
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.accent, maxLines = 1)
    }
}

@Composable
private fun ToolbarIconButton(
    icon: ImageVector,
    label: String,
    colors: TodayColors,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.35f)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = colors.label, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun ToolbarVerticalDivider(colors: TodayColors) {
    Box(
        Modifier
            .padding(horizontal = 4.dp)
            .width(1.dp)
            .height(20.dp)
            .background(colors.separator),
    )
}

private enum class MentionTab { All, People, Conversations }

private sealed interface MentionCandidateRow {
    data class Member(val member: WorkspaceMember) : MentionCandidateRow
    data class Session(val session: CatalogSession) : MentionCandidateRow
}

/**
 * Docked `@` mention picker positioned directly above the keyboard toolbar without dismissing IME.
 * Supports All / People / Conversations tabs with >= 48 dp rows.
 */
@Composable
fun TodayMentionBar(
    query: String,
    members: List<WorkspaceMember>,
    snapshot: CatalogSnapshot?,
    accountUserId: String,
    colors: TodayColors,
    onSelect: (kind: String, id: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasOtherMembers = remember(members, accountUserId) { members.any { it.id != accountUserId } }
    var activeTab by remember(hasOtherMembers) { mutableStateOf(if (hasOtherMembers) MentionTab.All else MentionTab.Conversations) }
    val trimmed = query.trim()
    val missingTitle = stringResource(R.string.today_mention_session_missing)

    val rows = remember(trimmed, activeTab, hasOtherMembers, members, snapshot) {
        val matchedMembers = if (hasOtherMembers) {
            members.filter {
                trimmed.isEmpty() ||
                    it.name.contains(trimmed, ignoreCase = true) ||
                    it.id.contains(trimmed, ignoreCase = true)
            }
        } else emptyList()

        val matchedSessions = snapshot?.sessions.orEmpty()
            .filter { !ChatListModel.isTab(it) && !it.archived }
            .filter { trimmed.isEmpty() || it.title.contains(trimmed, ignoreCase = true) }
            .sortedByDescending { it.lastMessageAt ?: 0L }

        when (activeTab) {
            MentionTab.All ->
                matchedMembers.take(4).map { MentionCandidateRow.Member(it) } +
                    matchedSessions.take(8).map { MentionCandidateRow.Session(it) }
            MentionTab.People -> matchedMembers.map { MentionCandidateRow.Member(it) }
            MentionTab.Conversations -> matchedSessions.take(20).map { MentionCandidateRow.Session(it) }
        }
    }

    if (rows.isEmpty() && trimmed.isEmpty()) return

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
            .background(colors.elevatedSurface),
    ) {
        HorizontalDivider(thickness = 0.5.dp, color = colors.separator)
        if (hasOtherMembers) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.cardFill)
                    .padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                MentionTab.entries.forEach { tab ->
                    val label = when (tab) {
                        MentionTab.All -> stringResource(R.string.today_mention_tab_all)
                        MentionTab.People -> stringResource(R.string.today_mention_tab_people)
                        MentionTab.Conversations -> stringResource(R.string.today_mention_tab_conversations)
                    }
                    val selected = tab == activeTab
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) colors.elevatedSurface else Color.Transparent)
                            .clickable(role = Role.Tab) { activeTab = tab },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) colors.label else colors.secondaryLabel,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 196.dp),
        ) {
            items(rows, key = {
                when (it) {
                    is MentionCandidateRow.Member -> "m:${it.member.id}"
                    is MentionCandidateRow.Session -> "s:${it.session.id}"
                }
            }) { item ->
                when (item) {
                    is MentionCandidateRow.Member -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable { onSelect("member", item.member.id) }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Avatar(item.member.image, item.member.name.ifBlank { item.member.id }, 24.dp)
                            Column(Modifier.weight(1f)) {
                                Text(
                                    item.member.name.ifBlank { item.member.id },
                                    style = LodyTheme.typography.bodyEmphasis,
                                    color = colors.label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    stringResource(R.string.today_mention_tab_people),
                                    style = LodyTheme.typography.caption,
                                    color = colors.secondaryLabel,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    is MentionCandidateRow.Session -> {
                        val resolved = TodaySessionStatusResolver.resolve(item.session.id, snapshot, missingTitle)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable { onSelect("session", item.session.id) }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            TodaySessionStatusIcon(resolved.status, colors, size = 16.dp)
                            Text(
                                item.session.title,
                                style = LodyTheme.typography.bodyEmphasis,
                                color = colors.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(start = 52.dp),
                    thickness = 0.5.dp,
                    color = colors.separator,
                )
            }
        }
    }
}

enum class TodayBatchAction {
    CycleTodo,
    Indent,
    Outdent,
    MoveUp,
    MoveDown,
    ConvertToTask,
    Copy,
    Delete,
    Done,
}

/** Safe-area-docked bottom batch action bar for multi-block selection mode. */
@Composable
fun TodayBatchBar(
    selectedCount: Int,
    colors: TodayColors,
    onAction: (TodayBatchAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.elevatedSurface)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
    ) {
        HorizontalDivider(thickness = 0.5.dp, color = colors.separator)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.today_batch_selected_count, selectedCount),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.secondaryLabel,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { onAction(TodayBatchAction.Done) }) {
                Text(stringResource(R.string.today_done), color = colors.accent, fontWeight = FontWeight.SemiBold)
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BatchChip(LodyIcons.ListTodo, stringResource(R.string.today_toolbar_todo), colors) {
                onAction(TodayBatchAction.CycleTodo)
            }
            BatchChip(LodyIcons.IndentIncrease, stringResource(R.string.today_toolbar_indent), colors) {
                onAction(TodayBatchAction.Indent)
            }
            BatchChip(LodyIcons.IndentDecrease, stringResource(R.string.today_toolbar_outdent), colors) {
                onAction(TodayBatchAction.Outdent)
            }
            BatchChip(LodyIcons.ArrowUp, stringResource(R.string.today_toolbar_move_up), colors) {
                onAction(TodayBatchAction.MoveUp)
            }
            BatchChip(LodyIcons.ArrowDown, stringResource(R.string.today_toolbar_move_down), colors) {
                onAction(TodayBatchAction.MoveDown)
            }
            BatchChip(
                LodyIcons.Sparkles,
                stringResource(R.string.today_action_convert_to_task),
                colors,
                enabled = selectedCount == 1,
            ) {
                onAction(TodayBatchAction.ConvertToTask)
            }
            BatchChip(LodyIcons.Copy, stringResource(R.string.today_action_copy), colors) {
                onAction(TodayBatchAction.Copy)
            }
            BatchChip(LodyIcons.Trash, stringResource(R.string.today_action_delete), colors, destructive = true) {
                onAction(TodayBatchAction.Delete)
            }
        }
    }
}

@Composable
private fun BatchChip(
    icon: ImageVector,
    label: String,
    colors: TodayColors,
    enabled: Boolean = true,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val bg = if (destructive) colors.dangerFill else colors.cardFill
    val fg = if (destructive) colors.danger else colors.label
    Row(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.38f)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = fg, maxLines = 1)
    }
}
