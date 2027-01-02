package app.lody.android.chat

import android.widget.Toast
import app.lody.android.designsystem.addInlinePill
import app.lody.android.designsystem.drawInlineTextPills
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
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
import androidx.compose.ui.graphics.drawscope.DrawScope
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
import androidx.compose.ui.semantics.Role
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
import app.lody.android.chat.genui.GenuiInlineMarkdown
import app.lody.android.designsystem.LodyDarkColors
import app.lody.android.designsystem.LodyIconButton
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLightColors
import app.lody.android.designsystem.LodyMonoFontFamily
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyHorizontalScrollbar
import app.lody.android.designsystem.lodyVerticalScrollbar
import com.mikepenz.markdown.annotator.annotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.compose.LocalBulletListHandler
import com.mikepenz.markdown.compose.LocalImageTransformer
import com.mikepenz.markdown.compose.LocalMarkdownAnimations
import com.mikepenz.markdown.compose.LocalMarkdownAnnotator
import com.mikepenz.markdown.compose.LocalMarkdownColors
import com.mikepenz.markdown.compose.LocalMarkdownComponents
import com.mikepenz.markdown.compose.LocalMarkdownDimens
import com.mikepenz.markdown.compose.LocalMarkdownExtendedSpans
import com.mikepenz.markdown.compose.LocalMarkdownInlineContent
import com.mikepenz.markdown.compose.LocalMarkdownPadding
import com.mikepenz.markdown.compose.LocalMarkdownTypography
import com.mikepenz.markdown.compose.LocalOrderedListHandler
import com.mikepenz.markdown.compose.LocalReferenceLinkHandler
import com.mikepenz.markdown.compose.components.MarkdownComponentModel
import com.mikepenz.markdown.compose.components.MarkdownComponents
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownCodeBlock
import com.mikepenz.markdown.compose.elements.MarkdownCodeFence
import com.mikepenz.markdown.compose.elements.MarkdownHeader
import com.mikepenz.markdown.compose.elements.MarkdownListItems
import com.mikepenz.markdown.compose.elements.MarkdownParagraph
import com.mikepenz.markdown.compose.elements.MarkdownTableBasicText
import com.mikepenz.markdown.compose.elements.listDepth
import com.mikepenz.markdown.compose.elements.material.MarkdownBasicText
import com.mikepenz.markdown.compose.extendedspans.ExtendedSpanPainter
import com.mikepenz.markdown.compose.extendedspans.ExtendedSpans
import com.mikepenz.markdown.compose.extendedspans.SpanDrawInstructions
import com.mikepenz.markdown.compose.extendedspans.drawBehind
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.DefaultMarkdownAnimation
import com.mikepenz.markdown.model.MarkdownAnimations
import com.mikepenz.markdown.model.MarkdownAnnotator
import com.mikepenz.markdown.model.MarkdownColors
import com.mikepenz.markdown.model.MarkdownDimens
import com.mikepenz.markdown.model.MarkdownExtendedSpans
import com.mikepenz.markdown.model.MarkdownInlineContent
import com.mikepenz.markdown.model.MarkdownPadding
import com.mikepenz.markdown.model.MarkdownTypography
import com.mikepenz.markdown.model.NoOpImageTransformerImpl
import com.mikepenz.markdown.model.ReferenceLinkHandler
import com.mikepenz.markdown.model.ReferenceLinkHandlerImpl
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
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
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
 * Draws per-line rounded pill backgrounds for spans annotated via `LodyInlineTextPills`.
 * Shared between [LodyInlineCodeSpanPainter] (used by lists/blockquotes) and [LodyCachedMarkdownText]
 * (used by cached paragraphs, headings, and table cells).
 */
private fun DrawScope.drawInlineCodePills(layoutResult: TextLayoutResult) {
    drawInlineTextPills(layoutResult)
}

/**
 * Strips `SpanStyle.background` into unified `LodyInlineTextPills` annotations once during build so
 * [AnnotatedBlockCache] stores the final display-ready [AnnotatedString] and blocks without
 * inline code or badges skip pill drawing and `onTextLayout` altogether.
 */
private fun prepareInlineText(raw: AnnotatedString): PreparedInlineText {
    val spanStyles = raw.spanStyles
    var hasBg = false
    for (i in spanStyles.indices) {
        if (!spanStyles[i].item.background.isUnspecified) {
            hasBg = true
            break
        }
    }
    val hasPills = hasBg || app.lody.android.designsystem.hasInlinePillAnnotations(raw)
    val hasLinks = raw.carriesLinkAnnotations()
    if (!hasBg) {
        return PreparedInlineText(displayText = raw, hasInlineCodePill = hasPills, hasLinks = hasLinks)
    }
    val decorated = buildAnnotatedString {
        append(raw.text)
        for (range in spanStyles) {
            val style = range.item
            if (!style.background.isUnspecified) {
                addInlinePill(
                    range.start,
                    range.end,
                    app.lody.android.designsystem.LodyInlinePillStyles.inlineCode(fill = style.background),
                )
                addStyle(style.copy(background = Color.Unspecified), range.start, range.end)
            } else {
                addStyle(style, range.start, range.end)
            }
        }
        for (range in raw.paragraphStyles) {
            addStyle(range.item, range.start, range.end)
        }
        for (range in raw.getStringAnnotations(0, raw.length)) {
            addStringAnnotation(range.tag, range.item, range.start, range.end)
        }
        for (range in raw.getTtsAnnotations(0, raw.length)) {
            addTtsAnnotation(range.item, range.start, range.end)
        }
        for (range in raw.getLinkAnnotations(0, raw.length)) {
            when (val item = range.item) {
                is LinkAnnotation.Url -> addLink(item, range.start, range.end)
                is LinkAnnotation.Clickable -> addLink(item, range.start, range.end)
            }
        }
    }
    return PreparedInlineText(displayText = decorated, hasInlineCodePill = true, hasLinks = hasLinks)
}

