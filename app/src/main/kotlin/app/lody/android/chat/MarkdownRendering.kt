package app.lody.android.chat

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.isUnspecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.lody.android.R
import app.lody.android.designsystem.LodyIconButton
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyMonoFontFamily
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTheme
import com.mikepenz.markdown.annotator.annotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.compose.LocalMarkdownColors
import com.mikepenz.markdown.compose.LocalMarkdownExtendedSpans
import com.mikepenz.markdown.compose.LocalMarkdownInlineContent
import com.mikepenz.markdown.compose.components.MarkdownComponentModel
import com.mikepenz.markdown.compose.components.MarkdownComponents
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownCodeBlock
import com.mikepenz.markdown.compose.elements.MarkdownCodeFence
import com.mikepenz.markdown.compose.elements.MarkdownListItems
import com.mikepenz.markdown.compose.elements.MarkdownTableBasicText
import com.mikepenz.markdown.compose.elements.listDepth
import com.mikepenz.markdown.compose.elements.material.MarkdownBasicText
import com.mikepenz.markdown.compose.extendedspans.ExtendedSpanPainter
import com.mikepenz.markdown.compose.extendedspans.ExtendedSpans
import com.mikepenz.markdown.compose.extendedspans.SpanDrawInstructions
import com.mikepenz.markdown.compose.extendedspans.drawBehind
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.MarkdownAnnotator
import com.mikepenz.markdown.model.MarkdownDimens
import com.mikepenz.markdown.model.MarkdownExtendedSpans
import com.mikepenz.markdown.model.MarkdownInlineContent
import com.mikepenz.markdown.model.MarkdownPadding
import com.mikepenz.markdown.model.MarkdownTypography
import com.mikepenz.markdown.model.markdownDimens
import com.mikepenz.markdown.model.markdownExtendedSpans
import com.mikepenz.markdown.model.markdownPadding
import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.BoldHighlight
import dev.snipme.highlights.model.ColorHighlight
import dev.snipme.highlights.model.SyntaxLanguage
import dev.snipme.highlights.model.SyntaxTheme
import dev.snipme.highlights.model.SyntaxThemes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMTokenTypes

/**
 * Extracts CommonMark inline code text from a `CODE_SPAN` AST node without unescaping backslashes
 * or injecting synthetic padding spaces. Collapses line endings to spaces and strips one matching
 * leading/trailing space when the span contains non-space characters (CommonMark §6.1).
 */
internal fun extractInlineCodeText(content: String, codeSpanNode: ASTNode): String {
    val children = codeSpanNode.children
    val raw = if (children.size >= 2) {
        val start = children.first().endOffset.coerceIn(0, content.length)
        val end = children.last().startOffset.coerceIn(start, content.length)
        content.substring(start, end)
    } else {
        codeSpanNode.getTextInNode(content).toString().trim('`')
    }
    val normalized = raw.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ')
    return if (
        normalized.length >= 2 &&
        normalized.startsWith(' ') &&
        normalized.endsWith(' ') &&
        normalized.any { it != ' ' }
    ) {
        normalized.substring(1, normalized.length - 1)
    } else {
        normalized
    }
}

/**
 * Renders file links via [rememberFileLinkMarkdown] and ordinary inline code spans with scaled
 * monospace typography (`0.88.em`) and a subtle rounded pill background without extra spaces.
 */
@Composable
internal fun rememberLodyMarkdownAnnotator(): Pair<MarkdownAnnotator, MarkdownInlineContent> {
    val colors = LodyTheme.colors
    val pillColor = remember(colors.codeInlineBg) {
        colors.codeInlineBg.copy(alpha = colors.codeInlineBg.alpha * 0.76f)
    }
    val inlineCodeStyle = remember(pillColor) {
        SpanStyle(
            fontFamily = LodyMonoFontFamily,
            fontSize = 0.88.em,
            fontWeight = FontWeight.Normal,
            letterSpacing = 0.sp,
            background = pillColor,
        )
    }
    val linkedInlineCodeStyle = remember {
        SpanStyle(
            fontFamily = LodyMonoFontFamily,
            fontSize = 0.88.em,
            letterSpacing = 0.sp,
        )
    }
    val handler = remember<AnnotatedString.Builder.(String, Boolean) -> Boolean>(inlineCodeStyle, linkedInlineCodeStyle) {
        { code, insideLink ->
            pushStyle(if (insideLink) linkedInlineCodeStyle else inlineCodeStyle)
            append(code)
            pop()
            true
        }
    }
    return rememberFileLinkMarkdown(
        inlineCodeStyle = inlineCodeStyle,
        onInlineCode = handler,
    )
}

/**
 * Draws per-line rounded pill backgrounds behind spans that carry `SpanStyle(background = …)`.
 * Uses per-line glyph bounding boxes (`flattenForFullParagraphs = false`) so multi-line inline code
 * in narrow table cells keeps tight per-line pills rather than expanding into one full-width box.
 */
