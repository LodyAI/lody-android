package app.lody.android.chat.genui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.ParentDataModifier
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.lody.android.R
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.lody.android.designsystem.LodyDropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyMonoFontFamily
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.LodyInlinePillStyles
import app.lody.android.designsystem.drawInlineTextPills
import app.lody.android.designsystem.withInlinePill
import app.lody.android.designsystem.lodyTactilePress
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Callback wired by [app.lody.android.chat.ChatScreen] so `lody.sendPrompt` sends a normal turn. */
internal val LocalGenuiSendPrompt = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** Optional callback notified whenever the user interacts with a GenUI control. */
internal val LocalGenuiInteraction = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Optional bridge override for tests; defaults to [GenuiBridge.get]. */
internal val LocalGenuiBridge = staticCompositionLocalOf<GenuiBridge?> { null }

internal typealias GenuiInvokeHandler = (GenuiValue.FunctionRef, List<Any?>) -> Unit

/**
 * Renders one ```genui block as a live interactive surface inside the transcript.
 *
 * Reads the cached surface snapshot synchronously when available so LazyColumn recycling never
 * flashes empty; otherwise mounts via [GenuiBridge] on `Dispatchers.Default`. When a settled
 * fence cannot compile or produces an empty view (`fatal == true`), falls back to [fallback]
 * (the ordinary fenced code card).
 */
