package app.lody.android.chat

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transform
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser

/** One message's text as it arrives; `streaming` is false once the reply completes. */
data class MessageText(val text: String, val streaming: Boolean)

/**
 * A message split into top-level Markdown blocks. A streaming reply renders the blocks as
 * separate list items, so only the growing tail re-renders (iOS `ChatMarkdownStore` reuses
 * unchanged blocks the same way); a finished answer renders them as one item so its text can be
 * selected across paragraphs.
 */
@Immutable
data class MarkdownBlocks(
    val blocks: List<String>,
    val streaming: Boolean,
    val repairMicros: Long = 0,
    val splitMicros: Long = 0,
) {
    internal var parsedBlocks: List<ParsedMarkdownBlock> = emptyList()
        private set

    internal constructor(
        blocks: List<String>,
        streaming: Boolean,
        repairMicros: Long = 0,
        splitMicros: Long = 0,
        parsedBlocks: List<ParsedMarkdownBlock>,
    ) : this(blocks, streaming, repairMicros, splitMicros) {
        this.parsedBlocks = parsedBlocks
    }

    internal fun resolvedParsedBlocks(): List<ParsedMarkdownBlock> =
        if (parsedBlocks.size == blocks.size) parsedBlocks else blocks.map(ChatMarkdownStore::getOrParse)
}

object MarkdownBlockSplitter {
    private val flavour = TranscriptGfmFlavour
    private val separators = setOf(MarkdownTokenTypes.EOL, MarkdownTokenTypes.WHITE_SPACE)

    /**
     * Top-level blocks in source order. Link reference definitions stay their own block,
     * so references across blocks do not resolve; agent replies rarely use them.
     */
    fun split(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val tree = MarkdownParser(flavour = flavour, cancellationToken = CancellationToken.NonCancellable).buildMarkdownTreeFromString(text as CharSequence)
        return tree.children
            .filter { it.type !in separators }
            .map { text.substring(it.startOffset, it.endOffset) }
            .filter { it.isNotBlank() }
    }

    internal fun topLevelNodes(tree: ASTNode): List<ASTNode> =
        tree.children.filter { it.type !in separators }
}

/**
 * Stateful O(1)-tail streaming Markdown processor for one prose item.
 *
 * As a streaming reply grows monotonically, completed top-level blocks ahead of the active tail
 * whose syntax delimiters are balanced (safe for `remend` and CommonMark block boundaries) are
 * frozen once into [ChatMarkdownStore] / [CodeHighlightCache] and reused by reference. Only the
 * active tail block is sent through QuickJS repair and parsed on each tick, and ephemeral tail
 * prefixes bypass the shared LRU caches so historical blocks are never evicted.
 */
internal class StreamingMarkdownSession {
    private var committedRawLength: Int = 0
    private var committedRawPrefix: String = ""
    private var committedTexts: ArrayList<String> = ArrayList()
    private var committedParsed: ArrayList<ParsedMarkdownBlock> = ArrayList()
    private var lastFreezeScanNewline: Int = -1
    private var lastTailCodeText: String? = null
    private var lastTailCodeLanguage: String? = null
    private var lastTailCodeDark: Boolean? = null
    private var lastTailCodeHighlight: AnnotatedString? = null
    private var lastTailCodeHighlightNanos: Long = 0L

    fun reset() {
        committedRawLength = 0
        committedRawPrefix = ""
        committedTexts = ArrayList()
        committedParsed = ArrayList()
        lastFreezeScanNewline = -1
        clearTailCodeCache()
    }

    private fun clearTailCodeCache() {
        lastTailCodeText = null
        lastTailCodeLanguage = null
        lastTailCodeDark = null
        lastTailCodeHighlight = null
        lastTailCodeHighlightNanos = 0L
    }

