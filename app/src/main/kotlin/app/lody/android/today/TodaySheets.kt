package app.lody.android.today

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lody.android.R
import app.lody.android.auth.WorkspaceMember
import app.lody.android.create.CreateSessionScreen
import app.lody.android.create.CreationService
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyTheme
import app.lody.android.home.Avatar
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.CreateRequest
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.StatusTier
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

/** Half-height month calendar sheet with Yesterday / Today / Tomorrow quick pills and registered-date dots. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodayCalendarSheet(
    selectedDate: String,
    localToday: String,
    registeredDates: Set<String>,
    colors: TodayColors,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val initialMonth = remember(selectedDate) {
        val d = TodayDateHelper.parse(selectedDate) ?: LocalDate.now()
        YearMonth.of(d.year, d.month)
    }
    var displayedMonth by remember(selectedDate) { mutableStateOf(initialMonth) }
    val locale = androidx.compose.ui.platform.LocalLocale.current.platformLocale
    val firstDayOfWeek = remember(locale) { WeekFields.of(locale).firstDayOfWeek }
    val weekdays = remember(firstDayOfWeek) {
        (0..6).map { firstDayOfWeek.plus(it.toLong()) }
    }
    val monthTitle = remember(displayedMonth, locale) {
        displayedMonth.atDay(1).format(DateTimeFormatter.ofPattern("MMMM yyyy", locale))
    }
    val yesterday = remember(localToday) { TodayDateHelper.offset(localToday, -1) ?: localToday }
    val tomorrow = remember(localToday) { TodayDateHelper.offset(localToday, 1) ?: localToday }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.elevatedSurface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.today_calendar_title),
                    style = LodyTheme.typography.headline,
                    color = colors.label,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.today_cancel), color = colors.accent)
                }
            }

            // Yesterday / Today / Tomorrow quick pills
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CalendarQuickPill(stringResource(R.string.today_date_yesterday), selectedDate == yesterday, colors, Modifier.weight(1f)) {
                    onSelect(yesterday)
                }
                CalendarQuickPill(stringResource(R.string.today_date_today), selectedDate == localToday, colors, Modifier.weight(1f)) {
                    onSelect(localToday)
                }
                CalendarQuickPill(stringResource(R.string.today_date_tomorrow), selectedDate == tomorrow, colors, Modifier.weight(1f)) {
                    onSelect(tomorrow)
                }
            }

            // Month navigation
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { displayedMonth = displayedMonth.minusMonths(1) }) {
                    Icon(LodyIcons.Back, contentDescription = null, tint = colors.label, modifier = Modifier.size(20.dp))
                }
                Text(
                    monthTitle,
                    style = LodyTheme.typography.headline,
                    color = colors.label,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { displayedMonth = displayedMonth.plusMonths(1) }) {
                    Icon(LodyIcons.Forward, contentDescription = null, tint = colors.label, modifier = Modifier.size(20.dp))
                }
            }

            // Weekday headers
            Row(modifier = Modifier.fillMaxWidth()) {
                weekdays.forEach { day ->
                    Text(
                        day.getDisplayName(TextStyle.NARROW, locale),
                        style = LodyTheme.typography.caption,
                        color = colors.tertiaryLabel,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Day grid
            val firstDay = displayedMonth.atDay(1)
            val leadingBlanks = ((firstDay.dayOfWeek.value - firstDayOfWeek.value) + 7) % 7
            val daysInMonth = displayedMonth.lengthOfMonth()
            val totalCells = leadingBlanks + daysInMonth
            val rows = (totalCells + 6) / 7
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (r in 0 until rows) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        for (c in 0 until 7) {
                            val idx = r * 7 + c - leadingBlanks
                            if (idx in 0 until daysInMonth) {
                                val cellDate = displayedMonth.atDay(idx + 1)
                                val dateStr = TodayDateHelper.format(cellDate)
                                val isSelected = dateStr == selectedDate
                                val isToday = dateStr == localToday
                                val hasNotes = dateStr in registeredDates
                                val bg = when {
                                    isSelected -> colors.accent
                                    isToday -> colors.accent.copy(alpha = 0.12f)
                                    else -> Color.Transparent
                                }
                                val fg = when {
                                    isSelected -> colors.onAccent
                                    isToday -> colors.accent
                                    else -> colors.label
                                }
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(42.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(bg)
                                        .clickable(role = Role.Button) { onSelect(dateStr) },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Text(
                                        "${idx + 1}",
                                        fontSize = 15.sp,
                                        fontWeight = if (isSelected || isToday) FontWeight.SemiBold else FontWeight.Normal,
                                        color = fg,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Box(
                                        Modifier
                                            .size(4.5.dp)
                                            .background(
                                                if (hasNotes) (if (isSelected) colors.onAccent else colors.accent) else Color.Transparent,
                                                CircleShape,
                                            ),
                                    )
                                }
                            } else {
                                Spacer(Modifier.weight(1f).height(42.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarQuickPill(
    label: String,
    active: Boolean,
    colors: TodayColors,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) colors.accent else colors.cardFill)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = if (active) colors.onAccent else colors.label,
            maxLines = 1,
        )
    }
}

/** Member switcher sheet listing workspace members (current user first with "You" subtitle). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodayMemberSheet(
    members: List<WorkspaceMember>,
    selectedUserId: String,
    accountUserId: String,
    colors: TodayColors,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.elevatedSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
        ) {
            Text(
                stringResource(R.string.today_member_title),
                style = LodyTheme.typography.headline,
                color = colors.label,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
            HorizontalDivider(thickness = 0.5.dp, color = colors.separator)
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                items(members, key = { it.id }) { member ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clickable { onSelect(member.id) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Avatar(member.image, member.name.ifBlank { member.id }, 28.dp)
                        Column(Modifier.weight(1f)) {
                            Text(
                                member.name.ifBlank { member.id },
                                style = LodyTheme.typography.body,
                                color = colors.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (member.id == accountUserId) {
                                Text(
                                    stringResource(R.string.today_member_you),
                                    style = LodyTheme.typography.caption,
                                    color = colors.secondaryLabel,
                                )
                            }
                        }
                        if (member.id == selectedUserId) {
                            Icon(LodyIcons.Check, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

/** Compact sheet for browse-mode `@Session` mention tap (status row + Open Conversation + Copy Link). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodaySessionSheet(
    resolved: TodayResolvedSession,
    canManageStatus: Boolean,
    colors: TodayColors,
    onToggleRead: () -> Unit,
    onLater: () -> Unit,
    onSettleOrFocus: () -> Unit,
    onOpenConversation: () -> Unit,
    onCopyLink: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.elevatedSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Box(Modifier.padding(top = 3.dp)) {
                    TodaySessionStatusIcon(resolved.status, colors, size = 16.dp)
                }
                Text(
                    resolved.title,
                    style = LodyTheme.typography.headline,
                    color = if (resolved.isAccessible) colors.label else colors.secondaryLabel,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }

            if (canManageStatus && resolved.isAccessible && (resolved.statusRow?.canManage != false)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (resolved.canToggleUnread) {
                        val readLabel = stringResource(if (resolved.isUnread) R.string.today_session_action_read else R.string.today_session_action_unread)
                        val readIcon = if (resolved.isUnread) LodyIcons.MailOpen else LodyIcons.Mail
                        SessionQuickTile(readIcon, readLabel, colors, Modifier.weight(1f)) {
                            onDismiss(); onToggleRead()
                        }
                    }
                    if (resolved.statusRow?.followsParent != true) {
                        SessionQuickTile(LodyIcons.Clock, stringResource(R.string.status_later), colors, Modifier.weight(1f)) {
                            onDismiss(); onLater()
                        }
                    }
                    val isSettled = resolved.statusRow?.tier == StatusTier.Settled
                    val settleLabel = stringResource(if (isSettled) R.string.status_action_focus else R.string.status_action_settle)
                    val settleIcon = if (isSettled) LodyIcons.Undo else LodyIcons.StateDone
                    SessionQuickTile(settleIcon, settleLabel, colors, Modifier.weight(1f)) {
                        onDismiss(); onSettleOrFocus()
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (resolved.isAccessible) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.accent)
                            .clickable(role = Role.Button) { onDismiss(); onOpenConversation() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            stringResource(R.string.today_mention_open_conversation),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onAccent,
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .then(if (resolved.isAccessible) Modifier.width(48.dp) else Modifier.weight(1f))
                        .height(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.cardFill)
                        .clickable(role = Role.Button) { onDismiss(); onCopyLink() },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(LodyIcons.Link, contentDescription = stringResource(R.string.today_action_copy_link), tint = colors.label, modifier = Modifier.size(18.dp))
                    if (!resolved.isAccessible) {
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.today_action_copy_link), style = LodyTheme.typography.bodyEmphasis, color = colors.label)
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionQuickTile(
    icon: ImageVector,
    label: String,
    colors: TodayColors,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.cardFill)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, contentDescription = null, tint = colors.label, modifier = Modifier.size(16.dp))
        Text(
            label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = colors.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

enum class TodayNodeMenuAction { Focus, CycleTodo, ConvertToTask, MoveToToday, Select, Copy, CopyLink, Delete }

/** Node action sheet presented on browse-mode long-press release or toolbar More. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodayNodeMenuSheet(
    colors: TodayColors,
    canMoveToToday: Boolean,
    canCopyLink: Boolean = false,
    onAction: (TodayNodeMenuAction) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.elevatedSurface,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            NodeMenuRow(LodyIcons.Maximize2, stringResource(R.string.today_action_focus_node), colors) {
                onDismiss(); onAction(TodayNodeMenuAction.Focus)
            }
            NodeMenuRow(LodyIcons.ListTodo, stringResource(R.string.today_toolbar_todo), colors) {
                onDismiss(); onAction(TodayNodeMenuAction.CycleTodo)
            }
            NodeMenuRow(LodyIcons.Sparkles, stringResource(R.string.today_action_convert_to_task), colors) {
                onDismiss(); onAction(TodayNodeMenuAction.ConvertToTask)
            }
            if (canMoveToToday) {
                NodeMenuRow(LodyIcons.CalendarArrowUp, stringResource(R.string.today_action_move_to_today), colors) {
                    onDismiss(); onAction(TodayNodeMenuAction.MoveToToday)
                }
            }
            NodeMenuRow(LodyIcons.ListChecks, stringResource(R.string.today_action_multi_select), colors) {
                onDismiss(); onAction(TodayNodeMenuAction.Select)
            }
            NodeMenuRow(LodyIcons.Copy, stringResource(R.string.today_action_copy), colors) {
                onDismiss(); onAction(TodayNodeMenuAction.Copy)
            }
            if (canCopyLink) {
                NodeMenuRow(LodyIcons.Link, stringResource(R.string.today_action_copy_link), colors) {
                    onDismiss(); onAction(TodayNodeMenuAction.CopyLink)
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = colors.separator)
            NodeMenuRow(LodyIcons.Trash, stringResource(R.string.today_action_delete), colors, destructive = true) {
                onDismiss(); onAction(TodayNodeMenuAction.Delete)
            }
        }
    }
}

@Composable
private fun NodeMenuRow(
    icon: ImageVector,
    label: String,
    colors: TodayColors,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val fg = if (destructive) colors.danger else colors.label
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
        Text(label, style = LodyTheme.typography.body, color = fg)
    }
}

/** Ancestor jump sheet opened when tapping `…` in collapsed Focus breadcrumbs. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodayAncestorSheet(
    items: List<Pair<String, String?>>, // (label, nodeId or null for day/stream)
    colors: TodayColors,
    onSelect: (index: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.elevatedSurface,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Text(
                stringResource(R.string.today_focus_jump_to_ancestor),
                style = LodyTheme.typography.headline,
                color = colors.label,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
            HorizontalDivider(thickness = 0.5.dp, color = colors.separator)
            items.forEachIndexed { idx, (label, _) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { onDismiss(); onSelect(idx) }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(label, style = LodyTheme.typography.body, color = colors.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/**
 * Convert to Task overlay reusing CreateSessionScreen with an isolated draft, breadcrumb header,
 * and optional "Include parent context" switch.
 */
