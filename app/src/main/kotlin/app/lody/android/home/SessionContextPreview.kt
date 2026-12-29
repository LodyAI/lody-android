package app.lody.android.home

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import app.lody.android.R
import app.lody.android.chat.readable
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.LodyDropdownMenuItem
import app.lody.android.designsystem.LodyElevations
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyMenuIcon
import app.lody.android.designsystem.LodyMenuIcons
import app.lody.android.designsystem.LodyMenuItemHeight
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodySpring
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyFloatingOutlineColor
import app.lody.android.designsystem.lodyFloatingSurface
import app.lody.android.designsystem.shadow
import app.lody.android.runtime.SessionSnapshot
import app.lody.android.runtime.SystemNotice
import app.lody.android.runtime.TurnItem
import kotlinx.coroutines.flow.Flow

/** One displayable item in a conversation context-menu tail preview. */
internal sealed interface PreviewTailItem {
    val key: String

    data class User(override val key: String, val text: String) : PreviewTailItem
    data class Assistant(override val key: String, val text: String) : PreviewTailItem
    data class Thought(override val key: String, val text: String) : PreviewTailItem
    data class Activity(override val key: String, val label: String, val isError: Boolean = false) : PreviewTailItem
}

/** Extracts the most recent visible tail items of a conversation for context-menu peek previews. */
internal object SessionPreviewTail {
    fun extract(
        snapshot: SessionSnapshot?,
        limit: Int = 8,
        resources: android.content.res.Resources? = null,
    ): List<PreviewTailItem> {
        if (snapshot == null || limit <= 0) return emptyList()
        val items = ArrayList<PreviewTailItem>()
        for (message in snapshot.messages) {
            when (message.role) {
                "user" -> {
                    val trimmed = message.text.trim()
                    if (trimmed.isNotEmpty()) {
                        items += PreviewTailItem.User("${message.id}:user", trimmed)
                    } else if (message.attachments.isNotEmpty()) {
                        val label = message.attachments.mapNotNull { it.name.takeIf(String::isNotBlank) }
                            .joinToString(", ")
                            .ifEmpty { "Attachment" }
                        items += PreviewTailItem.Activity("${message.id}:att", label)
                    }
                }
                "assistant" -> {
                    if (message.items.isNotEmpty()) {
                        for (item in message.items) {
                            when (item) {
                                is TurnItem.Text -> item.text.trim().takeIf(String::isNotEmpty)?.let {
                                    items += PreviewTailItem.Assistant("${message.id}:${item.id}", it)
                                }
                                is TurnItem.ProposedPlan -> item.markdown.trim().takeIf(String::isNotEmpty)?.let {
                                    items += PreviewTailItem.Assistant("${message.id}:${item.id}", it)
                                }
                                is TurnItem.Thought -> item.text.trim().takeIf(String::isNotEmpty)?.let {
                                    items += PreviewTailItem.Thought("${message.id}:${item.id}", it)
                                }
                                is TurnItem.Tool -> {
                                    val label = item.title.ifBlank { item.path ?: item.kind }
                                    if (label.isNotBlank()) {
                                        items += PreviewTailItem.Activity(
                                            "${message.id}:${item.id}",
                                            label,
                                            isError = item.status == "failed",
                                        )
                                    }
                                }
                                is TurnItem.Images -> {
                                    val count = item.images.size
                                    val label = if (count > 1) "$count images" else item.images.firstOrNull()?.fileName.orEmpty().ifBlank { "Image" }
                                    items += PreviewTailItem.Activity("${message.id}:${item.id}", label)
                                }
                                is TurnItem.File -> {
                                    items += PreviewTailItem.Activity("${message.id}:${item.id}", item.fileName.ifBlank { "File" })
                                }
                                is TurnItem.Notice -> item.text.trim().takeIf(String::isNotEmpty)?.let {
                                    items += PreviewTailItem.Activity("${message.id}:${item.id}", it, isError = item.failure)
                                }
                                is TurnItem.Task -> {
                                    val label = listOf(item.actor, item.description).filter(String::isNotBlank).joinToString(" · ")
                                    if (label.isNotBlank()) {
                                        items += PreviewTailItem.Activity("${message.id}:${item.id}", label, isError = item.state == "failed")
                                    }
                                }
                                is TurnItem.BotMessage -> {
                                    val preview = item.body.trim().ifEmpty { item.card?.title?.trim().orEmpty() }
                                    if (preview.isNotEmpty()) {
                                        items += PreviewTailItem.Assistant("${message.id}:${item.id}", preview)
                                    }
                                }
                                is TurnItem.Compaction,
                                is TurnItem.Checklist,
                                is TurnItem.Proposal,
                                is TurnItem.BotReaction,
                                is TurnItem.BotStatus,
                                is TurnItem.BotNotice -> Unit
                            }
                        }
                    } else {
                        val trimmed = message.text.trim()
                        if (trimmed.isNotEmpty()) {
                            items += PreviewTailItem.Assistant("${message.id}:text", trimmed)
                        }
                    }
                }
                "system" -> {
                    for ((idx, notice) in message.notices.withIndex()) {
                        when (notice) {
                            is SystemNotice.Failure -> {
                                val text = (notice.message ?: notice.reason)?.trim().orEmpty()
                                if (text.isNotEmpty()) {
                                    items += PreviewTailItem.Activity("${message.id}:notice:$idx", text, isError = true)
                                }
                            }
                            is SystemNotice.Warning -> {
                                val text = notice.message.trim()
                                if (text.isNotEmpty()) {
                                    items += PreviewTailItem.Activity("${message.id}:notice:$idx", text, isError = false)
                                }
                            }
                            is SystemNotice.Settled -> if (resources != null) {
                                items += PreviewTailItem.Activity(
                                    "${message.id}:notice:$idx",
                                    app.lody.android.chat.SettledPresentation.fallbackSummary(notice, resources),
                                    isError = false,
                                )
                            }
                            else -> Unit
                        }
                    }
                }
            }
        }
        return if (items.size <= limit) items else items.takeLast(limit)
    }
}

