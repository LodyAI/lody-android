package app.lody.android.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.*
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Settings › AI Usage (mirrors iOS `AIUsageController` / `AIUsageSections`): workspace-aggregate
 * tokens, estimated cost, interactive timeline bar chart with Tokens/Cost metric toggle, and token
 * mix breakdown across Day / Week / Month / All time.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AIUsageScreen(
    service: UsageService?,
    scope: RuntimeScope?,
    onBack: () -> Unit,
) {
    val state = remember(service, scope) {
        if (service != null && scope != null) AIUsageState(service, scope) else null
    }
    val colors = LodyTheme.colors
    val tasks = rememberCoroutineScope()
    val locale = LocalLocale.current.platformLocale
    var pulling by remember { mutableStateOf(false) }

    LaunchedEffect(state) { state?.refresh() }

    Scaffold(
        containerColor = colors.bgBase,
        topBar = {
            Column(Modifier.fillMaxWidth().statusBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = LodySpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(LodyIcons.Back, stringResource(R.string.settings_agent_back))
                    }
                    Text(
                        stringResource(R.string.settings_usage),
                        Modifier.weight(1f),
                        style = LodyTheme.typography.headline,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (state != null) {
                    RangeSegmentedBar(
                        selected = state.range,
                        onSelect = { next -> tasks.launch { state.selectRange(next) } },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.sm),
                    )
                }
            }
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = pulling,
            onRefresh = {
                tasks.launch {
                    pulling = true
                    try { state?.refresh() } finally { pulling = false }
                }
            },
            modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()),
        ) {
            val snapshot = state?.current
            val unavailable = stringResource(R.string.ai_usage_unavailable)
            val noticeRes = when {
                state == null || state.failed -> R.string.usage_load_failed
                snapshot?.errors?.isNotEmpty() == true -> R.string.usage_partial_short
                else -> null
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = LodyLayout.screenPaddingX,
                    end = LodyLayout.screenPaddingX,
                    top = LodySpacing.sm,
                    bottom = padding.calculateBottomPadding() + LodySpacing.xxl,
                ),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
            ) {
                if (state?.loading == true && snapshot == null && !pulling) {
                    item(key = "loading") {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }

                if (noticeRes != null) {
                    val onRetry: (() -> Unit)? = state?.let { currentState ->
                        {
                            tasks.launch { currentState.refresh() }
                        }
                    }
                    item(key = "notice") {
                        UsageNoticeBanner(
                            text = stringResource(noticeRes),
                            onRetry = onRetry,
                        )
                    }
                }

                if (state == null || snapshot == null) return@LazyColumn

                val aggregate = snapshot.aggregate
                item(key = "overview") {
                    UsageStatsCard(
                        aggregate = aggregate,
                        locale = locale,
                        unavailable = unavailable,
                    )
                }

                val bars = snapshot.timeline?.let { AIUsageModel.buildBars(it, locale) }
                if (bars != null) {
                    item(key = "timeline-${snapshot.range.wire}") {
                        UsageBarsCard(
                            bars = bars,
                            locale = locale,
                        )
                    }
                }

                val breakdown = aggregate?.breakdown
                if (breakdown != null) {
                    item(key = "mix") {
                        UsageMixCard(
                            items = AIUsageModel.buildMix(breakdown),
                            unavailable = unavailable,
                        )
                    }
                }

                item(key = "footer") {
                    val updated = AIUsageFormat.utc(snapshot.retrievedAt.toDouble(), "HH:mm", locale)
                    Text(
                        stringResource(R.string.usage_footer, updated),
                        style = LodyTheme.typography.footnote,
                        color = colors.textTertiary,
                        modifier = Modifier.padding(horizontal = LodySpacing.xs),
                    )
                }
            }
        }
    }
}

