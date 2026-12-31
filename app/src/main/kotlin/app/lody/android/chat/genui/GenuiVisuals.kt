package app.lody.android.chat.genui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lody.android.designsystem.LodyColors
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
internal fun genuiVisualInkColor(tone: GenuiVisualTone): Color {
    val colors = LodyTheme.colors
    return when (tone) {
        GenuiVisualTone.Neutral -> colors.textPrimary
        GenuiVisualTone.Success -> colors.successDefault
        GenuiVisualTone.Warning -> colors.warningDefault
        GenuiVisualTone.Danger -> colors.dangerDefault
        GenuiVisualTone.Accent -> colors.accentFg
    }
}

@Composable
internal fun genuiSeriesFillColor(tone: GenuiSeriesTone): Color {
    val colors = LodyTheme.colors
    val isDark = colors.bgBase.luminance() < 0.5f
    return when (tone) {
        GenuiSeriesTone.Neutral -> colors.textSecondary
        GenuiSeriesTone.Slate -> if (isDark) Color(0xFF8B9DB3) else Color(0xFF708299)
        GenuiSeriesTone.Teal -> if (isDark) Color(0xFF38C6B0) else Color(0xFF2A9D8B)
        GenuiSeriesTone.Success -> colors.successDefault
        GenuiSeriesTone.Warning -> colors.warningDefault
        GenuiSeriesTone.Danger -> colors.dangerDefault
        GenuiSeriesTone.Accent -> colors.accentDefault
    }
}

internal fun genuiToneSurfaceColors(
    colors: LodyColors,
    variant: String,
    tone: GenuiVisualTone,
): Pair<Color, Color?> {
    val accent = when (tone) {
        GenuiVisualTone.Neutral -> null
        GenuiVisualTone.Success -> colors.successDefault
        GenuiVisualTone.Warning -> colors.warningDefault
        GenuiVisualTone.Danger -> colors.dangerDefault
        GenuiVisualTone.Accent -> colors.accentDefault
    }
    return when (variant) {
        "plain" -> Color.Transparent to null
        "outlined" -> {
            val border = accent?.copy(alpha = 0.55f) ?: colors.borderDefault
            colors.bgRaised to border
        }
        "tinted" -> {
            if (accent == null) {
                colors.fillTertiary to colors.borderDefault
            } else {
                val bg = accent.copy(alpha = 0.09f).compositeOver(colors.bgRaised)
                bg to accent.copy(alpha = 0.45f)
            }
        }
        else -> colors.textPrimary.copy(alpha = 0.045f) to null
    }
}

@Composable
internal fun GenuiProgressView(
    props: Map<String, GenuiValue>,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val maxVal = max(1.0, props.genuiNumber("max", 100.0))
    val current = props.genuiOptionalNumber("value")?.coerceIn(0.0, maxVal)
    val label = props.genuiOptionalString("label").orEmpty()
    val showValue = props.genuiBool("showValue", false)
    val tone = GenuiBadgeTone.parse(props.genuiOptionalString("tone") ?: "running")
    val barColor = when (tone) {
        GenuiBadgeTone.Neutral -> colors.textSecondary
        GenuiBadgeTone.Success -> colors.successDefault
        GenuiBadgeTone.Warning -> colors.warningDefault
        GenuiBadgeTone.Danger -> colors.dangerDefault
        GenuiBadgeTone.Running -> colors.accentDefault
    }
    val pct = current?.let { (it / maxVal).toFloat().coerceIn(0f, 1f) } ?: 0.35f

    Column(
        modifier = modifier.fillMaxWidth().widthIn(min = 80.dp),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        if (label.isNotEmpty() || (showValue && current != null)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (label.isNotEmpty()) {
                    Text(
                        text = label,
                        style = type.footnote,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                if (showValue && current != null) {
                    Text(
                        text = "${((current / maxVal) * 100.0).roundToInt()}%",
                        style = type.footnote.copy(fontFeatureSettings = "tnum"),
                        color = colors.textSecondary,
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape)
                .background(colors.fillSecondary),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(pct)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(barColor),
            )
        }
    }
}

@Composable
internal fun GenuiAlertView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val tone = GenuiVisualTone.parse(node.props.genuiOptionalString("tone"), GenuiVisualTone.Neutral)
    val title = node.props.genuiOptionalString("title").orEmpty()
    val (bg, border) = genuiToneSurfaceColors(colors, "tinted", tone)
    val shape = RoundedCornerShape(LodyRadius.md)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .then(if (border != null) Modifier.border(1.dp, border, shape) else Modifier)
            .padding(LodySpacing.md),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        if (title.isNotEmpty()) {
            Text(
                text = title,
                style = type.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = genuiVisualInkColor(tone),
            )
        }
        for (child in node.children) {
            GenuiNodeView(child, onInvoke)
        }
    }
}