@Composable
internal fun GenuiBlock(
    surfaceId: String,
    source: String,
    streaming: Boolean,
    modifier: Modifier = Modifier,
    fallback: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val bridge = LocalGenuiBridge.current ?: remember(context) { GenuiBridge.get(context) }
    val hostActions by rememberUpdatedState(LocalGenuiHostActions.current)
    val sendPrompt by rememberUpdatedState(LocalGenuiSendPrompt.current)
    val onInteraction by rememberUpdatedState(LocalGenuiInteraction.current)
    val scope = rememberCoroutineScope()

    var mounted by remember(surfaceId) {
        mutableStateOf(bridge.cached(surfaceId, source, streaming) ?: bridge.cachedAny(surfaceId))
    }
    var mountFailed by remember(surfaceId, source, streaming) { mutableStateOf(false) }

    LaunchedEffect(bridge, surfaceId, source, streaming) {
        val cachedExact = bridge.cached(surfaceId, source, streaming)
        if (cachedExact != null) {
            mounted = cachedExact
            mountFailed = false
            return@LaunchedEffect
        }
        val result = bridge.mount(surfaceId, source, streaming)
        if (result == null) {
            mountFailed = true
        } else {
            mounted = result
            mountFailed = false
        }
    }

    val current = mounted
    val latestGeneration by rememberUpdatedState(current?.generation ?: 0)
    val intervalDelays = if (streaming) emptyList() else current?.intervals.orEmpty()
    LaunchedEffect(bridge, surfaceId, source, streaming, intervalDelays) {
        if (streaming || intervalDelays.none { it != null }) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            intervalDelays.forEachIndexed { index, delayMs ->
                if (delayMs != null) {
                    launch {
                        while (isActive) {
                            delay(delayMs.toLong())
                            val tick = bridge.tickInterval(
                                surfaceId = surfaceId,
                                source = source,
                                streaming = false,
                                generation = latestGeneration,
                                index = index,
                            )
                            tick.tree?.let { nextTree ->
                                if (mounted == null || nextTree.generation >= (mounted?.generation ?: 0)) {
                                    mounted = nextTree
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (mountFailed || (current != null && current.fatal && !streaming)) {
        if (fallback != null) {
            fallback()
        } else {
            GenuiErrorView(diagnostics = current?.diagnostics.orEmpty(), modifier = modifier)
        }
        return
    }
    if (current == null || current.nodes.isEmpty()) {
        if (!streaming) {
            if (fallback != null) {
                fallback()
            } else {
                GenuiErrorView(diagnostics = current?.diagnostics.orEmpty(), modifier = modifier)
            }
        }
        return
    }

    val invokeHandler: GenuiInvokeHandler = remember(bridge, surfaceId, source, streaming) {
        { ref, args ->
            onInteraction?.invoke()
            scope.launch {
                val res = bridge.invokeAndMount(surfaceId, source, streaming, ref, args)
                res.tree?.let { nextTree -> mounted = nextTree }
                dispatchGenuiHostEffects(
                    effects = res.effects,
                    host = hostActions,
                    fallbackSendPrompt = sendPrompt,
                    fallbackCopyText = { text -> copyTextToClipboard(context, text) },
                )
            }
        }
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
        GenuiSurfaceContent(
            nodes = current.nodes,
            onInvoke = invokeHandler,
        )
        if (fallback == null && current.diagnostics.isNotEmpty()) {
            GenuiErrorView(diagnostics = current.diagnostics.take(3))
        }
    }
}

/** Structured error card matching desktop PR #5344 (`GenuiErrorView`) for broken surfaces without fallback. */
@Composable
internal fun GenuiErrorView(
    diagnostics: List<GenuiDiagnostic>,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val shape = RoundedCornerShape(LodyRadius.md)
    val wellBg = colors.dangerDefault.copy(alpha = 0.06f).compositeOver(colors.bgSunken)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(wellBg)
            .border(1.dp, colors.dangerDefault.copy(alpha = 0.22f), shape)
            .padding(LodySpacing.md)
            .testTag("genui-error-card"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = LodyIcons.Alert,
                contentDescription = null,
                tint = colors.dangerDefault,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = stringResource(R.string.genui_error),
                style = type.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = colors.dangerDefault,
            )
        }
        if (diagnostics.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                for (diag in diagnostics) {
                    Text(
                        text = "${diag.phase}: ${diag.message}",
                        style = type.footnote.copy(fontFamily = LodyMonoFontFamily),
                        color = colors.textSecondary,
                    )
                }
            }
        }
    }
}

/** Pure Compose renderer over an already-evaluated [GenuiRenderedNode] tree (used live and in tests). */
@Composable
internal fun GenuiSurfaceContent(
    nodes: List<GenuiRenderedNode>,
    onInvoke: GenuiInvokeHandler = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    // Interactive surfaces may sit inside QuotableSelection (`SelectionContainer`); disabling
    // selection inside the surface prevents gesture stealing and SelectionContainer crashes.
    DisableSelection {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .testTag("genui-surface"),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            for (node in nodes) {
                GenuiNodeView(node, onInvoke)
            }
        }
    }
}

@Composable
internal fun GenuiNodeView(
    node: GenuiRenderedNode,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    when (node) {
        is GenuiRenderedNode.Text -> {
            if (node.text.isNotBlank()) {
                Text(
                    text = node.text,
                    style = LodyTheme.typography.bodySmall,
                    color = LodyTheme.colors.textPrimary,
                    modifier = modifier,
                )
            }
        }
        is GenuiRenderedNode.Element -> {
            val layoutModifier = modifier.genuiLayoutData(node)
            when (node.tag) {
                "Card" -> GenuiCardView(node, onInvoke, layoutModifier)
                "Grid" -> GenuiGridView(node, onInvoke, layoutModifier)
                "Box" -> GenuiBoxView(node, onInvoke, layoutModifier)
                "Row" -> GenuiRowView(node, onInvoke, layoutModifier)
                "Column" -> GenuiColumnView(node, onInvoke, layoutModifier)
                "Divider" -> HorizontalDivider(
                    modifier = layoutModifier.fillMaxWidth(),
                    thickness = 1.dp,
                    color = LodyTheme.colors.borderSubtle,
                )
                "Spacer" -> GenuiSpacerView(node.props, layoutModifier)
                "Text", "Span" -> GenuiTextView(node, layoutModifier)
                "List" -> GenuiListView(node, onInvoke, layoutModifier)
                "List:Item" -> Column(modifier = layoutModifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (child in node.children) GenuiNodeView(child, onInvoke)
                }
                "Code" -> GenuiCodeView(node, layoutModifier)
                "CodeBlock" -> GenuiCodeBlockView(node, layoutModifier)
                "Diff" -> GenuiDiffView(node.props, layoutModifier)
                "Link" -> GenuiLinkView(node, layoutModifier)
                "Heading" -> GenuiHeadingView(node, layoutModifier)
                "Badge" -> GenuiBadgeView(node, onInvoke, layoutModifier)
                "Icon" -> GenuiIconView(node.props, layoutModifier)
                "Progress" -> GenuiProgressView(node.props, layoutModifier)
                "Alert" -> GenuiAlertView(node, onInvoke, layoutModifier)
                "Tabs" -> GenuiTabsView(node, onInvoke, layoutModifier)
                "Tabs:Panel" -> Column(modifier = layoutModifier, verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                    for (child in node.children) GenuiNodeView(child, onInvoke)
                }
                "Accordion" -> GenuiAccordionView(node, onInvoke, layoutModifier)
                "Accordion:Item" -> Column(modifier = layoutModifier, verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                    for (child in node.children) GenuiNodeView(child, onInvoke)
                }
                "Table" -> GenuiTableView(node, onInvoke, layoutModifier)
                "Table:Row", "Table:Cell" -> Row(modifier = layoutModifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (child in node.children) GenuiNodeView(child, onInvoke)
                }
                "Stat" -> GenuiStatView(node.props, layoutModifier)
                "Chart" -> GenuiChartView(node.props, onInvoke, layoutModifier)
                "BarChart" -> GenuiBarChartView(node.props, layoutModifier)
                "Timeline" -> GenuiTimelineView(node.props, layoutModifier)
                "Flow" -> GenuiFlowView(node, onInvoke, layoutModifier)
                "Flow:Node" -> GenuiFlowNodeView(node, onInvoke, layoutModifier)
                "Flow:Arrow" -> GenuiFlowArrowView(node.props, layoutModifier)
                "Flow:Split" -> GenuiFlowSplitView(node, onInvoke, layoutModifier)
                "Button" -> GenuiButtonView(node, onInvoke, layoutModifier)
                "Input" -> GenuiInputView(node.props, onInvoke, layoutModifier)
                "NumberField" -> GenuiNumberFieldView(node.props, onInvoke, layoutModifier)
                "Textarea" -> GenuiTextareaView(node.props, onInvoke, layoutModifier)
                "Checkbox" -> GenuiCheckboxView(node, onInvoke, layoutModifier)
                "Switch" -> GenuiSwitchView(node, onInvoke, layoutModifier)
                "Select" -> GenuiSelectView(node.props, onInvoke, layoutModifier)
                "SegmentedControl" -> GenuiSegmentedControlView(node.props, onInvoke, layoutModifier)
                "RadioGroup" -> GenuiRadioGroupView(node, onInvoke, layoutModifier)
                "Radio" -> GenuiStandaloneRadioView(node, layoutModifier)
                "Slider" -> GenuiSliderView(node.props, onInvoke, layoutModifier)
                "Mock" -> GenuiMockView(node, layoutModifier)
                "svg" -> GenuiSvgView(node, onInvoke, layoutModifier)
                else -> GenuiUnknownView(node, onInvoke, layoutModifier)
            }
        }
    }
}

// MARK: - Layout parent data & custom Flex Row / Grid

internal data class GenuiLayoutMeta(
    val flex: Float? = null,
    val span: Int? = null,
    val isSpacer: Boolean = false,
    val spacerMinDp: Float = 0f,
    val canShrink: Boolean = false,
    val prefersShrinkBeforeWrap: Boolean = false,
    val minWidthDp: Float = 0f,
)

private class GenuiLayoutModifier(private val meta: GenuiLayoutMeta) : ParentDataModifier {
    override fun Density.modifyParentData(parentData: Any?): Any = meta
}

private fun Modifier.genuiLayoutData(node: GenuiRenderedNode.Element): Modifier {
    val props = node.props
    val explicitFlex = props.genuiOptionalNumber("flex")?.takeIf { it > 0.0 }?.toFloat()
    val span = props.genuiOptionalNumber("span")?.roundToInt()?.takeIf { it > 1 }
    val meta = when (node.tag) {
        "Spacer" -> GenuiLayoutMeta(
            flex = explicitFlex ?: 1f,
            span = span,
            isSpacer = true,
            spacerMinDp = max(0.0, props.genuiNumber("size", 0.0)).toFloat(),
            canShrink = true,
        )
        "Slider" -> GenuiLayoutMeta(
            flex = explicitFlex ?: 1f,
            span = span,
            canShrink = true,
            prefersShrinkBeforeWrap = true,
            minWidthDp = 120f,
        )
        "Input" -> GenuiLayoutMeta(
            flex = explicitFlex ?: 1f,
            span = span,
            canShrink = true,
            prefersShrinkBeforeWrap = true,
            minWidthDp = 110f,
        )
        "Select" -> GenuiLayoutMeta(
            flex = explicitFlex,
            span = span,
            canShrink = true,
            // Select prefers wrapping intact onto a fresh line instead of squeezing its label.
            prefersShrinkBeforeWrap = false,
            minWidthDp = 96f,
        )
        "Text", "Heading", "Code" -> GenuiLayoutMeta(
            flex = explicitFlex,
            span = span,
            canShrink = true,
            prefersShrinkBeforeWrap = true,
            minWidthDp = 44f,
        )
        "svg" -> {
            val hasExplicitW = props["width"] != null && props.genuiString("width").let { it.isNotEmpty() && !it.endsWith('%') }
            GenuiLayoutMeta(
                flex = explicitFlex ?: if (hasExplicitW) null else 1f,
                span = span,
                canShrink = true,
                prefersShrinkBeforeWrap = true,
                minWidthDp = if (hasExplicitW) 16f else 80f,
            )
        }
        "Mock" -> {
            val hasExplicitW = (props.genuiOptionalNumber("w") ?: 0.0) > 0.0
            GenuiLayoutMeta(
                flex = explicitFlex ?: if (hasExplicitW) null else 1f,
                span = span,
                canShrink = true,
                prefersShrinkBeforeWrap = true,
                minWidthDp = 80f,
            )
        }
        "Card", "Box", "Column", "Grid", "Progress", "Alert", "Tabs", "Accordion", "Table", "List", "CodeBlock", "Diff", "Stat", "Chart", "BarChart", "Timeline", "Flow", "Textarea", "RadioGroup" -> GenuiLayoutMeta(
            flex = explicitFlex,
            span = span,
            canShrink = true,
            prefersShrinkBeforeWrap = true,
            minWidthDp = 80f,
        )
        "Row" -> GenuiLayoutMeta(
            flex = explicitFlex,
            span = span,
            canShrink = true,
            // Nested Rows (e.g. `<Row><Switch /><Text>Label</Text></Row>`) wrap cleanly before shrinking.
            prefersShrinkBeforeWrap = false,
            minWidthDp = 48f,
        )
        else -> GenuiLayoutMeta(
            flex = explicitFlex,
            span = span,
            canShrink = false,
            prefersShrinkBeforeWrap = false,
        )
    }
    return this.then(GenuiLayoutModifier(meta))
}

private fun IntrinsicMeasurable.genuiMeta(): GenuiLayoutMeta =
    (parentData as? GenuiLayoutMeta) ?: GenuiLayoutMeta()

/**
 * Wrapping flex row mirroring Web CSS Flexbox (`flex-wrap: wrap` by default) and our fixed iOS
 * `GenuiRowView`: keeps `Select`, `Button`, `Switch`, `Checkbox`, and nested `Row` groups intact
 * when wrapping to the next line, while distributing `flex` and `Spacer` space on each line.
 */
@Composable
internal fun GenuiFlexRow(
    gap: Dp = 8.dp,
    align: String = "center",
    justify: String = "start",
    wrap: Boolean = true,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val policy = remember(gap, align, justify, wrap) {
        GenuiFlexRowMeasurePolicy(gap, align, justify, wrap)
    }
    Layout(content = content, modifier = modifier, measurePolicy = policy)
}

private class GenuiFlexRowMeasurePolicy(
    private val gap: Dp,
    private val align: String,
    private val justify: String,
    private val wrap: Boolean,
) : MeasurePolicy {
    private data class ItemSpec(
        val index: Int,
        val measurable: Measurable,
        val meta: GenuiLayoutMeta,
        val naturalWidth: Int,
        val minWidth: Int,
        val isFlex: Boolean,
    )

    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        if (measurables.isEmpty()) return layout(constraints.minWidth, constraints.minHeight) {}
        val gapPx = gap.roundToPx().coerceAtLeast(0)
        val bounded = constraints.hasBoundedWidth
        val maxWidth = if (bounded) constraints.maxWidth.coerceAtLeast(0) else Int.MAX_VALUE
        val childMaxHeight = constraints.maxHeight

        val items = measurables.mapIndexed { idx, measurable ->
            val meta = measurable.genuiMeta()
            val minPx = meta.minWidthDp.dp.roundToPx()
            val spacerMinPx = meta.spacerMinDp.dp.roundToPx()
            val isFlex = meta.isSpacer || (meta.flex != null && meta.flex > 0f)
            val natural = when {
                meta.isSpacer -> spacerMinPx
                isFlex -> minPx
                else -> runCatching { measurable.maxIntrinsicWidth(Int.MAX_VALUE) }
                    .getOrElse { if (bounded) maxWidth else 0 }
                    .coerceAtLeast(0)
                    .let { if (bounded) min(it, maxWidth) else it }
            }
            ItemSpec(
                index = idx,
                measurable = measurable,
                meta = meta,
                naturalWidth = natural,
                minWidth = if (meta.isSpacer) spacerMinPx else min(minPx, natural),
                isFlex = isFlex,
            )
        }

        // Partition into wrapped lines.
        val lines = ArrayList<MutableList<ItemSpec>>()
        var currentLine = ArrayList<ItemSpec>()
        var lineUsed = 0

        for (idx in items.indices) {
            val item = items[idx]
            if (!wrap || !bounded || currentLine.isEmpty()) {
                if (currentLine.isNotEmpty()) lineUsed += gapPx
                currentLine.add(item)
                lineUsed += item.naturalWidth
                continue
            }
            // If an elastic `<Spacer />` separates a trailing group (e.g. `Label + Select`) that
            // cannot fit together on the current line, break cleanly at the Spacer so the label
            // stays attached to its control on the next line.
            if (item.meta.isSpacer && item.minWidth == 0 && idx + 1 < items.size) {
                var trailingW = 0
                var k = idx + 1
                while (k < items.size && !items[k].meta.isSpacer) {
                    if (k > idx + 1) trailingW += gapPx
                    trailingW += items[k].naturalWidth
                    k++
                }
                if (trailingW > 0 && lineUsed + gapPx + trailingW > maxWidth) {
                    lines.add(currentLine)
                    currentLine = ArrayList()
                    lineUsed = 0
                    continue
                }
            }
            val needed = lineUsed + gapPx + item.naturalWidth
            if (needed <= maxWidth) {
                currentLine.add(item)
                lineUsed = needed
                continue
            }
            // Only shrinkable text/inputs/containers shrink in place before wrapping.
            val remaining = maxWidth - lineUsed - gapPx
            if (!item.meta.isSpacer && item.meta.prefersShrinkBeforeWrap && remaining >= item.minWidth && remaining > 0) {
                currentLine.add(item)
                lineUsed = maxWidth
                continue
            }
            // Start a new line; drop redundant trailing/leading zero-min Spacers on wrap.
            lines.add(currentLine)
            currentLine = ArrayList()
            lineUsed = 0
            if (item.meta.isSpacer && item.minWidth == 0) continue
            currentLine.add(item)
            lineUsed = item.naturalWidth
        }
        if (currentLine.isNotEmpty()) lines.add(currentLine)

        data class PlacedLine(
            val items: List<ItemSpec>,
            val placeables: List<Placeable>,
            val width: Int,
            val height: Int,
        )

        val placedLines = ArrayList<PlacedLine>(lines.size)
        for (line in lines) {
            val totalGap = gapPx * max(0, line.size - 1)
            val available = if (bounded) max(0, maxWidth - totalGap) else Int.MAX_VALUE
            val allocated = IntArray(line.size) { line[it].naturalWidth }
            val fixedSum = line.indices.sumOf { if (line[it].isFlex) 0 else allocated[it] }
            val flexWeightSum = line.sumOf { if (it.isFlex) (it.meta.flex ?: 1f).toDouble() else 0.0 }.toFloat()

            if (bounded) {
                val baseTotal = allocated.sum()
                if (baseTotal > available) {
                    var overflow = baseTotal - available
                    // First shrink items that allow shrinking down toward their minWidth.
                    val shrinkable = line.indices.filter { line[it].meta.canShrink && allocated[it] > line[it].minWidth }
                    val slack = shrinkable.sumOf { allocated[it] - line[it].minWidth }
                    if (slack > 0) {
                        val take = min(overflow, slack)
                        for (i in shrinkable) {
                            val itemSlack = allocated[i] - line[i].minWidth
                            val cut = (take.toLong() * itemSlack / slack).toInt()
                            allocated[i] = max(line[i].minWidth, allocated[i] - cut)
                        }
                        overflow = max(0, allocated.sum() - available)
                    }
                    // If still wider (e.g. wrap = false or oversized item), clamp proportionally.
                    if (overflow > 0 && allocated.sum() > 0) {
                        val sum = allocated.sum()
                        for (i in allocated.indices) {
                            allocated[i] = max(0, (allocated[i].toLong() * available / sum).toInt())
                        }
                    }
                } else if (flexWeightSum > 0f && available > fixedSum) {
                    // Distribute free width across flex items and Spacers.
                    val flexPool = max(0, available - fixedSum)
                    var remainingPool = flexPool
                    var remainingWeight = flexWeightSum
                    for (i in line.indices) {
                        if (!line[i].isFlex) continue
                        val w = line[i].meta.flex ?: 1f
                        val share = if (remainingWeight <= w) {
                            remainingPool
                        } else {
                            (flexPool * (w / flexWeightSum)).roundToInt().coerceIn(0, remainingPool)
                        }
                        allocated[i] = max(line[i].minWidth, share)
                        remainingPool = max(0, remainingPool - share)
                        remainingWeight -= w
                    }
                }
            }

            val placeables = ArrayList<Placeable>(line.size)
            var lineHeight = 0
            var lineWidth = totalGap
            line.forEachIndexed { idx, item ->
                val targetW = if (bounded) allocated[idx].coerceIn(0, maxWidth) else allocated[idx]
                val childConstraints = when {
                    item.meta.isSpacer -> Constraints.fixed(
                        width = targetW,
                        height = item.meta.spacerMinDp.dp.roundToPx().coerceAtMost(childMaxHeight),
                    )
                    item.isFlex && bounded -> Constraints(
                        minWidth = targetW,
                        maxWidth = targetW,
                        minHeight = 0,
                        maxHeight = childMaxHeight,
                    )
                    bounded -> Constraints(
                        minWidth = 0,
                        maxWidth = targetW.coerceAtLeast(0),
                        minHeight = 0,
                        maxHeight = childMaxHeight,
                    )
                    else -> Constraints(minWidth = 0, maxWidth = Constraints.Infinity, minHeight = 0, maxHeight = childMaxHeight)
                }
                val placeable = item.measurable.measure(childConstraints)
                placeables.add(placeable)
                lineHeight = max(lineHeight, placeable.height)
                lineWidth += placeable.width
            }
            placedLines.add(PlacedLine(line, placeables, lineWidth, lineHeight))
        }

        val contentHeight = placedLines.sumOf { it.height } + gapPx * max(0, placedLines.size - 1)
        val layoutWidth = if (bounded) {
            val hasExpand = items.any { it.isFlex } || justify != "start" || placedLines.size > 1
            if (hasExpand) maxWidth.coerceIn(constraints.minWidth, constraints.maxWidth)
            else (placedLines.maxOfOrNull { it.width } ?: 0).coerceIn(constraints.minWidth, constraints.maxWidth)
        } else {
            (placedLines.maxOfOrNull { it.width } ?: 0).coerceAtLeast(constraints.minWidth)
        }
        val layoutHeight = contentHeight.coerceIn(constraints.minHeight, constraints.maxHeight)

        return layout(layoutWidth, layoutHeight) {
            var y = 0
            for (line in placedLines) {
                val extra = max(0, layoutWidth - line.width)
                var x = when (justify) {
                    "end" -> extra
                    "center" -> extra / 2
                    else -> 0
                }
                val betweenGap = if (justify == "between" && line.placeables.size > 1) {
                    gapPx + extra / (line.placeables.size - 1)
                } else {
                    gapPx
                }
                line.placeables.forEachIndexed { idx, placeable ->
                    val childY = when (align) {
                        "start" -> y
                        "end" -> y + max(0, line.height - placeable.height)
                        else -> y + max(0, (line.height - placeable.height) / 2)
                    }
                    placeable.placeRelative(x, childY)
                    x += placeable.width + if (idx < line.placeables.lastIndex) betweenGap else 0
                }
                y += line.height + gapPx
            }
        }
    }

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(
        measurables: List<IntrinsicMeasurable>,
        height: Int,
    ): Int {
        if (measurables.isEmpty()) return 0
        val gapPx = gap.roundToPx().coerceAtLeast(0)
        var total = gapPx * max(0, measurables.size - 1)
        for (m in measurables) {
            val meta = m.genuiMeta()
            total += when {
                meta.isSpacer -> meta.spacerMinDp.dp.roundToPx()
                else -> runCatching { m.maxIntrinsicWidth(height) }.getOrDefault(0)
            }
        }
        return total
    }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(
        measurables: List<IntrinsicMeasurable>,
        height: Int,
    ): Int {
        if (measurables.isEmpty()) return 0
        return if (wrap) {
            measurables.maxOfOrNull { runCatching { it.minIntrinsicWidth(height) }.getOrDefault(0) } ?: 0
        } else {
            val gapPx = gap.roundToPx().coerceAtLeast(0)
            gapPx * max(0, measurables.size - 1) +
                measurables.sumOf { runCatching { it.minIntrinsicWidth(height) }.getOrDefault(0) }
        }
    }
}

@Composable
internal fun GenuiGridLayout(
    cols: Int,
    gap: Dp = 12.dp,
    align: String = "stretch",
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val clampedCols = cols.coerceIn(1, 6)
    val policy = remember(clampedCols, gap, align) {
        GenuiGridMeasurePolicy(clampedCols, gap, align)
    }
    Layout(content = content, modifier = modifier.fillMaxWidth(), measurePolicy = policy)
}

private class GenuiGridMeasurePolicy(
    private val requestedCols: Int,
    private val gap: Dp,
    private val align: String,
) : MeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        if (measurables.isEmpty()) return layout(constraints.minWidth, constraints.minHeight) {}
        val gapPx = gap.roundToPx().coerceAtLeast(0)
        val maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else (360.dp.roundToPx())
        // Keep columns readable on narrow folded outer screens (~312 dp content -> 2 balanced cols)
        // while allowing 3-4 cols on unfolded split/full foldable screens. Avoid awkward 3+1 orphans
        // when a 4-column grid with 4 single-span items steps down in a split pane.
        val minColPx = 132.dp.roundToPx()
        val rawCols = max(1, min(requestedCols, max(1, (maxWidth + gapPx) / (minColPx + gapPx))))
        val hasMultiSpan = measurables.any { (it.genuiMeta().span ?: 1) > 1 }
        val effectiveCols = if (!hasMultiSpan && requestedCols == 4 && rawCols == 3 && measurables.size == 4) {
            2
        } else {
            rawCols
        }
        val colWidth = max(1, (maxWidth - gapPx * (effectiveCols - 1)) / effectiveCols)

        data class PlannedCell(val measurable: Measurable, val col: Int, val span: Int, val cellWidth: Int)
        data class Cell(val placeable: Placeable, val col: Int, val span: Int)

        val plannedRows = ArrayList<MutableList<PlannedCell>>()
        var currentPlanned = ArrayList<PlannedCell>()
        var cursorCol = 0

        for (measurable in measurables) {
            val span = (measurable.genuiMeta().span ?: 1).coerceIn(1, effectiveCols)
            if (cursorCol + span > effectiveCols && currentPlanned.isNotEmpty()) {
                plannedRows.add(currentPlanned)
                currentPlanned = ArrayList()
                cursorCol = 0
            }
            val cellWidth = colWidth * span + gapPx * (span - 1)
            currentPlanned.add(PlannedCell(measurable, cursorCol, span, cellWidth))
            cursorCol += span
        }
        if (currentPlanned.isNotEmpty()) plannedRows.add(currentPlanned)

        val rows = plannedRows.map { planned ->
            val stretchMinH = if (align == "stretch" && planned.size > 1) {
                val maxIntrinsic = planned.maxOfOrNull { cell ->
                    runCatching { cell.measurable.maxIntrinsicHeight(cell.cellWidth) }.getOrDefault(0)
                } ?: 0
                maxIntrinsic.coerceIn(0, constraints.maxHeight)
            } else {
                0
            }
            planned.map { cell ->
                val placeable = cell.measurable.measure(
                    Constraints(
                        minWidth = cell.cellWidth,
                        maxWidth = cell.cellWidth,
                        minHeight = stretchMinH,
                        maxHeight = constraints.maxHeight,
                    ),
                )
                Cell(placeable, cell.col, cell.span)
            }
        }

        val rowHeights = rows.map { row -> row.maxOfOrNull { it.placeable.height } ?: 0 }
        val totalHeight = rowHeights.sum() + gapPx * max(0, rows.size - 1)

        return layout(maxWidth.coerceIn(constraints.minWidth, constraints.maxWidth), totalHeight.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            var y = 0
            rows.forEachIndexed { rowIdx, row ->
                val rowH = rowHeights[rowIdx]
                for (cell in row) {
                    val x = cell.col * (colWidth + gapPx)
                    val childY = when (align) {
                        "center" -> y + max(0, (rowH - cell.placeable.height) / 2)
                        "end" -> y + max(0, rowH - cell.placeable.height)
                        else -> y
                    }
                    cell.placeable.placeRelative(x, childY)
                }
                y += rowH + gapPx
            }
        }
    }
}