private class LodyInlineCodeSpanPainter : ExtendedSpanPainter() {
    private val path = Path()

    override fun decorate(
        span: SpanStyle,
        start: Int,
        end: Int,
        text: AnnotatedString,
        builder: AnnotatedString.Builder,
    ): SpanStyle {
        if (span.background.isUnspecified) return span
        builder.addStringAnnotation(TAG, annotation = span.background.value.toString(), start = start, end = end)
        return span.copy(background = Color.Unspecified)
    }

    override fun decorate(
        linkAnnotation: LinkAnnotation,
        start: Int,
        end: Int,
        text: AnnotatedString,
        builder: AnnotatedString.Builder,
    ): LinkAnnotation = linkAnnotation

    override fun drawInstructionsFor(layoutResult: TextLayoutResult, color: Color?): SpanDrawInstructions {
        val text = layoutResult.layoutInput.text
        val annotations = text.getStringAnnotations(TAG, start = 0, end = text.length)
        if (annotations.isEmpty()) return SpanDrawInstructions {}

        return SpanDrawInstructions {
            val horizontalPad = 2.dp.toPx()
            val maxVerticalInset = 2.dp.toPx()
            val radius = CornerRadius(4.dp.toPx())
            val textLength = layoutResult.layoutInput.text.length

            for (annotation in annotations) {
                if (annotation.start < 0 || annotation.end <= annotation.start || annotation.end > textLength) continue
                val background = annotation.item.toULongOrNull()?.let { Color(it) } ?: continue
                val firstLine = layoutResult.getLineForOffset(annotation.start)
                val lastLine = layoutResult.getLineForOffset(annotation.end - 1)
                for (line in firstLine..lastLine) {
                    if (line >= layoutResult.lineCount) break
                    val start = maxOf(annotation.start, layoutResult.getLineStart(line))
                    val end = minOf(annotation.end, layoutResult.getLineEnd(line, visibleEnd = true))
                    if (end <= start) continue
                    val startBox = layoutResult.getBoundingBox(start)
                    val lastOffset = if (end - 1 > start && text[end - 1].isLowSurrogate()) end - 2 else end - 1
                    val endBox = layoutResult.getBoundingBox(lastOffset)
                    val left = minOf(startBox.left, endBox.left) - horizontalPad
                    val right = maxOf(startBox.right, endBox.right) + horizontalPad
                    val lineTop = layoutResult.getLineTop(line)
                    val lineBottom = layoutResult.getLineBottom(line)
                    val inset = minOf(maxVerticalInset, (lineBottom - lineTop) * 0.15f)
                    val top = lineTop + inset
                    val bottom = lineBottom - inset
                    if (right <= left || bottom - top < 1f) continue
                    path.rewind()
                    path.addRoundRect(
                        RoundRect(
                            left = left,
                            top = top,
                            right = right,
                            bottom = bottom,
                            cornerRadius = radius,
                        ),
                    )
                    drawPath(path = path, color = background, style = Fill)
                }
            }
        }
    }

    private companion object {
        const val TAG = "lody_inline_code_bg"
    }
}

@Composable
internal fun rememberLodyMarkdownExtendedSpans(): MarkdownExtendedSpans {
    val provider = remember<@Composable () -> ExtendedSpans> {
        { remember { ExtendedSpans(LodyInlineCodeSpanPainter()) } }
    }
    return markdownExtendedSpans(provider)
}

@Composable
internal fun lodyMarkdownTypography(secondary: Boolean): MarkdownTypography {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val body = if (secondary) type.callout.copy(lineHeight = 22.sp) else type.reading.copy(lineHeight = 24.sp)
    return markdownTypography(
        h1 = if (secondary) type.title.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold)
        else type.title.copy(fontWeight = FontWeight.SemiBold),
        h2 = type.headline.copy(
            fontSize = if (secondary) 17.sp else 18.sp,
            lineHeight = if (secondary) 23.sp else 24.sp,
            fontWeight = FontWeight.SemiBold,
        ),
        h3 = type.bodyEmphasis.copy(
            fontSize = if (secondary) 16.sp else 17.sp,
            lineHeight = if (secondary) 22.sp else 23.sp,
            fontWeight = FontWeight.SemiBold,
        ),
        h4 = type.bodyEmphasis.copy(
            fontSize = if (secondary) 15.sp else 16.sp,
            fontWeight = FontWeight.SemiBold,
        ),
        h5 = type.subhead.copy(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold),
        h6 = type.subhead.copy(fontWeight = FontWeight.SemiBold, color = colors.textSecondary),
        text = body,
        code = type.code,
        inlineCode = TextStyle(fontFamily = type.code.fontFamily, fontSize = 0.88.em, letterSpacing = 0.sp),
        quote = body.copy(color = colors.textSecondary),
        paragraph = body,
        ordered = body,
        bullet = body,
        list = body,
        textLink = TextLinkStyles(style = SpanStyle(color = colors.textLink)),
        table = type.bodySmall,
    )
}