internal data class QuickMenuTile(
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
)

/**
 * Full-screen Glass Context Menu overlay pairing a live/cached conversation tail preview card
 * above a compact LodyGlass action menu (matching iOS `UIContextMenuConfiguration` with preview).
 */
@Composable
internal fun SessionContextOverlay(
    chat: ChatItem,
    section: HomeSection,
    row: RowActions,
    sections: List<HomeSection>,
    status: StatusListControls?,
    archivedList: Boolean,
    peekSession: ((String) -> Flow<SessionSnapshot?>)?,
    onOpenChat: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LodyTheme.colors
    var snapshot by remember(chat.id) { mutableStateOf<SessionSnapshot?>(null) }
    var peekFinished by remember(chat.id) { mutableStateOf(peekSession == null) }
    LaunchedEffect(chat.id, peekSession) {
        snapshot = null
        peekFinished = peekSession == null
        if (peekSession != null) {
            peekSession(chat.id).collect { next ->
                snapshot = next
                if (next != null && (next.readable || next.status == "offline")) {
                    peekFinished = true
                }
            }
        }
    }
    val resources = androidx.compose.ui.platform.LocalContext.current.resources
    val tailItems = remember(snapshot, resources) { SessionPreviewTail.extract(snapshot, resources = resources) }
    val loading = !peekFinished && tailItems.isEmpty()
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, LodySpring.snappy()) }
    var sectionsOpen by remember(chat.id) { mutableStateOf(false) }

    val subtitle = remember(chat.place, chat.branch) {
        listOf(chat.place, chat.branch).filter { it.isNotBlank() }.joinToString(" · ")
    }

    var anchorRect by remember { mutableStateOf<IntRect?>(null) }
    val positionProvider = remember {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                anchorRect = anchorBounds
                return IntOffset.Zero
            }
        }
    }

    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismiss,
        properties = PopupProperties(
            focusable = true,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            clippingEnabled = false,
        ),
    ) {
        val p = progress.value.coerceIn(0f, 1f)
        val density = LocalDensity.current
        val layoutDirection = LocalLayoutDirection.current
        val safeInsets = WindowInsets.systemBars
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.44f * p))
                .pointerInput(Unit) { detectTapGestures { onDismiss() } },
        ) {
            Layout(
                modifier = Modifier.fillMaxSize(),
                content = {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 380.dp)
                            .fillMaxWidth()
                            .graphicsLayer {
                                val s = 0.94f + 0.06f * p
                                scaleX = s
                                scaleY = s
                                transformOrigin = TransformOrigin(0.5f, 0.25f)
                                alpha = p
                            },
                        horizontalAlignment = Alignment.Start,
                        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        ConversationTailPreviewCard(
                            title = chat.title,
                            subtitle = subtitle,
                            items = tailItems,
                            loading = loading,
                            onClick = {
                                onDismiss()
                                onOpenChat()
                            },
                        )
                        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides colors.bgOverlay) {
                            SessionContextMenuCard(
                                section = section,
                                chat = chat,
                                row = row,
                                sections = sections,
                                status = status,
                                archivedList = archivedList,
                                sectionsOpen = sectionsOpen,
                                onToggleSections = { sectionsOpen = !sectionsOpen },
                                close = onDismiss,
                            )
                        }
                    }
                },
            ) { measurables, constraints ->
                val edgePx = with(density) { LodySpacing.lg.roundToPx() }
                val topSafe = safeInsets.getTop(density) + edgePx
                val bottomSafe = safeInsets.getBottom(density) + edgePx
                val leftSafe = safeInsets.getLeft(density, layoutDirection) + edgePx
                val rightSafe = safeInsets.getRight(density, layoutDirection) + edgePx
                val maxW = (constraints.maxWidth - leftSafe - rightSafe).coerceAtLeast(0)
                val maxH = (constraints.maxHeight - topSafe - bottomSafe).coerceAtLeast(0)
                val placeable = measurables.first().measure(
                    constraints.copy(minWidth = 0, maxWidth = maxW, minHeight = 0, maxHeight = maxH),
                )
                val anchor = anchorRect
                val minX = leftSafe
                val maxX = (constraints.maxWidth - rightSafe - placeable.width).coerceAtLeast(minX)
                val wideThresholdPx = with(density) { 600.dp.roundToPx() }
                val x = if (anchor != null && constraints.maxWidth > wideThresholdPx) {
                    anchor.left.coerceIn(minX, maxX)
                } else {
                    ((constraints.maxWidth - placeable.width) / 2).coerceIn(minX, maxX)
                }
                val minY = topSafe
                val maxY = (constraints.maxHeight - bottomSafe - placeable.height).coerceAtLeast(minY)
                val desiredY = anchor?.top ?: ((constraints.maxHeight - placeable.height) / 2)
                val y = desiredY.coerceIn(minY, maxY)
                layout(constraints.maxWidth, constraints.maxHeight) {
                    placeable.placeRelative(x, y)
                }
            }
        }
    }
}