@Composable
internal fun GenuiTabsView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    data class TabPanel(val value: String, val label: String, val children: List<GenuiRenderedNode>)
    val panels = node.children.mapNotNull { child ->
        if (child !is GenuiRenderedNode.Element || child.tag != "Tabs:Panel") return@mapNotNull null
        val v = child.props.genuiOptionalString("value").orEmpty()
        val l = child.props.genuiOptionalString("label") ?: v
        if (v.isEmpty() && l.isEmpty()) return@mapNotNull null
        TabPanel(value = v.ifEmpty { l }, label = l.ifEmpty { v }, children = child.children)
    }
    if (panels.isEmpty()) return
    val controlled = node.props.genuiOptionalString("value")?.takeIf { it.isNotEmpty() }
    val defaultValue = node.props.genuiOptionalString("defaultValue")?.takeIf { it.isNotEmpty() } ?: panels.first().value
    var localValue by remember(defaultValue) { mutableStateOf(defaultValue) }
    val active = controlled ?: localValue
    val onValueChange = node.props.genuiFunction("onChange") ?: node.props.genuiFunction("onValueChange")
    val stretch = node.props.genuiBool("stretch", false)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        val tabBarModifier = if (stretch) Modifier.fillMaxWidth() else Modifier.horizontalScroll(rememberScrollState())
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(LodyRadius.md))
                .background(colors.fillTertiary)
                .padding(3.dp)
                .then(tabBarModifier),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            for (panel in panels) {
                val selected = panel.value == active
                val pillShape = RoundedCornerShape(LodyRadius.sm)
                Box(
                    modifier = Modifier
                        .then(if (stretch) Modifier.weight(1f) else Modifier)
                        .clip(pillShape)
                        .background(if (selected) colors.bgRaised else Color.Transparent)
                        .clickable(role = Role.Tab) {
                            if (controlled == null) localValue = panel.value
                            onValueChange?.let { onInvoke(it, listOf(panel.value)) }
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = panel.label,
                        style = type.footnote.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                        color = if (selected) colors.textPrimary else colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        val activePanel = panels.firstOrNull { it.value == active } ?: panels.first()
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            for (child in activePanel.children) {
                GenuiNodeView(child, onInvoke)
            }
        }
    }
}