@Composable
internal fun lodyMarkdownPadding(): MarkdownPadding = markdownPadding(
    block = LodySpacing.xs,
    list = LodySpacing.xxs,
    listItemTop = 3.dp,
    listItemBottom = 3.dp,
    listIndent = LodySpacing.lg,
    blockQuote = PaddingValues(start = LodySpacing.md, top = LodySpacing.xxs, bottom = LodySpacing.xxs),
    blockQuoteBar = PaddingValues.Absolute(left = 0.dp, top = 2.dp, right = 0.dp, bottom = 2.dp),
)

@Composable
internal fun lodyMarkdownDimens(): MarkdownDimens = markdownDimens(
    blockQuoteThickness = 3.dp,
    codeBackgroundCornerSize = LodyRadius.lg,
    tableCornerSize = LodyRadius.lg,
)

internal fun lodyMarkdownComponents(secondary: Boolean): MarkdownComponents = markdownComponents(
    codeFence = { model ->
        MarkdownCodeFence(model.content, model.node, model.typography.code) { code, language, style ->
            LodyMarkdownCodeCard(code = code, language = language, style = style)
        }
    },
    codeBlock = { model ->
        MarkdownCodeBlock(model.content, model.node, model.typography.code) { code, language, style ->
            LodyMarkdownCodeCard(code = code, language = language, style = style)
        }
    },
    table = { model ->
        LodyMarkdownTable(
            content = model.content,
            node = model.node,
            style = model.typography.table,
            interactive = true,
        )
    },
    orderedList = { model -> LodyMarkdownOrderedList(model, secondary = secondary) },
    unorderedList = { model -> LodyMarkdownBulletList(model, secondary = secondary) },
)

internal enum class MarkdownBlockKind { Heading, Table, CodeFence, Other }

internal data class MarkdownBlockSpacing(val topDp: Int, val bottomDp: Int)

private val atxHeadingRegex = Regex("^#{1,6}(?:[ \\t]+.*|\$)")
private val setextUnderlineRegex = Regex("^(?:={2,}|-{2,})\$")
private val tableSeparatorCellRegex = Regex("^:?-+:?\$")

private fun isGfmTableSeparator(line: String): Boolean {
    if ('|' !in line) return false
    val stripped = line.trim().removePrefix("|").removeSuffix("|")
    val cells = stripped.split('|')
    return cells.isNotEmpty() && cells.all { it.trim().matches(tableSeparatorCellRegex) }
}

internal fun markdownBlockKind(block: String): MarkdownBlockKind {
    val trimmed = block.trim()
    if (trimmed.isEmpty()) return MarkdownBlockKind.Other
    if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) return MarkdownBlockKind.CodeFence
    val lines = trimmed.lines()
    val first = lines.first().trim()
    if (atxHeadingRegex.matches(first)) return MarkdownBlockKind.Heading
    if (lines.size >= 2 && '|' in first && isGfmTableSeparator(lines[1])) {
        return MarkdownBlockKind.Table
    }
    if (
        lines.size >= 2 &&
        first.isNotEmpty() &&
        !first.startsWith(">") &&
        !first.startsWith("-") &&
        !first.startsWith("*") &&
        !first.startsWith("+") &&
        lines.last().trim().matches(setextUnderlineRegex)
    ) {
        return MarkdownBlockKind.Heading
    }
    return MarkdownBlockKind.Other
}

/**
 * Mirrors iOS `ChatMarkdownTheme` block rhythm: headings open a clearer section gap above and hug
 * the content below, tables/code cards breathe slightly on both sides, and paragraphs keep 8 dp.
 */
internal fun markdownBlockSpacing(
    blocks: List<String>,
    index: Int,
    trailingBottomDp: Int = 12,
): MarkdownBlockSpacing {
    val kind = markdownBlockKind(blocks[index])
    val isFirst = index == 0
    val isLast = index == blocks.lastIndex
    val topDp = when {
        !isFirst && kind == MarkdownBlockKind.Heading -> 8
        !isFirst && (kind == MarkdownBlockKind.Table || kind == MarkdownBlockKind.CodeFence) -> 4
        else -> 0
    }
    val bottomDp = when {
        isLast -> trailingBottomDp
        kind == MarkdownBlockKind.Heading -> 4
        kind == MarkdownBlockKind.Table || kind == MarkdownBlockKind.CodeFence -> 12
        else -> 8
    }
    return MarkdownBlockSpacing(topDp = topDp, bottomDp = bottomDp)
}

internal enum class MarkdownTableAlignment { Start, Center, End }

internal data class ParsedMarkdownTable(
    val header: List<ASTNode?>,
    val rows: List<List<ASTNode?>>,
    val alignments: List<MarkdownTableAlignment>,
    val columnCount: Int,
)