@Composable
private fun RangeSegmentedBar(
    selected: UsageRange,
    onSelect: (UsageRange) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val shape = RoundedCornerShape(LodyRadius.md)
    Row(
        modifier
            .clip(shape)
            .background(colors.fillSecondary)
            .padding(LodySpacing.xxs),
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
    ) {
        UsageRange.entries.forEach { range ->
            val active = range == selected
            val label = stringResource(rangeLabelRes(range))
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 34.dp)
                    .clip(RoundedCornerShape(LodyRadius.sm))
                    .then(
                        if (active) {
                            Modifier
                                .background(colors.bgRaised)
                                .border(LodyStroke.default, colors.borderSubtle, RoundedCornerShape(LodyRadius.sm))
                        } else {
                            Modifier
                        }
                    )
                    .clickable(role = Role.Tab) { onSelect(range) }
                    .semantics { this.selected = active },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = LodyTheme.typography.label,
                    color = if (active) colors.textPrimary else colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun UsageNoticeBanner(text: String, onRetry: (() -> Unit)?) {
    val colors = LodyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(LodyRadius.lg))
            .background(colors.bgRaised)
            .border(LodyStroke.default, colors.borderSubtle, RoundedCornerShape(LodyRadius.lg))
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Icon(LodyIcons.Alert, null, Modifier.size(LodyIconSize.md), tint = colors.textSecondary)
        Text(text, Modifier.weight(1f), style = LodyTheme.typography.footnote, color = colors.textSecondary)
        if (onRetry != null) {
            TextButton(onClick = onRetry) {
                Text(stringResource(R.string.chat_retry))
            }
        }
    }
}