@Composable
internal fun GenuiStatView(
    props: Map<String, GenuiValue>,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val tone = GenuiVisualTone.parse(props.genuiOptionalString("tone"), GenuiVisualTone.Neutral)
    val label = props.genuiOptionalString("label").orEmpty()
    val valueText = when (val v = props["value"]) {
        is GenuiValue.Text -> v.value
        is GenuiValue.Number -> GenuiNumberFormat.format(v.value)
        else -> ""
    }
    val caption = props.genuiOptionalString("caption") ?: props.genuiOptionalString("delta").orEmpty()
    val progress = props.genuiOptionalNumber("progress")
    val maxVal = max(1.0, props.genuiNumber("max", 100.0))
    val progressTone = props.genuiOptionalString("progressTone") ?: when (tone) {
        GenuiVisualTone.Neutral, GenuiVisualTone.Accent -> "running"
        GenuiVisualTone.Success -> "success"
        GenuiVisualTone.Warning -> "warning"
        GenuiVisualTone.Danger -> "danger"
    }

    GenuiCardFrame(modifier = modifier) {
        if (label.isNotEmpty()) {
            Text(
                text = label,
                style = type.footnote.copy(fontWeight = FontWeight.Medium),
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (valueText.isNotEmpty()) {
            Text(
                text = valueText,
                style = type.title.copy(
                    fontSize = 24.sp,
                    lineHeight = 28.sp,
                    fontWeight = FontWeight.Bold,
                    fontFeatureSettings = "tnum",
                ),
                color = genuiVisualInkColor(tone),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                autoSize = TextAutoSize.StepBased(
                    minFontSize = 15.sp,
                    maxFontSize = 24.sp,
                    stepSize = 1.sp,
                ),
            )
        }
        if (progress != null) {
            GenuiProgressView(
                props = mapOf(
                    "value" to GenuiValue.Number(progress),
                    "max" to GenuiValue.Number(maxVal),
                    "tone" to GenuiValue.Text(progressTone),
                ),
            )
        }
        if (caption.isNotEmpty()) {
            Text(text = caption, style = type.footnote, color = colors.textSecondary)
        }
    }
}

@Composable
internal fun GenuiBarChartView(
    props: Map<String, GenuiValue>,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    data class SeriesDef(val key: String?, val label: String, val tone: GenuiSeriesTone)
    data class BarVal(val value: Double, val tone: GenuiSeriesTone)
    data class BarItem(val label: String, val subtitle: String?, val values: List<BarVal>)

    val seriesList = props.genuiArray("series").orEmpty().mapIndexedNotNull { idx, entry ->
        val fallbackTone = GenuiSeriesTone.Defaults[idx % GenuiSeriesTone.Defaults.size]
        when (entry) {
            is GenuiValue.Text -> entry.value.takeIf { it.isNotEmpty() }?.let { SeriesDef(null, it, fallbackTone) }
            is GenuiValue.Obj -> {
                val lbl = entry.fields.genuiOptionalString("label") ?: entry.fields.genuiOptionalString("key") ?: return@mapIndexedNotNull null
                SeriesDef(
                    key = entry.fields.genuiOptionalString("key"),
                    label = lbl,
                    tone = GenuiSeriesTone.parse(entry.fields.genuiOptionalString("tone"), fallbackTone),
                )
            }
            else -> null
        }
    }

    val items = props.genuiArray("items").orEmpty().mapNotNull { entry ->
        if (entry !is GenuiValue.Obj) return@mapNotNull null
        val fields = entry.fields
        val label = fields.genuiOptionalString("label")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val subtitle = fields.genuiOptionalString("subtitle")?.takeIf { it.isNotEmpty() }
        val vals = ArrayList<BarVal>()
        when (val rawVals = fields["values"]) {
            is GenuiValue.Array -> rawVals.items.forEachIndexed { idx, raw ->
                val v = max(0.0, (raw as? GenuiValue.Number)?.value?.takeIf { it.isFinite() } ?: 0.0)
                val tone = seriesList.getOrNull(idx)?.tone ?: GenuiSeriesTone.Defaults[idx % GenuiSeriesTone.Defaults.size]
                vals.add(BarVal(v, tone))
            }
            is GenuiValue.Obj -> {
                if (seriesList.isNotEmpty()) {
                    seriesList.forEachIndexed { idx, s ->
                        val raw = if (s.key != null) rawVals.fields[s.key] else rawVals.fields[s.label]
                        val v = max(0.0, (raw as? GenuiValue.Number)?.value?.takeIf { it.isFinite() } ?: 0.0)
                        vals.add(BarVal(v, s.tone))
                    }
                } else {
                    rawVals.fields.values.forEachIndexed { idx, raw ->
                        val v = max(0.0, (raw as? GenuiValue.Number)?.value?.takeIf { it.isFinite() } ?: 0.0)
                        vals.add(BarVal(v, GenuiSeriesTone.Defaults[idx % GenuiSeriesTone.Defaults.size]))
                    }
                }
            }
            else -> {
                fields.genuiOptionalNumber("value")?.let { v ->
                    val tone = GenuiSeriesTone.parse(
                        fields.genuiOptionalString("tone"),
                        seriesList.firstOrNull()?.tone ?: GenuiSeriesTone.Slate,
                    )
                    vals.add(BarVal(max(0.0, v), tone))
                }
            }
        }
        BarItem(label, subtitle, vals)
    }

    val observedMax = items.maxOfOrNull { item -> item.values.maxOfOrNull { it.value } ?: 0.0 } ?: 0.0
    val explicitMax = props.genuiOptionalNumber("max")?.takeIf { it > 0.0 } ?: 100.0
    val scaleMax = max(max(explicitMax, observedMax), 1.0)
    val unit = props.genuiOptionalString("unit").orEmpty()
    val showValues = props.genuiBool("showValues", default = unit.isNotEmpty())

    GenuiCardFrame(
        title = props.genuiOptionalString("title"),
        subtitle = props.genuiOptionalString("subtitle"),
        caption = props.genuiOptionalString("caption"),
        modifier = modifier,
    ) {
        if (seriesList.isNotEmpty()) {
            GenuiFlexRow(gap = 12.dp, wrap = true) {
                for (s in seriesList) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(genuiSeriesFillColor(s.tone)))
                        Text(text = s.label, style = type.footnote, color = colors.textSecondary)
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (item in items) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.label,
                            style = type.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        val trailing = when {
                            showValues && item.values.size == 1 -> "${GenuiNumberFormat.format(item.values[0].value)}$unit"
                            item.subtitle != null -> item.subtitle
                            else -> null
                        }
                        if (trailing != null) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = trailing,
                                style = type.footnote.copy(fontFeatureSettings = "tnum"),
                                color = colors.textSecondary,
                            )
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        for (bar in item.values) {
                            val pct = (bar.value / scaleMax).toFloat().coerceIn(0f, 1f)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(7.dp)
                                        .clip(CircleShape)
                                        .background(colors.fillSecondary),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(max(pct, if (bar.value > 0.0) 0.02f else 0f))
                                            .fillMaxHeight()
                                            .clip(CircleShape)
                                            .background(genuiSeriesFillColor(bar.tone)),
                                    )
                                }
                                if (showValues && item.values.size > 1) {
                                    Text(
                                        text = "${GenuiNumberFormat.format(bar.value)}$unit",
                                        style = type.footnote.copy(fontFeatureSettings = "tnum"),
                                        color = colors.textSecondary,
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

@Composable
internal fun GenuiTimelineView(
    props: Map<String, GenuiValue>,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val cols = props.genuiArray("columns").orEmpty().mapNotNull {
        when (it) {
            is GenuiValue.Text -> it.value.takeIf { s -> s.isNotEmpty() }
            is GenuiValue.Number -> GenuiNumberFormat.format(it.value)
            else -> null
        }
    }
    val colCount = max(1, cols.size)

    fun resolveIndex(raw: GenuiValue?): Int {
        val maxIdx = max(0, colCount - 1)
        return when (raw) {
            is GenuiValue.Number -> if (raw.value.isFinite()) raw.value.roundToInt().coerceIn(0, maxIdx) else 0
            is GenuiValue.Text -> {
                val trimmed = raw.value.trim()
                val exact = cols.indexOf(trimmed)
                if (exact >= 0) exact
                else {
                    val ci = cols.indexOfFirst { it.trim().equals(trimmed, ignoreCase = true) }
                    if (ci >= 0) ci else trimmed.toDoubleOrNull()?.roundToInt()?.coerceIn(0, maxIdx) ?: 0
                }
            }
            else -> 0
        }
    }

    data class TimelineRow(
        val label: String,
        val subtitle: String?,
        val start: Int,
        val end: Int,
        val tone: GenuiSeriesTone,
        val badge: String?,
    )

    val rows = props.genuiArray("rows").orEmpty().mapNotNull { entry ->
        if (entry !is GenuiValue.Obj) return@mapNotNull null
        val f = entry.fields
        val label = f.genuiOptionalString("label")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val s = resolveIndex(f["start"])
        val e = resolveIndex(f["end"])
        TimelineRow(
            label = label,
            subtitle = f.genuiOptionalString("subtitle")?.takeIf { it.isNotEmpty() },
            start = min(s, e),
            end = max(s, e),
            tone = GenuiSeriesTone.parse(f.genuiOptionalString("tone"), GenuiSeriesTone.Slate),
            badge = f.genuiOptionalString("badge")?.takeIf { it.isNotEmpty() },
        )
    }

    val trackWidthDp = max(200, colCount * 48).dp
    val labelWidthDp = 112.dp
    val minBarFraction = (0.45f / colCount).coerceIn(0.06f, 0.22f)

    GenuiCardFrame(
        title = props.genuiOptionalString("title"),
        subtitle = props.genuiOptionalString("subtitle"),
        caption = props.genuiOptionalString("caption"),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (cols.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.width(labelWidthDp + 12.dp))
                    Row(modifier = Modifier.width(trackWidthDp)) {
                        for (col in cols) {
                            Text(
                                text = col,
                                style = type.micro.copy(fontFeatureSettings = "tnum"),
                                color = colors.textSecondary,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
            for (row in rows) {
                val startFrac = ((row.start + 0.5f) / colCount).coerceIn(0f, 1f)
                val endFrac = ((row.end + 0.5f) / colCount).coerceIn(startFrac, 1f)
                val barFrac = max(minBarFraction, endFrac - startFrac).coerceAtMost(max(0f, 1f - startFrac))
                val barColor = genuiSeriesFillColor(row.tone)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.width(labelWidthDp)) {
                        Text(
                            text = row.label,
                            style = type.footnote.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (row.subtitle != null) {
                            Text(
                                text = row.subtitle,
                                style = type.micro,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .width(trackWidthDp)
                            .height(26.dp),
                    ) {
                        Canvas(Modifier.matchParentSize()) {
                            for (idx in 0 until colCount) {
                                val x = size.width * ((idx + 0.5f) / colCount)
                                drawLine(
                                    color = colors.borderSubtle,
                                    start = Offset(x, 0f),
                                    end = Offset(x, size.height),
                                    strokeWidth = 1.dp.toPx(),
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .offset(x = trackWidthDp * startFrac)
                                .width(trackWidthDp * barFrac)
                                .height(22.dp)
                                .align(Alignment.CenterStart)
                                .clip(RoundedCornerShape(LodyRadius.xs))
                                .background(barColor)
                                .padding(horizontal = 6.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (row.badge != null) {
                                Text(
                                    text = row.badge,
                                    style = type.micro.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.textOnAccent,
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
}

@Composable
internal fun GenuiFlowView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val gap = max(0.0, node.props.genuiNumber("gap", 8.0)).dp
    GenuiCardFrame(
        title = node.props.genuiOptionalString("title"),
        subtitle = node.props.genuiOptionalString("subtitle"),
        caption = node.props.genuiOptionalString("caption"),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            for (child in node.children) {
                GenuiNodeView(child, onInvoke)
            }
        }
    }
}

@Composable
internal fun GenuiFlowNodeView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val items = node.props.genuiArray("items").orEmpty().mapNotNull {
        when (it) {
            is GenuiValue.Text -> it.value.takeIf { s -> s.isNotEmpty() }
            is GenuiValue.Number -> GenuiNumberFormat.format(it.value)
            else -> null
        }
    }
    val rawVariant = node.props.genuiOptionalString("variant")
    val variant = when (rawVariant) {
        "plain", "subtle", "outlined", "tinted" -> rawVariant
        else -> if (items.isNotEmpty()) "outlined" else "subtle"
    }
    val tone = GenuiVisualTone.parse(node.props.genuiOptionalString("tone"), GenuiVisualTone.Neutral)
    val align = when (node.props.genuiOptionalString("align")) {
        "start" -> "start"
        "center" -> "center"
        else -> if (items.isNotEmpty()) "start" else "center"
    }
    val (bg, border) = genuiToneSurfaceColors(colors, variant, tone)
    val shape = RoundedCornerShape(LodyRadius.md)
    val titleColor = if (tone != GenuiVisualTone.Neutral && (variant == "outlined" || variant == "plain")) {
        genuiVisualInkColor(tone)
    } else {
        colors.textPrimary
    }
    val title = node.props.genuiOptionalString("title").orEmpty()
    val subtitle = node.props.genuiOptionalString("subtitle").orEmpty()
    val note = node.props.genuiOptionalString("note").orEmpty()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .then(if (border != null) Modifier.border(1.dp, border, shape) else Modifier)
            .padding(horizontal = 14.dp, vertical = if (variant == "plain") 6.dp else 10.dp),
        horizontalAlignment = if (align == "center") Alignment.CenterHorizontally else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val textAlign = if (align == "center") TextAlign.Center else TextAlign.Start
        if (title.isNotEmpty()) {
            Text(text = title, style = type.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = titleColor, textAlign = textAlign)
        }
        if (subtitle.isNotEmpty()) {
            Text(text = subtitle, style = type.footnote, color = colors.textSecondary, textAlign = textAlign)
        }
        if (note.isNotEmpty()) {
            Text(text = note, style = type.micro, color = colors.textTertiary, textAlign = textAlign)
        }
        if (items.isNotEmpty()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 4.dp)
                    .height(1.dp)
                    .background(colors.borderSubtle),
            )
            for (item in items) {
                Text(text = item, style = type.footnote, color = colors.textPrimary)
            }
        }
        for (child in node.children) {
            GenuiNodeView(child, onInvoke)
        }
    }
}

@Composable
internal fun GenuiFlowArrowView(
    props: Map<String, GenuiValue>,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val tone = GenuiVisualTone.parse(props.genuiOptionalString("tone"), GenuiVisualTone.Neutral)
    val ink = if (tone == GenuiVisualTone.Neutral) colors.textTertiary else genuiVisualInkColor(tone)
    val isLine = props.genuiOptionalString("variant") == "line"
    val label = props.genuiOptionalString("label").orEmpty()

    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = if (isLine) 0.dp else 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Canvas(modifier = Modifier.size(width = 16.dp, height = 18.dp)) {
            val cx = size.width / 2f
            val sw = 1.5.dp.toPx()
            drawLine(
                color = ink,
                start = Offset(cx, 1.dp.toPx()),
                end = Offset(cx, size.height - 3.dp.toPx()),
                strokeWidth = sw,
                cap = StrokeCap.Round,
            )
            if (!isLine) {
                val tipY = size.height - 2.dp.toPx()
                val arm = 3.5.dp.toPx()
                drawLine(ink, Offset(cx - arm, tipY - arm), Offset(cx, tipY), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(ink, Offset(cx + arm, tipY - arm), Offset(cx, tipY), strokeWidth = sw, cap = StrokeCap.Round)
            }
        }
        if (label.isNotEmpty()) {
            Text(text = label, style = type.micro, color = colors.textSecondary, textAlign = TextAlign.Center)
        }
    }
}

@Composable
internal fun GenuiFlowSplitView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val branches = node.children
    if (branches.isEmpty()) return
    val cols = node.props.genuiOptionalNumber("cols")?.roundToInt()?.coerceIn(1, 4) ?: branches.size.coerceIn(1, 4)
    val gap = max(0.0, node.props.genuiNumber("gap", 10.0)).dp
    val labels = node.props.genuiArray("labels").orEmpty().map { (it as? GenuiValue.Text)?.value.orEmpty() }
    val showConnector = (node.props.genuiBool("connector", false) || labels.any { it.isNotEmpty() }) && cols >= 2

    Column(modifier = modifier.fillMaxWidth()) {
        if (showConnector) {
            Canvas(modifier = Modifier.fillMaxWidth().height(20.dp)) {
                val stroke = 1.5.dp.toPx()
                val colW = size.width / cols
                val firstX = colW * 0.5f
                val lastX = size.width - colW * 0.5f
                val midY = size.height * 0.45f
                drawLine(colors.borderStrong, Offset(size.width / 2f, 0f), Offset(size.width / 2f, midY), stroke)
                drawLine(colors.borderStrong, Offset(firstX, midY), Offset(lastX, midY), stroke)
                for (i in 0 until cols) {
                    val x = colW * (i + 0.5f)
                    drawLine(colors.borderStrong, Offset(x, midY), Offset(x, size.height), stroke)
                }
            }
            if (labels.any { it.isNotEmpty() }) {
                Row(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    for (i in 0 until cols) {
                        Text(
                            text = labels.getOrElse(i) { "" },
                            style = type.micro,
                            color = colors.textSecondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
        GenuiGridLayout(cols = cols, gap = gap) {
            for (branch in branches) {
                GenuiNodeView(branch, onInvoke)
            }
        }
    }
}