// MARK: - Container components

@Composable
internal fun GenuiCardFrame(
    title: String? = null,
    subtitle: String? = null,
    caption: String? = null,
    padding: Dp = 14.dp,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val shape = RoundedCornerShape(LodyRadius.lg)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.bgRaised)
            .border(1.dp, colors.borderDefault, shape)
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        if (!title.isNullOrEmpty() || !subtitle.isNullOrEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (!title.isNullOrEmpty()) {
                    Text(
                        text = title,
                        style = type.bodyEmphasis.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
                        color = colors.textPrimary,
                    )
                }
                if (!subtitle.isNullOrEmpty()) {
                    Text(
                        text = subtitle,
                        style = type.footnote,
                        color = colors.textSecondary,
                    )
                }
            }
        }
        content()
        if (!caption.isNullOrEmpty()) {
            Text(
                text = caption,
                style = type.footnote,
                color = colors.textSecondary,
            )
        }
    }
}

@Composable
private fun GenuiCardView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val pad = node.props.genuiOptionalNumber("padding")?.coerceIn(0.0, 48.0)?.dp ?: 14.dp
    val selected = node.props.genuiBool("selected", false)
    val onClick = node.props.genuiFunction("onClick")
    val shape = RoundedCornerShape(LodyRadius.lg)
    val cardMod = modifier
        .then(if (selected) Modifier.border(1.5.dp, colors.accentDefault, shape) else Modifier)
        .then(
            if (onClick != null) {
                Modifier.clickable(role = Role.Button) { onInvoke(onClick, emptyList()) }
            } else {
                Modifier
            },
        )
    GenuiCardFrame(
        title = node.props.genuiOptionalString("title"),
        subtitle = node.props.genuiOptionalString("subtitle"),
        caption = node.props.genuiOptionalString("caption"),
        padding = pad,
        modifier = cardMod,
    ) {
        for (child in node.children) {
            GenuiNodeView(child, onInvoke)
        }
    }
}