internal fun extractMarkdownTable(content: String, node: ASTNode): ParsedMarkdownTable? {
    val headerCells = node.findChildOfType(GFMElementTypes.HEADER)
        ?.children
        ?.filter { it.type == GFMTokenTypes.CELL }
        .orEmpty()
    val bodyRows = node.children
        .filter { it.type == GFMElementTypes.ROW }
        .map { row -> row.children.filter { it.type == GFMTokenTypes.CELL } }
    val columnCount = maxOf(headerCells.size, bodyRows.maxOfOrNull { it.size } ?: 0)
    if (columnCount == 0) return null

    val separatorText = node.findChildOfType(GFMTokenTypes.TABLE_SEPARATOR)
        ?.getTextInNode(content)
        ?.toString()
        ?.trim()
        .orEmpty()
    val parsedAlignments = if (separatorText.isEmpty()) {
        emptyList()
    } else {
        separatorText.split('|')
            .let { parts ->
                var start = 0
                var end = parts.size
                if (start < end && parts[start].isBlank()) start++
                if (end > start && parts[end - 1].isBlank()) end--
                parts.subList(start, end)
            }
            .map { cell ->
                val spec = cell.trim()
                val left = spec.startsWith(':')
                val right = spec.endsWith(':')
                when {
                    left && right -> MarkdownTableAlignment.Center
                    right -> MarkdownTableAlignment.End
                    else -> MarkdownTableAlignment.Start
                }
            }
    }

    val paddedHeader = List(columnCount) { index -> headerCells.getOrNull(index) }
    val paddedRows = bodyRows.map { row -> List(columnCount) { index -> row.getOrNull(index) } }
    val paddedAlignments = List(columnCount) { index -> parsedAlignments.getOrNull(index) ?: MarkdownTableAlignment.Start }
    return ParsedMarkdownTable(
        header = paddedHeader,
        rows = paddedRows,
        alignments = paddedAlignments,
        columnCount = columnCount,
    )
}

/** True when this node or any descendant is a Markdown image (`![alt](url)`). */
internal fun ASTNode.containsImage(): Boolean =
    type == MarkdownElementTypes.IMAGE || children.any { it.containsImage() }

/**
 * Interactive links become separate semantics nodes inside a text; a traversal group keeps them in
 * source order for TalkBack, as the library's `MarkdownText` does. Plain cell text needs no group.
 */
internal fun AnnotatedString.carriesLinkAnnotations(): Boolean =
    getLinkAnnotations(0, length).isNotEmpty()

/**
 * Computes column widths from each column's single-line intrinsic width:
 * - Clamps columns to `[minColWidthPx, maxColWidthPx]` so wide columns wrap neatly and trigger
 *   horizontal scrolling instead of truncating, while narrow columns stay compact.
 * - If the clamped table is narrower than `containerWidthPx`, expands columns cleanly to fill the
 *   container, prioritizing columns whose natural width exceeded `maxColWidthPx` first.
 */
internal fun computeTableColumnWidths(
    columnNaturalWidthsPx: IntArray,
    containerWidthPx: Int,
    minColWidthPx: Int,
    maxColWidthPx: Int,
    dividerWidthPx: Int,
): IntArray {
    if (columnNaturalWidthsPx.isEmpty()) return IntArray(0)
    val effectiveMax = maxOf(minColWidthPx, maxColWidthPx)
    val widths = IntArray(columnNaturalWidthsPx.size) { index ->
        columnNaturalWidthsPx[index].coerceIn(minColWidthPx, effectiveMax)
    }
    val dividersTotal = (columnNaturalWidthsPx.size - 1).coerceAtLeast(0) * dividerWidthPx.coerceAtLeast(0)
    val sumClamped = widths.sum() + dividersTotal
    if (containerWidthPx <= sumClamped) return widths

    var extra = containerWidthPx - sumClamped
    val overflowNeed = IntArray(widths.size) { index ->
        (columnNaturalWidthsPx[index] - widths[index]).coerceAtLeast(0)
    }
    val totalNeed = overflowNeed.sum()
    if (totalNeed > 0) {
        val grant = minOf(extra, totalNeed)
        var distributed = 0
        for (i in widths.indices) {
            if (overflowNeed[i] == 0) continue
            val share = ((grant.toLong() * overflowNeed[i]) / totalNeed).toInt().coerceAtMost(overflowNeed[i])
            widths[i] += share
            distributed += share
        }
        var remainder = grant - distributed
        for (i in widths.indices) {
            if (remainder <= 0) break
            val room = overflowNeed[i] - (widths[i] - columnNaturalWidthsPx[i].coerceIn(minColWidthPx, effectiveMax))
            if (room > 0) {
                val add = minOf(remainder, room)
                widths[i] += add
                remainder -= add
            }
        }
        extra -= grant
    }

    if (extra > 0) {
        val baseTotal = widths.sum().coerceAtLeast(1)
        var distributed = 0
        for (i in 0 until widths.lastIndex) {
            val share = ((extra.toLong() * widths[i]) / baseTotal).toInt()
            widths[i] += share
            distributed += share
        }
        widths[widths.lastIndex] += extra - distributed
    }
    return widths
}

