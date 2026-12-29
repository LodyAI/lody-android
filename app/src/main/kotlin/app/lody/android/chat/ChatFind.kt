package app.lody.android.chat

import app.lody.android.runtime.TurnItem
import java.text.Normalizer
import java.util.Locale
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMTokenTypes

/** Half-open UTF-16 character range `[start, end)` within a text string. */
internal data class TextMatchRange(val start: Int, val end: Int) {
    init {
        require(start >= 0 && end >= start) { "Invalid range [$start, $end)" }
    }
}

/**
 * Case-insensitive and diacritic-insensitive non-overlapping substring search, mirroring iOS
 * `TextSearch.ranges` (`localizedStandardRange` semantics without allocating per-match slices).
 */
internal object TextSearch {
    /**
     * Returns all non-overlapping UTF-16 ranges of [query] in [text], left to right.
     * Blank queries return an empty list.
     */
    fun ranges(text: String, query: String): List<TextMatchRange> {
        val needle = query.trim()
        if (needle.isEmpty() || text.isEmpty()) return emptyList()
        if (isAscii(text) && isAscii(needle)) {
            return asciiRanges(text, needle)
        }
        return unicodeRanges(text, needle)
    }

    /**
     * Searches [text] while logically skipping [excluded] UTF-16 spans (such as inline file-link
     * icon placeholders and their synthetic spacer), returning each match split into one or more
     * non-excluded UTF-16 segments in [text] so highlight drawing never paints over icons.
     */
    fun rangesExcluding(
        text: String,
        query: String,
        excluded: List<TextMatchRange>,
    ): List<List<TextMatchRange>> {
        if (excluded.isEmpty()) {
            return ranges(text, query).map { listOf(it) }
        }
        val needle = query.trim()
        if (needle.isEmpty() || text.isEmpty()) return emptyList()
        val sortedExcluded = excluded
            .filter { it.start < it.end && it.start < text.length && it.end > 0 }
            .map { TextMatchRange(it.start.coerceIn(0, text.length), it.end.coerceIn(0, text.length)) }
            .sortedBy { it.start }
        if (sortedExcluded.isEmpty()) {
            return ranges(text, query).map { listOf(it) }
        }
        val filtered = StringBuilder(text.length)
        val mapToOriginal = IntArray(text.length)
        var outLen = 0
        var exIndex = 0
        var i = 0
        while (i < text.length) {
            while (exIndex < sortedExcluded.size && sortedExcluded[exIndex].end <= i) {
                exIndex++
            }
            val currentEx = sortedExcluded.getOrNull(exIndex)
            if (currentEx != null && i >= currentEx.start && i < currentEx.end) {
                i = currentEx.end
                continue
            }
            filtered.append(text[i])
            mapToOriginal[outLen++] = i
            i++
        }
        if (outLen == 0) return emptyList()
        val rawMatches = ranges(filtered.toString(), needle)
        if (rawMatches.isEmpty()) return emptyList()
        return rawMatches.mapNotNull { match ->
            val segments = ArrayList<TextMatchRange>(2)
            var segStart = mapToOriginal[match.start]
            var prev = segStart
            for (k in match.start + 1 until match.end) {
                val orig = mapToOriginal[k]
                if (orig != prev + 1) {
                    segments += TextMatchRange(segStart, prev + 1)
                    segStart = orig
                }
                prev = orig
            }
            segments += TextMatchRange(segStart, prev + 1)
            segments.takeIf { it.isNotEmpty() }
        }
    }

    private fun isAscii(value: String): Boolean {
        for (i in 0 until value.length) {
            if (value[i].code >= 128) return false
        }
        return true
    }

    private fun asciiRanges(text: String, needle: String): List<TextMatchRange> {
        val nLen = needle.length
        val limit = text.length - nLen
        if (limit < 0) return emptyList()
        val results = ArrayList<TextMatchRange>()
        var i = 0
        while (i <= limit) {
            if (text.regionMatches(i, needle, 0, nLen, ignoreCase = true)) {
                results += TextMatchRange(i, i + nLen)
                i += nLen
            } else {
                i++
            }
        }
        return results
    }

    private data class FoldedText(
        val folded: String,
        val origStart: IntArray,
        val origEnd: IntArray,
    )

