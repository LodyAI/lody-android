package app.lody.android.chat

import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem as DropdownMenuItem
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.lody.android.R
import app.lody.android.designsystem.*
import app.lody.android.runtime.MessageQuoteCard
import app.lody.android.runtime.QueuedAttachment
import app.lody.android.runtime.QueuedMessage
import app.lody.android.runtime.QueuedRunConfig
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal fun canDeleteQueueEdit(
    edit: QueueEditState?,
    visibleQueuedMessages: List<QueuedMessage>,
    canMutateQueue: Boolean,
    queueBusy: Boolean,
    sending: Boolean,
    stopping: Boolean,
): Boolean {
    if (edit == null || edit.saving || !canMutateQueue || queueBusy || sending || stopping) return false
    return visibleQueuedMessages.any { it.cid == edit.cid && it.id == edit.id && !it.steering }
}

// Legacy CIDs can change across refreshes. A host revision identifies
// exactly one body, even when a newer edit retains the same message ID.
internal fun QueuedMessage.matchesQueueVersion(expectedCid: String, expectedId: String): Boolean {
    if (expectedCid.startsWith("qr1:") || cid.startsWith("qr1:")) return cid == expectedCid && id == expectedId
    return cid == expectedCid || id == expectedId
}

internal fun List<QueuedMessage>.excludingQueueRemovals(removals: Map<String, Pair<String, Boolean>>): List<QueuedMessage> {
    if (removals.isEmpty()) return this
    return filterNot { row -> removals.any { (cid, removed) -> row.matchesQueueVersion(cid, removed.first) } }
}

internal suspend fun confirmedQueueRemoval(remove: suspend () -> String): Boolean = try {
    when (remove()) {
        "ok", "gone" -> true
        else -> false
    }
} catch (cancelled: kotlinx.coroutines.CancellationException) {
    throw cancelled
} catch (_: Exception) {
    false
}

internal data class ChatQueueRowItem(
    val cid: String,
    val id: String,
    val text: String,
    val displayText: String,
    val attachments: List<String> = emptyList(),
    val paused: Boolean = false,
    val isEditing: Boolean = false,
    val steering: Boolean = false,
    val canSteer: Boolean = true,
    val isPendingLocal: Boolean = false,
    val source: QueuedMessage? = null,
)

// Guide can select any eligible message. Interrupt resumes FIFO, so it must
// name the head or an explicitly resumed paused draft.
internal fun ChatQueueRowItem.canInterrupt(firstQueuedId: String?): Boolean =
    canSteer && !isPendingLocal && !isEditing && !steering && (paused || id == firstQueuedId)

internal data class ComposerRunConfigStash(
    val stagedAgent: app.lody.android.runtime.CreationAgent? = null,
    val edits: SessionComposerEdits = SessionComposerEdits(),
    val pickedRole: SessionRoles.Pick? = null,
)

internal data class QueueEditState(
    val cid: String,
    val id: String,
    val position: Int,
    val keptAttachments: List<QueuedAttachment>,
    val original: QueuedMessage,
    val saving: Boolean = false,
    val stashedPrompt: TextFieldValue,
    val stashedAttachments: List<PendingAttachment>,
    val stashedQuotes: List<MessageQuoteCard>,
    val stashedRunConfig: ComposerRunConfigStash,
    val initialModelId: String?,
    val initialEffort: String?,
    val initialModeId: String?,
    val initialOptionValues: Map<String, Any>,
    val initialRoleId: String?,
)

internal data class DescribedQueuedRunConfig(
    val agentLabel: String? = null,
    val roleName: String? = null,
    val modelLabel: String? = null,
    val reasoningLabel: String? = null,
    val modeLabel: String? = null,
    val planOn: Boolean = false,
    val fastOn: Boolean = false,
)