    suspend fun update(
        text: String,
        streaming: Boolean,
        repair: MarkdownRepair,
        prewarmCodeDark: Boolean? = null,
    ): MarkdownBlocks {
        if (text.isBlank()) {
            reset()
            return MarkdownBlocks(emptyList(), streaming = streaming)
        }

        if (committedRawLength > 0 && (text.length < committedRawLength || !text.startsWith(committedRawPrefix))) {
            reset()
        }

        var rawTail = if (committedRawLength == 0) text else text.substring(committedRawLength)
        var frozenDuringTick = false

        // Only scan for newly completed prefix blocks when a new line arrived in rawTail.
        val freezeStart = System.nanoTime()
        var reusedRawTree: ASTNode? = null
        if (streaming) {
            val latestNewline = rawTail.lastIndexOf('\n')
            if (latestNewline > lastFreezeScanNewline) {
                lastFreezeScanNewline = latestNewline
                if (!startsWithUnclosedFence(rawTail)) {
                    val rawTree = MarkdownParser(flavour = TranscriptGfmFlavour, cancellationToken = CancellationToken.NonCancellable)
                        .buildMarkdownTreeFromString(rawTail as CharSequence)
                    val nodes = MarkdownBlockSplitter.topLevelNodes(rawTree)
                    if (nodes.size >= 2) {
                        var freezeCount = 0
                        while (freezeCount < nodes.size - 1) {
                            val node = nodes[freezeCount]
                            val blockText = rawTail.substring(node.startOffset, node.endOffset)
                            if (blockText.isNotBlank() && !isNodeSafeToFreeze(node, blockText)) break
                            freezeCount++
                        }
                        if (freezeCount > 0) {
                            val advanceBy = nodes[freezeCount].startOffset
                            for (i in 0 until freezeCount) {
                                val node = nodes[i]
                                val blockText = rawTail.substring(node.startOffset, node.endOffset)
                                if (blockText.isBlank()) continue
                                val parsed = ChatMarkdownStore.getOrParse(blockText)
                                if (prewarmCodeDark != null && parsed.mermaidSource == null && parsed.genuiFence == null && parsed.genuiHtmlFence == null) {
                                    parsed.codeFence?.let { fence ->
                                        val reusable = lastTailCodeHighlight?.takeIf {
                                            lastTailCodeText == fence.code &&
                                                lastTailCodeLanguage == fence.language &&
                                                lastTailCodeDark == prewarmCodeDark
                                        }
                                        if (reusable != null) {
                                            CodeHighlightCache.seed(fence.code, fence.language, prewarmCodeDark, reusable)
                                        } else {
                                            CodeHighlightCache.prewarm(fence.code, fence.language, prewarmCodeDark)
                                        }
                                    }
                                }
                                committedTexts.add(blockText)
                                committedParsed.add(parsed)
                            }
                            committedRawLength += advanceBy
                            committedRawPrefix = text.substring(0, committedRawLength)
                            rawTail = text.substring(committedRawLength)
                            lastFreezeScanNewline = rawTail.lastIndexOf('\n')
                            clearTailCodeCache()
                            frozenDuringTick = true
                        } else {
                            reusedRawTree = rawTree
                        }
                    } else {
                        reusedRawTree = rawTree
                    }
                }
            }
        }
        val freezeOverhead = System.nanoTime() - freezeStart

        val repairStart = System.nanoTime()
        val tailSource = if (streaming) repair.repair(rawTail) else rawTail
        val splitStart = System.nanoTime()

        val tailTexts: List<String>
        val tailParsed: List<ParsedMarkdownBlock>
        if (tailSource.isBlank()) {
            tailTexts = emptyList()
            tailParsed = emptyList()
        } else {
            val tailTree = if (reusedRawTree != null && tailSource == rawTail) {
                reusedRawTree
            } else {
                MarkdownParser(flavour = TranscriptGfmFlavour, cancellationToken = CancellationToken.NonCancellable)
                    .buildMarkdownTreeFromString(tailSource as CharSequence)
            }
            val tailNodes = MarkdownBlockSplitter.topLevelNodes(tailTree)
            val texts = ArrayList<String>(tailNodes.size)
            val parsedList = ArrayList<ParsedMarkdownBlock>(tailNodes.size)
            for (index in tailNodes.indices) {
                val node = tailNodes[index]
                val blockText = tailSource.substring(node.startOffset, node.endOffset)
                if (blockText.isBlank()) continue
                texts.add(blockText)
                val isLiveTail = streaming && index == tailNodes.lastIndex
                if (isLiveTail) {
                    val parsed = if (tailNodes.size == 1 && node.startOffset == 0 && node.endOffset == tailSource.length) {
                        ChatMarkdownStore.parseBlockFromTree(blockText, tailTree, isStreamingTail = true)
                    } else {
                        ChatMarkdownStore.parseBlock(blockText, isStreamingTail = true)
                    }
                    if (prewarmCodeDark != null && parsed.mermaidSource == null && parsed.genuiFence == null && parsed.genuiHtmlFence == null) {
                        parsed.codeFence?.let { fence ->
                            parsed.streamingCodeHighlight = highlightStreamingCode(
                                code = fence.code,
                                language = fence.language,
                                isDark = prewarmCodeDark,
                            )
                        }
                    }
                    parsedList.add(parsed)
                } else {
                    val parsed = ChatMarkdownStore.getOrParse(blockText)
                    if (prewarmCodeDark != null && parsed.mermaidSource == null && parsed.genuiFence == null && parsed.genuiHtmlFence == null) {
                        parsed.codeFence?.let { fence ->
                            CodeHighlightCache.prewarm(fence.code, fence.language, prewarmCodeDark)
                        }
                    }
                    parsedList.add(parsed)
                }
            }
            tailTexts = texts
            tailParsed = parsedList
        }

        val end = System.nanoTime()

        val allTexts = if (committedTexts.isEmpty()) {
            tailTexts
        } else if (tailTexts.isEmpty()) {
            ArrayList(committedTexts)
        } else {
            ArrayList<String>(committedTexts.size + tailTexts.size).apply {
                addAll(committedTexts)
                addAll(tailTexts)
            }
        }
        val allParsed = if (committedParsed.isEmpty()) {
            tailParsed
        } else if (tailParsed.isEmpty()) {
            ArrayList(committedParsed)
        } else {
            ArrayList<ParsedMarkdownBlock>(committedParsed.size + tailParsed.size).apply {
                addAll(committedParsed)
                addAll(tailParsed)
            }
        }

        if (!streaming) {
            committedRawLength = text.length
            committedRawPrefix = text
            committedTexts = ArrayList(allTexts)
            committedParsed = ArrayList(allParsed)
            lastFreezeScanNewline = -1
            clearTailCodeCache()
        } else if (!frozenDuringTick && tailParsed.lastOrNull()?.codeFence == null) {
            clearTailCodeCache()
        }

        return MarkdownBlocks(
            blocks = allTexts,
            streaming = streaming,
            repairMicros = (splitStart - repairStart) / 1_000,
            splitMicros = (end - splitStart + freezeOverhead) / 1_000,
            parsedBlocks = allParsed,
        )
    }

