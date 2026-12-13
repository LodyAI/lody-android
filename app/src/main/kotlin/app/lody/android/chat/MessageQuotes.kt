package app.lody.android.chat

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.BreakIterator
import app.lody.android.R
import app.lody.android.designsystem.LodyButton
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTextButton
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.MessageQuoteBlock
import app.lody.android.runtime.MessageQuoteCard
import app.lody.android.runtime.MessageReference
import app.lody.android.runtime.TurnItem

/**
 * Message quotes with comments, as Web sends them (`@lody/shared` message-quote.ts): the
 * runtime writes the final text and its `message_quote` spans; this formats the same text for
 * the optimistic bubble and splits a turn's text around its quote blocks for display.
 */
internal object MessageQuotes {
    /** Web `MAX_SELECTION_TEXT`, in UTF-16 code units (Kotlin `String.length`). */
    const val MAX_CHARS = 50_000
    private const val HEADER = "<message-quote>\nQuoted message (context):\n"
    private const val FOOTER = "\n</message-quote>"

    /** The session's computer accepts quote spans (`protocolCapabilities.messageQuotes` >= 1). */
    fun supported(capabilities: Map<String, Int>) = (capabilities["messageQuotes"] ?: 0) >= 1

    fun format(snapshot: String): String =
        HEADER + snapshot.replace("\r\n", "\n").replace('\r', '\n').split('\n').joinToString("\n") { "> $it" } + FOOTER

    /**
     * The snapshot inside a wire-format quote block ([format]'s text), or null when [text] is not
     * such a block. Presented text from older clients keeps only the block, without the span's
     * `quote` field; the block itself then carries the snapshot.
     */
    fun snapshotFromBlock(text: String): String? {
        if (!text.startsWith(HEADER) || !text.endsWith(FOOTER) || text.length <= HEADER.length + FOOTER.length) return null
        val lines = text.substring(HEADER.length, text.length - FOOTER.length).split('\n')
        if (lines.any { !it.startsWith("> ") }) return null
        return lines.joinToString("\n") { it.removePrefix("> ") }.takeIf { it.isNotBlank() }
    }

    /**
     * The bubble's preview, as iOS `ChatUserMentions.quoteBlock`: at most [maxLines] source lines
     * and [maxChars] characters (grapheme clusters, as Swift's `String.prefix`), ending in "…"
     * when either cut. A wrapped paragraph is one source line and may run on, so a quote is never
     * clipped to a fixed number of visual lines.
     */
    fun preview(snapshot: String, maxLines: Int = 3, maxChars: Int = 240): String {
        val lines = snapshot.split('\n').take(maxLines).joinToString("\n")
        val shown = lines.takeGraphemes(maxChars)
        // iOS trims `.whitespaces` only — tab and Unicode space separators, not line breaks — so a
        // cut landing on a line break keeps it and "…" starts the next line.
        return if (shown.length < snapshot.length) {
            shown.trimEnd { it == '\t' || it.category == CharCategory.SPACE_SEPARATOR } + "…"
        } else shown
    }

    /** The first [max] grapheme clusters, so an emoji pair or a base character with its accents is never split. */
    private fun String.takeGraphemes(max: Int): String {
        if (length <= max) return this
        val boundary = BreakIterator.getCharacterInstance()
        boundary.setText(this)
        var end = 0
        repeat(max) {
            val next = boundary.next()
            if (next == BreakIterator.DONE) return this
            end = next
        }
        return substring(0, end)
    }

    /**
     * The width left for a quote's text beside its bar and gap. A window narrower than the bar
     * still measures with a valid constraint instead of a negative one.
     */
    fun quoteTextWidth(textWidth: Int, barWidth: Int): Int = (textWidth - barWidth).coerceAtLeast(0)