@Composable
fun TodayConvertToTaskOverlay(
    breadcrumb: String,
    plainPrompt: String,
    promptWithAncestors: String?,
    snapshot: CatalogSnapshot?,
    creation: CreationService,
    runtimeScope: RuntimeScope,
    colors: TodayColors,
    onSubmit: (CreateRequest) -> Unit,
    onSubmitAfterLeaving: (CreateRequest) -> Unit,
    onDismiss: () -> Unit,
) {
    var includeParents by remember(promptWithAncestors) { mutableStateOf(promptWithAncestors != null) }
    var promptSeedRevision by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val seededPrompt = if (includeParents && promptWithAncestors != null) promptWithAncestors else plainPrompt

    val projectAdding = (androidx.compose.ui.platform.LocalContext.current.applicationContext as? app.lody.android.LodyApplication)?.projectAdding
    Box(Modifier.fillMaxSize().background(colors.background)) {
        CreateSessionScreen(
            snapshot = snapshot,
            repository = creation,
            runtimeScope = runtimeScope,
            onSubmit = onSubmit,
            onSubmitAfterLeaving = onSubmitAfterLeaving,
            onBack = onDismiss,
            persistDraft = false,
            initialPrompt = seededPrompt,
            promptSeedKey = promptSeedRevision,
            titleOverride = stringResource(R.string.today_action_convert_to_task),
            projectAdding = projectAdding,
            headerContent = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.elevatedSurface),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            breadcrumb,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.secondaryLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (promptWithAncestors != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    stringResource(R.string.today_convert_include_parents),
                                    style = LodyTheme.typography.subhead,
                                    color = colors.label,
                                    modifier = Modifier.weight(1f),
                                )
                                Switch(
                                    checked = includeParents,
                                    onCheckedChange = { next ->
                                        includeParents = next
                                        promptSeedRevision += 1
                                    },
                                )
                            }
                        }
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = colors.separator)
                }
            },
        )
    }
}