@Composable
private fun ConversationTailPreviewCard(
    title: String,
    subtitle: String,
    items: List<PreviewTailItem>,
    loading: Boolean,
    onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val shape = RoundedCornerShape(LodyRadius.xl)
    val scroll = rememberScrollState()
    LaunchedEffect(items.size, items.lastOrNull()?.key) {
        scroll.scrollTo(scroll.maxValue)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .dropShadow(shape, LodyElevations.lg.shadow())
            .clip(shape)
            .background(colors.bgBase, shape)
            .border(0.5.dp, lodyFloatingOutlineColor(), shape)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                title,
                style = type.subhead,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = type.caption,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = colors.borderSubtle)
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 104.dp, max = 216.dp),
        ) {
            when {
                loading -> Box(
                    Modifier.fillMaxWidth().height(104.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(LodyIconSize.md),
                        strokeWidth = 2.dp,
                        color = colors.iconSecondary,
                    )
                }
                items.isEmpty() -> Box(
                    Modifier.fillMaxWidth().height(104.dp).padding(horizontal = LodySpacing.lg),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.home_preview_empty),
                        style = type.footnote,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center,
                    )
                }
                else -> {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(scroll)
                            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        items.forEach { item ->
                            when (item) {
                                is PreviewTailItem.User -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                                    Text(
                                        item.text,
                                        style = type.bodySmall,
                                        color = colors.textPrimary,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .widthIn(max = 280.dp)
                                            .clip(RoundedCornerShape(LodyRadius.md))
                                            .background(colors.fillSecondary)
                                            .padding(horizontal = 11.dp, vertical = 7.dp),
                                    )
                                }
                                is PreviewTailItem.Assistant -> Text(
                                    item.text,
                                    style = type.bodySmall,
                                    color = colors.textPrimary,
                                    maxLines = 7,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                is PreviewTailItem.Thought -> Text(
                                    item.text,
                                    style = type.footnote,
                                    color = colors.textSecondary,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                is PreviewTailItem.Activity -> Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        if (item.isError) LodyIcons.Alert else LodyIcons.Terminal,
                                        contentDescription = null,
                                        tint = if (item.isError) colors.dangerDefault else colors.iconSecondary,
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Text(
                                        item.label,
                                        style = type.footnote,
                                        color = if (item.isError) colors.dangerDefault else colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                    if (scroll.maxValue > 0) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(26.dp)
                                .align(Alignment.TopCenter)
                                .background(Brush.verticalGradient(listOf(colors.bgBase, Color.Transparent))),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionContextMenuCard(
    section: HomeSection,
    chat: ChatItem,
    row: RowActions,
    sections: List<HomeSection>,
    status: StatusListControls?,
    archivedList: Boolean,
    sectionsOpen: Boolean,
    onToggleSections: () -> Unit,
    close: () -> Unit,
) {
    val colors = LodyTheme.colors
    val shape = RoundedCornerShape(LodyRadius.xl)
    val actions = status?.actions

    val quickTiles = buildList {
        if (chat.pinned) {
            row.pin?.let { unpin ->
                add(QuickMenuTile(stringResource(R.string.status_action_unpin), LodyMenuIcons.PinSlash) {
                    close()
                    unpin()
                })
            }
            if (status != null && chat.canPrefer) {
                add(QuickMenuTile(stringResource(R.string.status_action_move_section), LodyMenuIcons.Folder, onToggleSections))
            }
            // Settling a pinned conversation unpins it into Settled (the planner's rule, as on desktop).
            if (row.settle && actions != null) {
                add(QuickMenuTile(stringResource(R.string.status_swipe_settle), LodyMenuIcons.CheckCircle) {
                    close()
                    actions.settle(row.target)
                })
            }
        } else {
            if (row.status && actions != null) {
                if (row.later) {
                    add(QuickMenuTile(stringResource(R.string.status_later), LodyMenuIcons.Clock) {
                        close()
                        actions.later(row.target)
                    })
                }
                if (row.settle) {
                    add(QuickMenuTile(stringResource(R.string.status_swipe_settle), LodyMenuIcons.CheckCircle) {
                        close()
                        actions.settle(row.target)
                    })
                } else if (row.focus) {
                    add(QuickMenuTile(stringResource(R.string.status_focus), LodyMenuIcons.UndoCircle) {
                        close()
                        actions.focus(row.target)
                    })
                }
            }
            row.pin?.let { pin ->
                add(QuickMenuTile(stringResource(R.string.status_action_pin), LodyMenuIcons.Pin) {
                    close()
                    pin()
                })
            }
        }
    }

    val scroll = rememberScrollState()
    Column(
        Modifier
            .width(276.dp)
            .heightIn(max = 360.dp)
            .lodyFloatingSurface(shape = shape, elevation = LodyElevations.lg)
            .clip(shape)
            .pointerInput(Unit) { detectTapGestures { } }
            .verticalScroll(scroll)
            .padding(vertical = LodySpacing.xs),
    ) {
        if (quickTiles.size >= 2) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs),
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
            ) {
                quickTiles.forEach { tile ->
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(LodyRadius.lg))
                            .background(colors.fillSecondary)
                            .clickable(role = Role.Button, onClick = tile.onClick)
                            .padding(horizontal = LodySpacing.xs, vertical = LodySpacing.sm),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
                    ) {
                        Icon(tile.icon, contentDescription = null, tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.md))
                        Text(
                            tile.label,
                            style = LodyTheme.typography.caption,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            ContextMenuDivider()
        } else {
            quickTiles.forEach { tile ->
                LodyDropdownMenuItem(
                    text = { Text(tile.label, style = LodyTheme.typography.body, color = colors.textPrimary) },
                    leadingIcon = { LodyMenuIcon(tile.icon) },
                    modifier = Modifier.height(LodyMenuItemHeight),
                    onClick = tile.onClick,
                )
            }
        }

        // When both Focus and Settle apply, expose Move to Focus in the list.
        if (!chat.pinned && row.status && actions != null && row.settle && row.focus) {
            LodyDropdownMenuItem(
                text = { Text(stringResource(R.string.status_action_focus), style = LodyTheme.typography.body, color = colors.textPrimary) },
                leadingIcon = { LodyMenuIcon(LodyMenuIcons.UndoCircle) },
                modifier = Modifier.height(LodyMenuItemHeight),
                onClick = { close(); actions.focus(row.target) },
            )
        }

        // Move to section: non-pinned rows keep it here; pinned rows toggle it from the quick bar above.
        if (!chat.pinned && status != null && chat.canPrefer) {
            LodyDropdownMenuItem(
                text = { Text(stringResource(R.string.status_action_move_section), style = LodyTheme.typography.body, color = colors.textPrimary) },
                leadingIcon = { LodyMenuIcon(LodyMenuIcons.Folder) },
                trailingIcon = {
                    Icon(
                        if (sectionsOpen) LodyMenuIcons.ChevronDown else LodyMenuIcons.ChevronRight,
                        contentDescription = null,
                        tint = colors.iconTertiary,
                        modifier = Modifier.size(LodyIconSize.sm),
                    )
                },
                modifier = Modifier.height(LodyMenuItemHeight),
                onClick = onToggleSections,
            )
        }

        if (sectionsOpen && status != null && chat.canPrefer) {
            val current = section.header as? HomeSection.Header.Pinned
            status.pinSections.filterNot { (sectionId, _) -> current != null && sectionId == current.sectionId }.forEach { (sectionId, name) ->
                LodyDropdownMenuItem(
                    text = { Text("  " + (name ?: stringResource(R.string.home_group_pinned)), style = LodyTheme.typography.body, color = colors.textPrimary) },
                    modifier = Modifier.height(LodyMenuItemHeight),
                    onClick = {
                        close()
                        StatusMoves.toSection(sections, chat, sectionId)?.let { status.run(it) {} }
                    },
                )
            }
            if (status.manageSections) {
                LodyDropdownMenuItem(
                    text = { Text("  " + stringResource(R.string.status_section_new), style = LodyTheme.typography.body, color = colors.textPrimary) },
                    leadingIcon = { LodyMenuIcon(LodyMenuIcons.Plus) },
                    modifier = Modifier.height(LodyMenuItemHeight),
                    onClick = { close(); status.onNewSection(chat.id) },
                )
            }
        }

        // Desktop's parent actions: attach or re-parent through a picker, or detach as standalone.
        row.setParent?.let { pick ->
            LodyDropdownMenuItem(
                text = { Text(stringResource(if (row.hasParent) R.string.status_parent_change else R.string.status_parent_set), style = LodyTheme.typography.body, color = colors.textPrimary) },
                leadingIcon = { LodyMenuIcon(LodyMenuIcons.Branch) },
                modifier = Modifier.height(LodyMenuItemHeight),
                onClick = { close(); pick() },
            )
        }
        row.detach?.let { detach ->
            LodyDropdownMenuItem(
                text = { Text(stringResource(R.string.status_parent_detach), style = LodyTheme.typography.body, color = colors.textPrimary) },
                leadingIcon = { LodyMenuIcon(LodyMenuIcons.Link) },
                modifier = Modifier.height(LodyMenuItemHeight),
                onClick = { close(); detach() },
            )
        }

        val hasLowerActions = row.rename != null || row.addToToday != null || row.archive != null
        val hasOrganizeAbove = row.setParent != null || (!chat.pinned && status != null && chat.canPrefer)
        if (hasLowerActions && hasOrganizeAbove) {
            ContextMenuDivider()
        }

        row.rename?.let { rename ->
            LodyDropdownMenuItem(
                text = { Text(stringResource(R.string.session_action_rename), style = LodyTheme.typography.body, color = colors.textPrimary) },
                leadingIcon = { LodyMenuIcon(LodyMenuIcons.Pencil) },
                modifier = Modifier.height(LodyMenuItemHeight),
                onClick = { close(); rename() },
            )
        }
        row.addToToday?.let { add ->
            LodyDropdownMenuItem(
                text = { Text(stringResource(R.string.today_action_add_to_today), style = LodyTheme.typography.body, color = colors.textPrimary) },
                leadingIcon = { LodyMenuIcon(LodyMenuIcons.CalendarPlus) },
                modifier = Modifier.height(LodyMenuItemHeight),
                onClick = { close(); add() },
            )
        }
        LocalArchiveSelection.current?.let { selection ->
            if (chat.id in selection.visible) {
                LodyDropdownMenuItem(
                    text = { Text(stringResource(R.string.home_batch_select), style = LodyTheme.typography.body, color = colors.textPrimary) },
                    leadingIcon = { LodyMenuIcon(LodyMenuIcons.CheckCircle) },
                    modifier = Modifier.height(LodyMenuItemHeight),
                    onClick = { close(); selection.start(chat.id) },
                )
            }
        }
        row.archive?.let { archive ->
            LodyDropdownMenuItem(
                text = { Text(stringResource(if (archivedList) R.string.home_unarchive else R.string.home_archive), style = LodyTheme.typography.body, color = colors.textPrimary) },
                leadingIcon = { LodyMenuIcon(if (archivedList) LodyMenuIcons.Unarchive else LodyMenuIcons.Archive) },
                modifier = Modifier.height(LodyMenuItemHeight),
                onClick = { close(); archive() },
            )
        }
    }
}

@Composable
private fun ContextMenuDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = LodySpacing.lg, vertical = LodySpacing.xxs),
        thickness = 0.5.dp,
        color = lodyFloatingOutlineColor(),
    )
}