    /**
     * Line caps for the segments of a collapsed user bubble, in order; null hides a segment past
     * the budget. iOS clips the whole user label to [limit] lines, quote blocks included, so the
     * text, quotes and comments share one budget instead of each keeping six lines.
     */
    fun collapsedLineCaps(lines: List<Int>, limit: Int = 6): List<Int?> {
        var left = limit
        return lines.map { count ->
            val shown = if (left <= 0) null else minOf(count, left)
            left = maxOf(0, left - count)
            shown
        }
    }

    /** The turn as the runtime composes it: the main text, then each card's block and comment, joined by blank lines. */
    fun compose(text: String, cards: List<MessageQuoteCard>): Pair<String, List<MessageQuoteBlock>> {
        val out = StringBuilder(text)
        val blocks = cards.map { card ->
            if (out.isNotEmpty()) out.append("\n\n")
            val start = out.length
            out.append(format(card.snapshot))
            val block = MessageQuoteBlock(start, out.length, card.snapshot)
            card.comment.trim().takeIf { it.isNotEmpty() }?.let { out.append("\n\n").append(it) }
            block
        }
        return out.toString() to blocks
    }

    sealed interface Segment {
        /** Text around the quotes, blank lines at its edges removed, with its references rebased; [comment] when it directly follows a quote. */
        data class Plain(val text: String, val references: List<MessageReference>, val comment: Boolean = false) : Segment
        data class Quote(val snapshot: String) : Segment
    }

    /** [text] split at its quote blocks, in order; without quotes, the text as one segment. */
    fun segments(text: String, references: List<MessageReference>, quotes: List<MessageQuoteBlock>): List<Segment> {
        val valid = quotes.filter { it.start >= 0 && it.end <= text.length && it.end > it.start }.sortedBy { it.start }
            .fold(emptyList<MessageQuoteBlock>()) { kept, quote -> if (kept.isNotEmpty() && quote.start < kept.last().end) kept else kept + quote }
        if (valid.isEmpty()) return listOf(Segment.Plain(text, references))
        val result = ArrayList<Segment>()
        fun plain(from: Int, to: Int) {
            var start = from
            var end = to
            val inSlice = references.filter { it.start >= from && it.end <= to }
            val minStart = inSlice.minOfOrNull { it.start } ?: end
            val maxEnd = inSlice.maxOfOrNull { it.end } ?: start
            while (start < minStart && text[start].isWhitespace()) start++
            while (end > maxOf(start, maxEnd) && text[end - 1].isWhitespace()) end--
            if (start >= end) return
            val inside = inSlice.map { MessageReference(it.start - start, it.end - start) }
            result += Segment.Plain(text.substring(start, end), inside, result.lastOrNull() is Segment.Quote)
        }
        var cursor = 0
        valid.forEach { quote ->
            plain(cursor, quote.start)
            result += Segment.Quote(quote.snapshot)
            cursor = quote.end
        }
        plain(cursor, text.length)
        return result
    }

    /**
     * A located quote origin in the transcript: [rowKey] identifies the highlighted block or entry
     * (e.g. `turn:content:item#2`, `turn:content:item`, or a user entry id), [expandWorkedKey]
     * names any collapsed "Worked for …" disclosure that hides it, [scrollRowKey] gives the
     * enclosing LazyColumn item key when a finished multi-block answer or plan shares one row,
     * and [expandPlanKey] names a clamped plan card to expand before aligning.
     */
    data class SourceTarget(
        val rowKey: String,
        val expandWorkedKey: String? = null,
        val scrollRowKey: String = rowKey,
        val expandPlanKey: String? = null,
    )

    private val markdownLinkRegex = Regex("""\[([^\]]+)\]\([^)]+\)""")
    private val markdownFenceRegex = Regex("""(?m)^`{3,}[^\n]*$""")
    private val markdownPrefixRegex = Regex("""(?m)^\s*(?:#{1,6}\s+|>\s*|[-*+]\s+|\d+\.\s+)""")
    private val markdownSyntaxRegex = Regex("""[*_~`]+""")