    private fun foldUnicode(input: String): FoldedText {
        val sb = StringBuilder(input.length)
        var starts = IntArray(input.length + 4)
        var ends = IntArray(input.length + 4)
        var outCount = 0

        fun ensureCapacity(extra: Int) {
            val needed = outCount + extra
            if (needed <= starts.size) return
            val nextSize = maxOf(needed, starts.size * 2)
            starts = starts.copyOf(nextSize)
            ends = ends.copyOf(nextSize)
        }

        val locale = Locale.ROOT
        var i = 0
        while (i < input.length) {
            val cp = Character.codePointAt(input, i)
            val cpLen = Character.charCount(cp)
            val nextIndex = i + cpLen
            // Combining marks in the source belong to the preceding base character's span.
            if (isCombiningMark(cp)) {
                if (outCount > 0) {
                    ends[outCount - 1] = nextIndex
                }
                i = nextIndex
                continue
            }
            val piece = input.substring(i, nextIndex)
            val decomposed = Normalizer.normalize(piece, Normalizer.Form.NFD)
            var j = 0
            while (j < decomposed.length) {
                val dcp = Character.codePointAt(decomposed, j)
                val dLen = Character.charCount(dcp)
                if (!isCombiningMark(dcp)) {
                    val lowered = decomposed.substring(j, j + dLen).lowercase(locale)
                    ensureCapacity(lowered.length)
                    for (c in 0 until lowered.length) {
                        sb.append(lowered[c])
                        starts[outCount] = i
                        ends[outCount] = nextIndex
                        outCount++
                    }
                }
                j += dLen
            }
            i = nextIndex
        }
        return FoldedText(sb.toString(), starts, ends)
    }

    private fun isCombiningMark(codePoint: Int): Boolean {
        val type = Character.getType(codePoint)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt()
    }

    private fun unicodeRanges(text: String, needle: String): List<TextMatchRange> {
        val foldedNeedle = foldUnicode(needle).folded
        if (foldedNeedle.isEmpty()) return emptyList()
        val foldedHay = foldUnicode(text)
        val hay = foldedHay.folded
        val nLen = foldedNeedle.length
        if (hay.length < nLen) return emptyList()
        val results = ArrayList<TextMatchRange>()
        var pos = 0
        while (pos <= hay.length - nLen) {
            val found = hay.indexOf(foldedNeedle, pos)
            if (found < 0) break
            val start = foldedHay.origStart[found]
            val end = foldedHay.origEnd[found + nLen - 1]
            if (end > start) {
                results += TextMatchRange(start, end)
            }
            pos = found + nLen
        }
        return results
    }
}

/**
 * Leaf text segment within a [ParsedMarkdownBlock], keyed by AST offsets so Compose highlight
 * drawing maps matches to exact ordinals regardless of recomposition order.
 */
internal data class MarkdownTextLeaf(
    val leafKey: Long,
    val text: String,
)

/**
 * Extracts readable plain text leaves from a [ParsedMarkdownBlock], mirroring iOS
 * `MarkdownPlainText` and Android's `MarkdownRendering` / `FileLinks` pipeline:
 * no link URLs, format delimiters, fence markers, HTML tags, or inline media cards escape into
 * search results.
 */
internal object MarkdownPlainText {
    internal const val CODE_LEAF_KEY: Long = -1L

    internal fun packOffsets(startOffset: Int, endOffset: Int): Long =
        (startOffset.toLong() shl 32) or (endOffset.toLong() and 0xFFFF_FFFFL)

    fun leaves(parsed: ParsedMarkdownBlock): List<MarkdownTextLeaf> {
        if (parsed.mermaidSource != null || parsed.genuiFence != null || parsed.genuiHtmlFence != null) return emptyList()
        parsed.codeFence?.let { fence ->
            return if (fence.code.isEmpty()) emptyList() else listOf(MarkdownTextLeaf(CODE_LEAF_KEY, fence.code))
        }
        parsed.table?.let { table ->
            return tableLeaves(parsed.text, table)
        }
        val out = ArrayList<MarkdownTextLeaf>()
        collectBlockLeaves(parsed.text, parsed.node, out)
        return out
    }

    fun plainText(parsed: ParsedMarkdownBlock): String =
        leaves(parsed).joinToString("\n") { it.text }

    fun plainText(markdown: String): String =
        plainText(ChatMarkdownStore.getOrParse(markdown))

