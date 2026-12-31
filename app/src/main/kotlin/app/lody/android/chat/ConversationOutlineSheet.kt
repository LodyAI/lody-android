package app.lody.android.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.LodyElevations
import app.lody.android.designsystem.LodyFormDivider
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyMenuIcons
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodyRoundGlassButton
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyFloatingSurface

/**
 * Adaptive full-round conversation directory: docks into the right-hand Inspector column on
 * unfolded foldables / tablets (`Wide` / `Book` via `LodyDetailPanel`), and presents as a
 * `ModalBottomSheet` on `Compact` screens while sharing the same `bgGrouped` / `bgRaised`
 * inset card list and `LazyColumn` scroll positioning.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConversationOutlineSheet(
    entries: List<ConversationOutlineEntry>,
    activeIndex: Int,
    historyHasMore: Boolean,
    historyLoading: Boolean,
    onLoadEarlier: () -> Unit,
    onSelect: (ConversationOutlineEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LodyTheme.colors
    val page = colors.bgGrouped
    app.lody.android.home.LodyDetailPanel(
        onDismiss = onDismiss,
        providesOwnCloseButton = true,
        sheetContent = {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = onDismiss,
                sheetState = sheetState,
                containerColor = page,
            ) {
                OutlineDirectoryBody(
                    entries = entries,
                    activeIndex = activeIndex,
                    historyHasMore = historyHasMore,
                    historyLoading = historyLoading,
                    onLoadEarlier = onLoadEarlier,
                    onSelect = onSelect,
                    onDismiss = onDismiss,
                    inInspector = false,
                    pageColor = page,
                )
            }
        },
        inspectorContent = {
            OutlineDirectoryBody(
                entries = entries,
                activeIndex = activeIndex,
                historyHasMore = historyHasMore,
                historyLoading = historyLoading,
                onLoadEarlier = onLoadEarlier,
                onSelect = onSelect,
                onDismiss = onDismiss,
                inInspector = true,
                pageColor = colors.bgBase,
            )
        },
    )
}

@Composable
private fun OutlineDirectoryBody(
    entries: List<ConversationOutlineEntry>,
    activeIndex: Int,
    historyHasMore: Boolean,
    historyLoading: Boolean,
    onLoadEarlier: () -> Unit,
    onSelect: (ConversationOutlineEntry) -> Unit,
    onDismiss: () -> Unit,
    inInspector: Boolean,
    pageColor: androidx.compose.ui.graphics.Color,
) {
    val colors = LodyTheme.colors
    val typography = LodyTheme.typography
    val hasEarlierRow = historyHasMore || historyLoading
    val headerItemsCount = (if (hasEarlierRow) 1 else 0) + 1
    val initialIndex = if (activeIndex > 1) {
        (headerItemsCount + activeIndex - 1).coerceAtMost(headerItemsCount + entries.lastIndex)
    } else {
        0
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)

    CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides pageColor) {
        Column(
            modifier = (if (inInspector) Modifier.fillMaxSize().background(pageColor).padding(top = LodySpacing.sm) else Modifier.fillMaxWidth()),
        ) {
            Box(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.sm)) {
                Text(
                    text = stringResource(R.string.chat_outline_title),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = LodySize.controlLg + LodySpacing.sm),
                    style = typography.headline,
                    color = colors.textPrimary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                LodyRoundGlassButton(
                    icon = LodyIcons.Close,
                    contentDescription = stringResource(R.string.message_close),
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.CenterEnd),
                    fillAlpha = LodyOpacity.glassControlFill,
                )
            }
            Spacer(Modifier.height(LodySpacing.md))

            LazyColumn(
                state = listState,
                modifier = if (inInspector) {
                    Modifier.fillMaxWidth().weight(1f)
                } else {
                    Modifier.fillMaxWidth().navigationBarsPadding()
                },
                contentPadding = PaddingValues(
                    start = LodyLayout.screenPaddingX,
                    end = LodyLayout.screenPaddingX,
                    bottom = LodySpacing.xxl,
                ),
            ) {
                val cardFill = if (inInspector) colors.bgSunken else colors.bgRaised
                if (hasEarlierRow) {
                    item(key = "outline-load-earlier") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = LodySpacing.md)
                                .clip(RoundedCornerShape(LodyRadius.lg))
                                .background(cardFill)
                                .heightIn(min = LodySize.controlLg)
                                .clickable(enabled = !historyLoading, role = Role.Button, onClick = onLoadEarlier)
                                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                        ) {
                            if (historyLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(LodyIconSize.md),
                                    strokeWidth = 2.dp,
                                    color = colors.accentDefault,
                                )
                            } else {
                                Icon(
                                    LodyIcons.History,
                                    contentDescription = null,
                                    tint = colors.accentDefault,
                                    modifier = Modifier.size(LodyIconSize.md),
                                )
                            }
                            Text(
                                text = stringResource(
                                    if (historyLoading) R.string.chat_outline_loading_earlier else R.string.chat_load_earlier,
                                ),
                                style = typography.body.copy(fontWeight = FontWeight.Medium),
                                color = if (historyLoading) colors.textSecondary else colors.accentDefault,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                item(key = "outline-rounds-header") {
                    val headerText = if (hasEarlierRow) {
                        pluralStringResource(R.plurals.chat_outline_loaded_only_footer, entries.size, entries.size)
                    } else {
                        pluralStringResource(R.plurals.chat_outline_rounds_header, entries.size, entries.size)
                    }
                    Text(
                        text = headerText,
                        style = typography.footnote,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(start = LodySpacing.lg, bottom = LodySpacing.xs),
                    )
                }

                itemsIndexed(entries, key = { _, entry -> entry.key }) { index, entry ->
                    val isCurrent = index == activeIndex
                    val isFirst = index == 0
                    val isLast = index == entries.lastIndex
                    val rowShape = RoundedCornerShape(
                        topStart = if (isFirst) LodyRadius.lg else 0.dp,
                        topEnd = if (isFirst) LodyRadius.lg else 0.dp,
                        bottomStart = if (isLast) LodyRadius.lg else 0.dp,
                        bottomEnd = if (isLast) LodyRadius.lg else 0.dp,
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(rowShape)
                            .background(cardFill),
                    ) {
                        if (!isFirst) LodyFormDivider()
                        OutlineRoundRow(
                            entry = entry,
                            isCurrent = isCurrent,
                            onClick = { onSelect(entry) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OutlineRoundRow(
    entry: ConversationOutlineEntry,
    isCurrent: Boolean,
    onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    val typography = LodyTheme.typography
    val title = roundDisplayTitle(entry)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlLg)
            .semantics { this.selected = isCurrent }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Box(
            modifier = Modifier
                .padding(top = 1.dp)
                .widthIn(min = 28.dp)
                .clip(RoundedCornerShape(LodyRadius.sm))
                .background(if (isCurrent) colors.accentSubtle else colors.bgSunken)
                .padding(horizontal = LodySpacing.xs + 2.dp, vertical = LodySpacing.xxs),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "${entry.roundNumber}",
                style = typography.caption.copy(
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (isCurrent) colors.accentDefault else colors.textTertiary,
                maxLines = 1,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
        ) {
            if (entry.startsWithAgent) {
                Text(
                    text = stringResource(R.string.chat_outline_agent_tag),
                    style = typography.caption.copy(fontWeight = FontWeight.Medium),
                    color = colors.accentDefault,
                    maxLines = 1,
                )
            }
            Text(
                text = title,
                style = typography.body.copy(
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.preview.isNotEmpty()) {
                Text(
                    text = entry.preview,
                    style = typography.footnote,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (isCurrent) {
            Icon(
                LodyMenuIcons.Checkmark,
                contentDescription = stringResource(R.string.chat_outline_current_round),
                tint = colors.accentDefault,
                modifier = Modifier.padding(top = 2.dp).size(LodyIconSize.sm),
            )
        }
    }
}

/** Floating Liquid Glass preview card shown beside the scrubbed tick. */
@Composable
internal fun OutlinePreviewCard(
    entry: ConversationOutlineEntry,
    totalRounds: Int,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val typography = LodyTheme.typography
    val title = roundDisplayTitle(entry)
    val preview = entry.preview.ifEmpty {
        stringResource(
            if (entry.startsWithAgent) R.string.chat_outline_started_by_agent
            else R.string.chat_outline_no_reply_yet,
        )
    }

    Column(
        modifier = modifier
            .lodyFloatingSurface(
                shape = RoundedCornerShape(LodyRadius.xl),
                elevation = LodyElevations.md,
                surfaceAlpha = LodyOpacity.floatingSurfaceExpanded,
                fillAlpha = LodyOpacity.floatingSurfaceExpanded,
            )
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            Text(
                text = stringResource(R.string.chat_outline_badge_fraction, entry.roundNumber, totalRounds),
                style = typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = colors.accentDefault,
                maxLines = 1,
            )
            if (entry.startsWithAgent) {
                Text(
                    text = stringResource(R.string.chat_outline_agent_tag),
                    style = typography.caption,
                    color = colors.textTertiary,
                    maxLines = 1,
                )
            }
        }
        Text(
            text = title,
            style = typography.subhead.copy(fontWeight = FontWeight.Medium),
            color = colors.textPrimary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = preview,
            style = typography.footnote,
            color = colors.textSecondary,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun roundDisplayTitle(entry: ConversationOutlineEntry): String =
    entry.title.ifEmpty {
        if (entry.startsWithAgent) stringResource(R.string.chat_outline_started_by_agent)
        else stringResource(R.string.chat_outline_untitled_round, entry.roundNumber)
    }