    private fun normalizeMatch(text: String): String =
        text.replace("\r\n", "\n").replace('\r', '\n').replace(Regex("\\s+"), " ").trim()

    private fun stripMarkdown(text: String): String =
        normalizeMatch(
            text
                .replace(markdownLinkRegex, "$1")
                .replace(markdownFenceRegex, " ")
                .replace(markdownPrefixRegex, "")
                .replace(markdownSyntaxRegex, ""),
        )

    private fun matchesSnapshot(haystack: String, needleRaw: String, needlePlain: String, isMarkdown: Boolean): Boolean {
        val hayRaw = normalizeMatch(haystack)
        if (hayRaw.isEmpty()) return false
        if (needleRaw.isNotEmpty() && hayRaw.contains(needleRaw, ignoreCase = true)) return true
        if (needlePlain.isNotEmpty() && hayRaw.contains(needlePlain, ignoreCase = true)) return true
        if (isMarkdown && needlePlain.isNotEmpty()) {
            val hayPlain = stripMarkdown(haystack)
            if (hayPlain.isNotEmpty() && hayPlain.contains(needlePlain, ignoreCase = true)) return true
        }
        return false
    }

    /**
     * Reverse-search earlier transcript entries to locate the original passage for a tapped quote.
     * Skips quote blocks inside earlier user bubbles so re-quoted text jumps to its true origin.
     */
    fun findSource(entries: List<ChatEntry>, beforeEntryId: String, snapshot: String): SourceTarget? {
        val needleRaw = normalizeMatch(snapshot)
        val needlePlain = stripMarkdown(snapshot)
        if (needleRaw.isEmpty() && needlePlain.isEmpty()) return null

        val endIndex = entries.indexOfFirst { it.id == beforeEntryId }.let { if (it >= 0) it else entries.size }
        for (index in endIndex - 1 downTo 0) {
            when (val entry = entries[index]) {
                is ChatEntry.Assistant -> {
                    fun scanBlocks(blocks: List<TurnLayout.Block>, expandWorkedKey: String?): SourceTarget? {
                        for (blockIndex in blocks.size - 1 downTo 0) {
                            val block = blocks[blockIndex] as? TurnLayout.Content ?: continue
                            when (val item = block.item) {
                                is TurnItem.Text -> {
                                    val rendered = entry.prose[item.id]?.blocks.orEmpty()
                                    for (partIndex in rendered.size - 1 downTo 0) {
                                        if (matchesSnapshot(rendered[partIndex], needleRaw, needlePlain, isMarkdown = true)) {
                                            return SourceTarget(
                                                rowKey = "${block.key}#$partIndex",
                                                expandWorkedKey = expandWorkedKey,
                                                scrollRowKey = "${block.key}#0",
                                            )
                                        }
                                    }
                                    if (rendered.size > 1 && matchesSnapshot(rendered.joinToString("\n\n"), needleRaw, needlePlain, isMarkdown = true)) {
                                        return SourceTarget(
                                            rowKey = block.key,
                                            expandWorkedKey = expandWorkedKey,
                                            scrollRowKey = "${block.key}#0",
                                        )
                                    }
                                    if (matchesSnapshot(item.text, needleRaw, needlePlain, isMarkdown = true)) {
                                        val rowKey = when {
                                            rendered.size > 1 -> block.key
                                            rendered.size == 1 -> "${block.key}#0"
                                            else -> block.key
                                        }
                                        val scrollKey = if (rendered.isNotEmpty()) "${block.key}#0" else block.key
                                        return SourceTarget(rowKey, expandWorkedKey, scrollRowKey = scrollKey)
                                    }
                                }
                                is TurnItem.ProposedPlan -> {
                                    val parts = entry.prose[item.id]?.blocks ?: listOf(item.markdown)
                                    for (partIndex in parts.size - 1 downTo 0) {
                                        if (matchesSnapshot(parts[partIndex], needleRaw, needlePlain, isMarkdown = true)) {
                                            return SourceTarget(
                                                rowKey = "${block.key}#$partIndex",
                                                expandWorkedKey = expandWorkedKey,
                                                scrollRowKey = block.key,
                                                expandPlanKey = block.key,
                                            )
                                        }
                                    }
                                    if (matchesSnapshot(item.markdown, needleRaw, needlePlain, isMarkdown = true)) {
                                        return SourceTarget(
                                            rowKey = block.key,
                                            expandWorkedKey = expandWorkedKey,
                                            scrollRowKey = block.key,
                                            expandPlanKey = block.key,
                                        )
                                    }
                                }
                                is TurnItem.Tool -> {
                                    val carriedPlan = item.plan?.takeIf {
                                        item.kind == "switch_mode" && !entry.layout.separatePlan && it.isNotBlank()
                                    } ?: continue
                                    val parts = entry.prose[item.id]?.blocks ?: listOf(carriedPlan)
                                    for (partIndex in parts.size - 1 downTo 0) {
                                        if (matchesSnapshot(parts[partIndex], needleRaw, needlePlain, isMarkdown = true)) {
                                            return SourceTarget(
                                                rowKey = "${block.key}#$partIndex",
                                                expandWorkedKey = expandWorkedKey,
                                                scrollRowKey = block.key,
                                                expandPlanKey = block.key,
                                            )
                                        }
                                    }
                                    if (matchesSnapshot(carriedPlan, needleRaw, needlePlain, isMarkdown = true)) {
                                        return SourceTarget(
                                            rowKey = block.key,
                                            expandWorkedKey = expandWorkedKey,
                                            scrollRowKey = block.key,
                                            expandPlanKey = block.key,
                                        )
                                    }
                                }
                                else -> continue
                            }
                        }
                        val textBlocks = blocks.mapNotNull { block ->
                            val content = block as? TurnLayout.Content ?: return@mapNotNull null
                            val textItem = content.item as? TurnItem.Text ?: return@mapNotNull null
                            content to textItem
                        }
                        if (textBlocks.size > 1) {
                            val combined = textBlocks.joinToString("\n\n") { (_, item) ->
                                entry.prose[item.id]?.blocks?.joinToString("\n\n")?.takeIf { it.isNotBlank() } ?: item.text
                            }
                            if (matchesSnapshot(combined, needleRaw, needlePlain, isMarkdown = true)) {
                                val (firstBlock, firstItem) = textBlocks.first()
                                val rendered = entry.prose[firstItem.id]?.blocks.orEmpty()
                                val rowKey = when {
                                    rendered.size > 1 -> firstBlock.key
                                    rendered.size == 1 -> "${firstBlock.key}#0"
                                    else -> firstBlock.key
                                }
                                val scrollKey = if (rendered.isNotEmpty()) "${firstBlock.key}#0" else firstBlock.key
                                return SourceTarget(rowKey, expandWorkedKey, scrollRowKey = scrollKey)
                            }
                        }
                        return null
                    }
                    scanBlocks(entry.layout.visible, expandWorkedKey = null)?.let { return it }
                    if (entry.layout.folded) {
                        scanBlocks(entry.layout.folding, expandWorkedKey = "${entry.id}#worked")?.let { return it }
                    }
                }
                is ChatEntry.User -> {
                    val nonQuoteText = segments(entry.text, entry.references, entry.quotes)
                        .filterIsInstance<Segment.Plain>()
                        .joinToString("\n\n") { it.text }
                    if (matchesSnapshot(nonQuoteText, needleRaw, needlePlain, isMarkdown = false)) {
                        return SourceTarget(entry.id)
                    }
                }
                is ChatEntry.Operations -> Unit
            }
        }
        return null
    }
}