@Composable
private fun GenuiGridView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val cols = node.props.genuiNumber("cols", 2.0).roundToInt().coerceIn(1, 6)
    val gap = max(0.0, node.props.genuiNumber("gap", 12.0)).dp
    val align = node.props.genuiOptionalString("align") ?: "stretch"
    GenuiGridLayout(cols = cols, gap = gap, align = align, modifier = modifier) {
        for (child in node.children) {
            GenuiNodeView(child, onInvoke)
        }
    }
}

@Composable
private fun GenuiBoxView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val props = node.props
    val rawVariant = props.genuiOptionalString("variant")
    val hasCustomBg = props["background"] != null || props["bg"] != null
    val variant = when (rawVariant) {
        "plain", "outlined", "tinted", "subtle" -> rawVariant
        else -> if (hasCustomBg) "plain" else "subtle"
    }
    val tone = GenuiVisualTone.parse(props.genuiOptionalString("tone"), GenuiVisualTone.Neutral)
    val pad = props.genuiOptionalNumber("padding")?.coerceIn(0.0, 48.0)?.dp ?: 12.dp
    val padX = props.genuiOptionalNumber("paddingX")?.coerceIn(0.0, 48.0)?.dp ?: pad
    val padY = props.genuiOptionalNumber("paddingY")?.coerceIn(0.0, 48.0)?.dp ?: pad
    val gap = max(0.0, props.genuiNumber("gap", 8.0)).dp
    val selected = props.genuiBool("selected", false)
    val onClick = props.genuiFunction("onClick")
    val opacity = props.genuiOptionalNumber("opacity")?.coerceIn(0.0, 1.0)?.toFloat() ?: 1f
    val explicitW = props.genuiOptionalNumber("width")?.coerceIn(1.0, 1200.0)?.dp
    val explicitH = props.genuiOptionalNumber("height")?.coerceIn(1.0, 1200.0)?.dp
    val (defaultBg, defaultBorder) = genuiToneSurfaceColors(colors, variant, tone)
    val customBg = resolveGenuiBackground(props.genuiOptionalString("background") ?: props.genuiOptionalString("bg"), colors)
    val bg = customBg ?: defaultBg
    val border = if (selected) colors.accentDefault else defaultBorder
    val radius = when (val r = props["radius"]) {
        is GenuiValue.Number -> max(0.0, r.value).dp
        is GenuiValue.Text -> when (r.value.lowercase()) {
            "none" -> 0.dp
            "sm" -> LodyRadius.xs
            "md" -> LodyRadius.md
            "lg" -> LodyRadius.lg
            "xl" -> 16.dp
            "2xl" -> 20.dp
            "full" -> 999.dp
            else -> LodyRadius.md
        }
        else -> LodyRadius.md
    }
    val shape = RoundedCornerShape(radius)
    val baseMod = modifier
        .then(if (explicitW != null) Modifier.width(explicitW) else Modifier.fillMaxWidth())
        .then(if (explicitH != null) Modifier.height(explicitH) else Modifier)
        .alpha(opacity)
        .clip(shape)
        .background(bg)
        .then(if (border != null) Modifier.border(if (selected) 1.5.dp else 1.dp, border, shape) else Modifier)
        .then(
            if (onClick != null) {
                Modifier.clickable(role = Role.Button) { onInvoke(onClick, emptyList()) }
            } else {
                Modifier
            },
        )
        .padding(horizontal = padX, vertical = padY)

    if (props.genuiOptionalString("direction") == "row") {
        GenuiFlexRow(
            gap = gap,
            align = props.genuiOptionalString("align") ?: "center",
            justify = props.genuiOptionalString("justify") ?: "start",
            wrap = props.genuiBool("wrap", default = true),
            modifier = baseMod,
        ) {
            for (child in node.children) {
                GenuiNodeView(child, onInvoke)
            }
        }
        return
    }

    val align = when (props.genuiOptionalString("align")) {
        "center" -> Alignment.CenterHorizontally
        "end" -> Alignment.End
        else -> Alignment.Start
    }
    Column(
        modifier = baseMod,
        verticalArrangement = Arrangement.spacedBy(gap),
        horizontalAlignment = align,
    ) {
        for (child in node.children) {
            GenuiNodeView(child, onInvoke)
        }
    }
}