@Composable
private fun UsageStatsCard(
    aggregate: UsageTotals?,
    locale: Locale,
    unavailable: String,
) {
    val colors = LodyTheme.colors
    val tokensLabel = stringResource(R.string.ai_usage_tokens)
    val costLabel = stringResource(R.string.usage_cost_short)
    val tokensCompact = AIUsageFormat.compactNumber(aggregate?.tokens, locale)
    val tokensFull = AIUsageFormat.fullNumber(aggregate?.tokens, unavailable)
    val costCompact = AIUsageFormat.compactCost(aggregate?.costUSD)
    val costFull = AIUsageFormat.fullCost(aggregate?.costUSD, unavailable)

    UsageCard {
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatColumn(
                label = tokensLabel,
                value = tokensCompact,
                accessibility = "$tokensLabel: $tokensFull",
                modifier = Modifier.weight(1f),
            )
            VerticalDivider(
                modifier = Modifier.fillMaxHeight().padding(horizontal = LodySpacing.lg),
                color = colors.borderSubtle,
            )
            StatColumn(
                label = costLabel,
                value = costCompact,
                accessibility = "$costLabel: $costFull",
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun StatColumn(
    label: String,
    value: String,
    accessibility: String,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    Column(
        modifier.semantics(mergeDescendants = true) { contentDescription = accessibility },
        verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        Text(
            label,
            style = LodyTheme.typography.footnote,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            value,
            style = LodyTheme.typography.title.copy(fontFeatureSettings = "tnum"),
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun UsageBarsCard(
    bars: UsageBarsModel,
    locale: Locale,
) {
    val colors = LodyTheme.colors
    var selectedId by remember(bars) { mutableStateOf<String?>(null) }
    var metricIndex by remember(bars) { mutableIntStateOf(0) }
    val showCost = metricIndex == 1 && bars.hasCostMetric

    val chartTitle = stringResource(if (showCost) R.string.usage_cost_chart_title else R.string.usage_chart_title)
    val selectedItem = bars.items.firstOrNull { it.id == selectedId }
    val headline = if (selectedItem != null) {
        stringResource(
            R.string.usage_bucket_detail,
            AIUsageFormat.compactCost(selectedItem.costUSD),
            selectedItem.timeLabel,
            AIUsageFormat.compactNumber(selectedItem.tokens, locale),
        )
    } else if (showCost && bars.costPeak != null) {
        stringResource(
            R.string.usage_peak,
            bars.costPeak.timeLabel,
            AIUsageFormat.compactCost(bars.costPeak.costUSD),
        )
    } else {
        stringResource(
            R.string.usage_peak,
            bars.tokenPeak.timeLabel,
            AIUsageFormat.compactNumber(bars.tokenPeak.tokens, locale),
        )
    }

    val values = remember(bars, showCost) {
        bars.items.map { if (showCost) (it.costUSD ?: 0.0) else it.tokens }
    }
    val maxValue = remember(values) { values.maxOrNull()?.takeIf { it > 0.0 } ?: 1.0 }

    UsageCard {
        Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
            Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs)) {
                Text(chartTitle, style = LodyTheme.typography.footnote, color = colors.textSecondary)
                Text(
                    headline,
                    style = LodyTheme.typography.headline.copy(fontFeatureSettings = "tnum"),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                Modifier.fillMaxWidth().height(170.dp),
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                val barColor = colors.accentDefault
                val highlightColor = colors.accentSubtle
                val gridColor = colors.borderSubtle
                val selectedIndex = bars.items.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 }

                Canvas(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .pointerInput(bars.items) {
                            detectTapGestures { offset ->
                                if (bars.items.isEmpty() || size.width <= 0) return@detectTapGestures
                                val idx = ((offset.x / size.width) * bars.items.size)
                                    .toInt()
                                    .coerceIn(0, bars.items.lastIndex)
                                val tapped = bars.items[idx].id
                                selectedId = if (selectedId == tapped) null else tapped
                            }
                        }
                        .pointerInput(bars.items) {
                            detectHorizontalDragGestures { change, _ ->
                                if (bars.items.isEmpty() || size.width <= 0) return@detectHorizontalDragGestures
                                val idx = ((change.position.x / size.width) * bars.items.size)
                                    .toInt()
                                    .coerceIn(0, bars.items.lastIndex)
                                selectedId = bars.items[idx].id
                            }
                        },
                ) {
                    val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                    val topPad = 6.dp.toPx()
                    val plotHeight = (size.height - topPad).coerceAtLeast(1f)
                    for (step in 0..2) {
                        val y = topPad + plotHeight * (step / 2f)
                        drawLine(
                            color = gridColor,
                            start = Offset(0f, y),
                            end = Offset(size.width, y),
                            strokeWidth = 1f,
                            pathEffect = dash,
                        )
                    }
                    val count = bars.items.size
                    if (count == 0) return@Canvas
                    val slotWidth = size.width / count.toFloat()
                    val gap = (slotWidth * 0.22f).coerceIn(1.dp.toPx(), 4.dp.toPx())
                    val barWidth = (slotWidth - gap).coerceAtLeast(2.dp.toPx())
                    val corner = CornerRadius(3.dp.toPx(), 3.dp.toPx())

                    if (selectedIndex != null) {
                        val left = selectedIndex * slotWidth
                        drawRoundRect(
                            color = highlightColor,
                            topLeft = Offset(left, 0f),
                            size = Size(slotWidth, size.height),
                            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                        )
                    }

                    bars.items.forEachIndexed { index, _ ->
                        val fraction = (values[index] / maxValue).toFloat().coerceIn(0f, 1f)
                        if (fraction <= 0f) return@forEachIndexed
                        val barHeight = (plotHeight * fraction).coerceAtLeast(2.dp.toPx())
                        val left = index * slotWidth + (slotWidth - barWidth) / 2f
                        val top = size.height - barHeight
                        val alpha = if (selectedIndex == null || selectedIndex == index) 1f else 0.4f
                        drawRoundRect(
                            color = barColor.copy(alpha = alpha),
                            topLeft = Offset(left, top),
                            size = Size(barWidth, barHeight),
                            cornerRadius = corner,
                        )
                    }
                }

                Column(
                    Modifier.fillMaxHeight().widthIn(min = 38.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.End,
                ) {
                    Text(
                        AIUsageFormat.axisValue(maxValue, showCost, locale),
                        style = LodyTheme.typography.micro.copy(fontFeatureSettings = "tnum"),
                        color = colors.textTertiary,
                        maxLines = 1,
                    )
                    Text(
                        AIUsageFormat.axisValue(maxValue / 2.0, showCost, locale),
                        style = LodyTheme.typography.micro.copy(fontFeatureSettings = "tnum"),
                        color = colors.textTertiary,
                        maxLines = 1,
                    )
                    Text(
                        AIUsageFormat.axisValue(0.0, showCost, locale),
                        style = LodyTheme.typography.micro.copy(fontFeatureSettings = "tnum"),
                        color = colors.textTertiary,
                        maxLines = 1,
                    )
                }
            }

            val axisTicks = remember(bars) { bars.items.mapNotNull { it.axisLabel } }
            if (axisTicks.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().padding(end = 46.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    axisTicks.forEach { label ->
                        Text(
                            label,
                            style = LodyTheme.typography.micro.copy(fontFeatureSettings = "tnum"),
                            color = colors.textTertiary,
                            maxLines = 1,
                        )
                    }
                }
            }

            if (bars.hasCostMetric) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    MetricToggle(
                        selected = metricIndex,
                        onSelect = { metricIndex = it },
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricToggle(selected: Int, onSelect: (Int) -> Unit) {
    val colors = LodyTheme.colors
    val labels = listOf(stringResource(R.string.ai_usage_tokens), stringResource(R.string.usage_cost_metric))
    Row(
        Modifier
            .widthIn(max = 220.dp)
            .clip(RoundedCornerShape(LodyRadius.md))
            .background(colors.fillSecondary)
            .padding(LodySpacing.xxs),
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
    ) {
        labels.forEachIndexed { index, label ->
            val active = index == selected
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 30.dp)
                    .clip(RoundedCornerShape(LodyRadius.sm))
                    .then(
                        if (active) {
                            Modifier
                                .background(colors.bgRaised)
                                .border(LodyStroke.default, colors.borderSubtle, RoundedCornerShape(LodyRadius.sm))
                        } else {
                            Modifier
                        }
                    )
                    .clickable(role = Role.Tab) { onSelect(index) }
                    .semantics { this.selected = active }
                    .padding(horizontal = LodySpacing.md),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = LodyTheme.typography.caption,
                    color = if (active) colors.textPrimary else colors.textSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun UsageMixCard(
    items: List<UsageMixItem>,
    unavailable: String,
) {
    val colors = LodyTheme.colors
    val palette = listOf(
        colors.labelBlueFg,
        colors.labelOrangeFg,
        colors.labelIndigoFg,
        colors.labelTealFg,
        colors.labelPurpleFg,
    )

    Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
        Text(
            stringResource(R.string.usage_mix),
            style = LodyTheme.typography.footnote,
            color = colors.textSecondary,
            modifier = Modifier.padding(horizontal = LodySpacing.xs),
        )
        UsageCard {
            Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
                val positive = items.mapIndexedNotNull { idx, item ->
                    if (item.fraction > 0f) palette[idx % palette.size] to item.fraction else null
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(12.dp)
                        .clip(RoundedCornerShape(LodyRadius.xs))
                        .background(colors.fillTertiary),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    positive.forEach { (color, fraction) ->
                        Box(
                            Modifier
                                .weight(fraction.coerceAtLeast(0.01f))
                                .fillMaxHeight()
                                .background(color),
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.xs)) {
                    items.forEachIndexed { index, item ->
                        val label = stringResource(breakdownLabelRes(item.field))
                        val formattedValue = if (item.value == null) AIUsageFormat.MISSING
                        else AIUsageFormat.fullNumber(item.value, unavailable)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 32.dp)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = if (item.value == null) {
                                        "$label: $unavailable"
                                    } else {
                                        "$label: $formattedValue, ${item.percent}"
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                        ) {
                            Box(
                                Modifier
                                    .size(10.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(palette[index % palette.size]),
                            )
                            Text(
                                label,
                                Modifier.weight(1f),
                                style = LodyTheme.typography.subhead,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                formattedValue,
                                style = LodyTheme.typography.subhead.copy(fontFeatureSettings = "tnum"),
                                color = colors.textPrimary,
                                maxLines = 1,
                            )
                            Text(
                                item.percent,
                                Modifier.widthIn(min = 44.dp),
                                style = LodyTheme.typography.subhead.copy(fontFeatureSettings = "tnum"),
                                color = colors.textSecondary,
                                textAlign = TextAlign.End,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UsageCard(content: @Composable () -> Unit) {
    val colors = LodyTheme.colors
    val shape = RoundedCornerShape(LodyRadius.lg)
    Box(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.bgRaised)
            .border(LodyStroke.default, colors.borderSubtle, shape)
            .padding(LodySpacing.lg),
    ) {
        content()
    }
}

private fun rangeLabelRes(range: UsageRange): Int = when (range) {
    UsageRange.Day -> R.string.usage_range_day
    UsageRange.Week -> R.string.usage_range_week
    UsageRange.Month -> R.string.usage_range_month
    UsageRange.Total -> R.string.usage_range_total
}

private fun breakdownLabelRes(field: UsageBreakdownField): Int = when (field) {
    UsageBreakdownField.Input -> R.string.usage_mix_input
    UsageBreakdownField.Output -> R.string.usage_mix_output
    UsageBreakdownField.CacheRead -> R.string.usage_mix_cache_read
    UsageBreakdownField.CacheWrite -> R.string.usage_mix_cache_write
    UsageBreakdownField.Reasoning -> R.string.usage_mix_reasoning
}