/** Row key currently highlighted after tapping a quote in a user message. */
internal val LocalQuoteHighlightKey = compositionLocalOf<String?> { null }

/** One-shot `(entryId, jumpSerial)` requesting a collapsed user bubble to expand on quote jump. */
internal val LocalQuoteExpandTarget = compositionLocalOf<Pair<String, Int>?> { null }

/**
 * Mutable coordinate holder reporting a highlighted sub-block's `(topInRowPx, heightPx)` inside a
 * finished multi-block `markdown-run` row so quote jumps can align deep paragraphs without adding
 * layout observers to ordinary rows.
 */
@Stable
internal class QuoteSubBlockBounds {
    private var key: String? = null
    private var topPx: Int = 0
    private var heightPx: Int = 0

    fun record(blockKey: String, topInRowPx: Int, heightPx: Int) {
        this.key = blockKey
        this.topPx = topInRowPx
        this.heightPx = heightPx
    }

    fun read(blockKey: String): Pair<Int, Int>? =
        if (key == blockKey && heightPx > 0) topPx to heightPx else null

    fun clear() {
        key = null
        topPx = 0
        heightPx = 0
    }
}

internal val LocalQuoteSubBlockBounds = staticCompositionLocalOf<QuoteSubBlockBounds?> { null }

/**
 * The transcript's one live selection. Each selectable answer surface owns its own
 * [SelectionContainer], which only clears for taps inside itself; this lets a new selection, or a
 * tap anywhere else in the transcript ([clearsTranscriptSelection]), clear the previous one. A
 * finished answer's paragraphs share one surface, so its selection spans them.
 */