private fun resolveGenuiBackground(
    raw: String?,
    colors: app.lody.android.designsystem.LodyColors,
): Color? {
    val trimmed = raw?.trim() ?: return null
    return when (trimmed) {
        "surface", "elevated" -> colors.bgRaised
        "surface-secondary", "subtle" -> colors.textPrimary.copy(alpha = 0.04f)
        "surface-tertiary", "sunken" -> colors.textPrimary.copy(alpha = 0.08f)
        "accent" -> colors.accentSubtle
        "accent-solid" -> colors.accentDefault
        "success" -> colors.successSubtle
        "success-solid" -> colors.successDefault
        "warning" -> colors.warningSubtle
        "warning-solid" -> colors.warningDefault
        "danger" -> colors.dangerSubtle
        "danger-solid" -> colors.dangerDefault
        "transparent" -> Color.Transparent
        else -> parseSvgColorArgb(trimmed)?.let { Color(it) }
    }
}

@Composable
private fun GenuiRowView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val gap = max(0.0, node.props.genuiNumber("gap", 8.0)).dp
    val align = node.props.genuiOptionalString("align") ?: "center"
    val justify = node.props.genuiOptionalString("justify") ?: "start"
    val wrap = node.props.genuiBool("wrap", default = true)
    val onClick = node.props.genuiFunction("onClick")
    val rowMod = if (onClick != null) {
        modifier.clickable(role = Role.Button) { onInvoke(onClick, emptyList()) }
    } else {
        modifier
    }
    GenuiFlexRow(gap = gap, align = align, justify = justify, wrap = wrap, modifier = rowMod) {
        for (child in node.children) {
            GenuiNodeView(child, onInvoke)
        }
    }
}

@Composable
private fun GenuiColumnView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val gap = max(0.0, node.props.genuiNumber("gap", 8.0)).dp
    val align = when (node.props.genuiOptionalString("align")) {
        "center" -> Alignment.CenterHorizontally
        "end" -> Alignment.End
        else -> Alignment.Start
    }
    val onClick = node.props.genuiFunction("onClick")
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button) { onInvoke(onClick, emptyList()) }
                } else {
                    Modifier
                },
            ),
        verticalArrangement = Arrangement.spacedBy(gap),
        horizontalAlignment = align,
    ) {
        for (child in node.children) {
            GenuiNodeView(child, onInvoke)
        }
    }
}

@Composable
private fun GenuiSpacerView(
    props: Map<String, GenuiValue>,
    modifier: Modifier = Modifier,
) {
    val size = max(0.0, props.genuiNumber("size", 0.0)).dp
    Spacer(modifier = modifier.defaultMinSize(minWidth = size, minHeight = size))
}

// MARK: - Typography & Leaf Visuals