    /**
     * Highlights an actively growing code fence without polluting [CodeHighlightCache]. Reuses
     * the previous highlight plus plain appended characters between 180 ms refreshes so regex
     * syntax highlighting never dominates streaming frame budget while still keeping live code
     * highlighted on frame 1.
     */
    private fun highlightStreamingCode(code: String, language: String?, isDark: Boolean): AnnotatedString {
        if (code.isEmpty()) return AnnotatedString("")
        if (code.length > MAX_STREAMING_HIGHLIGHT_CHARS) return AnnotatedString(code)
        val prevCode = lastTailCodeText
        val prevHighlight = lastTailCodeHighlight
        if (prevCode != null && prevHighlight != null && lastTailCodeLanguage == language && lastTailCodeDark == isDark) {
            if (code == prevCode) return prevHighlight
            val nowNanos = System.nanoTime()
            if (
                code.startsWith(prevCode) &&
                (nowNanos - lastTailCodeHighlightNanos) < STREAMING_HIGHLIGHT_MIN_INTERVAL_NANOS
            ) {
                return buildAnnotatedString {
                    append(prevHighlight)
                    append(code, prevCode.length, code.length)
                }
            }
        }
        val highlighted = buildCodeHighlights(code, language, isDark, theme = null)
        lastTailCodeText = code
        lastTailCodeLanguage = language
        lastTailCodeDark = isDark
        lastTailCodeHighlight = highlighted
        lastTailCodeHighlightNanos = System.nanoTime()
        return highlighted
    }