@Stable
internal class TranscriptSelection {
    private var active: SelectionState? = null

    fun selected(state: SelectionState) {
        if (active !== state) active?.clear()
        active = state
    }

    fun released(state: SelectionState) {
        if (active === state) active = null
    }

    fun clear() {
        active?.clear()
        active = null
    }
}

internal val LocalTranscriptSelection = staticCompositionLocalOf<TranscriptSelection?> { null }

/**
 * Clears [selection] on a tap anywhere in this area. Observed before the children so a link or
 * another block still gets the tap; drags (scrolling) and long presses (selecting) never clear.
 */
internal fun Modifier.clearsTranscriptSelection(selection: TranscriptSelection) = pointerInput(selection) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var tapped = false
        withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                if (!change.pressed) { tapped = true; break }
            }
        }
        if (tapped) selection.clear()
    }
}

/** Quotes a selected passage into the conversation composer; null where there is no composer. */
internal val LocalMessageQuoter = compositionLocalOf<((String) -> Unit)?> { null }

/**
 * Makes [content]'s text selectable within this one surface, with Quote beside the system Copy
 * and Select all. A finished answer passes all of its paragraphs here, so one passage can span
 * them. The passage comes from the selection state, so the clipboard is never touched.
 * Without a quoter (previews, no composer) the content renders as before.
 */
@Composable
internal fun QuotableSelection(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val quote = LocalMessageQuoter.current
    if (quote == null) {
        Box(modifier) { content() }
        return
    }
    val state = rememberSelectionState()
    val transcript = LocalTranscriptSelection.current
    if (transcript != null) {
        // Avoid spawning a LaunchedEffect + snapshotFlow per scrolled block: only the single block
        // that actually holds an active selection registers with TranscriptSelection.
        val hasSelection by remember(state) { androidx.compose.runtime.derivedStateOf { state.selectedTexts.isNotEmpty() } }
        if (hasSelection) {
            DisposableEffect(state, transcript) {
                transcript.selected(state)
                onDispose { transcript.released(state) }
            }
        }
    }
    val label = stringResource(R.string.quote_action)
    Box(modifier.appendTextContextMenuComponents {
        item(key = QuoteMenuKey, label = label) {
            val text = state.selectedTexts.joinToString("\n") { it.text }
            close()
            state.clear()
            quote(text)
        }
    }) {
        Box(Modifier.excludesKeyboardTapDismiss()) {
            SelectionContainer(state) { content() }
        }
    }
}

private val QuoteMenuKey = Any()

