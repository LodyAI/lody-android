package app.lody.android.chat.genui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lody.android.chat.clipboardTextTooLarge
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyMonoFontFamily
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class GenuiChoiceOption(
    val value: String,
    val rawValue: Any,
    val label: String,
    val disabled: Boolean = false,
)

internal fun parseGenuiOptions(props: Map<String, GenuiValue>): List<GenuiChoiceOption> {
    val raw = props.genuiArray("options") ?: props.genuiArray("items") ?: return emptyList()
    return raw.mapNotNull { entry ->
        when (entry) {
            is GenuiValue.Obj -> {
                val rawVal = entry.fields["value"]
                val valueStr = entry.fields.genuiString("value")
                val typedVal: Any = when (rawVal) {
                    is GenuiValue.Number -> rawVal.value
                    is GenuiValue.Bool -> rawVal.value
                    else -> valueStr
                }
                val label = entry.fields.genuiOptionalString("label") ?: valueStr
                val disabled = entry.fields.genuiBool("disabled", false)
                GenuiChoiceOption(value = valueStr, rawValue = typedVal, label = label, disabled = disabled)
            }
            is GenuiValue.Text -> GenuiChoiceOption(entry.value, entry.value, entry.value)
            is GenuiValue.Number -> {
                val s = GenuiNumberFormat.format(entry.value)
                GenuiChoiceOption(s, entry.value, s)
            }
            else -> null
        }
    }
}

internal fun copyTextToClipboard(context: Context, text: String): Boolean {
    if (clipboardTextTooLarge(text)) return false
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
    return runCatching {
        manager.setPrimaryClip(ClipData.newPlainText("GenUI", text))
        true
    }.getOrDefault(false)
}

@Composable
internal fun GenuiFieldWrap(
    label: String?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (label.isNullOrEmpty()) {
        Box(modifier = modifier) { content() }
        return
    }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = LodyTheme.typography.footnote.copy(fontWeight = FontWeight.Medium),
            color = LodyTheme.colors.textSecondary,
        )
        content()
    }
}

// MARK: - List / List:Item

@Composable
internal fun GenuiListView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val marker = when (node.props.genuiOptionalString("marker")?.lowercase()) {
        "number" -> "number"
        "none" -> "none"
        else -> "bullet"
    }
    val gap = max(0.0, node.props.genuiNumber("gap", 6.0)).dp
    val items = node.children.filterIsInstance<GenuiRenderedNode.Element>().filter { it.tag == "List:Item" }
    val renderChildren = if (items.isNotEmpty()) items else node.children

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        renderChildren.forEachIndexed { idx, child ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                if (marker == "bullet") {
                    Text(
                        text = "•",
                        style = type.bodySmall,
                        color = colors.textSecondary,
                    )
                } else if (marker == "number") {
                    Text(
                        text = "${idx + 1}.",
                        style = type.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.textSecondary,
                        modifier = Modifier.widthIn(min = 18.dp),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (child is GenuiRenderedNode.Element && child.tag == "List:Item") {
                        for (grand in child.children) {
                            GenuiNodeView(grand, onInvoke)
                        }
                    } else {
                        GenuiNodeView(child, onInvoke)
                    }
                }
            }
        }
    }
}

// MARK: - CodeBlock / Diff / Link

@Composable
internal fun GenuiCodeBlockView(
    node: GenuiRenderedNode.Element,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val context = LocalContext.current
    val textContent = node.props.genuiOptionalString("code") ?: node.plainText
    val lang = node.props.genuiOptionalString("language").orEmpty()
    val headerText = node.props.genuiOptionalString("title")?.takeIf { it.isNotEmpty() } ?: lang
    var copied by remember(textContent) { mutableStateOf(false) }

    val shape = RoundedCornerShape(LodyRadius.md)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.textPrimary.copy(alpha = 0.03f))
            .border(1.dp, colors.borderSubtle, shape),
    ) {
        if (headerText.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = headerText,
                    style = type.footnote,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(LodyRadius.xs))
                        .clickable(role = Role.Button) {
                            copyTextToClipboard(context, textContent)
                            copied = true
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (copied) LodyIcons.Check else LodyIcons.Copy,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(12.dp),
                    )
                    Text(
                        text = if (copied) "Copied" else "Copy",
                        style = type.footnote,
                        color = colors.textSecondary,
                    )
                }
            }
            HorizontalDivider(thickness = 1.dp, color = colors.borderSubtle)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(12.dp),
        ) {
            Text(
                text = textContent,
                style = type.code.copy(fontSize = 12.5.sp, lineHeight = 19.sp),
                color = colors.textPrimary,
            )
        }
    }
}

private enum class DiffOpKind { Same, Removed, Added }
private data class DiffOp(val kind: DiffOpKind, val value: String)