@Composable
internal fun LodyMarkdownTable(
    content: String,
    node: ASTNode,
    style: TextStyle,
    interactive: Boolean = true,
    containerWidth: Dp? = null,
) {
    val parsed = remember(content, node) { extractMarkdownTable(content, node) } ?: return
    val rawMarkdown = remember(content, node) { content.substring(node.startOffset, node.endOffset).trim() }
    val colors = LodyTheme.colors
    val shape = RoundedCornerShape(LodyRadius.lg)
    val density = LocalDensity.current
    val containerWidthPx = remember(containerWidth, density) {
        containerWidth?.let { with(density) { it.roundToPx() } }
    }
    var viewerOpen by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .then(if (interactive) Modifier.fillMaxWidth() else Modifier)
            .clip(shape)
            .background(colors.bgRaised)
            .border(LodyStroke.default, colors.borderSubtle, shape),
    ) {
        if (interactive) {
            DisableSelection {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.fillTertiary)
                        .heightIn(min = 38.dp)
                        .padding(start = LodySpacing.md, end = LodySpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.chat_markdown_table),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    MarkdownCopyIconButton(
                        text = rawMarkdown,
                        copyLabel = stringResource(R.string.chat_table_copy),
                    )
                    LodyIconButton(onClick = { viewerOpen = true }) {
                        Icon(
                            imageVector = LodyIcons.Maximize,
                            contentDescription = stringResource(R.string.chat_table_open),
                            tint = colors.iconSecondary,
                            modifier = Modifier.size(LodyIconSize.sm),
                        )
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(LodyStroke.default).background(colors.borderSubtle))
        }

        if (interactive) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val containerWidthPx = constraints.maxWidth
                Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    MarkdownTableGrid(
                        content = content,
                        table = parsed,
                        style = style,
                        containerWidthPx = containerWidthPx,
                        maxColWidth = TableMaxColWidth,
                    )
                }
            }
        } else {
            MarkdownTableGrid(
                content = content,
                table = parsed,
                style = style,
                containerWidthPx = containerWidthPx,
                maxColWidth = TableMaxColWidth,
            )
        }
    }

    if (interactive && viewerOpen) {
        MarkdownTableViewerDialog(
            content = content,
            table = parsed,
            rawMarkdown = rawMarkdown,
            style = style,
            onDismiss = { viewerOpen = false },
        )
    }
}

private class TableGridGeometry {
    var colWidths: IntArray = IntArray(0)
    var rowHeights: IntArray = IntArray(0)
    var dividerWidthPx: Int = 1
}