/**
 * A quoted snapshot: a leading bar and secondary text, clipped to [maxLines] when given. With
 * [linked] the text reads as the Web quote link (iOS system link ink, underlined a little under
 * the glyphs); the sheets and composer keep the secondary ink. Assistive tech reads the shown text,
 * as iOS's truncated label; the full snapshot lives behind a tap.
 */
@Composable
internal fun QuoteSnapshot(
    snapshot: String,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    linked: Boolean = false,
    onOverflow: (Boolean) -> Unit = {},
    findLeafKey: Long? = null,
) {
    val colors = LodyTheme.colors
    // The bubble clips this row to a rounded rect, and the last line's underline sits just below
    // the text bounds; reserve that strip so the final line keeps its underline too.
    val underlineReserve = with(LocalDensity.current) { QuoteUnderlineOffset.toDp() + QuoteUnderlineStroke.toDp() }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val findHighlight = if (findLeafKey != null && LocalBlockFindContext.current != null) {
        rememberLeafFindHighlight(remember(snapshot) { androidx.compose.ui.text.AnnotatedString(snapshot) }, findLeafKey, layout)
    } else {
        LeafFindHighlight.None
    }
    val underline = if (linked) Modifier.drawBehind {
        val result = layout ?: return@drawBehind
        val stroke = QuoteUnderlineStroke.toPx()
        for (line in 0 until result.lineCount) {
            val baseline = result.getLineBaseline(line)
            drawLine(
                colors.textQuoteLink,
                Offset(result.getLineLeft(line), baseline + QuoteUnderlineOffset.toPx()),
                Offset(result.getLineRight(line), baseline + QuoteUnderlineOffset.toPx()),
                strokeWidth = stroke,
            )
        }
    } else Modifier
    Row(modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
        Box(Modifier.width(QuoteBarWidth).fillMaxHeight().background(colors.borderStrong, RoundedCornerShape(LodyRadius.full)))
        Text(
            snapshot, style = LodyTheme.typography.reading,
            color = if (linked) colors.textQuoteLink else colors.textSecondary,
            maxLines = maxLines, overflow = TextOverflow.Ellipsis,
            onTextLayout = {
                layout = it
                onOverflow(it.hasVisualOverflow)
            },
            modifier = Modifier.weight(1f, fill = false)
                .then(if (linked) Modifier.padding(bottom = underlineReserve) else Modifier)
                .then(underline)
                .then(findHighlight.drawModifier(layout)),
        )
    }
}

/** Room under the baseline before a quote link's underline, so the line does not touch the glyphs. */
private val QuoteUnderlineOffset = 6.sp
private val QuoteUnderlineStroke = 1.sp

internal val QuoteBarWidth = LodyStroke.focus + LodyStroke.default