private fun computeLcsDiff(a: List<String>, b: List<String>): List<DiffOp> {
    val m = a.size
    val n = b.size
    if (m * n > 40_000) {
        val out = ArrayList<DiffOp>(2)
        if (m > 0) out.add(DiffOp(DiffOpKind.Removed, a.joinToString("")))
        if (n > 0) out.add(DiffOp(DiffOpKind.Added, b.joinToString("")))
        return out
    }
    val dp = Array(m + 1) { IntArray(n + 1) }
    for (i in m - 1 downTo 0) {
        for (j in n - 1 downTo 0) {
            dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else max(dp[i + 1][j], dp[i][j + 1])
        }
    }
    val ops = ArrayList<DiffOp>(m + n)
    var i = 0
    var j = 0
    while (i < m && j < n) {
        when {
            a[i] == b[j] -> {
                ops.add(DiffOp(DiffOpKind.Same, a[i]))
                i++
                j++
            }
            dp[i + 1][j] >= dp[i][j + 1] -> {
                ops.add(DiffOp(DiffOpKind.Removed, a[i]))
                i++
            }
            else -> {
                ops.add(DiffOp(DiffOpKind.Added, b[j]))
                j++
            }
        }
    }
    while (i < m) ops.add(DiffOp(DiffOpKind.Removed, a[i++]))
    while (j < n) ops.add(DiffOp(DiffOpKind.Added, b[j++]))
    return ops
}

private fun splitWordTokens(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val out = ArrayList<String>()
    var start = 0
    var inSpace = text[0].isWhitespace()
    for (i in 1 until text.length) {
        val ws = text[i].isWhitespace()
        if (ws != inSpace) {
            out.add(text.substring(start, i))
            start = i
            inSpace = ws
        }
    }
    out.add(text.substring(start))
    return out
}

@Composable
internal fun GenuiDiffView(
    props: Map<String, GenuiValue>,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val before = props.genuiString("before")
    val after = props.genuiString("after")
    val title = props.genuiOptionalString("title").orEmpty()
    val mode = props.genuiOptionalString("mode")?.lowercase()
    val isLines = mode == "lines" || before.contains('\n') || after.contains('\n')
    val isMono = props.genuiBool("mono", false) || isLines

    val shape = RoundedCornerShape(LodyRadius.md)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.bgRaised)
            .border(1.dp, colors.borderSubtle, shape),
    ) {
        if (title.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = type.footnote.copy(fontWeight = FontWeight.Medium),
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "−",
                        style = type.micro.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.dangerDefault,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(colors.dangerDefault.copy(alpha = 0.14f))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                    Text(
                        text = "+",
                        style = type.micro.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.successDefault,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(colors.successDefault.copy(alpha = 0.14f))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
            HorizontalDivider(thickness = 1.dp, color = colors.borderSubtle)
        }
        if (isLines) {
            val ops = remember(before, after) { computeLcsDiff(before.split('\n'), after.split('\n')) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 6.dp),
            ) {
                for (op in ops) {
                    val rowBg = when (op.kind) {
                        DiffOpKind.Removed -> colors.dangerDefault.copy(alpha = 0.12f)
                        DiffOpKind.Added -> colors.successDefault.copy(alpha = 0.12f)
                        DiffOpKind.Same -> Color.Transparent
                    }
                    val ink = when (op.kind) {
                        DiffOpKind.Removed -> colors.dangerDefault
                        DiffOpKind.Added -> colors.successDefault
                        DiffOpKind.Same -> colors.textPrimary
                    }
                    val gutter = when (op.kind) {
                        DiffOpKind.Removed -> "−"
                        DiffOpKind.Added -> "+"
                        DiffOpKind.Same -> " "
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(rowBg)
                            .padding(horizontal = 12.dp, vertical = 1.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = gutter,
                            style = type.code.copy(fontSize = 12.sp, lineHeight = 18.sp),
                            color = ink.copy(alpha = 0.7f),
                            modifier = Modifier.width(12.dp),
                        )
                        Text(
                            text = op.value,
                            style = type.code.copy(fontSize = 12.sp, lineHeight = 18.sp),
                            color = ink,
                        )
                    }
                }
            }
        } else {
            val ops = remember(before, after) {
                computeLcsDiff(splitWordTokens(before), splitWordTokens(after))
            }
            val annotated = buildAnnotatedString {
                for (op in ops) {
                    when (op.kind) {
                        DiffOpKind.Same -> append(op.value)
                        DiffOpKind.Removed -> withStyle(
                            SpanStyle(
                                color = colors.dangerDefault,
                                background = colors.dangerDefault.copy(alpha = 0.16f),
                                textDecoration = TextDecoration.LineThrough,
                            ),
                        ) { append(op.value) }
                        DiffOpKind.Added -> withStyle(
                            SpanStyle(
                                color = colors.successDefault,
                                background = colors.successDefault.copy(alpha = 0.16f),
                            ),
                        ) { append(op.value) }
                    }
                }
            }
            Text(
                text = annotated,
                style = if (isMono) {
                    type.code.copy(fontSize = 12.5.sp, lineHeight = 20.sp)
                } else {
                    type.bodySmall.copy(lineHeight = 21.sp)
                },
                color = colors.textPrimary,
                modifier = Modifier.padding(12.dp),
            )
        }
    }
}

private val SafeLinkProtocol = Regex("^(?:https?:|mailto:)", RegexOption.IGNORE_CASE)

@Composable
internal fun GenuiLinkView(
    node: GenuiRenderedNode.Element,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val uriHandler = LocalUriHandler.current
    val rawHref = node.props.genuiString("href").trim()
    val safeHref = rawHref.takeIf { SafeLinkProtocol.containsMatchIn(it) }
    val label = node.plainText.ifEmpty { rawHref }
    if (safeHref == null) {
        Text(
            text = label,
            style = type.bodySmall,
            color = colors.textPrimary,
            modifier = modifier,
        )
        return
    }
    Row(
        modifier = modifier
            .clickable(role = Role.Button) {
                runCatching { uriHandler.openUri(safeHref) }
            },
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = type.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = colors.accentFg,
        )
        Icon(
            imageVector = LodyIcons.ExternalLink,
            contentDescription = null,
            tint = colors.accentFg,
            modifier = Modifier.size(12.dp),
        )
    }
}