internal sealed interface QueueRowAction {
    data class Steer(val item: QueuedMessage, val interruptTurnId: String? = null) : QueueRowAction
    data class SendNow(val item: QueuedMessage) : QueueRowAction
    data class Edit(val item: QueuedMessage, val position: Int) : QueueRowAction
    data class Details(val item: QueuedMessage) : QueueRowAction
    data class MoveToTop(val item: QueuedMessage) : QueueRowAction
    data class MoveUp(val item: QueuedMessage) : QueueRowAction
    data class MoveDown(val item: QueuedMessage) : QueueRowAction
    data class Remove(val item: QueuedMessage) : QueueRowAction
    data object FocusEdit : QueueRowAction
}

/**
 * Collapsible message queue sheet tucked above the composer (Web `MessageQueueDisplay` / iOS `ChatQueueView`).
 * Starts expanded; folding is local presentation state only and never cancels an active composer edit.
 */
@Composable
internal fun ChatQueueSheet(
    items: List<ChatQueueRowItem>,
    canMutate: Boolean,
    running: Boolean,
    canSteerNow: Boolean,
    nativeSteerAvailable: Boolean,
    interruptTurnId: String? = null,
    editingCid: String?,
    steeringId: String? = null,
    onAction: (QueueRowAction) -> Unit,
) {
    if (items.isEmpty()) return
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    var expanded by remember { mutableStateOf(true) }
    val chevronRotation by animateFloatAsState(if (expanded) 0f else -90f, label = "queue-chevron")
    val shape = RoundedCornerShape(LodyRadius.lg)
    val realItems = remember(items) { items.filterNot { it.isPendingLocal } }
    val firstQueuedId = realItems.firstOrNull()?.id
    val anyEditing = editingCid != null
    val anySteering = items.any { it.steering || (steeringId != null && it.id == steeringId) }

    Column(
        Modifier
            .padding(horizontal = LodyLayout.screenPaddingX)
            .padding(bottom = LodySpacing.xs)
            .fillMaxWidth()
            .clip(shape)
            .background(colors.bgGrouped, shape)
            .border(0.5.dp, colors.borderSubtle, shape)
            .testTag("session-queue"),
    ) {
        val baseCountLabel = stringResource(R.string.chat_queue_count, items.size)
        val countLabel = if (!expanded && anySteering) {
            "$baseCountLabel · ${stringResource(R.string.chat_queue_interrupting_short)}"
        } else {
            baseCountLabel
        }
        val headerLabel = "${stringResource(R.string.chat_queue_up_next)}, $countLabel"
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 36.dp)
                .clickable(role = Role.Button) { expanded = !expanded }
                .padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs)
                .semantics { contentDescription = headerLabel }
                .testTag("session-queue-toggle"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            Icon(
                LodyIcons.Expand,
                contentDescription = null,
                tint = colors.iconSecondary,
                modifier = Modifier.size(LodyIconSize.xs).rotate(chevronRotation),
            )
            Text(
                stringResource(R.string.chat_queue_up_next),
                style = type.footnote,
                color = colors.textPrimary,
            )
            Text(
                countLabel,
                style = type.caption,
                color = colors.textSecondary,
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(Modifier.fillMaxWidth()) {
                HorizontalDivider(color = colors.borderSubtle, thickness = 0.5.dp)
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp),
                ) {
                    itemsIndexed(items, key = { _, row -> row.cid }) { index, row ->
                        if (index > 0) {
                            HorizontalDivider(
                                color = colors.borderSubtle,
                                thickness = 0.5.dp,
                                modifier = Modifier.padding(start = LodySpacing.md),
                            )
                        }
                        val source = row.source
                        val isEditedHere = editingCid != null && (row.cid == editingCid || row.id == editingCid)
                        val isEditedElsewhere = !isEditedHere && row.isEditing
                        val isSteering = row.steering || (steeringId != null && row.id == steeringId)
                        val dimmed = isEditedHere || isEditedElsewhere
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .clickable(enabled = !row.isPendingLocal && source != null) {
                                    if (isEditedHere) onAction(QueueRowAction.FocusEdit)
                                    else if (source != null) onAction(QueueRowAction.Details(source))
                                }
                                .padding(start = LodySpacing.md, end = LodySpacing.xs, top = LodySpacing.xs, bottom = LodySpacing.xs)
                                .testTag("queue-row:${row.id}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                        ) {
                            Text(
                                "${index + 1}",
                                style = type.caption,
                                color = colors.textTertiary,
                                modifier = Modifier.widthIn(min = 16.dp).alpha(if (dimmed) 0.55f else 1f),
                            )
                            Column(
                                Modifier.weight(1f).alpha(if (dimmed) 0.55f else 1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                val preview = row.displayText.ifBlank { row.text }
                                Text(
                                    preview.ifBlank { stringResource(R.string.chat_queue_attachments_only) },
                                    style = type.subhead,
                                    color = if (preview.isBlank()) colors.textTertiary else colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (isSteering || row.paused || row.attachments.isNotEmpty()) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                                    ) {
                                        if (isSteering) {
                                            Text(
                                                stringResource(R.string.chat_queue_interrupting),
                                                style = type.caption,
                                                color = colors.textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        } else if (row.paused) {
                                            Text(
                                                stringResource(R.string.chat_queue_paused),
                                                style = type.caption,
                                                color = colors.textSecondary,
                                            )
                                        }
                                        if (row.attachments.isNotEmpty()) {
                                            Icon(
                                                LodyIcons.Attach,
                                                contentDescription = null,
                                                tint = colors.iconTertiary,
                                                modifier = Modifier.size(12.dp),
                                            )
                                            Text(
                                                row.attachments.joinToString(" · "),
                                                style = type.caption,
                                                color = colors.textTertiary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                            when {
                                row.isPendingLocal || isSteering -> {
                                    val interruptingLabel = stringResource(R.string.chat_queue_interrupting)
                                    Box(
                                        Modifier
                                            .size(40.dp)
                                            .then(
                                                if (isSteering) {
                                                    Modifier
                                                        .semantics { contentDescription = interruptingLabel }
                                                        .testTag("queue-steering:${row.id}")
                                                } else {
                                                    Modifier
                                                },
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = colors.iconSecondary,
                                        )
                                    }
                                }
                                isEditedHere -> {
                                    Row(
                                        Modifier
                                            .heightIn(min = 36.dp)
                                            .clip(RoundedCornerShape(LodyRadius.sm))
                                            .clickable(role = Role.Button) { onAction(QueueRowAction.FocusEdit) }
                                            .padding(horizontal = LodySpacing.sm),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
                                    ) {
                                        Icon(
                                            LodyIcons.Edit,
                                            contentDescription = null,
                                            tint = colors.accentFg,
                                            modifier = Modifier.size(12.dp),
                                        )
                                        Text(
                                            stringResource(R.string.chat_queue_editing),
                                            style = type.caption,
                                            color = colors.accentFg,
                                        )
                                    }
                                }
                                isEditedElsewhere -> {
                                    Text(
                                        stringResource(R.string.chat_queue_editing),
                                        style = type.caption,
                                        color = colors.textTertiary,
                                        modifier = Modifier.padding(horizontal = LodySpacing.sm),
                                    )
                                }
                                source != null -> {
                                    var menuExpanded by remember { mutableStateOf(false) }
                                    Box {
                                        val moreLabel = stringResource(R.string.chat_queue_more_actions)
                                        Box(
                                            Modifier
                                                .size(width = 40.dp, height = 36.dp)
                                                .clip(RoundedCornerShape(LodyRadius.sm))
                                                .clickable(role = Role.Button) { menuExpanded = true }
                                                .semantics { contentDescription = moreLabel }
                                                .testTag("queue-more:${row.id}"),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                LodyIcons.More,
                                                contentDescription = null,
                                                tint = colors.iconSecondary,
                                                modifier = Modifier.size(LodyIconSize.sm),
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = menuExpanded,
                                            onDismissRequest = { menuExpanded = false },
                                        ) {
                                            if (running && canSteerNow && row.canSteer && nativeSteerAvailable) {
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.chat_queue_steer), style = type.body, color = colors.textPrimary) },
                                                    leadingIcon = { Icon(LodyIcons.Send, contentDescription = null, tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.sm)) },
                                                    onClick = { menuExpanded = false; onAction(QueueRowAction.Steer(source)) },
                                                )
                                            }
                                            if (interruptTurnId != null && !anyEditing && row.canInterrupt(firstQueuedId)) {
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.chat_queue_interrupt_and_send), style = type.body, color = colors.textPrimary) },
                                                    leadingIcon = { Icon(LodyIcons.Send, contentDescription = null, tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.sm)) },
                                                    onClick = { menuExpanded = false; onAction(QueueRowAction.Steer(source, interruptTurnId)) },
                                                )
                                            } else if (!running && canMutate && row.canSteer) {
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.chat_queue_send_now), style = type.body, color = colors.textPrimary) },
                                                    leadingIcon = { Icon(LodyIcons.Send, contentDescription = null, tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.sm)) },
                                                    onClick = { menuExpanded = false; onAction(QueueRowAction.SendNow(source)) },
                                                )
                                            }
                                            if (canMutate && !anyEditing) {
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.chat_queue_edit), style = type.body, color = colors.textPrimary) },
                                                    leadingIcon = { Icon(LodyIcons.Edit, contentDescription = null, tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.sm)) },
                                                    onClick = { menuExpanded = false; onAction(QueueRowAction.Edit(source, index + 1)) },
                                                )
                                            }
                                            if (canMutate && realItems.size > 1 && !anyEditing) {
                                                if (index > 0) {
                                                    DropdownMenuItem(
                                                        text = { Text(stringResource(R.string.chat_queue_move_to_top), style = type.body, color = colors.textPrimary) },
                                                        leadingIcon = { Icon(LodyIcons.ArrowUpToLine, contentDescription = null, tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.sm)) },
                                                        onClick = { menuExpanded = false; onAction(QueueRowAction.MoveToTop(source)) },
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text(stringResource(R.string.chat_queue_move_up), style = type.body, color = colors.textPrimary) },
                                                        leadingIcon = { Icon(LodyIcons.Send, contentDescription = null, tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.sm)) },
                                                        onClick = { menuExpanded = false; onAction(QueueRowAction.MoveUp(source)) },
                                                    )
                                                }
                                                if (index < realItems.size - 1) {
                                                    DropdownMenuItem(
                                                        text = { Text(stringResource(R.string.chat_queue_move_down), style = type.body, color = colors.textPrimary) },
                                                        leadingIcon = { Icon(LodyIcons.ArrowDown, contentDescription = null, tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.sm)) },
                                                        onClick = { menuExpanded = false; onAction(QueueRowAction.MoveDown(source)) },
                                                    )
                                                }
                                            }
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.chat_queue_details), style = type.body, color = colors.textPrimary) },
                                                leadingIcon = { Icon(LodyIcons.Info, contentDescription = null, tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.sm)) },
                                                onClick = { menuExpanded = false; onAction(QueueRowAction.Details(source)) },
                                            )
                                            if (canMutate) {
                                                HorizontalDivider(color = colors.borderSubtle, thickness = 0.5.dp)
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.chat_queue_delete), style = type.body, color = colors.dangerDefault) },
                                                    leadingIcon = { Icon(LodyIcons.Trash, contentDescription = null, tint = colors.dangerDefault, modifier = Modifier.size(LodyIconSize.sm)) },
                                                    onClick = { menuExpanded = false; onAction(QueueRowAction.Remove(source)) },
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
        }
    }
}