@Composable
private fun MarkdownTableGrid(
    content: String,
    table: ParsedMarkdownTable,
    style: TextStyle,
    containerWidthPx: Int?,
    maxColWidth: Dp,
) {
    val colors = LodyTheme.colors
    val density = LocalDensity.current
    val dividerWidthPx = with(density) { LodyStroke.default.roundToPx().coerceAtLeast(1) }
    val minColWidthPx = with(density) { TableMinColWidth.roundToPx() }
    val maxColWidthPx = with(density) { maxColWidth.roundToPx() }
    val minRowHeightPx = with(density) { TableMinRowHeight.roundToPx() }
    // fillTertiary is already translucent ink; copy(alpha = …) replaces that alpha instead of
    // scaling it, which turned the header into 65% black. Scale the token's own alpha to keep the
    // subtle iOS table-header tint (~3.5% ink) in both themes.
    val headerBg = colors.fillTertiary.copy(alpha = colors.fillTertiary.alpha * 0.65f)
    val dividerColor = colors.borderSubtle
    val geometry = remember { TableGridGeometry() }
    val totalRows = 1 + table.rows.size
    val cols = table.columnCount

    Layout(
        modifier = Modifier
            .semantics { collectionInfo = CollectionInfo(rowCount = totalRows, columnCount = cols) }
            .drawBehind {
                val colWidths = geometry.colWidths
                val rowHeights = geometry.rowHeights
                val div = geometry.dividerWidthPx.toFloat()
                if (colWidths.isEmpty() || rowHeights.isEmpty()) return@drawBehind

                drawRect(
                    color = headerBg,
                    topLeft = Offset.Zero,
                    size = Size(size.width, rowHeights[0].toFloat()),
                )

                var y = 0f
                for (r in 0 until rowHeights.lastIndex) {
                    y += rowHeights[r]
                    drawRect(
                        color = dividerColor,
                        topLeft = Offset(0f, y),
                        size = Size(size.width, div),
                    )
                    y += div
                }

                if (layoutDirection == LayoutDirection.Rtl) {
                    var x = size.width
                    for (c in 0 until colWidths.lastIndex) {
                        x -= colWidths[c] + div
                        drawRect(
                            color = dividerColor,
                            topLeft = Offset(x, 0f),
                            size = Size(div, size.height),
                        )
                    }
                } else {
                    var x = 0f
                    for (c in 0 until colWidths.lastIndex) {
                        x += colWidths[c]
                        drawRect(
                            color = dividerColor,
                            topLeft = Offset(x, 0f),
                            size = Size(div, size.height),
                        )
                        x += div
                    }
                }
            },
        content = {
            for (c in 0 until cols) {
                MarkdownTableCell(
                    content = content,
                    cell = table.header[c],
                    style = style.copy(fontWeight = FontWeight.SemiBold),
                    alignment = table.alignments[c],
                    rowIndex = 0,
                    colIndex = c,
                    isHeader = true,
                )
            }
            table.rows.forEachIndexed { rIndex, row ->
                val semanticRow = rIndex + 1
                for (c in 0 until cols) {
                    MarkdownTableCell(
                        content = content,
                        cell = row[c],
                        style = style,
                        alignment = table.alignments[c],
                        rowIndex = semanticRow,
                        colIndex = c,
                        isHeader = false,
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val intrinsicWidths = IntArray(cols) { c ->
            var maxIntrinsic = 0
            for (r in 0 until totalRows) {
                val measured = measurables[r * cols + c].maxIntrinsicWidth(Constraints.Infinity).coerceAtLeast(0)
                if (measured > maxIntrinsic) maxIntrinsic = measured
            }
            maxIntrinsic
        }

        val targetContainerWidth = containerWidthPx ?: constraints.minWidth
        var effectiveMaxColWidth = maxColWidthPx
        if (containerWidthPx == null && constraints.hasBoundedWidth && cols > 0) {
            val dividers = (cols - 1) * dividerWidthPx
            val availablePerCol = ((constraints.maxWidth - dividers) / cols).coerceAtLeast(minColWidthPx)
            effectiveMaxColWidth = minOf(maxColWidthPx, availablePerCol)
        }

        val colWidths = computeTableColumnWidths(
            columnNaturalWidthsPx = intrinsicWidths,
            containerWidthPx = targetContainerWidth,
            minColWidthPx = minColWidthPx,
            maxColWidthPx = effectiveMaxColWidth,
            dividerWidthPx = dividerWidthPx,
        )

        val placeables = Array(totalRows) { r ->
            Array(cols) { c ->
                val cellWidth = colWidths[c]
                measurables[r * cols + c].measure(
                    Constraints(minWidth = cellWidth, maxWidth = cellWidth, minHeight = 0, maxHeight = Constraints.Infinity),
                )
            }
        }

        val rowHeights = IntArray(totalRows) { r ->
            var maxH = minRowHeightPx
            for (c in 0 until cols) {
                val h = placeables[r][c].height
                if (h > maxH) maxH = h
            }
            maxH
        }

        val totalWidth = colWidths.sum() + (cols - 1).coerceAtLeast(0) * dividerWidthPx
        val totalHeight = rowHeights.sum() + (totalRows - 1).coerceAtLeast(0) * dividerWidthPx
        geometry.colWidths = colWidths
        geometry.rowHeights = rowHeights
        geometry.dividerWidthPx = dividerWidthPx

        layout(totalWidth, totalHeight) {
            var y = 0
            for (r in 0 until totalRows) {
                val rowHeight = rowHeights[r]
                var x = 0
                for (c in 0 until cols) {
                    val placeable = placeables[r][c]
                    val yOffset = ((rowHeight - placeable.height) / 2).coerceAtLeast(0)
                    placeable.placeRelative(x, y + yOffset)
                    x += colWidths[c] + dividerWidthPx
                }
                y += rowHeight + dividerWidthPx
            }
        }
    }
}

@Composable
private fun MarkdownTableCell(
    content: String,
    cell: ASTNode?,
    style: TextStyle,
    alignment: MarkdownTableAlignment,
    rowIndex: Int,
    colIndex: Int,
    isHeader: Boolean,
) {
    val boxAlignment = when (alignment) {
        MarkdownTableAlignment.Start -> Alignment.CenterStart
        MarkdownTableAlignment.Center -> Alignment.Center
        MarkdownTableAlignment.End -> Alignment.CenterEnd
    }
    val textAlign = when (alignment) {
        MarkdownTableAlignment.Start -> TextAlign.Start
        MarkdownTableAlignment.Center -> TextAlign.Center
        MarkdownTableAlignment.End -> TextAlign.End
    }
    val cellStyle = style.copy(textAlign = textAlign)
    val cellSemantics = Modifier.semantics {
        if (isHeader) heading()
        collectionItemInfo = CollectionItemInfo(
            rowIndex = rowIndex,
            rowSpan = 1,
            columnIndex = colIndex,
            columnSpan = 1,
        )
    }

    Box(
        modifier = cellSemantics.padding(horizontal = LodySpacing.md, vertical = 10.dp),
        contentAlignment = boxAlignment,
    ) {
        if (cell != null) {
            // The library's cell renderer is the only public path that resolves inline images
            // (`buildImageInlineContent` is internal); reuse it when a cell carries one so images
            // do not silently disappear when image support is enabled. Plain cells keep the
            // custom inline-code pill and extended-span rendering below.
            if (remember(cell) { cell.containsImage() }) {
                MarkdownTableBasicText(
                    content = content,
                    cell = cell,
                    style = cellStyle,
                    maxLines = Int.MAX_VALUE,
                    overflow = TextOverflow.Clip,
                )
            } else {
                val settings = annotatorSettings()
                val annotated = remember(
                    content,
                    cell,
                    cellStyle,
                    settings.annotator,
                    settings.codeSpanStyle,
                    settings.linkTextSpanStyle,
                    settings.highlightSpanStyle,
                    settings.referenceLinkHandler,
                ) {
                    buildAnnotatedString {
                        pushStyle(cellStyle.toSpanStyle())
                        buildMarkdownAnnotatedString(content = content, node = cell, annotatorSettings = settings)
                        pop()
                    }
                }
                val inlineContent = LocalMarkdownInlineContent.current.inlineContent
                val extendedSpans = LocalMarkdownExtendedSpans.current.extendedSpans?.invoke()
                val baseColor = LocalMarkdownColors.current.text
                val displayText = if (extendedSpans != null) {
                    remember(annotated, extendedSpans) { extendedSpans.extend(annotated) }
                } else {
                    annotated
                }
                val hasLinks = remember(annotated) { annotated.carriesLinkAnnotations() }
                val textModifier = Modifier
                    .fillMaxWidth()
                    .then(if (hasLinks) Modifier.semantics { isTraversalGroup = true } else Modifier)
                    .then(if (extendedSpans != null) Modifier.drawBehind(extendedSpans) else Modifier)
                MarkdownBasicText(
                    text = displayText,
                    modifier = textModifier,
                    style = cellStyle,
                    maxLines = Int.MAX_VALUE,
                    softWrap = true,
                    overflow = TextOverflow.Clip,
                    inlineContent = inlineContent,
                    onTextLayout = { extendedSpans?.onTextLayout(it, baseColor) },
                )
            }
        }
    }
}

@Composable
private fun MarkdownTableViewerDialog(
    content: String,
    table: ParsedMarkdownTable,
    rawMarkdown: String,
    style: TextStyle,
    onDismiss: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val density = LocalDensity.current
    val shape = RoundedCornerShape(LodyRadius.lg)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(Modifier.fillMaxSize().background(colors.bgBase)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = LodySpacing.lg, end = LodySpacing.xs, top = LodySpacing.xs, bottom = LodySpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.chat_markdown_table),
                    style = type.headline,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                MarkdownCopyIconButton(
                    text = rawMarkdown,
                    copyLabel = stringResource(R.string.chat_table_copy),
                )
                LodyIconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = LodyIcons.Close,
                        contentDescription = stringResource(R.string.chat_table_close),
                        tint = colors.iconPrimary,
                        modifier = Modifier.size(LodyIconSize.md),
                    )
                }
            }
            Box(Modifier.fillMaxWidth().height(LodyStroke.default).background(colors.borderSubtle))
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .navigationBarsPadding(),
            ) {
                val outerPadPx = with(density) { (LodySpacing.lg * 2).roundToPx() }
                val availableWidthPx = (constraints.maxWidth - outerPadPx).coerceAtLeast(1)
                SelectionContainer(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState())
                        .padding(LodySpacing.lg),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(shape)
                            .background(colors.bgRaised)
                            .border(LodyStroke.default, colors.borderSubtle, shape),
                    ) {
                        MarkdownTableGrid(
                            content = content,
                            table = table,
                            style = style,
                            containerWidthPx = availableWidthPx,
                            maxColWidth = TableExpandedMaxColWidth,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun LodyMarkdownCodeCard(
    code: String,
    language: String?,
    style: TextStyle,
    theme: SyntaxTheme? = null,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val isDark = colors.bgBase.luminance() < 0.5f
    val highlighted by produceCodeHighlights(code = code, language = language, isDark = isDark, theme = theme)
    val shape = RoundedCornerShape(LodyRadius.lg)
    val label = language?.trim()?.takeIf { it.isNotEmpty() } ?: stringResource(R.string.chat_markdown_code)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.codeBg)
            .border(LodyStroke.default, colors.codeBorder, shape),
    ) {
        DisableSelection {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.fillTertiary)
                    .heightIn(min = 38.dp)
                    .padding(start = LodySpacing.md, end = LodySpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    style = type.footnote.copy(fontFamily = type.code.fontFamily),
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                MarkdownCopyIconButton(
                    text = code,
                    copyLabel = stringResource(R.string.chat_code_copy),
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(LodyStroke.default).background(colors.codeBorder))
        androidx.compose.foundation.text.BasicText(
            text = highlighted,
            style = style.merge(color = colors.codeText),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
        )
    }
}

@Composable
private fun produceCodeHighlights(
    code: String,
    language: String?,
    isDark: Boolean,
    theme: SyntaxTheme?,
): State<AnnotatedString> {
    if (LocalInspectionMode.current) {
        val highlighted = remember(code, language, isDark, theme) {
            buildCodeHighlights(code, language, isDark, theme)
        }
        return remember(highlighted) { mutableStateOf(highlighted) }
    }
    return produceState(AnnotatedString(code), code, language, isDark, theme) {
        val job = launch(Dispatchers.Default) {
            value = buildCodeHighlights(code, language, isDark, theme)
        }
        awaitDispose { job.cancel() }
    }
}

private fun buildCodeHighlights(
    code: String,
    language: String?,
    isDark: Boolean,
    theme: SyntaxTheme?,
): AnnotatedString {
    val syntaxLanguage = language?.trim()?.takeIf { it.isNotEmpty() }?.let { SyntaxLanguage.getByName(it) }
    val highlights = Highlights.Builder()
        .theme(theme ?: SyntaxThemes.atom(isDark))
        .code(code)
        .let { if (syntaxLanguage != null) it.language(syntaxLanguage) else it }
        .build()
        .getHighlights()
    return buildAnnotatedString {
        append(code)
        for (highlight in highlights) {
            val start = highlight.location.start.coerceIn(0, code.length)
            val end = highlight.location.end.coerceIn(start, code.length)
            if (end <= start) continue
            val spanStyle = when (highlight) {
                is ColorHighlight -> SpanStyle(color = Color(highlight.rgb).copy(alpha = 1f))
                is BoldHighlight -> SpanStyle(fontWeight = FontWeight.Bold)
            }
            addStyle(style = spanStyle, start = start, end = end)
        }
    }
}

@Composable
private fun MarkdownCopyIconButton(text: String, copyLabel: String) {
    val colors = LodyTheme.colors
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    var copyCount by remember(text) { mutableIntStateOf(0) }
    var copied by remember(text) { mutableStateOf(false) }
    // Key on the copy count, not the boolean: copying again while the check is visible must restart
    // the full hold instead of letting the previous delay clear the fresh confirmation.
    LaunchedEffect(copyCount) {
        if (copyCount > 0) {
            copied = true
            delay(1600)
            copied = false
        }
    }
    LodyIconButton(
        onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
            if (clipboardTextTooLarge(text)) {
                Toast.makeText(context, R.string.chat_diff_copy_too_large, Toast.LENGTH_SHORT).show()
            } else {
                clipboard.setText(AnnotatedString(text))
                copyCount++
            }
        },
    ) {
        Icon(
            imageVector = if (copied) LodyIcons.Check else LodyIcons.Copy,
            contentDescription = if (copied) stringResource(R.string.message_copied) else copyLabel,
            tint = if (copied) colors.successDefault else colors.iconSecondary,
            modifier = Modifier.size(LodyIconSize.sm),
        )
    }
}

@Composable
internal fun LodyMarkdownOrderedList(
    model: MarkdownComponentModel,
    secondary: Boolean,
) {
    val colors = LodyTheme.colors
    val badgeBg = if (secondary) colors.textSecondary else colors.textPrimary
    val badgeFg = colors.bgBase
    val badgeTextStyle = LodyTheme.typography.micro.copy(fontWeight = FontWeight.SemiBold, lineHeight = 11.sp)

    MarkdownListItems(
        content = model.content,
        node = model.node,
        depth = model.listDepth,
        listModifier = { Modifier.weight(1f) },
    ) { index, listNumber, _ ->
        val number = listNumber + index
        DisableSelection {
            Box(
                modifier = Modifier
                    .padding(top = if (secondary) 2.dp else 3.dp, end = LodySpacing.sm)
                    .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                    .background(badgeBg, RoundedCornerShape(LodyRadius.full))
                    .padding(horizontal = if (number >= 10) 5.dp else 0.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = number.toString(),
                    style = badgeTextStyle,
                    color = badgeFg,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun LodyMarkdownBulletList(
    model: MarkdownComponentModel,
    secondary: Boolean,
) {
    val colors = LodyTheme.colors
    val depth = model.listDepth
    val topOffset = if (secondary) 8.5.dp else 9.5.dp

    MarkdownListItems(
        content = model.content,
        node = model.node,
        depth = depth,
        listModifier = { Modifier.weight(1f) },
    ) { _, _, _ ->
        DisableSelection {
            Box(
                modifier = Modifier.padding(top = topOffset, start = 4.dp, end = 10.dp),
            ) {
                when {
                    depth == 0 -> Box(
                        Modifier
                            .size(5.dp)
                            .background(colors.textSecondary, CircleShape),
                    )
                    depth == 1 -> Box(
                        Modifier
                            .size(5.dp)
                            .border(1.dp, colors.textSecondary, CircleShape),
                    )
                    else -> Box(
                        Modifier
                            .size(4.dp)
                            .background(colors.textSecondary, RoundedCornerShape(1.dp)),
                    )
                }
            }
        }
    }
}

private val TableMinColWidth = 56.dp
private val TableMaxColWidth = 220.dp
private val TableExpandedMaxColWidth = 300.dp
private val TableMinRowHeight = 36.dp
