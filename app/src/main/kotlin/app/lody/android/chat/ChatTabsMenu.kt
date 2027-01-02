package app.lody.android.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyMotion
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodySpring
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.CatalogSession
import kotlin.math.roundToInt

internal val ChatTabsPanelCornerRadius = 22.dp
private val ChatTabsPanelMinWidth = 200.dp
private val ChatTabsPanelMaxWidth = 320.dp
private val SwipeCloseMinWidth = 68.dp
private val SwipeCloseMaxWidth = LodySize.swipeActionMax
private val SwipeCloseMinRowContent = 120.dp

internal val ChatTabsDefaultLeadingReserve = LodyLayout.screenPaddingX
internal val ChatTabsControlLeadingReserve =
    LodySpacing.sm + (LodySize.controlLg - LodySize.controlMd) / 2 + LodySize.controlMd + LodySpacing.sm
internal val ChatTabsDefaultTrailingInset =
    LodySpacing.sm + (LodySize.controlLg - LodySize.controlMd) / 2

internal fun chatTabsPanelWidth(
    availableWidth: Dp,
    leadingReserve: Dp = ChatTabsDefaultLeadingReserve,
    trailingInset: Dp = LodyLayout.screenPaddingX,
): Dp {
    val maxAllowed = (availableWidth - leadingReserve - trailingInset).coerceAtLeast(0.dp)
    val minAllowed = minOf(ChatTabsPanelMinWidth, maxAllowed)
    return maxAllowed.coerceIn(minAllowed, ChatTabsPanelMaxWidth)
}

internal fun swipeClosePillWidthPx(
    labelWidthPx: Int,
    horizontalPaddingPx: Int,
    iconWidthPx: Int,
    iconGapPx: Int,
    minPillPx: Int,
    maxPillPx: Int,
    rowWidthPx: Int,
    marginEndPx: Int,
    minContentPx: Int,
): Int {
    val contentWidth = horizontalPaddingPx * 2 + iconWidthPx + iconGapPx + labelWidthPx
    val availableMax = if (rowWidthPx > 0) {
        (rowWidthPx - marginEndPx * 2 - minContentPx).coerceAtLeast(minPillPx)
    } else {
        maxPillPx
    }
    val ceiling = minOf(maxPillPx, availableMax).coerceAtLeast(minPillPx)
    return contentWidth.coerceIn(minPillPx, ceiling)
}

internal fun swipeRevealWidthPx(offsetPx: Int): Int =
    (-offsetPx).coerceAtLeast(0)

internal fun isSwipeActionVisible(offsetPx: Int): Boolean =
    offsetPx < -1