/**
 * Draws per-line rounded pill backgrounds behind spans that carry `SpanStyle(background = …)`
 * or unified inline pill annotations.
 * Uses per-line glyph bounding boxes (`flattenForFullParagraphs = false`) so multi-line inline code
 * in narrow table cells keeps tight per-line pills rather than expanding into one full-width box.
 */
private class LodyInlineCodeSpanPainter : ExtendedSpanPainter() {
    override fun decorate(
        span: SpanStyle,
        start: Int,
        end: Int,
        text: AnnotatedString,
        builder: AnnotatedString.Builder,
    ): SpanStyle {
        if (span.background.isUnspecified) return span
        builder.addInlinePill(
            start = start,
            end = end,
            style = app.lody.android.designsystem.LodyInlinePillStyles.inlineCode(fill = span.background),
        )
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
        if (!app.lody.android.designsystem.hasInlinePillAnnotations(text)) {
            return SpanDrawInstructions {}
        }
        return SpanDrawInstructions {
            drawInlineCodePills(layoutResult)
        }
    }
}

private object MarkdownAnimationsHolder {
    val NoOp: MarkdownAnimations = DefaultMarkdownAnimation { this }
    val NoOpImageTransformer = NoOpImageTransformerImpl()
    val BulletListHandler = com.mikepenz.markdown.model.BulletHandler { _, _, _, _, _ -> "• " }
    val OrderedListHandler = com.mikepenz.markdown.model.BulletHandler { _, _, _, _, _ -> "1. " }
}

/** Disables mikepenz's default `animateContentSize()` which caused height lag and overlap during fast scroll. */
internal val NoOpMarkdownAnimations: MarkdownAnimations
    get() = MarkdownAnimationsHolder.NoOp

/**
 * Hoisted, memoized style/component bundle shared across every Markdown block in a transcript.
 *
 * Creating this once per `(theme, secondary)` eliminates per-item allocation of colors,
 * typography, padding, dimens, annotators, inline content, and CompositionLocalProviders.
 */
@Immutable
internal class LodyMarkdownStyleBundle(
    val secondary: Boolean,
    val themeSignature: Long,
    val colors: MarkdownColors,
    val typography: MarkdownTypography,
    val padding: MarkdownPadding,
    val dimens: MarkdownDimens,
    val annotator: MarkdownAnnotator,
    val inlineContent: MarkdownInlineContent,
    val extendedSpans: MarkdownExtendedSpans,
    val components: MarkdownComponents,
    val referenceLinkHandler: ReferenceLinkHandler,
)

internal val LocalLodyMarkdownBundlePrimary = staticCompositionLocalOf<LodyMarkdownStyleBundle?> { null }
internal val LocalLodyMarkdownBundleSecondary = staticCompositionLocalOf<LodyMarkdownStyleBundle?> { null }
internal val LocalLodyMarkdownThemeSignature = staticCompositionLocalOf<Long> { 0L }
internal val LocalLodyActiveParsedBlock = staticCompositionLocalOf<ParsedMarkdownBlock?> { null }

@Composable
internal fun rememberLodyMarkdownStyleBundle(secondary: Boolean): LodyMarkdownStyleBundle {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val (annotator, inlineContent) = rememberLodyMarkdownAnnotator()
    val extendedSpans = rememberLodyMarkdownExtendedSpans()
    val mdColors = markdownColor(
        text = if (secondary) colors.textSecondary else colors.textPrimary,
        codeBackground = colors.codeBg,
        inlineCodeBackground = colors.codeInlineBg,
        dividerColor = colors.borderSubtle,
        tableBackground = colors.fillTertiary,
    )
    val mdTypography = lodyMarkdownTypography(secondary)
    val mdPadding = lodyMarkdownPadding()
    val mdDimens = lodyMarkdownDimens()
    val components = remember(secondary) { lodyMarkdownComponents(secondary) }
    val referenceLinkHandler = remember { ReferenceLinkHandlerImpl() }
    val themeSignature = remember(colors, type, secondary) {
        var h = colors.textPrimary.value.toLong()
        h = h * 31L + colors.textSecondary.value.toLong()
        h = h * 31L + colors.textLink.value.toLong()
        h = h * 31L + colors.codeInlineBg.value.toLong()
        h = h * 31L + type.reading.fontSize.value.toBits().toLong()
        h = h * 31L + if (secondary) 1L else 0L
        h
    }
    return remember(
        secondary,
        themeSignature,
        mdColors,
        mdTypography,
        mdPadding,
        mdDimens,
        annotator,
        inlineContent,
        extendedSpans,
        components,
        referenceLinkHandler,
    ) {
        LodyMarkdownStyleBundle(
            secondary = secondary,
            themeSignature = themeSignature,
            colors = mdColors,
            typography = mdTypography,
            padding = mdPadding,
            dimens = mdDimens,
            annotator = annotator,
            inlineContent = inlineContent,
            extendedSpans = extendedSpans,
            components = components,
            referenceLinkHandler = referenceLinkHandler,
        )
    }
}

/** Provides all mikepenz CompositionLocals once for a subtree so individual blocks skip provider setup. */
@Composable
internal fun ProvideLodyMarkdownLocals(
    bundle: LodyMarkdownStyleBundle,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalMarkdownColors provides bundle.colors,
        LocalMarkdownTypography provides bundle.typography,
        LocalMarkdownPadding provides bundle.padding,
        LocalMarkdownDimens provides bundle.dimens,
        LocalImageTransformer provides MarkdownAnimationsHolder.NoOpImageTransformer,
        LocalMarkdownAnnotator provides bundle.annotator,
        LocalMarkdownExtendedSpans provides bundle.extendedSpans,
        LocalMarkdownInlineContent provides bundle.inlineContent,
        LocalMarkdownComponents provides bundle.components,
        LocalMarkdownAnimations provides NoOpMarkdownAnimations,
        LocalReferenceLinkHandler provides bundle.referenceLinkHandler,
        LocalBulletListHandler provides MarkdownAnimationsHolder.BulletListHandler,
        LocalOrderedListHandler provides MarkdownAnimationsHolder.OrderedListHandler,
        LocalLodyMarkdownThemeSignature provides bundle.themeSignature,
        content = content,
    )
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
    codeBackgroundCornerSize = LodyRadius.md,
    tableCornerSize = LodyRadius.md,
)