@Composable
private fun GenuiTextView(
    node: GenuiRenderedNode.Element,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val props = node.props
    val muted = props.genuiBool("muted", false)
    val toneStr = props.genuiOptionalString("tone")?.lowercase()
    val textColor = when {
        toneStr == "success" -> colors.successDefault
        toneStr == "warning" -> colors.warningDefault
        toneStr == "danger" || toneStr == "destructive" -> colors.dangerDefault
        toneStr == "accent" || toneStr == "running" -> colors.accentFg
        muted || toneStr == "muted" -> colors.textSecondary
        else -> colors.textPrimary
    }
    val fontSize = when (val s = props["size"]) {
        is GenuiValue.Number -> s.value.takeIf { it.isFinite() }?.coerceIn(9.0, 48.0)?.sp ?: type.bodySmall.fontSize
        is GenuiValue.Text -> when (s.value.lowercase()) {
            "xs", "caption" -> 11.sp
            "sm", "small", "footnote" -> 13.sp
            "md", "medium", "base", "body" -> 15.sp
            "lg", "large", "headline" -> 17.sp
            "xl", "title" -> 20.sp
            else -> type.bodySmall.fontSize
        }
        else -> type.bodySmall.fontSize
    }
    val lineHeight = (fontSize.value * 1.4f).sp
    val fontWeight = when (val w = props["weight"]) {
        is GenuiValue.Text -> when (w.value.lowercase()) {
            "normal" -> FontWeight.Normal
            "medium" -> FontWeight.Medium
            "semibold" -> FontWeight.SemiBold
            "bold" -> FontWeight.Bold
            else -> null
        }
        is GenuiValue.Number -> FontWeight(w.value.roundToInt().coerceIn(100, 900))
        else -> null
    }
    val textAlign = when (props.genuiOptionalString("align")) {
        "center" -> TextAlign.Center
        "end" -> TextAlign.End
        "start" -> TextAlign.Start
        else -> TextAlign.Unspecified
    }
    val tabular = props.genuiBool("tabular", false)
    val italic = props.genuiBool("italic", false)
    val underline = props.genuiBool("underline", false)
    val strikethrough = props.genuiBool("strikethrough", false)
    val decoration = when {
        underline && strikethrough -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
        underline -> TextDecoration.Underline
        strikethrough -> TextDecoration.LineThrough
        else -> TextDecoration.None
    }
    val style = type.bodySmall.copy(
        fontSize = fontSize,
        lineHeight = lineHeight,
        fontWeight = fontWeight ?: type.bodySmall.fontWeight,
        fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
        textDecoration = decoration,
        fontFeatureSettings = if (tabular) "tnum" else null,
    )

    val hasRichInline = node.children.any { it is GenuiRenderedNode.Element }
    if (!hasRichInline) {
        val text = node.children.joinToString(separator = "") { it.plainText }
        Text(
            text = text,
            style = style,
            color = textColor,
            textAlign = textAlign,
            modifier = modifier,
        )
        return
    }

    val codeBg = colors.codeInlineBg
    val inlineMap = LinkedHashMap<String, InlineTextContent>()
    val annotated = buildAnnotatedString {
        var inlineIdx = 0
        fun appendNode(child: GenuiRenderedNode) {
            when (child) {
                is GenuiRenderedNode.Text -> append(child.text)
                is GenuiRenderedNode.Element -> when (child.tag) {
                    "Code" -> withInlinePill(
                        spanStyle = SpanStyle(
                            fontFamily = LodyMonoFontFamily,
                            fontSize = 0.9.em,
                            color = colors.textPrimary,
                        ),
                        pillStyle = LodyInlinePillStyles.inlineCode(fill = codeBg),
                    ) {
                        append(child.plainText)
                    }
                    "Icon" -> {
                        val iconName = child.props.genuiString("name")
                        val icon = GenuiIconRegistry.resolve(iconName)
                        if (icon != null) {
                            val id = "genui-inline-icon-${inlineIdx++}"
                            val iconPx = child.props.genuiNumber("size", 14.0).coerceIn(10.0, 28.0)
                            val tint = genuiIconTintColor(child.props.genuiOptionalString("color"), colors)
                            inlineMap[id] = InlineTextContent(
                                Placeholder(iconPx.sp, iconPx.sp, PlaceholderVerticalAlign.TextCenter),
                            ) {
                                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(iconPx.dp))
                            }
                            appendInlineContent(id, " ")
                        }
                    }
                    "Badge" -> {
                        val label = child.plainText
                        if (label.isNotEmpty()) {
                            val tone = GenuiBadgeTone.parse(child.props.genuiOptionalString("tone"))
                            val (bg, fg) = genuiBadgeColors(tone, colors)
                            withInlinePill(
                                spanStyle = SpanStyle(color = fg, fontWeight = FontWeight.Medium, fontSize = 0.85.em),
                                pillStyle = LodyInlinePillStyles.inlineBadge(fill = bg),
                            ) {
                                append(label)
                            }
                        }
                    }
                    "Span", "Text" -> {
                        val cProps = child.props
                        val cTone = cProps.genuiOptionalString("tone")?.lowercase()
                        val cColor = when {
                            cTone == "success" -> colors.successDefault
                            cTone == "warning" -> colors.warningDefault
                            cTone == "danger" || cTone == "destructive" -> colors.dangerDefault
                            cTone == "accent" || cTone == "running" -> colors.accentFg
                            cProps.genuiBool("muted", false) || cTone == "muted" -> colors.textSecondary
                            else -> Color.Unspecified
                        }
                        val cWeight = when (val w = cProps["weight"]) {
                            is GenuiValue.Text -> when (w.value.lowercase()) {
                                "normal" -> FontWeight.Normal
                                "medium" -> FontWeight.Medium
                                "semibold" -> FontWeight.SemiBold
                                "bold" -> FontWeight.Bold
                                else -> null
                            }
                            is GenuiValue.Number -> FontWeight(w.value.roundToInt().coerceIn(100, 900))
                            else -> null
                        }
                        val cUnderline = cProps.genuiBool("underline", false)
                        val cStrike = cProps.genuiBool("strikethrough", false)
                        val cDeco = when {
                            cUnderline && cStrike -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                            cUnderline -> TextDecoration.Underline
                            cStrike -> TextDecoration.LineThrough
                            else -> null
                        }
                        withStyle(
                            SpanStyle(
                                color = cColor,
                                fontWeight = cWeight,
                                fontStyle = if (cProps.genuiBool("italic", false)) FontStyle.Italic else null,
                                textDecoration = cDeco,
                            ),
                        ) {
                            for (grand in child.children) appendNode(grand)
                        }
                    }
                    else -> {
                        for (grand in child.children) appendNode(grand)
                    }
                }
            }
        }
        for (child in node.children) appendNode(child)
    }
    var layout by remember(annotated) { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    Text(
        text = annotated,
        inlineContent = inlineMap,
        style = style,
        color = textColor,
        textAlign = textAlign,
        onTextLayout = { layout = it },
        modifier = modifier.drawInlineTextPills { layout },
    )
}