/** Top banner inside the composer card while editing a queued message. */
@Composable
internal fun QueueEditBanner(
    edit: QueueEditState,
    deleteEnabled: Boolean,
    onDelete: (QueueEditState) -> Unit,
    onCancel: () -> Unit,
    onRemoveKept: (String) -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = LodySpacing.sm, vertical = LodySpacing.xxs)
            .testTag("composer-queue-edit-banner"),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            Icon(
                LodyIcons.Edit,
                contentDescription = null,
                tint = colors.accentFg,
                modifier = Modifier.size(LodyIconSize.xs),
            )
            Text(
                stringResource(R.string.chat_queue_editing_banner, edit.position),
                style = type.footnote,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            var confirming by remember(edit.cid, edit.id) { mutableStateOf(false) }
            val deleteLabel = stringResource(R.string.chat_queue_delete)
            val deleteActive = deleteEnabled && !edit.saving
            Box(
                Modifier
                    .size(LodySize.controlLg)
                    .clip(CircleShape)
                    .clickable(enabled = deleteActive, role = Role.Button) { confirming = true }
                    .semantics { contentDescription = deleteLabel }
                    .testTag("composer-queue-edit-delete"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    LodyIcons.Trash,
                    contentDescription = null,
                    tint = if (deleteActive) colors.dangerDefault else colors.iconSecondary,
                    modifier = Modifier.size(LodyIconSize.sm),
                )
            }
            if (confirming) {
                Dialog(
                    onDismissRequest = { confirming = false },
                    properties = DialogProperties(usePlatformDefaultWidth = false),
                ) {
                    CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides colors.bgBase) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { confirming = false },
                                )
                                .padding(horizontal = LodySpacing.xxl),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                Modifier
                                    .widthIn(max = 360.dp)
                                    .fillMaxWidth()
                                    .lodyFloatingSurface(
                                        shape = RoundedCornerShape(LodyRadius.xl),
                                        elevation = LodyElevations.lg,
                                        fillAlpha = LodyOpacity.glassControlFill,
                                    )
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = {},
                                    )
                                    .padding(LodySpacing.xl),
                                verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
                            ) {
                                Text(
                                    stringResource(R.string.chat_queue_delete_confirm),
                                    style = type.headline,
                                    color = colors.textPrimary,
                                )
                                Spacer(Modifier.height(LodySpacing.xs))
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                                ) {
                                    LodyGlassCapsuleButton(
                                        text = stringResource(R.string.preview_cancel),
                                        onClick = { confirming = false },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("composer-queue-edit-confirm-cancel"),
                                    )
                                    LodyGlassCapsuleButton(
                                        text = deleteLabel,
                                        onClick = { confirming = false; onDelete(edit) },
                                        enabled = deleteActive,
                                        role = LodyGlassButtonRole.Destructive,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("composer-queue-edit-confirm-delete"),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            val cancelLabel = stringResource(R.string.chat_queue_cancel_edit)
            Box(
                Modifier
                    .size(LodySize.controlLg)
                    .clip(CircleShape)
                    .clickable(enabled = !edit.saving, role = Role.Button, onClick = onCancel)
                    .semantics { contentDescription = cancelLabel }
                    .testTag("composer-queue-edit-cancel"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    LodyIcons.Close,
                    contentDescription = null,
                    tint = colors.iconSecondary,
                    modifier = Modifier.size(LodyIconSize.xs),
                )
            }
        }
        if (edit.keptAttachments.isNotEmpty()) {
            val removeLabel = stringResource(R.string.chat_queue_remove_attachment)
            LazyRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
            ) {
                items(edit.keptAttachments, key = { it.editId }) { item ->
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(LodyRadius.sm))
                            .background(colors.fillSecondary)
                            .padding(start = LodySpacing.sm, end = LodySpacing.xxs, top = LodySpacing.xxs, bottom = LodySpacing.xxs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
                    ) {
                        Icon(
                            if (item.type == "image") LodyIcons.Image else LodyIcons.File,
                            contentDescription = null,
                            tint = colors.iconSecondary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            item.displayName,
                            style = type.caption,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 140.dp),
                        )
                        Box(
                            Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .clickable(enabled = !edit.saving, role = Role.Button) { onRemoveKept(item.editId) }
                                .semantics { contentDescription = "$removeLabel ${item.displayName}" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                LodyIcons.Close,
                                contentDescription = null,
                                tint = colors.iconTertiary,
                                modifier = Modifier.size(12.dp),
                            )
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = colors.borderSubtle, thickness = 0.5.dp)
    }
}