    private fun tableLeaves(content: String, table: ParsedMarkdownTable): List<MarkdownTextLeaf> {
        val out = ArrayList<MarkdownTextLeaf>(table.columnCount * (table.rows.size + 1))
        for (cell in table.header) {
            if (cell != null) {
                val text = inlineText(content, cell)
                if (text.isNotEmpty()) out += MarkdownTextLeaf(packOffsets(cell.startOffset, cell.endOffset), text)
            }
        }
        for (row in table.rows) {
            for (cell in row) {
                if (cell != null) {
                    val text = inlineText(content, cell)
                    if (text.isNotEmpty()) out += MarkdownTextLeaf(packOffsets(cell.startOffset, cell.endOffset), text)
                }
            }
        }
        return out
    }

    private fun collectBlockLeaves(content: String, node: ASTNode, out: MutableList<MarkdownTextLeaf>) {
        when (node.type) {
            MarkdownElementTypes.PARAGRAPH -> {
                if (node.containsInlineMedia(content)) {
                    val run = ArrayList<ASTNode>()
                    fun flushRun() {
                        if (run.isEmpty()) return
                        val text = buildString {
                            for (child in run) appendInline(content, child, this)
                        }
                        if (text.isNotBlank()) {
                            out += MarkdownTextLeaf(
                                packOffsets(run.first().startOffset, run.last().endOffset),
                                text,
                            )
                        }
                        run.clear()
                    }
                    for (child in node.children) {
                        val isMedia = child.type == MarkdownElementTypes.IMAGE && classifyMarkdownImage(content, child) != null
                        if (isMedia) flushRun() else run += child
                    }
                    flushRun()
                } else {
                    val text = inlineText(content, node)
                    if (text.isNotEmpty()) {
                        out += MarkdownTextLeaf(packOffsets(node.startOffset, node.endOffset), text)
                    }
                }
            }
            MarkdownElementTypes.ATX_1,
            MarkdownElementTypes.ATX_2,
            MarkdownElementTypes.ATX_3,
            MarkdownElementTypes.ATX_4,
            MarkdownElementTypes.ATX_5,
            MarkdownElementTypes.ATX_6 -> {
                val inner = node.findChildOfType(MarkdownTokenTypes.ATX_CONTENT) ?: return
                val raw = inlineText(content, inner)
                val normalized = if (raw.startsWith(" ")) raw.substring(1) else raw
                if (normalized.isNotEmpty()) {
                    out += MarkdownTextLeaf(packOffsets(inner.startOffset, inner.endOffset), normalized)
                }
            }
            MarkdownElementTypes.SETEXT_1,
            MarkdownElementTypes.SETEXT_2 -> {
                val inner = node.findChildOfType(MarkdownTokenTypes.SETEXT_CONTENT) ?: return
                val raw = inlineText(content, inner)
                val normalized = if (raw.startsWith(" ")) raw.substring(1) else raw
                if (normalized.isNotEmpty()) {
                    out += MarkdownTextLeaf(packOffsets(inner.startOffset, inner.endOffset), normalized)
                }
            }
            MarkdownElementTypes.CODE_FENCE -> {
                val code = extractCodeFenceBody(content, node)
                if (code.isNotEmpty()) {
                    out += MarkdownTextLeaf(packOffsets(node.startOffset, node.endOffset), code)
                }
            }
            MarkdownElementTypes.CODE_BLOCK -> {
                val code = extractIndentedCodeBody(content, node)
                if (code.isNotEmpty()) {
                    out += MarkdownTextLeaf(packOffsets(node.startOffset, node.endOffset), code)
                }
            }
            GFMElementTypes.TABLE -> {
                extractMarkdownTable(content, node)?.let { out += tableLeaves(content, it) }
            }
            MarkdownTokenTypes.TEXT -> {
                val text = node.getTextInNode(content).toString()
                if (text.isNotEmpty()) {
                    out += MarkdownTextLeaf(packOffsets(node.startOffset, node.endOffset), text)
                }
            }
            MarkdownElementTypes.MARKDOWN_FILE,
            MarkdownElementTypes.BLOCK_QUOTE,
            MarkdownElementTypes.ORDERED_LIST,
            MarkdownElementTypes.UNORDERED_LIST,
            MarkdownElementTypes.LIST_ITEM -> {
                for (child in node.children) {
                    collectBlockLeaves(content, child, out)
                }
            }
            else -> Unit
        }
    }