@Composable
private fun GenuiCodeView(
    node: GenuiRenderedNode.Element,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    Text(
        text = node.plainText,
        style = LodyTheme.typography.code.copy(fontSize = 12.5.sp, lineHeight = 18.sp),
        color = colors.textPrimary,
        modifier = modifier
            .clip(RoundedCornerShape(LodyRadius.xs))
            .background(colors.codeInlineBg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun GenuiHeadingView(
    node: GenuiRenderedNode.Element,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val level = node.props.genuiNumber("level", 3.0).roundToInt().coerceIn(1, 6)
    val style = when (level) {
        1 -> type.title.copy(fontWeight = FontWeight.SemiBold)
        2 -> type.headline.copy(fontWeight = FontWeight.SemiBold)
        3 -> type.bodyEmphasis.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
        4 -> type.bodyEmphasis.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
        else -> type.bodySmall.copy(fontWeight = FontWeight.SemiBold)
    }
    val align = when (node.props.genuiOptionalString("align")) {
        "center" -> TextAlign.Center
        "end" -> TextAlign.End
        "start" -> TextAlign.Start
        else -> TextAlign.Unspecified
    }
    Text(
        text = node.plainText,
        style = style,
        color = if (level == 6) colors.textSecondary else colors.textPrimary,
        textAlign = align,
        modifier = modifier,
    )
}

internal fun genuiBadgeColors(
    tone: GenuiBadgeTone,
    colors: app.lody.android.designsystem.LodyColors,
): Pair<Color, Color> = when (tone) {
    GenuiBadgeTone.Neutral -> colors.fillSecondary to colors.textSecondary
    GenuiBadgeTone.Success -> colors.successSubtle to colors.successOnSubtle
    GenuiBadgeTone.Warning -> colors.warningSubtle to colors.warningOnSubtle
    GenuiBadgeTone.Danger -> colors.dangerSubtle to colors.dangerOnSubtle
    GenuiBadgeTone.Running -> colors.accentSubtle to colors.accentOnSubtle
}

@Composable
internal fun GenuiBadgePill(
    text: String,
    tone: GenuiBadgeTone,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val (bg, fg) = genuiBadgeColors(tone, colors)
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = LodyTheme.typography.micro.copy(fontWeight = FontWeight.SemiBold),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun GenuiBadgeView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val label = node.plainText
    if (label.isEmpty()) return
    val tone = GenuiBadgeTone.parse(node.props.genuiOptionalString("tone"))
    val onClick = node.props.genuiFunction("onClick")
    val clickMod = if (onClick != null) {
        modifier.clickable(role = Role.Button) { onInvoke(onClick, emptyList()) }
    } else {
        modifier
    }
    GenuiBadgePill(text = label, tone = tone, modifier = clickMod)
}

internal fun genuiIconTintColor(
    rawColor: String?,
    colors: app.lody.android.designsystem.LodyColors,
): Color = when (rawColor?.trim()?.lowercase()) {
    "danger", "destructive" -> colors.dangerDefault
    "success" -> colors.successDefault
    "warning" -> colors.warningDefault
    "accent", "running" -> colors.accentDefault
    else -> colors.iconSecondary
}

@Composable
private fun GenuiIconView(
    props: Map<String, GenuiValue>,
    modifier: Modifier = Modifier,
) {
    val name = props.genuiString("name")
    val vector = GenuiIconRegistry.resolve(name) ?: return
    val sizeDp = props.genuiNumber("size", 14.0).coerceIn(8.0, 48.0).dp
    val tint = genuiIconTintColor(props.genuiOptionalString("color"), LodyTheme.colors)
    Icon(
        imageVector = vector,
        contentDescription = null,
        tint = tint,
        modifier = modifier.size(sizeDp),
    )
}

// MARK: - Interactive controls

@Composable
private fun GenuiButtonView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val variant = node.props.genuiOptionalString("variant")?.lowercase() ?: "secondary"
    val size = node.props.genuiOptionalString("size")?.lowercase() ?: "medium"
    val disabled = node.props.genuiBool("disabled", false)
    val onClick = node.props.genuiFunction("onClick")

    val (bg, fg, border) = when (variant) {
        "primary" -> Triple(colors.accentSolid, colors.textOnAccent, null)
        "destructive" -> Triple(colors.dangerSolid, colors.textOnDanger, null)
        "ghost" -> Triple(Color.Transparent, colors.textPrimary, null)
        "link" -> Triple(Color.Transparent, colors.accentFg, null)
        else -> Triple(colors.fillTertiary, colors.textPrimary, BorderStroke(1.dp, colors.borderDefault))
    }

    val (padH, padV, minH, fontSp) = when (size) {
        "mini" -> listOf(8f, 4f, 26f, 11.5f)
        "small" -> listOf(10f, 6f, 32f, 13f)
        "large" -> listOf(16f, 10f, 44f, 15f)
        else -> listOf(13f, 8f, 36f, 14f)
    }

    val shape = RoundedCornerShape(LodyRadius.md)
    val interaction = remember { MutableInteractionSource() }
    val enabled = !disabled && onClick != null
    val textDecoration = if (variant == "link") TextDecoration.Underline else TextDecoration.None

    Row(
        modifier = modifier
            .lodyTactilePress(interaction, pressedScale = 0.96f, enabled = enabled)
            .heightIn(min = minH.dp)
            .clip(shape)
            .background(bg)
            .then(if (border != null) Modifier.border(border, shape) else Modifier)
            .alpha(if (disabled) 0.45f else 1f)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
            ) {
                onClick?.let { onInvoke(it, emptyList()) }
            }
            .padding(horizontal = padH.dp, vertical = padV.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        val hasElementChildren = node.children.any { it is GenuiRenderedNode.Element }
        if (!hasElementChildren) {
            Text(
                text = node.plainText,
                style = type.bodySmall.copy(
                    fontSize = fontSp.sp,
                    lineHeight = (fontSp * 1.25f).sp,
                    fontWeight = if (variant == "primary" || variant == "destructive") FontWeight.SemiBold else FontWeight.Medium,
                    textDecoration = textDecoration,
                ),
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            for (child in node.children) {
                when (child) {
                    is GenuiRenderedNode.Text -> if (child.text.isNotEmpty()) {
                        Text(
                            text = child.text,
                            style = type.bodySmall.copy(
                                fontSize = fontSp.sp,
                                lineHeight = (fontSp * 1.25f).sp,
                                fontWeight = FontWeight.Medium,
                                textDecoration = textDecoration,
                            ),
                            color = fg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    is GenuiRenderedNode.Element -> if (child.tag == "Icon") {
                        val vector = GenuiIconRegistry.resolve(child.props.genuiString("name"))
                        if (vector != null) {
                            val iconSize = child.props.genuiNumber("size", 14.0).coerceIn(10.0, 24.0).dp
                            Icon(vector, contentDescription = null, tint = fg, modifier = Modifier.size(iconSize))
                        }
                    } else {
                        GenuiNodeView(child, onInvoke)
                    }
                }
            }
        }
    }
}

@Composable
private fun GenuiInputView(
    props: Map<String, GenuiValue>,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val label = props.genuiOptionalString("label")
    val inputType = props.genuiOptionalString("type")?.lowercase() ?: "text"
    val value = props.genuiString("value")
    val placeholder = props.genuiOptionalString("placeholder").orEmpty()
    val disabled = props.genuiBool("disabled", false)
    val onChange = props.genuiFunction("onChange") ?: props.genuiFunction("onValueChange")
    val onSubmit = props.genuiFunction("onSubmit")
    var localText by remember { mutableStateOf(value) }
    var focused by remember { mutableStateOf(false) }

    LaunchedEffect(value) {
        if (value != localText) localText = value
    }

    fun emitValue(handler: GenuiValue.FunctionRef, raw: String) {
        if (inputType == "number") {
            val parsed = raw.trim().toDoubleOrNull()
            if (raw.isEmpty()) onInvoke(handler, listOf(""))
            else if (parsed != null && parsed.isFinite()) onInvoke(handler, listOf(parsed))
            else onInvoke(handler, listOf(raw))
        } else {
            onInvoke(handler, listOf(raw))
        }
    }

    val shape = RoundedCornerShape(LodyRadius.md)
    val borderColor = if (focused) colors.accentDefault else colors.borderDefault
    GenuiFieldWrap(label = label, modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 36.dp)
                .clip(shape)
                .background(colors.bgBase)
                .border(1.dp, borderColor, shape)
                .alpha(if (disabled) 0.5f else 1f)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            BasicTextField(
                value = localText,
                onValueChange = { next ->
                    localText = next
                    onChange?.let { emitValue(it, next) }
                },
                enabled = !disabled,
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = when (inputType) {
                        "number" -> KeyboardType.Decimal
                        "email" -> KeyboardType.Email
                        else -> KeyboardType.Text
                    },
                    imeAction = if (onSubmit != null) ImeAction.Done else ImeAction.Default,
                ),
                keyboardActions = KeyboardActions(
                    onDone = { onSubmit?.let { emitValue(it, localText) } },
                ),
                textStyle = type.bodySmall.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accentDefault),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { focused = it.isFocused },
                decorationBox = { inner ->
                    if (localText.isEmpty() && placeholder.isNotEmpty()) {
                        Text(
                            text = placeholder,
                            style = type.bodySmall,
                            color = colors.textTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                },
            )
        }
    }
}

@Composable
private fun GenuiCheckboxView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val props = node.props
    val checked = if (props["checked"] != null) props.genuiBool("checked", false) else props.genuiBool("value", false)
    val disabled = props.genuiBool("disabled", false)
    val onChange = props.genuiFunction("onChange") ?: props.genuiFunction("onCheckedChange")
    val labelText = node.plainText.ifEmpty { props.genuiOptionalString("label").orEmpty() }
    Row(
        modifier = modifier
            .alpha(if (disabled) 0.45f else 1f)
            .then(
                if (labelText.isNotEmpty()) {
                    Modifier.clickable(enabled = !disabled, role = Role.Checkbox) {
                        onChange?.let { onInvoke(it, listOf(!checked)) }
                    }
                } else {
                    Modifier
                },
            ),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(32.dp), contentAlignment = Alignment.Center) {
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = if (disabled) null else ({ next -> onChange?.let { onInvoke(it, listOf(next)) } }),
                    enabled = !disabled,
                    colors = CheckboxDefaults.colors(
                        checkedColor = colors.accentDefault,
                        checkmarkColor = colors.textOnAccentDefault,
                        uncheckedColor = colors.borderStrong,
                    ),
                )
            }
        }
        if (labelText.isNotEmpty()) {
            Text(
                text = labelText,
                style = LodyTheme.typography.bodySmall,
                color = colors.textPrimary,
            )
        }
    }
}