/** Read-only sheet inspecting a queued message's full text, attachments and frozen run config. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QueuedMessageDetailsSheet(
    item: QueuedMessage,
    senderName: String?,
    summary: DescribedQueuedRunConfig,
    editDisabled: Boolean,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.bgBase,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
        ) {
            Text(stringResource(R.string.chat_queue_details), style = type.headline, color = colors.textPrimary)
            val fullText = item.displayText.ifBlank { item.task }
            if (fullText.isNotBlank()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(LodyRadius.md))
                        .background(colors.bgGrouped)
                        .padding(LodySpacing.md),
                ) {
                    SelectionContainer {
                        Text(fullText, style = type.body, color = colors.textPrimary)
                    }
                }
            }
            if (item.attachments.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.xs)) {
                    item.attachments.forEach { attachment ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                        ) {
                            Icon(
                                if (attachment.type == "image") LodyIcons.Image else LodyIcons.File,
                                contentDescription = null,
                                tint = colors.iconSecondary,
                                modifier = Modifier.size(LodyIconSize.xs),
                            )
                            Text(
                                attachment.displayName,
                                style = type.footnote,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            val queuedAt = remember(item.timestamp) { formatQueuedTimestamp(item.timestamp) }
            val onText = stringResource(R.string.chat_queue_details_on)
            val rows = buildList {
                if (!senderName.isNullOrBlank()) add(stringResource(R.string.chat_queue_details_sender) to senderName)
                if (queuedAt != null) add(stringResource(R.string.chat_queue_details_queued_at) to queuedAt)
                if (item.steering) add(stringResource(R.string.chat_queue_details_status) to stringResource(R.string.chat_queue_interrupting))
                else if (item.paused) add(stringResource(R.string.chat_queue_details_status) to stringResource(R.string.chat_queue_paused))
                summary.roleName?.takeIf { it.isNotBlank() }?.let { add(stringResource(R.string.chat_queue_details_role) to it) }
                summary.agentLabel?.takeIf { it.isNotBlank() }?.let { add(stringResource(R.string.chat_queue_details_agent) to it) }
                summary.modelLabel?.takeIf { it.isNotBlank() }?.let { add(stringResource(R.string.chat_queue_details_model) to it) }
                summary.reasoningLabel?.takeIf { it.isNotBlank() }?.let { add(stringResource(R.string.chat_queue_details_reasoning) to it) }
                summary.modeLabel?.takeIf { it.isNotBlank() }?.let { add(stringResource(R.string.chat_queue_details_mode) to it) }
                if (summary.planOn) add(stringResource(R.string.chat_queue_details_plan) to onText)
                if (summary.fastOn) add(stringResource(R.string.chat_queue_details_fast) to onText)
            }
            if (rows.isNotEmpty()) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(LodyRadius.md))
                        .background(colors.bgGrouped)
                        .padding(LodySpacing.md),
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    rows.forEach { (term, value) ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(term, style = type.footnote, color = colors.textSecondary)
                            Spacer(Modifier.width(LodySpacing.md))
                            Text(
                                value,
                                style = type.footnote,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            LodyButton(
                onClick = { onDismiss(); onEdit() },
                enabled = !editDisabled,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(LodyIcons.Edit, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm))
                Spacer(Modifier.width(LodySpacing.xs))
                Text(stringResource(R.string.chat_queue_edit))
            }
            Spacer(Modifier.height(LodySpacing.xl))
        }
    }
}

private fun formatQueuedTimestamp(iso: String?): String? {
    if (iso.isNullOrBlank()) return null
    val instant = runCatching { Instant.parse(iso) }.getOrNull() ?: return null
    return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault())
        .format(instant)
}

internal fun applyQueuedRunConfig(
    runConfig: QueuedRunConfig?,
    fallbackModelId: String?,
    fallbackEffort: String?,
    fallbackModeId: String?,
    fallbackOptions: Map<String, Any>,
): Quadruple<String?, String?, String?, Map<String, Any>> {
    if (runConfig == null) return Quadruple(fallbackModelId, fallbackEffort, fallbackModeId, fallbackOptions)
    val mergedOptions = LinkedHashMap<String, Any>(fallbackOptions).apply {
        putAll(runConfig.configOptionValues)
    }
    return Quadruple(
        runConfig.modelId ?: fallbackModelId,
        runConfig.effort ?: fallbackEffort,
        runConfig.modeId ?: fallbackModeId,
        mergedOptions,
    )
}

internal data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