    private fun extractCodeFenceBody(content: String, fence: ASTNode): String {
        val langNode = fence.children.firstOrNull { it.type == MarkdownTokenTypes.FENCE_LANG }
        val startNode = fence.children.firstOrNull { it.type == MarkdownTokenTypes.CODE_FENCE_START }
        val endNode = fence.children.lastOrNull { it.type == MarkdownTokenTypes.CODE_FENCE_END }
        var bodyStart = langNode?.endOffset ?: startNode?.endOffset ?: fence.startOffset
        if (bodyStart < content.length && content[bodyStart] == '\r') bodyStart++
        if (bodyStart < content.length && content[bodyStart] == '\n') bodyStart++
        val bodyEnd = (endNode?.startOffset ?: fence.endOffset).coerceIn(bodyStart, content.length)
        return content.substring(bodyStart, bodyEnd).trimEnd('\n', '\r')
    }

    private fun extractIndentedCodeBody(content: String, block: ASTNode): String =
        content.substring(block.startOffset, block.endOffset)
            .lines()
            .joinToString("\n") { line ->
                when {
                    line.startsWith("    ") -> line.drop(4)
                    line.startsWith("\t") -> line.drop(1)
                    else -> line
                }
            }
            .trimEnd('\n', '\r')

    internal fun inlineText(content: String, node: ASTNode): String = buildString {
        for (child in node.children) {
            appendInline(content, child, this)
        }
    }

    private fun appendInline(content: String, node: ASTNode, out: StringBuilder) {
        when (node.type) {
            MarkdownElementTypes.CODE_SPAN -> out.append(extractInlineCodeText(content, node))
            MarkdownElementTypes.INLINE_LINK -> {
                val linkText = node.findChildOfType(MarkdownElementTypes.LINK_TEXT)
                val beforeLen = out.length
                if (linkText != null) {
                    for (child in linkText.children) {
                        if (child.type != MarkdownTokenTypes.LBRACKET && child.type != MarkdownTokenTypes.RBRACKET) {
                            appendInline(content, child, out)
                        }
                    }
                }
                if (out.length == beforeLen) {
                    val dest = node.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)
                        ?.getTextInNode(content)?.toString()?.trim()?.removePrefix("<")?.removeSuffix(">")
                    dest?.let { ChatFileLink.parse(it) }?.let { out.append(it.name) }
                }
            }
            MarkdownElementTypes.FULL_REFERENCE_LINK,
            MarkdownElementTypes.SHORT_REFERENCE_LINK -> {
                val linkText = node.findChildOfType(MarkdownElementTypes.LINK_TEXT) ?: return
                for (child in linkText.children) {
                    if (child.type != MarkdownTokenTypes.LBRACKET && child.type != MarkdownTokenTypes.RBRACKET) {
                        appendInline(content, child, out)
                    }
                }
            }
            MarkdownElementTypes.AUTOLINK -> {
                val raw = node.getTextInNode(content).toString()
                out.append(raw.removePrefix("<").removeSuffix(">"))
            }
            MarkdownElementTypes.IMAGE -> {
                val extracted = extractMarkdownImage(content, node) ?: return
                val target = ChatFileLink.parse(extracted.destination) ?: return
                if (ProjectFiles.isImage(target.path) || ProjectFiles.isVideo(target.path)) return
                out.append(extracted.alt.ifEmpty { target.name })
            }
            MarkdownElementTypes.EMPH,
            MarkdownElementTypes.STRONG,
            GFMElementTypes.STRIKETHROUGH -> {
                for (child in node.children) {
                    if (child.type != MarkdownTokenTypes.EMPH && child.type != GFMTokenTypes.TILDE) {
                        appendInline(content, child, out)
                    }
                }
            }
            MarkdownTokenTypes.HARD_LINE_BREAK -> out.append('\n')
            MarkdownTokenTypes.EOL -> out.append(' ')
            MarkdownTokenTypes.HTML_TAG,
            MarkdownElementTypes.HTML_BLOCK,
            GFMTokenTypes.CHECK_BOX -> Unit
            else -> {
                if (node.children.isEmpty()) {
                    out.append(node.getTextInNode(content))
                } else {
                    for (child in node.children) {
                        appendInline(content, child, out)
                    }
                }
            }
        }
    }
}

/**
 * One in-conversation full-text match, matching iOS `ChatFindMatch` while carrying the exact
 * Compose scroll key and expansion targets (`PlanCard`, collapsed `UserTurn`).
 */