// MARK: - Accordion / Accordion:Item

private data class AccordionItemSpec(
    val value: String,
    val title: String,
    val disabled: Boolean,
    val children: List<GenuiRenderedNode>,
)

private fun parseStringListProp(value: GenuiValue?): Set<String>? = when (value) {
    is GenuiValue.Array -> value.items.mapNotNull { item ->
        when (item) {
            is GenuiValue.Text -> item.value
            is GenuiValue.Number -> GenuiNumberFormat.format(item.value)
            else -> null
        }
    }.toSet()
    is GenuiValue.Text -> if (value.value.isNotEmpty()) setOf(value.value) else emptySet()
    else -> null
}

@Composable
internal fun GenuiAccordionView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val items = node.children.mapNotNull { child ->
        if (child !is GenuiRenderedNode.Element || child.tag != "Accordion:Item") return@mapNotNull null
        val title = child.props.genuiOptionalString("title") ?: child.props.genuiOptionalString("label") ?: ""
        val value = child.props.genuiOptionalString("value") ?: title
        if (value.isEmpty() && title.isEmpty()) return@mapNotNull null
        AccordionItemSpec(
            value = value.ifEmpty { title },
            title = title.ifEmpty { value },
            disabled = child.props.genuiBool("disabled", false),
            children = child.children,
        )
    }
    if (items.isEmpty()) return

    val multiple = node.props.genuiBool("multiple", false)
    val controlled = node.props["value"] != null && node.props["value"] !is GenuiValue.Undefined
    val controlledSet = parseStringListProp(node.props["value"]) ?: emptySet()
    val defaultSet = parseStringListProp(node.props["defaultValue"]) ?: emptySet()
    val onChange = node.props.genuiFunction("onChange") ?: node.props.genuiFunction("onValueChange")
    var localOpen by remember(node.props["defaultValue"]) { mutableStateOf(defaultSet) }
    val openSet = if (controlled) controlledSet else localOpen

    val shape = RoundedCornerShape(LodyRadius.md)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.bgRaised)
            .border(1.dp, colors.borderSubtle, shape),
    ) {
        items.forEachIndexed { idx, item ->
            val isOpen = item.value in openSet
            if (idx > 0) {
                HorizontalDivider(thickness = 1.dp, color = colors.borderSubtle)
            }
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(if (item.disabled) 0.45f else 1f)
                        .clickable(enabled = !item.disabled, role = Role.Button) {
                            val nextSet = if (multiple) {
                                if (isOpen) openSet - item.value else openSet + item.value
                            } else {
                                if (isOpen) emptySet() else setOf(item.value)
                            }
                            if (!controlled) localOpen = nextSet
                            onChange?.let {
                                val arg: Any = if (multiple) nextSet.toList() else (nextSet.firstOrNull() ?: "")
                                onInvoke(it, listOf(arg))
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = item.title,
                        style = type.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = LodyIcons.ChevronDown,
                        contentDescription = null,
                        tint = colors.iconSecondary,
                        modifier = Modifier.size(16.dp).rotate(if (isOpen) 0f else -90f),
                    )
                }
                if (isOpen && item.children.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        for (child in item.children) {
                            GenuiNodeView(child, onInvoke)
                        }
                    }
                }
            }
        }
    }
}

// MARK: - Table / Table:Row / Table:Cell

private data class TableCellSpec(
    val align: Alignment,
    val header: Boolean,
    val children: List<GenuiRenderedNode>,
)

private data class TableRowSpec(
    val header: Boolean,
    val selected: Boolean,
    val onClick: GenuiValue.FunctionRef?,
    val cells: List<TableCellSpec>,
)