/**
 * Writes or edits a quote card's comment. The snapshot above it is read only (collapsed to a few
 * lines, expandable); the comment field takes focus at once and may stay empty. Dismissing
 * discards a new quote and leaves an edited card unchanged.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuoteSheet(snapshot: String, comment: String, editing: Boolean, onDismiss: () -> Unit, onSave: (String) -> Unit, onRemove: () -> Unit) {
    val colors = LodyTheme.colors
    var text by remember(snapshot) { mutableStateOf(comment) }
    var expanded by remember(snapshot) { mutableStateOf(false) }
    var overflowing by remember(snapshot) { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(),
        containerColor = colors.bgBase,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg).padding(bottom = LodySpacing.lg),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
        ) {
            // The keyboard comes up with the sheet; a field not yet attached just stays unfocused.
            LaunchedEffect(Unit) { androidx.compose.runtime.withFrameNanos { }; runCatching { focus.requestFocus() } }
            val shown = stringResource(R.string.quote_snapshot)
            Column(Modifier.heightIn(max = QuoteSheetSnapshotMax).verticalScroll(rememberScrollState()).semantics { contentDescription = shown }) {
                QuoteSnapshot(snapshot, maxLines = if (expanded) Int.MAX_VALUE else 4, onOverflow = { if (!expanded) overflowing = it })
            }
            if (overflowing || expanded) LodyTextButton(onClick = { expanded = !expanded }) {
                Text(stringResource(if (expanded) R.string.message_show_less else R.string.message_show_more), color = colors.textSecondary)
            }
            OutlinedTextField(
                text, { text = it },
                placeholder = { Text(stringResource(R.string.quote_comment_placeholder), color = colors.textPlaceholder) },
                textStyle = LodyTheme.typography.body.copy(color = colors.textPrimary),
                minLines = 3, maxLines = 8,
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (editing) LodyTextButton(onClick = onRemove) {
                    Text(stringResource(R.string.quote_remove), color = colors.dangerDefault)
                }
                Spacer(Modifier.weight(1f))
                LodyButton(
                    onClick = { onSave(text.trim()) }, shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentSolid, contentColor = colors.textOnAccent),
                ) { Text(stringResource(if (editing) R.string.quote_save else R.string.quote_add)) }
            }
        }
    }
}

private val QuoteSheetSnapshotMax = LodySize.controlLg * 6

/**
 * A quote block's full snapshot in a sheet, selectable and copyable; user messages are not quotable.
 * The content runs beneath the navigation bar and a trailing inset lets it scroll clear of it,
 * the same way the files and diff sheets do.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuoteSnapshotSheet(snapshot: String, onDismiss: () -> Unit) {
    // iOS presents its quote viewer at the medium detent: about half the screen, the snapshot at
    // the top and blank space below until the text needs more room (then it scrolls). The scroll
    // sits outside the selection container so its minimum height never reaches the snapshot's
    // bar; the bar stays as tall as the text.
    val medium = (LocalConfiguration.current.screenHeightDp * LodyLayout.sheetMediumFraction).dp
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(),
        containerColor = LodyTheme.colors.bgBase,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = medium).verticalScroll(rememberScrollState())
                .padding(horizontal = LodySpacing.lg).padding(top = LodySpacing.lg, bottom = LodySpacing.xl)
                .navigationBarsPadding(),
        ) { SelectionContainer { QuoteSnapshot(snapshot) } }
    }
}

/**
 * A quote card in the composer's attachment strip: the quote glyph, a short excerpt of the
 * snapshot and the comment's first line (or "Add comment"), with a remove control. Tapping it
 * reopens the comment sheet.
 */
@Composable
internal fun QuoteCardChip(card: MessageQuoteCard, onOpen: () -> Unit, onRemove: () -> Unit, modifier: Modifier = Modifier) {
    val colors = LodyTheme.colors
    val remove = stringResource(R.string.chat_attach_remove)
    val label = stringResource(R.string.quote_action)
    val comment = card.comment.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
    Row(
        modifier
            .widthIn(max = QuoteCardMaxWidth)
            .background(colors.fillSecondary, RoundedCornerShape(LodyRadius.md))
            .clickable(role = Role.Button, onClick = onOpen)
            .semantics { contentDescription = "$label: ${card.snapshot.take(80)}" }
            .padding(start = LodySpacing.sm, top = LodySpacing.xs, bottom = LodySpacing.xs, end = LodySpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        Icon(LodyIcons.Quote, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
        Column(Modifier.weight(1f, fill = false)) {
            Text(card.snapshot.replace(Regex("\\s+"), " ").trim(), style = LodyTheme.typography.footnote, color = colors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                comment ?: stringResource(R.string.quote_comment_placeholder),
                style = LodyTheme.typography.footnote, color = if (comment != null) colors.textPrimary else colors.textPlaceholder,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            Modifier
                .size(LodySize.controlSm)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onRemove)
                .semantics { contentDescription = "$remove $label" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(LodyIcons.Close, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.xs))
        }
    }
}

private val QuoteCardMaxWidth = LodySize.controlLg * 5