@Composable
fun ChatTabsMenu(
    tabs: List<CatalogSession>,
    closed: List<CatalogSession>,
    currentId: String,
    creating: Boolean,
    busy: String?,
    onSelect: (String) -> Unit,
    onNew: () -> Unit,
    onClose: (String) -> Unit,
    onRestore: (String) -> Unit,
    initialHistory: Boolean = false,
    showNew: Boolean = true,
    panelWidth: Dp = chatTabsPanelWidth(LocalConfiguration.current.screenWidthDp.dp),
    /** Empty when the conversation has none, which leaves the panel a plain Tab list. */
    sideChats: List<CatalogSession> = emptyList(),
) {
    var history by remember(initialHistory) { mutableStateOf(initialHistory) }
    var swipedTabId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tabs, sideChats, history) {
        if (history || (tabs + sideChats).none { it.id == swipedTabId }) swipedTabId = null
    }
    BackHandler(history) { history = false }
    val colors = LodyTheme.colors

    AnimatedContent(
        history,
        transitionSpec = {
            val direction = if (targetState) 1 else -1
            (slideInHorizontally(LodySpring.spatial()) { direction * it } +
                fadeIn(tween(LodyMotion.menuEnterMillis, easing = LodyMotion.smoothOut))) togetherWith
                (slideOutHorizontally(LodySpring.spatial()) { -direction * it } +
                    fadeOut(tween(LodyMotion.menuExitMillis, easing = LodyMotion.softInOut)))
        },
        label = "tabList",
    ) { showingClosed ->
        Column(Modifier.width(panelWidth).clipToBounds()) {
            if (showingClosed) {
                TabMenuRow(
                    title = stringResource(R.string.chat_closed_tabs),
                    textColor = colors.textSecondary,
                    leading = {
                        Icon(
                            LodyIcons.Back,
                            stringResource(R.string.chat_back),
                            tint = colors.textSecondary,
                            modifier = Modifier.size(LodyIconSize.md),
                        )
                    },
                    onClick = { history = false },
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = LodySpacing.lg),
                    thickness = Dp.Hairline,
                    color = colors.borderSubtle,
                )
                if (closed.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = LodySize.listRow)
                            .padding(horizontal = LodySpacing.lg),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.chat_no_closed_tabs),
                            color = colors.textSecondary,
                            style = LodyTheme.typography.body,
                        )
                    }
                }
                closed.forEach { tab ->
                    key(tab.id) {
                        val enabled = busy == null
                        TabMenuRow(
                            title = tab.title.ifBlank { stringResource(R.string.chat_new_tab_title) },
                            textColor = colors.textPrimary,
                            enabled = enabled,
                            leading = {
                                DirectoryTabs.attention(listOf(tab))?.let {
                                    app.lody.android.home.AttentionGlyph(it)
                                }
                            },
                            trailing = {
                                if (busy == tab.id) {
                                    CircularProgressIndicator(Modifier.size(LodyIconSize.sm), strokeWidth = 2.dp)
                                } else {
                                    Icon(
                                        LodyIcons.Undo,
                                        stringResource(R.string.chat_restore_tab),
                                        tint = if (enabled) colors.accentFg else colors.iconDisabled,
                                        modifier = Modifier.size(LodyIconSize.sm),
                                    )
                                }
                            },
                            onClick = { onRestore(tab.id) },
                        )
                    }
                }
            } else {
                (tabs + sideChats).forEachIndexed { index, tab ->
                    if (sideChats.isNotEmpty() && index == tabs.size) {
                        Text(
                            text = stringResource(R.string.chat_side_chat),
                            modifier = Modifier
                                .padding(start = LodySpacing.lg, end = LodySpacing.lg, top = LodySpacing.md, bottom = LodySpacing.xs)
                                .semantics { heading() },
                            style = LodyTheme.typography.footnote,
                            color = colors.textSecondary,
                        )
                    }
                    key(tab.id) {
                        SwipeTabRow(
                            tab = tab,
                            current = tab.id == currentId,
                            busy = busy,
                            isOpen = swipedTabId == tab.id,
                            onOpenChange = { open ->
                                swipedTabId = if (open) tab.id else if (swipedTabId == tab.id) null else swipedTabId
                            },
                            onSelect = {
                                swipedTabId = null
                                onSelect(tab.id)
                            },
                            onClose = {
                                swipedTabId = null
                                onClose(tab.id)
                            },
                        )
                    }
                }
                if (tabs.isNotEmpty() || sideChats.isNotEmpty()) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = LodySpacing.lg),
                        thickness = Dp.Hairline,
                        color = colors.borderSubtle,
                    )
                }
                if (showNew) {
                    val newEnabled = !creating && busy == null
                    TabMenuRow(
                        title = stringResource(R.string.chat_new_tab),
                        textColor = if (newEnabled) colors.accentFg else colors.textDisabled,
                        enabled = newEnabled,
                        leading = {
                            Icon(
                                LodyIcons.Plus,
                                null,
                                tint = if (newEnabled) colors.accentFg else colors.iconDisabled,
                                modifier = Modifier.size(LodyIconSize.md),
                            )
                        },
                        onClick = {
                            swipedTabId = null
                            onNew()
                        },
                    )
                }
                TabMenuRow(
                    title = stringResource(R.string.chat_closed_tabs),
                    textColor = colors.textSecondary,
                    leading = {
                        Icon(
                            LodyIcons.Sessions,
                            null,
                            tint = colors.textSecondary,
                            modifier = Modifier.size(LodyIconSize.md),
                        )
                    },
                    trailing = {
                        Icon(
                            LodyIcons.Forward,
                            null,
                            tint = colors.textSecondary,
                            modifier = Modifier.size(LodyIconSize.sm),
                        )
                    },
                    onClick = {
                        swipedTabId = null
                        history = true
                    },
                )
            }
        }
    }
}