internal data class ChatFindMatch(
    /** Unique key of the sub-block or user row holding this match. */
    val blockKey: String,
    /** LazyColumn item key to scroll to when jumping to this match. */
    val scrollRowKey: String,
    /** 0-based match ordinal within [blockKey] in top-down visual render order. */
    val ordinalInBlock: Int,
    /** Non-null when this match lives inside a height-clamped `PlanCard`. */
    val expandPlanKey: String? = null,
    /** Non-null when this match lives inside a `UserTurn` that may be 6-line collapsed. */
    val expandUserEntryId: String? = null,
)

/** Per-block ordinal map built once per search pass so Compose leaves look up offsets in O(1). */
internal data class ChatFindIndex(
    val query: String,
    val matches: List<ChatFindMatch>,
    /** Maps `blockKey -> (leafKey -> starting match ordinal within blockKey)`. */
    val leafOrdinalOffsets: Map<String, Map<Long, Int>>,
    /** Blocks that contain at least one match; blocks absent from this set skip highlight work. */
    val matchedBlocks: Set<String>,
) {
    companion object {
        val Empty = ChatFindIndex("", emptyList(), emptyMap(), emptySet())
    }
}

/**
 * Pure full-text transcript search index and selection navigation, mirroring iOS
 * `LodyChatView+Find.swift`:
 * - Searches currently expanded/visible rows in chronological order (`user`, `text`, `thought`,
 *   `proposed_plan` / carried plan).
 * - Preserves an existing selection across streaming or fold updates; otherwise selects the
 *   latest (newest) match.
 * - Wraps around cleanly on previous (`-1`) and next (`+1`) navigation.
 */
internal object ChatFind {
    fun buildIndex(
        entries: List<ChatEntry>,
        open: Map<String, Boolean>,
        query: String,
        quotableEnabled: Boolean = true,
    ): ChatFindIndex {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || entries.isEmpty()) return ChatFindIndex.Empty
        val matches = ArrayList<ChatFindMatch>()
        val leafOffsets = HashMap<String, Map<Long, Int>>()
        val matchedBlocks = HashSet<String>()

        fun scanParsedBlocks(
            keyPrefix: String,
            blocks: List<ParsedMarkdownBlock>,
            scrollRowKeyOf: (partIndex: Int) -> String,
            expandPlanKey: String? = null,
        ) {
            blocks.forEachIndexed { partIndex, parsed ->
                val leaves = MarkdownPlainText.leaves(parsed)
                if (leaves.isEmpty()) return@forEachIndexed
                val blockKey = "$keyPrefix#$partIndex"
                var blockOrdinal = 0
                var perLeaf: HashMap<Long, Int>? = null
                for (leaf in leaves) {
                    val count = TextSearch.ranges(leaf.text, trimmed).size
                    if (count > 0) {
                        val map = perLeaf ?: HashMap<Long, Int>(leaves.size).also { perLeaf = it }
                        map[leaf.leafKey] = blockOrdinal
                        val scrollKey = scrollRowKeyOf(partIndex)
                        repeat(count) {
                            matches += ChatFindMatch(
                                blockKey = blockKey,
                                scrollRowKey = scrollKey,
                                ordinalInBlock = blockOrdinal++,
                                expandPlanKey = expandPlanKey,
                            )
                        }
                    }
                }
                perLeaf?.let { map ->
                    leafOffsets[blockKey] = map
                    matchedBlocks += blockKey
                }
            }
        }

        fun scanProse(
            keyPrefix: String,
            markdown: MarkdownBlocks?,
            quotable: Boolean,
        ) {
            if (markdown == null || markdown.blocks.isEmpty()) return
            val parsedBlocks = markdown.resolvedParsedBlocks()
            val isMarkdownRun = quotable && !markdown.streaming && parsedBlocks.size > 1
            scanParsedBlocks(
                keyPrefix = keyPrefix,
                blocks = parsedBlocks,
                scrollRowKeyOf = { partIndex -> if (isMarkdownRun) "$keyPrefix#0" else "$keyPrefix#$partIndex" },
            )
        }

        fun scanPlan(
            planKey: String,
            markdown: String,
            blocks: MarkdownBlocks?,
        ) {
            val parsedBlocks = blocks?.resolvedParsedBlocks()?.takeIf { it.isNotEmpty() }
                ?: listOf(ChatMarkdownStore.getOrParse(markdown))
            scanParsedBlocks(
                keyPrefix = planKey,
                blocks = parsedBlocks,
                scrollRowKeyOf = { planKey },
                expandPlanKey = planKey,
            )
        }