    companion object {
        private const val MAX_STREAMING_HIGHLIGHT_CHARS = 32_768
        private const val STREAMING_HIGHLIGHT_MIN_INTERVAL_NANOS = 180_000_000L

        /** Fast check that [rawTail] opens with a ``` or ~~~ fence and has not yet closed it. */
        internal fun startsWithUnclosedFence(rawTail: String): Boolean {
            var i = 0
            val len = rawTail.length
            while (i < len && (rawTail[i] == ' ' || rawTail[i] == '\t' || rawTail[i] == '\n' || rawTail[i] == '\r')) i++
            if (i + 2 >= len) return false
            val marker = rawTail[i]
            if (marker != '`' && marker != '~') return false
            if (rawTail[i + 1] != marker || rawTail[i + 2] != marker) return false
            var markerLen = 3
            while (i + markerLen < len && rawTail[i + markerLen] == marker) markerLen++
            val firstNewline = rawTail.indexOf('\n', i + markerLen)
            if (firstNewline < 0) return true
            var lineStart = firstNewline + 1
            while (lineStart < len) {
                var p = lineStart
                var spaces = 0
                while (p < len && rawTail[p] == ' ' && spaces < 3) { p++; spaces++ }
                var count = 0
                while (p < len && rawTail[p] == marker) { p++; count++ }
                if (count >= markerLen) {
                    var rest = p
                    while (rest < len && (rawTail[rest] == ' ' || rawTail[rest] == '\t' || rawTail[rest] == '\r')) rest++
                    if (rest == len || rawTail[rest] == '\n') return false
                }
                val nl = rawTail.indexOf('\n', lineStart)
                if (nl < 0) break
                lineStart = nl + 1
            }
            return true
        }

        internal fun isNodeSafeToFreeze(node: ASTNode, blockText: String): Boolean {
            if (node.type == MarkdownElementTypes.CODE_FENCE) {
                val hasEnd = node.children.any { it.type == MarkdownTokenTypes.CODE_FENCE_END }
                if (!hasEnd) return false
                // Backtick fences are skipped verbatim by remend once closed with an even fence count.
                if (blockText.trimStart().startsWith("```")) {
                    return countTripleBackticks(blockText) % 2 == 0
                }
            }
            return hasBalancedRemendDelimiters(blockText)
        }

        private fun countTripleBackticks(text: String): Int {
            var count = 0
            var i = 0
            val len = text.length
            while (i + 2 < len) {
                if (text[i] == '`' && text[i + 1] == '`' && text[i + 2] == '`') {
                    count++
                    i += 3
                } else {
                    i++
                }
            }
            return count
        }

        /**
         * Conservative single-pass check that [text] leaves remend's active delimiter scanners
         * (`links`, `bold`/`italic`, `inlineCode`, `strikethrough`) in a balanced state so
         * `remend(prefix + tail) == prefix + remend(tail)`.
         */
        internal fun hasBalancedRemendDelimiters(text: String): Boolean {
            var inFence = false
            var inCode = false
            var asterisks = 0
            var underscores = 0
            var tildes = 0
            var bracketDepth = 0
            val len = text.length
            var i = 0
            while (i < len) {
                val ch = text[i]
                if (ch == '\\' && i + 1 < len) {
                    i += 2
                    continue
                }
                if (ch == '`' && i + 2 < len && text[i + 1] == '`' && text[i + 2] == '`') {
                    inFence = !inFence
                    i += 3
                    continue
                }
                if (inFence) {
                    i++
                    continue
                }
                if (ch == '`') {
                    inCode = !inCode
                    i++
                    continue
                }
                if (inCode) {
                    i++
                    continue
                }
                when (ch) {
                    '[' -> bracketDepth++
                    ']' -> {
                        if (bracketDepth > 0) bracketDepth--
                    }
                    '*' -> {
                        val prev = if (i > 0) text[i - 1] else '\n'
                        val next = if (i + 1 < len) text[i + 1] else '\n'
                        val prevSpace = prev == ' ' || prev == '\t' || prev == '\n' || prev == '\r'
                        val nextSpace = next == ' ' || next == '\t' || next == '\n' || next == '\r'
                        if (!(prevSpace && nextSpace)) asterisks++
                    }
                    '_' -> {
                        val prev = if (i > 0) text[i - 1] else '\u0000'
                        val next = if (i + 1 < len) text[i + 1] else '\u0000'
                        if (!(prev.isLetterOrDigit() && next.isLetterOrDigit())) underscores++
                    }
                    '~' -> tildes++
                }
                i++
            }
            return !inFence && !inCode && bracketDepth == 0 &&
                asterisks % 2 == 0 && underscores % 2 == 0 && tildes % 2 == 0
        }
    }
}

/**
 * Direct off-main preparation for one message prose item: repairs while streaming, splits into
 * top-level blocks, and warms [ChatMarkdownStore] (plus [CodeHighlightCache] when [prewarmCodeDark]
 * is provided) before the blocks reach Compose so scrolling and streaming never hit `State.Loading`.
 */
suspend fun prepareMarkdown(
    text: String,
    streaming: Boolean,
    repair: MarkdownRepair,
    prewarmCodeDark: Boolean? = null,
): MarkdownBlocks = StreamingMarkdownSession().update(
    text = text,
    streaming = streaming,
    repair = repair,
    prewarmCodeDark = prewarmCodeDark,
)

/**
 * The streaming pipeline: coalesce chunks to at most one render per [frame] (the latest
 * text always renders, including the final one), incrementally freeze completed prefix blocks,
 * repair only the active streaming tail, then split and warm [ChatMarkdownStore] off the main thread.
 */
fun Flow<MessageText>.renderMarkdown(
    repair: MarkdownRepair,
    frame: Duration = 33.milliseconds,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    prewarmCodeDark: Boolean? = null,
): Flow<MarkdownBlocks> = flow {
    val session = StreamingMarkdownSession()
    conflate()
        .transform { value ->
            emit(value)
            if (value.streaming) delay(frame)
        }
        .collect { message ->
            emit(
                session.update(
                    text = message.text,
                    streaming = message.streaming,
                    repair = repair,
                    prewarmCodeDark = prewarmCodeDark,
                ),
            )
        }
}.flowOn(dispatcher)