@Composable
private fun GenuiSwitchView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val props = node.props
    val checked = if (props["checked"] != null) props.genuiBool("checked", false) else props.genuiBool("value", false)
    val disabled = props.genuiBool("disabled", false)
    val onChange = props.genuiFunction("onChange") ?: props.genuiFunction("onCheckedChange")
    val labelText = node.plainText.ifEmpty { props.genuiOptionalString("label").orEmpty() }
    val isDark = colors.bgBase.luminance() < 0.5f
    Row(
        modifier = modifier
            .alpha(if (disabled) 0.45f else 1f)
            .then(
                if (labelText.isNotEmpty()) {
                    Modifier.clickable(enabled = !disabled, role = Role.Switch) {
                        onChange?.let { onInvoke(it, listOf(!checked)) }
                    }
                } else {
                    Modifier
                },
            ),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(width = 44.dp, height = 28.dp),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                Switch(
                    checked = checked,
                    onCheckedChange = if (disabled) null else ({ next -> onChange?.let { onInvoke(it, listOf(next)) } }),
                    enabled = !disabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.textOnAccentDefault,
                        checkedTrackColor = colors.accentDefault,
                        checkedBorderColor = Color.Transparent,
                        uncheckedThumbColor = if (isDark) colors.textPrimary else colors.bgRaised,
                        uncheckedTrackColor = colors.fillSecondary,
                        uncheckedBorderColor = colors.borderStrong,
                    ),
                    modifier = Modifier.graphicsLayer {
                        scaleX = 0.78f
                        scaleY = 0.78f
                    },
                )
            }
        }
        if (labelText.isNotEmpty()) {
            Text(
                text = labelText,
                style = LodyTheme.typography.bodySmall,
                color = colors.textPrimary,
            )
        }
    }
}

@Composable
private fun GenuiSelectView(
    props: Map<String, GenuiValue>,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val label = props.genuiOptionalString("label")
    val options = parseGenuiOptions(props)
    val currentValue = props.genuiString("value")
    val placeholder = props.genuiOptionalString("placeholder").orEmpty()
    val disabled = props.genuiBool("disabled", false)
    val onChange = props.genuiFunction("onChange") ?: props.genuiFunction("onValueChange")
    val selectedLabel = options.firstOrNull { it.value == currentValue }?.label
        ?: currentValue.takeIf { it.isNotEmpty() }
        ?: placeholder
    var expanded by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(LodyRadius.md)

    GenuiFieldWrap(label = label, modifier = modifier) {
        Box {
            Row(
                modifier = Modifier
                    .heightIn(min = 34.dp)
                    .clip(shape)
                    .background(colors.fillTertiary)
                    .border(1.dp, colors.borderDefault, shape)
                    .alpha(if (disabled) 0.45f else 1f)
                    .clickable(enabled = !disabled && options.isNotEmpty(), role = Role.DropdownList) {
                        expanded = true
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = selectedLabel,
                    style = type.footnote.copy(fontWeight = FontWeight.Medium),
                    color = if (options.any { it.value == currentValue } || currentValue.isNotEmpty()) colors.textPrimary else colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    imageVector = LodyIcons.Expand,
                    contentDescription = null,
                    tint = colors.iconSecondary,
                    modifier = Modifier.size(14.dp),
                )
            }
            LodyDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                morphFromAnchor = false,
            ) {
                for (option in options) {
                    val isSelected = option.value == currentValue
                    LodyDropdownMenuItem(
                        text = {
                            Text(
                                text = option.label,
                                style = type.bodySmall,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        trailingIcon = if (isSelected) {
                            {
                                Icon(
                                    imageVector = LodyIcons.Check,
                                    contentDescription = null,
                                    tint = colors.accentDefault,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            expanded = false
                            if (!option.disabled) {
                                onChange?.let { onInvoke(it, listOf(option.rawValue)) }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun GenuiSliderView(
    props: Map<String, GenuiValue>,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val minVal = props.genuiNumber("min", 0.0).toFloat()
    val rawMax = props.genuiNumber("max", 100.0).toFloat()
    val maxVal = if (rawMax > minVal) rawMax else minVal + 1f
    val rawStep = props.genuiNumber("step", 1.0).toFloat()
    val step = if (rawStep > 0f) rawStep else 1f
    val propValue = props.genuiNumber("value", minVal.toDouble()).toFloat().coerceIn(minVal, maxVal)
    val disabled = props.genuiBool("disabled", false)
    val labelText = props.genuiOptionalString("label").orEmpty()
    val prefix = props.genuiOptionalString("valuePrefix").orEmpty()
    val suffix = props.genuiOptionalString("valueSuffix") ?: props.genuiOptionalString("unit").orEmpty()
    val showValue = props["showValue"]?.let { props.genuiBool("showValue", true) } ?: true
    val onChange = props.genuiFunction("onChange") ?: props.genuiFunction("onValueChange")

    var dragging by remember { mutableStateOf(false) }
    var localValue by remember { mutableFloatStateOf(propValue) }
    var lastEmitted by remember { mutableFloatStateOf(propValue) }

    LaunchedEffect(propValue, dragging) {
        if (!dragging) {
            localValue = propValue
            lastEmitted = propValue
        }
    }

    fun snap(raw: Float): Float {
        val snapped = minVal + round((raw - minVal) / step) * step
        return snapped.coerceIn(minVal, maxVal)
    }

    val formattedValue = "$prefix${GenuiNumberFormat.format(localValue.toDouble())}$suffix"
    val sliderControl: @Composable (Modifier) -> Unit = { mod ->
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
            Slider(
                value = localValue,
                onValueChange = { next ->
                    dragging = true
                    val snapped = snap(next)
                    localValue = snapped
                    if (snapped != lastEmitted) {
                        lastEmitted = snapped
                        onChange?.let { onInvoke(it, listOf(snapped.toDouble())) }
                    }
                },
                onValueChangeFinished = {
                    dragging = false
                    val snapped = snap(localValue)
                    if (snapped != lastEmitted) {
                        lastEmitted = snapped
                        onChange?.let { onInvoke(it, listOf(snapped.toDouble())) }
                    }
                },
                valueRange = minVal..maxVal,
                enabled = !disabled,
                colors = SliderDefaults.colors(
                    thumbColor = colors.accentDefault,
                    activeTrackColor = colors.accentDefault,
                    inactiveTrackColor = colors.fillSecondary,
                ),
                modifier = mod.height(30.dp),
            )
        }
    }

    if (labelText.isNotEmpty()) {
        Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = labelText,
                    style = type.footnote.copy(fontWeight = FontWeight.Medium),
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (showValue) {
                    Text(
                        text = formattedValue,
                        style = type.footnote.copy(fontFeatureSettings = "tnum"),
                        color = colors.textSecondary,
                        maxLines = 1,
                    )
                }
            }
            sliderControl(Modifier.fillMaxWidth())
        }
    } else {
        Row(
            modifier = modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            sliderControl(Modifier.weight(1f))
            if (showValue) {
                Text(
                    text = formattedValue,
                    style = type.footnote.copy(fontFeatureSettings = "tnum"),
                    color = colors.textSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun GenuiUnknownView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        Text(
            text = "<${node.tag}>",
            style = LodyTheme.typography.footnote.copy(fontStyle = FontStyle.Italic),
            color = colors.textTertiary,
        )
        for (child in node.children) {
            GenuiNodeView(child, onInvoke)
        }
    }
}