@Composable
private fun TabMenuRow(
    title: String,
    textColor: Color,
    leading: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = LodySize.listRow)
            .padding(horizontal = LodySpacing.lg),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Box(
            modifier = Modifier.size(LodyIconSize.md),
            contentAlignment = Alignment.Center,
        ) {
            leading()
        }
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = LodyTheme.typography.body,
            color = textColor,
        )
        if (trailing != null) {
            Box(
                modifier = Modifier.size(LodyIconSize.sm),
                contentAlignment = Alignment.Center,
            ) {
                trailing()
            }
        }
    }
}

@Composable
private fun SwipeTabRow(
    tab: CatalogSession,
    current: Boolean,
    busy: String?,
    isOpen: Boolean,
    onOpenChange: (Boolean) -> Unit,
    onSelect: () -> Unit,
    onClose: () -> Unit,
) {
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val close = stringResource(R.string.chat_close_tab)
    val labelStyle = LodyTheme.typography.label
    val colors = LodyTheme.colors
    val textMeasurer = rememberTextMeasurer()
    var rowWidthPx by remember { mutableIntStateOf(0) }

    val closeLabelWidthPx = remember(textMeasurer, close, labelStyle, density) {
        textMeasurer.measure(close, style = labelStyle, maxLines = 1, softWrap = false).size.width
    }
    val pillHorizontalPadPx = with(density) { LodySpacing.md.roundToPx() }
    val pillIconPx = with(density) { LodyIconSize.sm.roundToPx() }
    val pillIconGapPx = with(density) { LodySpacing.xs.roundToPx() }
    val marginEndPx = with(density) { LodySpacing.sm.roundToPx() }
    val gapBeforeRowPx = with(density) { LodySpacing.sm.roundToPx() }
    val minPillPx = with(density) { SwipeCloseMinWidth.roundToPx() }
    val maxPillPx = with(density) { SwipeCloseMaxWidth.roundToPx() }
    val minContentPx = with(density) { SwipeCloseMinRowContent.roundToPx() }

    val pillWidthPx = swipeClosePillWidthPx(
        labelWidthPx = closeLabelWidthPx,
        horizontalPaddingPx = pillHorizontalPadPx,
        iconWidthPx = pillIconPx,
        iconGapPx = pillIconGapPx,
        minPillPx = minPillPx,
        maxPillPx = maxPillPx,
        rowWidthPx = rowWidthPx,
        marginEndPx = marginEndPx,
        minContentPx = minContentPx,
    )
    val pillWidthDp = with(density) { pillWidthPx.toDp() }
    val revealWidthPx = (pillWidthPx + marginEndPx + gapBeforeRowPx).toFloat()

    var reveal by remember { mutableStateOf(false) }
    var drag by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }

    LaunchedEffect(isOpen) {
        if (!isOpen && !dragging && reveal) reveal = false
    }
    LaunchedEffect(busy) {
        if (busy != null) {
            reveal = false
            drag = 0f
            dragging = false
            onOpenChange(false)
        }
    }

    val target = when {
        dragging -> drag
        reveal && busy == null -> -revealWidthPx
        else -> 0f
    }
    val offset by animateFloatAsState(
        targetValue = target,
        animationSpec = if (dragging) snap() else LodySpring.spatial(),
        label = "tabSwipe",
    )
    val offsetPx = offset.roundToInt()
    val revealedPx = swipeRevealWidthPx(offsetPx)
    val actionVisible = isSwipeActionVisible(offsetPx)

    Box(
        Modifier
            .fillMaxWidth()
            .onSizeChanged { rowWidthPx = it.width }
            .clipToBounds(),
    ) {
        if (revealedPx > 0) {
            val visiblePillPx = (revealedPx - marginEndPx - gapBeforeRowPx).coerceIn(0, pillWidthPx)
            val pillProgress = (visiblePillPx.toFloat() / pillWidthPx.coerceAtLeast(1)).coerceIn(0f, 1f)
            val visiblePillDp = with(density) { visiblePillPx.toDp() }
            Box(Modifier.matchParentSize()) {
                if (visiblePillPx > 0) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(top = LodySpacing.xs, bottom = LodySpacing.xs, end = LodySpacing.sm)
                            .width(visiblePillDp)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .background(colors.dangerSolid)
                            .clickable(
                                enabled = actionVisible && reveal && busy == null,
                                role = Role.Button,
                                onClick = {
                                    reveal = false
                                    onOpenChange(false)
                                    onClose()
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (actionVisible) {
                            Row(
                                modifier = Modifier
                                    .requiredWidth(pillWidthDp)
                                    .padding(horizontal = LodySpacing.md)
                                    .graphicsLayer {
                                        alpha = ((pillProgress - 0.1f) / 0.45f).coerceIn(0f, 1f)
                                    },
                                horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = LodyIcons.Close,
                                    contentDescription = null,
                                    tint = colors.textOnDanger,
                                    modifier = Modifier.size(LodyIconSize.sm),
                                )
                                Text(
                                    text = close,
                                    color = colors.textOnDanger,
                                    style = labelStyle,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
        val swipeModifier = Modifier
            .offset { IntOffset(if (rtl) -offsetPx else offsetPx, 0) }
            .pointerInput(revealWidthPx, busy, rtl) {
                if (busy == null) {
                    try {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                drag = if (reveal) -revealWidthPx else 0f
                                dragging = true
                                onOpenChange(true)
                            },
                            onDragEnd = {
                                val nextReveal = drag < -revealWidthPx * 0.45f
                                reveal = nextReveal
                                dragging = false
                                onOpenChange(nextReveal)
                            },
                            onDragCancel = {
                                dragging = false
                                if (!reveal) onOpenChange(false)
                            },
                            onHorizontalDrag = { change, amount ->
                                change.consume()
                                val signed = if (rtl) -amount else amount
                                drag = (drag + signed).coerceIn(-revealWidthPx, 0f)
                            },
                        )
                    } finally {
                        if (dragging) {
                            dragging = false
                        }
                    }
                }
            }
            .semantics {
                if (current) selected = true
                customActions = listOf(
                    CustomAccessibilityAction(close) {
                        if (busy == null) {
                            onClose()
                            true
                        } else {
                            false
                        }
                    },
                )
            }
        TabMenuRow(
            title = tab.title.ifBlank { stringResource(R.string.chat_new_tab_title) },
            textColor = colors.textPrimary,
            enabled = busy == null,
            modifier = swipeModifier,
            leading = {
                DirectoryTabs.attention(listOf(tab))?.let { app.lody.android.home.AttentionGlyph(it) }
            },
            trailing = when {
                busy == tab.id -> ({ CircularProgressIndicator(Modifier.size(LodyIconSize.sm), strokeWidth = 2.dp) })
                current -> ({
                    Icon(
                        LodyIcons.Check,
                        stringResource(R.string.chat_current_tab),
                        tint = colors.accentFg,
                        modifier = Modifier.size(LodyIconSize.sm),
                    )
                })
                else -> null
            },
            onClick = {
                if (reveal) {
                    reveal = false
                    onOpenChange(false)
                } else {
                    onSelect()
                }
            },
        )
    }
}