@Composable
internal fun GenuiTableView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val compact = node.props.genuiBool("compact", false)
    val caption = node.props.genuiOptionalString("caption").orEmpty()

    val rows = node.children.mapNotNull { rowNode ->
        if (rowNode !is GenuiRenderedNode.Element || rowNode.tag != "Table:Row") return@mapNotNull null
        val cells = rowNode.children.mapNotNull { cellNode ->
            if (cellNode !is GenuiRenderedNode.Element || cellNode.tag != "Table:Cell") return@mapNotNull null
            val align = when (cellNode.props.genuiOptionalString("align")?.lowercase()) {
                "center" -> Alignment.Center
                "end", "right" -> Alignment.CenterEnd
                else -> Alignment.CenterStart
            }
            TableCellSpec(
                align = align,
                header = cellNode.props.genuiBool("header", false),
                children = cellNode.children,
            )
        }
        TableRowSpec(
            header = rowNode.props.genuiBool("header", false),
            selected = rowNode.props.genuiBool("selected", false),
            onClick = rowNode.props.genuiFunction("onClick"),
            cells = cells,
        )
    }
    if (rows.isEmpty()) return

    val colCount = rows.maxOfOrNull { it.cells.size } ?: 0
    if (colCount == 0) return

    val padV = if (compact) 6.dp else 9.dp
    val padH = if (compact) 8.dp else 10.dp
    val shape = RoundedCornerShape(LodyRadius.md)

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.bgRaised)
                .border(1.dp, colors.borderSubtle, shape),
        ) {
            val viewportWidthPx = constraints.maxWidth
            val orderedRows = rows.filter { it.header } + rows.filter { !it.header }
            Box(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                Layout(
                    content = {
                        orderedRows.forEachIndexed { rIdx, row ->
                            val rowBg = when {
                                row.header -> colors.textPrimary.copy(alpha = 0.04f)
                                row.selected -> colors.accentSubtle
                                else -> Color.Transparent
                            }
                            val clickableMod = if (!row.header && row.onClick != null) {
                                Modifier.clickable(role = Role.Button) {
                                    onInvoke(row.onClick, emptyList())
                                }
                            } else {
                                Modifier
                            }
                            // Background + divider strip per row (measured to exact full table width).
                            Box(
                                modifier = Modifier
                                    .background(rowBg)
                                    .then(clickableMod),
                            ) {
                                if (rIdx > 0) {
                                    HorizontalDivider(
                                        thickness = 1.dp,
                                        color = colors.borderSubtle,
                                        modifier = Modifier.align(Alignment.TopCenter),
                                    )
                                }
                            }
                            for (cIdx in 0 until colCount) {
                                val cell = row.cells.getOrNull(cIdx)
                                val isHeaderCell = row.header || cell?.header == true
                                Box(
                                    modifier = Modifier
                                        .padding(horizontal = padH, vertical = padV),
                                    contentAlignment = cell?.align ?: Alignment.CenterStart,
                                ) {
                                    if (cell != null) {
                                        val textOnly = cell.children.none { it is GenuiRenderedNode.Element }
                                        if (textOnly) {
                                            Text(
                                                text = cell.children.joinToString("") { it.plainText },
                                                style = if (isHeaderCell) {
                                                    type.footnote.copy(fontWeight = FontWeight.SemiBold)
                                                } else {
                                                    type.footnote
                                                },
                                                color = if (isHeaderCell) colors.textSecondary else colors.textPrimary,
                                            )
                                        } else {
                                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                for (child in cell.children) {
                                                    GenuiNodeView(child, onInvoke)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
                ) { measurables, tableConstraints ->
                    val minColPx = 76.dp.roundToPx()
                    val maxColPx = 220.dp.roundToPx()
                    val rowCount = orderedRows.size
                    val stride = colCount + 1
                    val colWidths = IntArray(colCount) { minColPx }
                    for (r in 0 until rowCount) {
                        val rowBase = r * stride
                        for (c in 0 until colCount) {
                            val intrinsic = runCatching {
                                measurables[rowBase + 1 + c].maxIntrinsicWidth(Int.MAX_VALUE)
                            }.getOrDefault(minColPx)
                            colWidths[c] = max(colWidths[c], intrinsic.coerceIn(minColPx, maxColPx))
                        }
                    }
                    var totalW = colWidths.sum()
                    if (viewportWidthPx > 0 && totalW < viewportWidthPx) {
                        val extra = viewportWidthPx - totalW
                        val perCol = extra / colCount
                        var rem = extra % colCount
                        for (c in 0 until colCount) {
                            colWidths[c] += perCol + if (rem > 0) { rem--; 1 } else 0
                        }
                        totalW = viewportWidthPx
                    }

                    val cellPlaceables = ArrayList<List<androidx.compose.ui.layout.Placeable>>(rowCount)
                    val bgPlaceables = ArrayList<androidx.compose.ui.layout.Placeable>(rowCount)
                    val rowHeights = IntArray(rowCount)
                    for (r in 0 until rowCount) {
                        val rowBase = r * stride
                        val measuredCells = ArrayList<androidx.compose.ui.layout.Placeable>(colCount)
                        var rowH = 0
                        for (c in 0 until colCount) {
                            val p = measurables[rowBase + 1 + c].measure(
                                androidx.compose.ui.unit.Constraints(
                                    minWidth = colWidths[c],
                                    maxWidth = colWidths[c],
                                    minHeight = 0,
                                    maxHeight = tableConstraints.maxHeight,
                                ),
                            )
                            measuredCells.add(p)
                            rowH = max(rowH, p.height)
                        }
                        rowHeights[r] = rowH
                        cellPlaceables.add(measuredCells)
                        bgPlaceables.add(
                            measurables[rowBase].measure(
                                androidx.compose.ui.unit.Constraints.fixed(totalW, rowH),
                            ),
                        )
                    }
                    val totalH = rowHeights.sum()
                    layout(totalW, totalH) {
                        var y = 0
                        for (r in 0 until rowCount) {
                            val rowH = rowHeights[r]
                            bgPlaceables[r].placeRelative(0, y)
                            var x = 0
                            for (c in 0 until colCount) {
                                val p = cellPlaceables[r][c]
                                p.placeRelative(x, y + max(0, (rowH - p.height) / 2))
                                x += colWidths[c]
                            }
                            y += rowH
                        }
                    }
                }
            }
        }
        if (caption.isNotEmpty()) {
            Text(
                text = caption,
                style = type.footnote,
                color = colors.textSecondary,
            )
        }
    }
}

// MARK: - Controls (NumberField, Textarea, SegmentedControl, RadioGroup / Radio)

@Composable
internal fun GenuiNumberFieldView(
    props: Map<String, GenuiValue>,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val label = props.genuiOptionalString("label")
    val minVal = props.genuiOptionalNumber("min")
    val maxVal = props.genuiOptionalNumber("max")
    val rawStep = props.genuiNumber("step", 1.0)
    val step = if (rawStep > 0.0) rawStep else 1.0
    val current = props.genuiOptionalNumber("value") ?: (minVal ?: 0.0)
    val disabled = props.genuiBool("disabled", false)
    val onChange = props.genuiFunction("onChange") ?: props.genuiFunction("onValueChange")
    var localText by remember { mutableStateOf(GenuiNumberFormat.format(current)) }
    LaunchedEffect(current) {
        val formatted = GenuiNumberFormat.format(current)
        if (formatted != localText) localText = formatted
    }

    fun emit(next: Double) {
        var clamped = next
        if (minVal != null) clamped = max(minVal, clamped)
        if (maxVal != null) clamped = min(maxVal, clamped)
        localText = GenuiNumberFormat.format(clamped)
        onChange?.let { onInvoke(it, listOf(clamped)) }
    }

    val shape = RoundedCornerShape(LodyRadius.md)
    GenuiFieldWrap(label = label, modifier = modifier) {
        Row(
            modifier = Modifier
                .heightIn(min = 34.dp)
                .clip(shape)
                .background(colors.bgBase)
                .border(1.dp, colors.borderDefault, shape)
                .alpha(if (disabled) 0.45f else 1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(width = 34.dp, height = 34.dp)
                    .clickable(enabled = !disabled && (minVal == null || current > minVal), role = Role.Button) {
                        emit(current - step)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "−", style = type.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = colors.textPrimary)
            }
            Box(
                modifier = Modifier
                    .widthIn(min = 48.dp, max = 88.dp)
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicTextField(
                    value = localText,
                    onValueChange = { next ->
                        localText = next
                        val parsed = next.trim().toDoubleOrNull()
                        if (parsed != null && parsed.isFinite()) {
                            var clamped = parsed
                            if (minVal != null) clamped = max(minVal, clamped)
                            if (maxVal != null) clamped = min(maxVal, clamped)
                            onChange?.let { onInvoke(it, listOf(clamped)) }
                        }
                    },
                    enabled = !disabled,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    textStyle = type.bodySmall.copy(
                        color = colors.textPrimary,
                        textAlign = TextAlign.Center,
                        fontFeatureSettings = "tnum",
                    ),
                    cursorBrush = SolidColor(colors.accentDefault),
                )
            }
            Box(
                modifier = Modifier
                    .size(width = 34.dp, height = 34.dp)
                    .clickable(enabled = !disabled && (maxVal == null || current < maxVal), role = Role.Button) {
                        emit(current + step)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "+", style = type.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = colors.textPrimary)
            }
        }
    }
}

@Composable
internal fun GenuiTextareaView(
    props: Map<String, GenuiValue>,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val label = props.genuiOptionalString("label")
    val value = props.genuiString("value")
    val placeholder = props.genuiOptionalString("placeholder").orEmpty()
    val rows = props.genuiNumber("rows", 3.0).roundToInt().coerceIn(2, 12)
    val disabled = props.genuiBool("disabled", false)
    val onChange = props.genuiFunction("onChange") ?: props.genuiFunction("onValueChange")
    var localText by remember { mutableStateOf(value) }
    var focused by remember { mutableStateOf(false) }

    LaunchedEffect(value) {
        if (value != localText) localText = value
    }

    val shape = RoundedCornerShape(LodyRadius.md)
    val borderColor = if (focused) colors.accentDefault else colors.borderDefault
    GenuiFieldWrap(label = label, modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = (rows * 22 + 16).dp)
                .clip(shape)
                .background(colors.bgBase)
                .border(1.dp, borderColor, shape)
                .alpha(if (disabled) 0.5f else 1f)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            contentAlignment = Alignment.TopStart,
        ) {
            BasicTextField(
                value = localText,
                onValueChange = { next ->
                    localText = next
                    onChange?.let { onInvoke(it, listOf(next)) }
                },
                enabled = !disabled,
                minLines = rows,
                maxLines = max(rows, 12),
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
                        )
                    }
                    inner()
                },
            )
        }
    }
}