@Composable
private fun LodyCachedMarkdownParagraph(model: MarkdownComponentModel) {
    if (remember(model.content, model.node) { model.node.containsInlineMedia(model.content) }) {
        LodyMarkdownParagraphWithMedia(model.content, model.node, style = model.typography.paragraph)
        return
    }
    if (remember(model.node) { model.node.containsImage() }) {
        // Non-media `![alt](file)` nodes are rendered as inline file hyperlinks by our annotator.
        LodyCachedMarkdownText(
            content = model.content,
            node = model.node,
            style = model.typography.paragraph,
            isHeading = false,
        )
        return
    }
    LodyCachedMarkdownText(
        content = model.content,
        node = model.node,
        style = model.typography.paragraph,
        isHeading = false,
    )
}

/**
 * Renders a paragraph containing one or more local computer image/video `![alt](path)` nodes:
 * contiguous non-media children keep normal inline text/link rendering, while each media node
 * renders as its own inline preview card without breaking text runs around it.
 */
@Composable
private fun LodyMarkdownParagraphWithMedia(
    content: String,
    node: ASTNode,
    style: TextStyle,
) {
    val settings = annotatorSettings()
    val inlineContent = LocalMarkdownInlineContent.current.inlineContent
    val segments = remember(content, node.startOffset, node.endOffset) {
        val out = mutableListOf<Any>()
        val textRun = mutableListOf<ASTNode>()
        fun flushText() {
            if (textRun.isNotEmpty()) {
                out.add(textRun.toList())
                textRun.clear()
            }
        }
        for (child in node.children) {
            val media = if (child.type == MarkdownElementTypes.IMAGE) classifyMarkdownImage(content, child) else null
            if (media != null) {
                flushText()
                out.add(media)
            } else {
                textRun.add(child)
            }
        }
        flushText()
        out
    }
    Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
        for (segment in segments) {
            when (segment) {
                is InlineMediaTarget -> MarkdownInlineMediaCard(segment)
                is List<*> -> {
                    @Suppress("UNCHECKED_CAST")
                    val nodes = segment as List<ASTNode>
                    val text = remember(content, nodes, style, settings) {
                        val raw = buildAnnotatedString {
                            pushStyle(style.toSpanStyle())
                            for (child in nodes) {
                                buildMarkdownAnnotatedString(content = content, node = child, annotatorSettings = settings)
                            }
                            pop()
                        }
                        if (raw.text.isBlank()) null else prepareInlineText(raw)
                    }
                    if (text != null) {
                        val semanticsModifier = if (text.hasLinks) {
                            Modifier.semantics { isTraversalGroup = true }
                        } else {
                            Modifier
                        }
                        val findCtx = LocalBlockFindContext.current
                        if (findCtx != null) {
                            val leafKey = MarkdownPlainText.packOffsets(nodes.first().startOffset, nodes.last().endOffset)
                            var layoutResult by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
                            val findHighlight = rememberLeafFindHighlight(text.displayText, leafKey, layoutResult)
                            MarkdownBasicText(
                                text = text.displayText,
                                modifier = semanticsModifier.then(findHighlight.drawModifier(layoutResult)),
                                style = style,
                                inlineContent = inlineContent,
                                onTextLayout = { layoutResult = it },
                            )
                        } else {
                            MarkdownBasicText(
                                text = text.displayText,
                                modifier = semanticsModifier,
                                style = style,
                                inlineContent = inlineContent,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LodyCachedMarkdownHeading(
    model: MarkdownComponentModel,
    style: TextStyle,
    contentChildType: IElementType,
) {
    val contentNode = model.node.findChildOfType(contentChildType)
    if (contentNode == null || remember(contentNode) { contentNode.containsImage() }) {
        MarkdownHeader(model.content, model.node, style = style, contentChildType = contentChildType)
        return
    }
    LodyCachedMarkdownText(
        content = model.content,
        node = contentNode,
        style = style,
        isHeading = true,
        trimLeadingSpace = true,
    )
}

@Composable
private fun LodyCachedMarkdownText(
    content: String,
    node: ASTNode,
    style: TextStyle,
    isHeading: Boolean,
    trimLeadingSpace: Boolean = false,
) {
    val settings = annotatorSettings()
    val themeSignature = LocalLodyMarkdownThemeSignature.current
    val baseInlineContent = LocalMarkdownInlineContent.current.inlineContent
    val colors = LodyTheme.colors
    val streamingTail = LocalLodyActiveParsedBlock.current?.isStreamingTail == true
    val sliceMayHaveGenui = remember(content, node.startOffset, node.endOffset) {
        val start = node.startOffset.coerceIn(0, content.length)
        val end = node.endOffset.coerceIn(start, content.length)
        GenuiInlineMarkdown.mayContainInlineTag(content.substring(start, end))
    }
    val (prepared, inlineContent) = remember(
        content,
        node.startOffset,
        node.endOffset,
        style,
        themeSignature,
        trimLeadingSpace,
        streamingTail,
        sliceMayHaveGenui,
        baseInlineContent,
    ) {
        if (sliceMayHaveGenui) {
            val extraInline = LinkedHashMap<String, androidx.compose.foundation.text.InlineTextContent>(baseInlineContent)
            val raw = buildAnnotatedString {
                pushStyle(style.toSpanStyle())
                appendMarkdownWithInlineGenui(
                    content = content,
                    node = node,
                    settings = settings,
                    colors = colors,
                    inlineContent = extraInline,
                )
                pop()
            }
            val normalized = if (trimLeadingSpace && raw.text.startsWith(" ")) {
                raw.subSequence(1, raw.length)
            } else {
                raw
            }
            prepareInlineText(normalized) to extraInline
        } else {
            fun build(): PreparedInlineText {
                val raw = buildAnnotatedString {
                    pushStyle(style.toSpanStyle())
                    buildMarkdownAnnotatedString(content = content, node = node, annotatorSettings = settings)
                    pop()
                }
                val normalized = if (trimLeadingSpace && raw.text.startsWith(" ")) {
                    raw.subSequence(1, raw.length)
                } else {
                    raw
                }
                return prepareInlineText(normalized)
            }
            val result = if (streamingTail) {
                // Ephemeral streaming prefixes must not evict finalized historical blocks from the LRU.
                build()
            } else {
                val cacheKey = AnnotatedBlockCache.Key(
                    content = content,
                    startOffset = node.startOffset,
                    endOffset = node.endOffset,
                    styleHash = style.hashCode() * 31 + if (trimLeadingSpace) 1 else 0,
                    themeSignature = themeSignature,
                )
                AnnotatedBlockCache.getOrBuild(cacheKey, ::build)
            }
            result to baseInlineContent
        }
    }
    val semanticsModifier = when {
        isHeading && prepared.hasLinks -> Modifier.semantics { heading(); isTraversalGroup = true }
        isHeading -> Modifier.semantics { heading() }
        prepared.hasLinks -> Modifier.semantics { isTraversalGroup = true }
        else -> Modifier
    }
    val findActive = LocalBlockFindContext.current != null
    if (prepared.hasInlineCodePill || findActive) {
        var layoutResult by remember(prepared) { mutableStateOf<TextLayoutResult?>(null) }
        val findHighlight = rememberLeafFindHighlight(
            text = prepared.displayText,
            leafKey = MarkdownPlainText.packOffsets(node.startOffset, node.endOffset),
            layout = layoutResult,
        )
        MarkdownBasicText(
            text = prepared.displayText,
            modifier = semanticsModifier
                .then(findHighlight.trackModifier)
                .drawBehind {
                    layoutResult?.let { layout ->
                        if (prepared.hasInlineCodePill) drawInlineCodePills(layout)
                        if (findHighlight.active) {
                            drawFindHighlights(layout, findHighlight.matches, findHighlight.activeLocalIndex, findHighlight.accentColor)
                        }
                    }
                },
            style = style,
            inlineContent = inlineContent,
            onTextLayout = { layoutResult = it },
        )
    } else {
        MarkdownBasicText(
            text = prepared.displayText,
            modifier = semanticsModifier,
            style = style,
            inlineContent = inlineContent,
        )
    }
}

private fun AnnotatedString.Builder.appendMarkdownWithInlineGenui(
    content: String,
    node: ASTNode,
    settings: com.mikepenz.markdown.annotator.AnnotatorSettings,
    colors: app.lody.android.designsystem.LodyColors,
    inlineContent: MutableMap<String, androidx.compose.foundation.text.InlineTextContent>,
) {
    val children = node.children
    var i = 0
    while (i < children.size) {
        val child = children[i]
        val start = child.startOffset
        val isCandidate = (child.type == MarkdownTokenTypes.HTML_TAG || child.type == MarkdownTokenTypes.LT) &&
            (content.startsWith("<Icon", start) || content.startsWith("<Badge", start) || content.startsWith("<Progress", start))
        if (isCandidate) {
            // Scan forward only across plain/inline-HTML tokens (never crossing code spans or links).
            var j = i
            while (j < children.size && isInlineGenuiToken(children[j].type)) j++
            val sliceEnd = if (j > i) children[j - 1].endOffset else child.endOffset
            val rawSlice = content.substring(start, sliceEnd.coerceAtMost(content.length))
            val segments = GenuiInlineMarkdown.tokenize(rawSlice)
            if (segments.any { it !is GenuiInlineMarkdown.Segment.Plain }) {
                GenuiInlineMarkdown.appendTokenized(
                    builder = this,
                    text = rawSlice,
                    colors = colors,
                    inlineContent = inlineContent,
                    idPrefix = "md-genui-$start",
                )
                i = j
                continue
            }
        }
        val wrapped = org.intellij.markdown.ast.CompositeASTNode(node.type, listOf(child))
        buildMarkdownAnnotatedString(content = content, node = wrapped, annotatorSettings = settings)
        i++
    }
}

private fun isInlineGenuiToken(type: IElementType): Boolean = when (type) {
    MarkdownElementTypes.CODE_SPAN,
    MarkdownElementTypes.INLINE_LINK,
    MarkdownElementTypes.FULL_REFERENCE_LINK,
    MarkdownElementTypes.SHORT_REFERENCE_LINK,
    MarkdownElementTypes.AUTOLINK,
    MarkdownElementTypes.IMAGE,
    MarkdownElementTypes.STRONG,
    MarkdownElementTypes.EMPH,
    GFMElementTypes.STRIKETHROUGH,
    GFMTokenTypes.GFM_AUTOLINK,
    -> false
    else -> true
}

internal fun lodyMarkdownComponents(secondary: Boolean): MarkdownComponents = markdownComponents(
    text = { model -> LodyCachedMarkdownText(content = model.content, node = model.node, style = model.typography.text, isHeading = false) },
    paragraph = { model -> LodyCachedMarkdownParagraph(model) },
    heading1 = { model -> LodyCachedMarkdownHeading(model, model.typography.h1, MarkdownTokenTypes.ATX_CONTENT) },
    heading2 = { model -> LodyCachedMarkdownHeading(model, model.typography.h2, MarkdownTokenTypes.ATX_CONTENT) },
    heading3 = { model -> LodyCachedMarkdownHeading(model, model.typography.h3, MarkdownTokenTypes.ATX_CONTENT) },
    heading4 = { model -> LodyCachedMarkdownHeading(model, model.typography.h4, MarkdownTokenTypes.ATX_CONTENT) },
    heading5 = { model -> LodyCachedMarkdownHeading(model, model.typography.h5, MarkdownTokenTypes.ATX_CONTENT) },
    heading6 = { model -> LodyCachedMarkdownHeading(model, model.typography.h6, MarkdownTokenTypes.ATX_CONTENT) },
    setextHeading1 = { model -> LodyCachedMarkdownHeading(model, model.typography.h1, MarkdownTokenTypes.SETEXT_CONTENT) },
    setextHeading2 = { model -> LodyCachedMarkdownHeading(model, model.typography.h2, MarkdownTokenTypes.SETEXT_CONTENT) },
    codeFence = { model ->
        val active = LocalLodyActiveParsedBlock.current?.takeIf { it.text == model.content }
        val cached = active?.codeFence ?: ChatMarkdownStore.get(model.content)?.codeFence
        if (cached != null) {
            LodyMarkdownCodeCard(
                code = cached.code,
                language = cached.language,
                style = model.typography.code,
                precomputedHighlight = active?.streamingCodeHighlight,
                leafKey = MarkdownPlainText.CODE_LEAF_KEY,
            )
        } else {
            val nestedLeafKey = MarkdownPlainText.packOffsets(model.node.startOffset, model.node.endOffset)
            MarkdownCodeFence(model.content, model.node, model.typography.code) { code, language, style ->
                LodyMarkdownCodeCard(code = code, language = language, style = style, leafKey = nestedLeafKey)
            }
        }
    },
    codeBlock = { model ->
        val active = LocalLodyActiveParsedBlock.current?.takeIf { it.text == model.content }
        val cached = active?.codeFence ?: ChatMarkdownStore.get(model.content)?.codeFence
        if (cached != null) {
            LodyMarkdownCodeCard(
                code = cached.code,
                language = cached.language,
                style = model.typography.code,
                precomputedHighlight = active?.streamingCodeHighlight,
                leafKey = MarkdownPlainText.CODE_LEAF_KEY,
            )
        } else {
            val nestedLeafKey = MarkdownPlainText.packOffsets(model.node.startOffset, model.node.endOffset)
            MarkdownCodeBlock(model.content, model.node, model.typography.code) { code, language, style ->
                LodyMarkdownCodeCard(code = code, language = language, style = style, leafKey = nestedLeafKey)
            }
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
    checkbox = { model -> LodyMarkdownCheckbox(model, secondary = secondary) },
    image = { model ->
        val media = remember(model.content, model.node) { classifyMarkdownImage(model.content, model.node) }
        if (media != null) {
            MarkdownInlineMediaCard(media)
        }
    },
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
): MarkdownBlockSpacing = markdownBlockSpacingForKind(
    kind = markdownBlockKind(blocks[index]),
    isFirst = index == 0,
    isLast = index == blocks.lastIndex,
    trailingBottomDp = trailingBottomDp,
)

/** O(1) spacing using pre-classified [ParsedMarkdownBlock.kind] without re-scanning text on the UI thread. */
@JvmName("markdownParsedBlockSpacing")
internal fun markdownBlockSpacing(
    blocks: List<ParsedMarkdownBlock>,
    index: Int,
    trailingBottomDp: Int = 12,
): MarkdownBlockSpacing = markdownBlockSpacingForKind(
    kind = blocks[index].kind,
    isFirst = index == 0,
    isLast = index == blocks.lastIndex,
    trailingBottomDp = trailingBottomDp,
)

private fun markdownBlockSpacingForKind(
    kind: MarkdownBlockKind,
    isFirst: Boolean,
    isLast: Boolean,
    trailingBottomDp: Int,
): MarkdownBlockSpacing {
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

private class ContainerWidthRef {
    var widthPx: Int = 0
}

@Composable
internal fun LodyMarkdownTable(
    content: String,
    node: ASTNode,
    style: TextStyle,
    interactive: Boolean = true,
    containerWidth: Dp? = null,
) {
    val activeBlock = LocalLodyActiveParsedBlock.current?.takeIf { it.text == content }
    val parsed = remember(content, node, activeBlock) {
        activeBlock?.table ?: ChatMarkdownStore.get(content)?.table ?: extractMarkdownTable(content, node)
    } ?: return
    val rawMarkdown = remember(content, node) { content.substring(node.startOffset, node.endOffset).trim() }
    val colors = LodyTheme.colors
    val shape = RoundedCornerShape(LodyRadius.md)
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
                        .heightIn(min = LodySize.controlSm)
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
                        compact = true,
                    )
                    MarkdownCompactIconButton(onClick = { viewerOpen = true }) {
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
            val widthRef = remember { ContainerWidthRef() }
            val tableScroll = rememberScrollState()
            Layout(
                modifier = Modifier.fillMaxWidth().lodyHorizontalScrollbar(tableScroll),
                content = {
                    Box(Modifier.fillMaxWidth().horizontalScroll(tableScroll)) {
                        MarkdownTableGrid(
                            content = content,
                            table = parsed,
                            style = style,
                            containerWidthPx = null,
                            containerWidthProvider = { widthRef.widthPx },
                            maxColWidth = TableMaxColWidth,
                            horizontalScroll = tableScroll,
                        )
                    }
                },
            ) { measurables, constraints ->
                widthRef.widthPx = constraints.maxWidth
                val placeable = measurables.first().measure(constraints)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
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
    containerWidthProvider: (() -> Int)? = null,
    horizontalScroll: androidx.compose.foundation.ScrollState? = null,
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
            fun columnStartPx(colIndex: Int): Float {
                val widths = geometry.colWidths
                var x = 0f
                val limit = minOf(colIndex, widths.size)
                for (i in 0 until limit) {
                    x += widths[i] + geometry.dividerWidthPx
                }
                return x
            }
            for (c in 0 until cols) {
                MarkdownTableCell(
                    content = content,
                    cell = table.header[c],
                    style = style.copy(fontWeight = FontWeight.SemiBold),
                    alignment = table.alignments[c],
                    rowIndex = 0,
                    colIndex = c,
                    isHeader = true,
                    horizontalScroll = horizontalScroll,
                    horizontalOriginPx = { columnStartPx(c) },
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
                        horizontalScroll = horizontalScroll,
                        horizontalOriginPx = { columnStartPx(c) },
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

        val resolvedContainerWidth = containerWidthPx ?: containerWidthProvider?.invoke()?.takeIf { it > 0 }
        val targetContainerWidth = resolvedContainerWidth ?: constraints.minWidth
        var effectiveMaxColWidth = maxColWidthPx
        if (resolvedContainerWidth == null && constraints.hasBoundedWidth && cols > 0) {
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
    horizontalScroll: androidx.compose.foundation.ScrollState? = null,
    horizontalOriginPx: () -> Float = { 0f },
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
                val themeSignature = LocalLodyMarkdownThemeSignature.current
                val inlineContent = LocalMarkdownInlineContent.current.inlineContent
                val streamingTail = LocalLodyActiveParsedBlock.current?.isStreamingTail == true
                val prepared = remember(
                    content,
                    cell.startOffset,
                    cell.endOffset,
                    cellStyle,
                    themeSignature,
                    streamingTail,
                ) {
                    fun build(): PreparedInlineText {
                        val raw = buildAnnotatedString {
                            pushStyle(cellStyle.toSpanStyle())
                            buildMarkdownAnnotatedString(content = content, node = cell, annotatorSettings = settings)
                            pop()
                        }
                        return prepareInlineText(raw)
                    }
                    if (streamingTail) {
                        build()
                    } else {
                        val cacheKey = AnnotatedBlockCache.Key(
                            content = content,
                            startOffset = cell.startOffset,
                            endOffset = cell.endOffset,
                            styleHash = cellStyle.hashCode(),
                            themeSignature = themeSignature,
                        )
                        AnnotatedBlockCache.getOrBuild(cacheKey, ::build)
                    }
                }
                val baseModifier = Modifier
                    .fillMaxWidth()
                    .then(if (prepared.hasLinks) Modifier.semantics { isTraversalGroup = true } else Modifier)
                val findActive = LocalBlockFindContext.current != null
                if (prepared.hasInlineCodePill || findActive) {
                    var layoutResult by remember(prepared) { mutableStateOf<TextLayoutResult?>(null) }
                    val findHighlight = rememberLeafFindHighlight(
                        text = prepared.displayText,
                        leafKey = MarkdownPlainText.packOffsets(cell.startOffset, cell.endOffset),
                        layout = layoutResult,
                        horizontalScroll = horizontalScroll,
                        horizontalOriginPx = horizontalOriginPx,
                    )
                    MarkdownBasicText(
                        text = prepared.displayText,
                        modifier = baseModifier
                            .then(findHighlight.trackModifier)
                            .drawBehind {
                                layoutResult?.let { layout ->
                                    if (prepared.hasInlineCodePill) drawInlineCodePills(layout)
                                    if (findHighlight.active) {
                                        drawFindHighlights(layout, findHighlight.matches, findHighlight.activeLocalIndex, findHighlight.accentColor)
                                    }
                                }
                            },
                        style = cellStyle,
                        maxLines = Int.MAX_VALUE,
                        softWrap = true,
                        overflow = TextOverflow.Clip,
                        inlineContent = inlineContent,
                        onTextLayout = { layoutResult = it },
                    )
                } else {
                    MarkdownBasicText(
                        text = prepared.displayText,
                        modifier = baseModifier,
                        style = cellStyle,
                        maxLines = Int.MAX_VALUE,
                        softWrap = true,
                        overflow = TextOverflow.Clip,
                        inlineContent = inlineContent,
                    )
                }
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
    val shape = RoundedCornerShape(LodyRadius.md)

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
                val tableVScroll = rememberScrollState()
                val tableHScroll = rememberScrollState()
                SelectionContainer(
                    modifier = Modifier
                        .lodyVerticalScrollbar(tableVScroll)
                        .lodyHorizontalScrollbar(tableHScroll)
                        .verticalScroll(tableVScroll)
                        .horizontalScroll(tableHScroll)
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

internal fun codeLineCount(code: String): Int {
    if (code.isEmpty()) return 1
    var count = 1
    for (ch in code) {
        if (ch == '\n') count++
    }
    return count
}

internal fun buildCodeLineNumbers(lineCount: Int): String =
    buildString(lineCount * 3) {
        for (line in 1..lineCount.coerceAtLeast(1)) {
            if (line > 1) append('\n')
            append(line)
        }
    }

@Composable
internal fun LodyMarkdownCodeCard(
    code: String,
    language: String?,
    style: TextStyle,
    theme: SyntaxTheme? = null,
    precomputedHighlight: AnnotatedString? = null,
    leafKey: Long = MarkdownPlainText.CODE_LEAF_KEY,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val isDark = colors.bgBase.luminance() < 0.5f
    val highlighted = precomputedHighlight ?: produceCodeHighlights(code = code, language = language, isDark = isDark, theme = theme).value
    val shape = RoundedCornerShape(LodyRadius.md)
    val label = language?.trim()?.takeIf { it.isNotEmpty() } ?: stringResource(R.string.chat_markdown_code)
    val lineNumbersText = remember(code) { buildCodeLineNumbers(codeLineCount(code)) }
    val codeTextStyle = style.merge(color = colors.codeText)
    val lineNumberStyle = style.merge(color = colors.codeGutter, textAlign = TextAlign.End)
    var viewerOpen by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.codeBg),
    ) {
        DisableSelection {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = LodySize.controlSm)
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
                    compact = true,
                )
                MarkdownCompactIconButton(onClick = { viewerOpen = true }) {
                    Icon(
                        imageVector = LodyIcons.Maximize,
                        contentDescription = stringResource(R.string.chat_code_open),
                        tint = colors.iconSecondary,
                        modifier = Modifier.size(LodyIconSize.sm),
                    )
                }
            }
        }
        val codeScroll = rememberScrollState()
        val findCtx = LocalBlockFindContext.current
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = LodySpacing.xs, bottom = LodySpacing.sm),
            verticalAlignment = Alignment.Top,
        ) {
            DisableSelection {
                androidx.compose.foundation.text.BasicText(
                    text = lineNumbersText,
                    style = lineNumberStyle,
                    softWrap = false,
                    modifier = Modifier.padding(start = LodySpacing.md, end = LodySpacing.sm),
                )
            }
            if (findCtx != null) {
                var codeLayout by remember(highlighted) { mutableStateOf<TextLayoutResult?>(null) }
                val findHighlight = rememberLeafFindHighlight(
                    text = highlighted,
                    leafKey = leafKey,
                    layout = codeLayout,
                    horizontalScroll = codeScroll,
                )
                androidx.compose.foundation.text.BasicText(
                    text = highlighted,
                    style = codeTextStyle,
                    softWrap = false,
                    onTextLayout = { codeLayout = it },
                    modifier = Modifier
                        .weight(1f)
                        .lodyHorizontalScrollbar(codeScroll)
                        .horizontalScroll(codeScroll)
                        .padding(end = LodySpacing.md)
                        .then(findHighlight.drawModifier(codeLayout)),
                )
            } else {
                androidx.compose.foundation.text.BasicText(
                    text = highlighted,
                    style = codeTextStyle,
                    softWrap = false,
                    modifier = Modifier
                        .weight(1f)
                        .lodyHorizontalScrollbar(codeScroll)
                        .horizontalScroll(codeScroll)
                        .padding(end = LodySpacing.md),
                )
            }
        }
    }

    if (viewerOpen) {
        MarkdownCodeViewerSheet(
            code = code,
            highlighted = highlighted,
            label = label,
            style = style,
            onDismiss = { viewerOpen = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MarkdownCodeViewerSheet(
    code: String,
    highlighted: AnnotatedString,
    label: String,
    style: TextStyle,
    onDismiss: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val lineNumbersText = remember(code) { buildCodeLineNumbers(codeLineCount(code)) }
    val codeTextStyle = style.merge(color = colors.codeText)
    val lineNumberStyle = style.merge(color = colors.codeGutter, textAlign = TextAlign.End)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.bgBase,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).navigationBarsPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = LodySpacing.lg, end = LodySpacing.xs, bottom = LodySpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    style = type.headline,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                MarkdownCopyIconButton(
                    text = code,
                    copyLabel = stringResource(R.string.chat_code_copy),
                )
                LodyIconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = LodyIcons.Close,
                        contentDescription = stringResource(R.string.chat_code_close),
                        tint = colors.iconPrimary,
                        modifier = Modifier.size(LodyIconSize.md),
                    )
                }
            }
            Box(Modifier.fillMaxWidth().height(LodyStroke.default).background(colors.borderSubtle))
            val codeVScroll = rememberScrollState()
            val codeHScroll = rememberScrollState()
            SelectionContainer(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .lodyVerticalScrollbar(codeVScroll)
                    .verticalScroll(codeVScroll),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = LodySpacing.md),
                    verticalAlignment = Alignment.Top,
                ) {
                    DisableSelection {
                        androidx.compose.foundation.text.BasicText(
                            text = lineNumbersText,
                            style = lineNumberStyle,
                            softWrap = false,
                            modifier = Modifier.padding(start = LodySpacing.lg, end = LodySpacing.md),
                        )
                    }
                    androidx.compose.foundation.text.BasicText(
                        text = highlighted,
                        style = codeTextStyle,
                        softWrap = false,
                        modifier = Modifier
                            .weight(1f)
                            .lodyHorizontalScrollbar(codeHScroll)
                            .horizontalScroll(codeHScroll)
                            .padding(end = LodySpacing.lg),
                    )
                }
            }
        }
    }
}

@Composable
private fun produceCodeHighlights(
    code: String,
    language: String?,
    isDark: Boolean,
    theme: SyntaxTheme?,
): State<AnnotatedString> {
    val cached = remember(code, language, isDark, theme) {
        CodeHighlightCache.get(code, language, isDark, theme)
    }
    if (cached != null) {
        return remember(cached) { mutableStateOf(cached) }
    }
    if (LocalInspectionMode.current) {
        val highlighted = remember(code, language, isDark, theme) {
            CodeHighlightCache.getOrCompute(code, language, isDark, theme)
        }
        return remember(highlighted) { mutableStateOf(highlighted) }
    }
    return produceState(AnnotatedString(code), code, language, isDark, theme) {
        val job = launch(Dispatchers.Default) {
            value = CodeHighlightCache.getOrCompute(code, language, isDark, theme)
        }
        awaitDispose { job.cancel() }
    }
}

internal fun isDiffCodeLanguage(language: String?): Boolean {
    val name = language
        ?.trim()
        ?.takeWhile { !it.isWhitespace() && it != '{' && it != ',' }
        .orEmpty()
    return name.equals("diff", ignoreCase = true) || name.equals("patch", ignoreCase = true)
}

internal fun buildCodeHighlights(
    code: String,
    language: String?,
    isDark: Boolean,
    theme: SyntaxTheme?,
): AnnotatedString {
    if (isDiffCodeLanguage(language)) {
        return buildDiffCodeHighlights(code, isDark)
    }
    val name = language?.trim().orEmpty()
    val syntaxLanguage = if (name.equals("golang", ignoreCase = true)) SyntaxLanguage.GO
        else SyntaxLanguage.getByName(name) ?: SyntaxLanguage.DEFAULT
    val palette = theme ?: SyntaxThemes.atom(isDark)
    fun style(rgb: Int) = SpanStyle(color = Color(rgb).copy(alpha = 1f))
    return buildAnnotatedString {
        append(code)
        val source = if (syntaxLanguage == SyntaxLanguage.GO) {
            highlightGoLiteralsAndComments(code, style(palette.string), style(palette.comment), style(palette.multilineComment))
        } else code
        val highlights = Highlights.Builder()
            .theme(palette)
            .code(source)
            .language(syntaxLanguage)
            .build()
            .getHighlights()
        for (highlight in highlights) {
            val start = highlight.location.start.coerceIn(0, code.length)
            val end = highlight.location.end.coerceIn(start, code.length)
            if (end <= start) continue
            val spanStyle = when (highlight) {
                is ColorHighlight -> style(highlight.rgb)
                is BoldHighlight -> SpanStyle(fontWeight = FontWeight.Bold)
            }
            addStyle(style = spanStyle, start = start, end = end)
        }
    }
}

private fun buildDiffCodeHighlights(code: String, isDark: Boolean): AnnotatedString {
    val colors = if (isDark) LodyDarkColors else LodyLightColors
    val addedStyle = SpanStyle(color = colors.diffAddedText)
    val removedStyle = SpanStyle(color = colors.diffRemovedText)
    val hunkStyle = SpanStyle(color = colors.diffHunkText)
    return buildAnnotatedString {
        append(code)
        var index = 0
        val length = code.length
        while (index < length) {
            val start = index
            var end = start
            while (end < length && code[end] != '\n' && code[end] != '\r') {
                end++
            }
            if (end > start) {
                val lineStyle = when {
                    code[start] == '+' && !(start + 2 < end && code[start + 1] == '+' && code[start + 2] == '+') -> addedStyle
                    code[start] == '-' && !(start + 2 < end && code[start + 1] == '-' && code[start + 2] == '-') -> removedStyle
                    code[start] == '@' && start + 1 < end && code[start + 1] == '@' -> hunkStyle
                    else -> null
                }
                if (lineStyle != null) {
                    addStyle(style = lineStyle, start = start, end = end)
                }
            }
            index = end
            while (index < length && (code[index] == '\n' || code[index] == '\r')) {
                index++
            }
        }
    }
}

// Highlights finds comments before strings in every language, so '#' hides its closing
// quote and the next rune can turn intervening Go code into a string. Scan in source
// order, leaving equal-width blanks for the library's keyword and operator passes.
internal fun AnnotatedString.Builder.highlightGoLiteralsAndComments(
    code: String,
    literal: SpanStyle,
    lineComment: SpanStyle,
    blockComment: SpanStyle,
): String {
    val masked = code.toCharArray()
    var i = 0
    while (i < code.length) {
        val start = i
        val first = code[i++]
        val style = when {
            first == '/' && code.getOrNull(i) == '/' -> {
                while (i < code.length && code[i] != '\n' && code[i] != '\r') i++
                lineComment
            }
            first == '/' && code.getOrNull(i) == '*' -> {
                val close = code.indexOf("*/", i + 1)
                i = if (close < 0) code.length else close + 2
                blockComment
            }
            first == '`' -> {
                val close = code.indexOf('`', i)
                i = if (close < 0) code.length else close + 1
                literal
            }
            first == '\'' || first == '"' -> {
                while (i < code.length && code[i] != '\n' && code[i] != '\r') {
                    val ch = code[i++]
                    if (ch == first) break
                    if (ch == '\\' && i < code.length && code[i] != '\n' && code[i] != '\r') i++
                }
                literal
            }
            else -> continue
        }
        addStyle(style, start, i)
        masked.fill(' ', start, i)
    }
    return masked.concatToString()
}

@Composable
private fun MarkdownCompactIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .size(LodySize.controlSm)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun MarkdownCopyIconButton(
    text: String,
    copyLabel: String,
    compact: Boolean = false,
) {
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
    val onClick: () -> Unit = {
        haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
        if (clipboardTextTooLarge(text)) {
            Toast.makeText(context, R.string.chat_diff_copy_too_large, Toast.LENGTH_SHORT).show()
        } else {
            clipboard.setText(AnnotatedString(text))
            copyCount++
        }
    }
    val icon: @Composable () -> Unit = {
        Icon(
            imageVector = if (copied) LodyIcons.Check else LodyIcons.Copy,
            contentDescription = if (copied) stringResource(R.string.message_copied) else copyLabel,
            tint = if (copied) colors.successDefault else colors.iconSecondary,
            modifier = Modifier.size(LodyIconSize.sm),
        )
    }
    if (compact) {
        MarkdownCompactIconButton(onClick = onClick, content = icon)
    } else {
        LodyIconButton(onClick = onClick, content = icon)
    }
}

internal fun isMarkdownCheckboxChecked(content: String, node: ASTNode): Boolean =
    node.getTextInNode(content).contains("[x]", ignoreCase = true)

@Composable
internal fun LodyMarkdownCheckbox(
    model: MarkdownComponentModel,
    secondary: Boolean,
) {
    val colors = LodyTheme.colors
    val checked = remember(model.content, model.node) {
        isMarkdownCheckboxChecked(model.content, model.node)
    }
    val shape = RoundedCornerShape(LodyRadius.xs)
    DisableSelection {
        Box(
            modifier = Modifier
                .padding(top = if (secondary) 3.dp else 4.dp, end = LodySpacing.sm)
                .size(16.dp)
                .clip(shape)
                .then(
                    if (checked) {
                        Modifier.background(colors.accentDefault)
                    } else {
                        Modifier.border(LodyStroke.strong, colors.borderStrong, shape)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(
                    imageVector = LodyIcons.Check,
                    contentDescription = null,
                    tint = colors.textOnAccentDefault,
                    modifier = Modifier.size(LodyIconSize.xs),
                )
            }
        }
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