        fun scanBlocks(entry: ChatEntry.Assistant, blocks: List<TurnLayout.Block>) {
            for (block in blocks) {
                when (block) {
                    is TurnLayout.Content -> when (val item = block.item) {
                        is TurnItem.Text -> scanProse(block.key, entry.prose[item.id], quotable = quotableEnabled)
                        is TurnItem.Thought -> scanProse(block.key, entry.prose[item.id], quotable = false)
                        is TurnItem.ProposedPlan -> scanPlan(block.key, item.markdown, entry.prose[item.id])
                        is TurnItem.Tool -> {
                            val carried = item.plan?.takeIf {
                                item.kind == "switch_mode" && !entry.layout.separatePlan && it.isNotBlank()
                            }
                            if (carried != null) {
                                scanPlan(block.key, carried, entry.prose[item.id])
                            }
                        }
                        else -> Unit
                    }
                    is TurnLayout.Activity -> {
                        val expanded = block.attention || (open[block.key] ?: false)
                        if (expanded) {
                            for (step in block.items) {
                                if (step is TurnItem.Thought) {
                                    scanProse("${block.key}:${step.id}", entry.prose[step.id], quotable = false)
                                }
                            }
                        }
                    }
                }
            }
        }

        for (entry in entries) {
            when (entry) {
                is ChatEntry.User -> {
                    val userSegments = userSearchSegments(entry)
                    var blockOrdinal = 0
                    var perLeaf: HashMap<Long, Int>? = null
                    userSegments.forEachIndexed { segIndex, segText ->
                        val count = TextSearch.ranges(segText, trimmed).size
                        if (count > 0) {
                            val map = perLeaf ?: HashMap<Long, Int>(userSegments.size).also { perLeaf = it }
                            map[segIndex.toLong()] = blockOrdinal
                            repeat(count) {
                                matches += ChatFindMatch(
                                    blockKey = entry.id,
                                    scrollRowKey = entry.id,
                                    ordinalInBlock = blockOrdinal++,
                                    expandUserEntryId = entry.id,
                                )
                            }
                        }
                    }
                    perLeaf?.let { map ->
                        leafOffsets[entry.id] = map
                        matchedBlocks += entry.id
                    }
                }
                is ChatEntry.Assistant -> {
                    val layout = entry.layout
                    if (layout.folded && open["${entry.id}#worked"] == true) {
                        scanBlocks(entry, layout.folding)
                    }
                    scanBlocks(entry, layout.visible)
                }
                is ChatEntry.BotBubble -> scanProse(entry.id, entry.markdown, quotable = false)
                is ChatEntry.Operations, is ChatEntry.SettledCard, is ChatEntry.SettledNotice, is ChatEntry.BotCard, is ChatEntry.BotNotice -> Unit
            }
        }

        return if (matches.isEmpty()) {
            ChatFindIndex(trimmed, emptyList(), emptyMap(), emptySet())
        } else {
            ChatFindIndex(trimmed, matches, leafOffsets, matchedBlocks)
        }
    }

    /** Exact rendered text segments of a [ChatEntry.User] bubble in top-down order. */
    internal fun userSearchSegments(entry: ChatEntry.User): List<String> {
        if (entry.quotes.isEmpty()) {
            return if (entry.text.isNotBlank()) listOf(entry.text) else emptyList()
        }
        return MessageQuotes.segments(entry.text, entry.references, entry.quotes).map { segment ->
            when (segment) {
                is MessageQuotes.Segment.Plain -> segment.text
                is MessageQuotes.Segment.Quote -> MessageQuotes.preview(segment.snapshot)
            }
        }
    }

    /**
     * Reconciles the active match after a transcript or fold update: preserves [current] if it
     * still exists in [matches], otherwise defaults to the latest match (`matches.lastOrNull()`).
     */
    fun reconcileSelection(
        matches: List<ChatFindMatch>,
        current: ChatFindMatch?,
    ): ChatFindMatch? {
        if (matches.isEmpty()) return null
        if (current != null && current in matches) return current
        return matches.last()
    }

    /** Steps [direction] (`-1` for previous, `+1` for next) with wrap-around. */
    fun moveSelection(
        matches: List<ChatFindMatch>,
        current: ChatFindMatch?,
        direction: Int,
    ): ChatFindMatch? {
        if (matches.isEmpty()) return null
        val index = current?.let { matches.indexOf(it) }?.takeIf { it >= 0 } ?: 0
        val next = ((index + direction) % matches.size + matches.size) % matches.size
        return matches[next]
    }
}