@Composable
internal fun GenuiSegmentedControlView(
    props: Map<String, GenuiValue>,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val options = parseGenuiOptions(props)
    if (options.isEmpty()) return
    val currentValue = props.genuiString("value")
    val block = props.genuiBool("block", false)
    val disabled = props.genuiBool("disabled", false)
    val onChange = props.genuiFunction("onChange") ?: props.genuiFunction("onValueChange")
    val containerShape = RoundedCornerShape(LodyRadius.md)
    val itemShape = RoundedCornerShape(LodyRadius.sm)

    Row(
        modifier = modifier
            .then(if (block) Modifier.fillMaxWidth() else Modifier.horizontalScroll(rememberScrollState()))
            .clip(containerShape)
            .background(colors.fillSecondary)
            .border(1.dp, colors.borderSubtle, containerShape)
            .alpha(if (disabled) 0.45f else 1f)
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (option in options) {
            val selected = option.value == currentValue
            val itemDisabled = disabled || option.disabled
            Box(
                modifier = Modifier
                    .then(if (block) Modifier.weight(1f) else Modifier)
                    .heightIn(min = 28.dp)
                    .clip(itemShape)
                    .background(if (selected) colors.bgRaised else Color.Transparent)
                    .then(
                        if (selected) Modifier.border(1.dp, colors.borderSubtle, itemShape) else Modifier,
                    )
                    .alpha(if (option.disabled && !disabled) 0.45f else 1f)
                    .clickable(enabled = !itemDisabled, role = Role.RadioButton) {
                        onChange?.let { onInvoke(it, listOf(option.rawValue)) }
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = option.label,
                    style = type.footnote.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (selected) colors.textPrimary else colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun GenuiRadioGroupView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val props = node.props
    val label = props.genuiOptionalString("label")
    val currentValue = props.genuiString("value")
    val disabled = props.genuiBool("disabled", false)
    val isRow = props.genuiOptionalString("direction")?.lowercase() == "row"
    val onChange = props.genuiFunction("onChange") ?: props.genuiFunction("onValueChange")

    val fromProps = parseGenuiOptions(props)
    val fromChildren = node.children.mapNotNull { child ->
        if (child !is GenuiRenderedNode.Element || child.tag != "Radio") return@mapNotNull null
        val valStr = child.props.genuiString("value")
        val rawVal: Any = when (val rv = child.props["value"]) {
            is GenuiValue.Number -> rv.value
            is GenuiValue.Bool -> rv.value
            else -> valStr
        }
        val optLabel = child.plainText.ifEmpty { child.props.genuiOptionalString("label") ?: valStr }
        GenuiChoiceOption(
            value = valStr,
            rawValue = rawVal,
            label = optLabel,
            disabled = child.props.genuiBool("disabled", false),
        )
    }
    val options = fromProps + fromChildren
    if (options.isEmpty()) return

    GenuiFieldWrap(label = label, modifier = modifier) {
        val content: @Composable () -> Unit = {
            for (option in options) {
                val selected = option.value == currentValue
                val itemDisabled = disabled || option.disabled
                Row(
                    modifier = Modifier
                        .alpha(if (itemDisabled) 0.45f else 1f)
                        .clickable(enabled = !itemDisabled, role = Role.RadioButton) {
                            onChange?.let { onInvoke(it, listOf(option.rawValue)) }
                        }
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                        RadioButton(
                            selected = selected,
                            onClick = if (itemDisabled) null else ({ onChange?.let { onInvoke(it, listOf(option.rawValue)) } }),
                            enabled = !itemDisabled,
                            colors = RadioButtonDefaults.colors(
                                selectedColor = colors.accentDefault,
                                unselectedColor = colors.borderStrong,
                            ),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Text(
                        text = option.label,
                        style = type.bodySmall,
                        color = colors.textPrimary,
                    )
                }
            }
        }
        if (isRow) {
            GenuiFlexRow(gap = 12.dp, align = "center", justify = "start", wrap = true) { content() }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
        }
    }
}

@Composable
internal fun GenuiStandaloneRadioView(
    node: GenuiRenderedNode.Element,
    modifier: Modifier = Modifier,
) {
    val label = node.plainText.ifEmpty { node.props.genuiOptionalString("label") ?: node.props.genuiString("value") }
    Text(
        text = label,
        style = LodyTheme.typography.bodySmall,
        color = LodyTheme.colors.textPrimary,
        modifier = modifier,
    )
}

// MARK: - Chart (bar / line / pie)

private data class ChartSeriesSpec(
    val dataKey: String,
    val label: String,
    val kind: String,
    val tone: GenuiSeriesTone,
    val valuePrefix: String,
    val valueSuffix: String,
)

private val ChartDefaultTones = listOf(
    GenuiSeriesTone.Teal,
    GenuiSeriesTone.Slate,
    GenuiSeriesTone.Accent,
    GenuiSeriesTone.Warning,
    GenuiSeriesTone.Danger,
    GenuiSeriesTone.Success,
)

private fun formatChartNum(v: Double): String {
    if (!v.isFinite()) return "0"
    val absVal = abs(v)
    return when {
        absVal >= 1_000_000_000 -> "${round(v / 100_000_000) / 10.0}B"
        absVal >= 1_000_000 -> "${round(v / 100_000) / 10.0}M"
        absVal >= 10_000 -> "${round(v / 100) / 10.0}k"
        else -> GenuiNumberFormat.format(round(v * 100.0) / 100.0)
    }
}

@Composable
internal fun GenuiChartView(
    props: Map<String, GenuiValue>,
    onInvoke: GenuiInvokeHandler,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val kind = when (props.genuiOptionalString("type")?.lowercase()) {
        "line" -> "line"
        "pie" -> "pie"
        else -> "bar"
    }
    val title = props.genuiOptionalString("title")
    val subtitle = props.genuiOptionalString("subtitle")
    val caption = props.genuiOptionalString("caption")
    val xKey = props.genuiOptionalString("xKey")?.takeIf { it.isNotEmpty() } ?: "name"
    val valuePrefix = props.genuiOptionalString("valuePrefix").orEmpty()
    val valueSuffix = props.genuiOptionalString("valueSuffix").orEmpty()
    val showDots = props.genuiBool("showDots", true)
    val chartHeight = props.genuiNumber("height", 190.0).coerceIn(110.0, 360.0).dp
    val controlledSelected = props.genuiOptionalNumber("selectedIndex")?.roundToInt()
    val onSelect = props.genuiFunction("onSelect")

    val rows = props.genuiArray("data").orEmpty().mapNotNull { (it as? GenuiValue.Obj)?.fields }
    val rawSeries = props.genuiArray("series").orEmpty().mapIndexedNotNull { idx, item ->
        val obj = (item as? GenuiValue.Obj)?.fields ?: return@mapIndexedNotNull null
        val dataKey = obj.genuiOptionalString("dataKey") ?: obj.genuiOptionalString("key") ?: return@mapIndexedNotNull null
        val label = obj.genuiOptionalString("label") ?: dataKey
        val sKind = obj.genuiOptionalString("type")?.lowercase() ?: if (kind == "line") "line" else "bar"
        val tone = GenuiSeriesTone.parse(
            obj.genuiOptionalString("tone") ?: obj.genuiOptionalString("color"),
            ChartDefaultTones[idx % ChartDefaultTones.size],
        )
        ChartSeriesSpec(
            dataKey = dataKey,
            label = label,
            kind = sKind,
            tone = tone,
            valuePrefix = obj.genuiOptionalString("valuePrefix") ?: valuePrefix,
            valueSuffix = obj.genuiOptionalString("valueSuffix") ?: valueSuffix,
        )
    }
    val series = if (rawSeries.isNotEmpty()) {
        rawSeries
    } else {
        val sample = rows.firstOrNull().orEmpty()
        val numericKeys = sample.entries.filter { (k, v) -> k != xKey && v is GenuiValue.Number }.map { it.key }
        numericKeys.mapIndexed { idx, key ->
            ChartSeriesSpec(
                dataKey = key,
                label = key,
                kind = if (kind == "line") "line" else "bar",
                tone = ChartDefaultTones[idx % ChartDefaultTones.size],
                valuePrefix = valuePrefix,
                valueSuffix = valueSuffix,
            )
        }
    }

    var localSelected by remember { mutableIntStateOf(-1) }
    val selectedIdx = controlledSelected ?: localSelected
    val seriesColors = series.map { genuiSeriesFillColor(it.tone) }
    val sliceColors = List(max(1, rows.size)) { idx ->
        val rowTone = rows.getOrNull(idx)?.genuiOptionalString("tone")
        genuiSeriesFillColor(GenuiSeriesTone.parse(rowTone, ChartDefaultTones[idx % ChartDefaultTones.size]))
    }

    val body: @Composable () -> Unit = {
        if (rows.isEmpty() || series.isEmpty()) {
            Text(
                text = "No data",
                style = type.footnote,
                color = colors.textSecondary,
                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                textAlign = TextAlign.Center,
            )
        } else if (kind == "pie") {
            val s0 = series.first()
            val values = rows.map { max(0.0, it.genuiNumber(s0.dataKey, 0.0)) }
            val total = values.sum().takeIf { it > 0.0 } ?: 1.0
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Canvas(
                    modifier = Modifier
                        .size(132.dp)
                        .pointerInput(rows.size, values) {
                            detectTapGestures { offset ->
                                val cx = size.width / 2f
                                val cy = size.height / 2f
                                val dist = hypot(offset.x - cx, offset.y - cy)
                                if (dist > min(cx, cy)) return@detectTapGestures
                                var deg = Math.toDegrees(atan2((offset.y - cy).toDouble(), (offset.x - cx).toDouble())) + 90.0
                                if (deg < 0) deg += 360.0
                                var acc = 0.0
                                for (i in values.indices) {
                                    val sweep = (values[i] / total) * 360.0
                                    if (deg >= acc && deg <= acc + sweep) {
                                        localSelected = i
                                        onSelect?.let { onInvoke(it, listOf(i)) }
                                        break
                                    }
                                    acc += sweep
                                }
                            }
                        },
                ) {
                    val strokeW = size.minDimension * 0.24f
                    val inset = strokeW / 2f + 2f
                    val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
                    var startDeg = -90f
                    values.forEachIndexed { idx, v ->
                        val sweep = ((v / total) * 360.0).toFloat()
                        if (sweep > 0.2f) {
                            val isSel = selectedIdx == idx
                            drawArc(
                                color = sliceColors[idx],
                                startAngle = startDeg,
                                sweepAngle = max(0.5f, sweep - 1.5f),
                                useCenter = false,
                                topLeft = Offset(inset, inset),
                                size = arcSize,
                                style = Stroke(width = if (isSel) strokeW + 3f else strokeW, cap = StrokeCap.Butt),
                            )
                        }
                        startDeg += sweep
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    rows.forEachIndexed { idx, row ->
                        val v = values[idx]
                        val pct = ((v / total) * 100.0).roundToInt()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (selectedIdx == idx) colors.fillSecondary else Color.Transparent)
                                .clickable {
                                    localSelected = idx
                                    onSelect?.let { onInvoke(it, listOf(idx)) }
                                }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(sliceColors[idx]),
                            )
                            Text(
                                text = row.genuiString(xKey, "${idx + 1}"),
                                style = type.footnote,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${s0.valuePrefix}${formatChartNum(v)}${s0.valueSuffix}",
                                style = type.footnote.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                                color = colors.textPrimary,
                            )
                            Text(
                                text = "$pct%",
                                style = type.micro.copy(fontFeatureSettings = "tnum"),
                                color = colors.textSecondary,
                                modifier = Modifier.widthIn(min = 30.dp),
                                textAlign = TextAlign.End,
                            )
                        }
                    }
                }
            }
        } else {
            val allVals = rows.flatMap { r -> series.map { r.genuiNumber(it.dataKey, 0.0) } }
            val minData = min(0.0, allVals.minOrNull() ?: 0.0)
            val maxData = max(1.0, allVals.maxOrNull() ?: 1.0)
            val range = max(1e-6, maxData - minData)
            val gridColor = colors.borderSubtle
            val highlightBg = colors.textPrimary.copy(alpha = 0.06f)

            if (series.size > 1 || selectedIdx in rows.indices) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GenuiFlexRow(gap = 10.dp, align = "center", justify = "start", wrap = true) {
                        series.forEachIndexed { idx, s ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(seriesColors[idx]),
                                )
                                Text(text = s.label, style = type.micro, color = colors.textSecondary)
                            }
                        }
                    }
                    if (selectedIdx in rows.indices) {
                        val row = rows[selectedIdx]
                        val readout = series.joinToString(" · ") { s ->
                            "${s.valuePrefix}${formatChartNum(row.genuiNumber(s.dataKey, 0.0))}${s.valueSuffix}"
                        }
                        Text(
                            text = "${row.genuiString(xKey)}: $readout",
                            style = type.micro.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(chartHeight),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column(
                        modifier = Modifier.height(chartHeight),
                        verticalArrangement = Arrangement.SpaceBetween,
                        horizontalAlignment = Alignment.End,
                    ) {
                        val ticks = listOf(maxData, minData + range * 0.5, minData)
                        for (tick in ticks) {
                            Text(
                                text = "${series.first().valuePrefix}${formatChartNum(tick)}${series.first().valueSuffix}",
                                style = type.micro.copy(fontFeatureSettings = "tnum"),
                                color = colors.textTertiary,
                                maxLines = 1,
                            )
                        }
                    }
                    Canvas(
                        modifier = Modifier
                            .weight(1f)
                            .height(chartHeight)
                            .pointerInput(rows.size) {
                                detectTapGestures { offset ->
                                    if (rows.isEmpty() || size.width <= 0) return@detectTapGestures
                                    val idx = ((offset.x / size.width) * rows.size).toInt().coerceIn(0, rows.size - 1)
                                    localSelected = idx
                                    onSelect?.let { onInvoke(it, listOf(idx)) }
                                }
                            },
                    ) {
                        val padTop = 8f
                        val padBottom = 8f
                        val plotH = max(1f, size.height - padTop - padBottom)
                        fun yOf(v: Double): Float = padTop + plotH * (1f - ((v - minData) / range).toFloat())
                        val zeroY = yOf(0.0).coerceIn(padTop, size.height - padBottom)

                        // Horizontal gridlines
                        for (t in 0..2) {
                            val gy = padTop + plotH * (t / 2f)
                            drawLine(gridColor, Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1f)
                        }

                        val slotW = size.width / rows.size.toFloat()
                        if (selectedIdx in rows.indices) {
                            drawRoundRect(
                                color = highlightBg,
                                topLeft = Offset(selectedIdx * slotW + 2f, padTop),
                                size = Size(max(2f, slotW - 4f), plotH),
                                cornerRadius = CornerRadius(6f, 6f),
                            )
                        }

                        val barSeries = series.withIndex().filter { it.value.kind != "line" }
                        if (barSeries.isNotEmpty()) {
                            val groupW = slotW * 0.72f
                            val barGap = if (barSeries.size > 1) 3f else 0f
                            val barW = max(4f, (groupW - barGap * (barSeries.size - 1)) / barSeries.size)
                            rows.forEachIndexed { rIdx, row ->
                                val groupStart = rIdx * slotW + (slotW - groupW) / 2f
                                barSeries.forEachIndexed { bIdx, (sIdx, s) ->
                                    val v = row.genuiNumber(s.dataKey, 0.0)
                                    val yVal = yOf(v)
                                    val top = min(yVal, zeroY)
                                    val h = max(2f, abs(zeroY - yVal))
                                    val x = groupStart + bIdx * (barW + barGap)
                                    drawRoundRect(
                                        color = seriesColors[sIdx],
                                        topLeft = Offset(x, top),
                                        size = Size(barW, h),
                                        cornerRadius = CornerRadius(min(5f, barW / 2f), min(5f, barW / 2f)),
                                    )
                                }
                            }
                        }

                        val lineSeries = series.withIndex().filter { it.value.kind == "line" }
                        for ((sIdx, s) in lineSeries) {
                            val path = Path()
                            val pts = rows.mapIndexed { rIdx, row ->
                                val x = if (rows.size == 1) size.width / 2f else (rIdx + 0.5f) * slotW
                                val y = yOf(row.genuiNumber(s.dataKey, 0.0))
                                Offset(x, y)
                            }
                            pts.forEachIndexed { idx, pt ->
                                if (idx == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
                            }
                            drawPath(
                                path = path,
                                color = seriesColors[sIdx],
                                style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                            )
                            if (showDots) {
                                pts.forEachIndexed { idx, pt ->
                                    val r = if (idx == selectedIdx) 5.dp.toPx() else 3.5.dp.toPx()
                                    drawCircle(color = seriesColors[sIdx], radius = r, center = pt)
                                }
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 36.dp),
                    horizontalArrangement = Arrangement.SpaceAround,
                ) {
                    val step = max(1, (rows.size + 5) / 6)
                    rows.forEachIndexed { idx, row ->
                        if (idx % step == 0 || idx == rows.lastIndex) {
                            Text(
                                text = row.genuiString(xKey),
                                style = type.micro,
                                color = if (idx == selectedIdx) colors.textPrimary else colors.textTertiary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    if (!title.isNullOrEmpty() || !subtitle.isNullOrEmpty() || !caption.isNullOrEmpty()) {
        GenuiCardFrame(title = title, subtitle = subtitle, caption = caption, modifier = modifier) {
            body()
        }
    } else {
        Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(LodySpacing.xs)) {
            body()
        }
    }
}
