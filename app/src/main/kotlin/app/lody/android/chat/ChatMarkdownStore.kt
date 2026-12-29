package app.lody.android.chat

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.AnnotatedString
import app.lody.android.chat.genui.GenuiFence
import app.lody.android.chat.genui.GenuiHtmlFence
import app.lody.android.chat.genui.genuiFenceSource
import app.lody.android.chat.genui.genuiHtmlFenceSource
import dev.snipme.highlights.model.SyntaxTheme
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser

/**
 * Thread-safe bounded LRU cache with both entry-count and approximate weight limits.
 *
 * Uses pure Kotlin/JVM collections (no Android framework dependency) so both the Android
 * runtime and JVM unit tests exercise the exact same eviction and thread-safety behavior.
 */
internal class BoundedLruCache<K : Any, V : Any>(
    private val maxEntries: Int,
    private val maxWeight: Int,
    private val weightOf: (K, V) -> Int = { _, _ -> 1 },
) {
    private val lock = Any()
    private val map = LinkedHashMap<K, Entry<V>>(maxEntries.coerceAtMost(64), 0.75f, true)
    private var totalWeight = 0

    private class Entry<V>(val value: V, val weight: Int)

    fun get(key: K): V? = synchronized(lock) { map[key]?.value }

    fun put(key: K, value: V): V {
        val weight = weightOf(key, value).coerceAtLeast(1)
        synchronized(lock) {
            val previous = map.put(key, Entry(value, weight))
            if (previous != null) totalWeight -= previous.weight
            totalWeight += weight
            trimLocked()
        }
        return value
    }

    fun getOrPut(key: K, compute: () -> V): V {
        get(key)?.let { return it }
        val computed = compute()
        val weight = weightOf(key, computed).coerceAtLeast(1)
        synchronized(lock) {
            map[key]?.let { return it.value }
            map[key] = Entry(computed, weight)
            totalWeight += weight
            trimLocked()
            return computed
        }
    }

    fun clear() = synchronized(lock) {
        map.clear()
        totalWeight = 0
    }

    val size: Int get() = synchronized(lock) { map.size }

    private fun trimLocked() {
        val iterator = map.entries.iterator()
        while ((map.size > maxEntries || totalWeight > maxWeight) && iterator.hasNext()) {
            val eldest = iterator.next()
            totalWeight -= eldest.value.weight
            iterator.remove()
        }
    }
}

/** Pre-extracted code fence payload so code cards never re-walk or re-slice on scroll. */
@Immutable
internal data class ParsedCodeFence(
    val code: String,
    val language: String?,
)

/**
 * Pre-parsed top-level Markdown block, mirroring iOS `ChatParseCache` / `ChatMarkdownBlock`.
 *
 * All AST parsing, table extraction, code fence extraction, and Mermaid detection happen once
 * (ideally off the main thread during `StreamingMarkdown` preparation) and are reused across
 * LazyColumn scroll recycling with zero `State.Loading` flash.
 */
@Immutable
internal class ParsedMarkdownBlock(
    val text: String,
    val kind: MarkdownBlockKind,
    val contentType: String,
    val node: ASTNode,
    val mermaidSource: String?,
    val table: ParsedMarkdownTable?,
    val codeFence: ParsedCodeFence?,
    val isStreamingTail: Boolean = false,
    val genuiFence: GenuiFence? = null,
    val genuiHtmlFence: GenuiHtmlFence? = null,
) {
    /**
     * Opaque cached slot for the synchronous mikepenz `State.Success` wrapper. Typed as `Any?`
     * so JVM 17 unit tests never load mikepenz JVM 21 bytecode while testing [ChatMarkdownStore].
     */
    @Volatile
    internal var cachedRenderState: Any? = null

    /**
     * Ephemeral syntax highlight attached to a streaming tail code fence so it renders highlighted
     * without polluting [CodeHighlightCache] with dead intermediate streaming prefixes.
     */
    @Volatile
    internal var streamingCodeHighlight: AnnotatedString? = null
}

/**
 * Process-wide bounded cache of parsed Markdown blocks (mirroring iOS `ChatParseCache`,
 * 512 entries / 8 MiB UTF-16 budget).
 *
 * Shared lock-free via synchronization between background `StreamingMarkdown` preparation
 * on `Dispatchers.Default` and synchronous reads on the Compose UI thread.
 */
internal object ChatMarkdownStore {
    private const val MAX_ENTRIES = 512
    private const val MAX_CHARS = 4 * 1024 * 1024 // ~8 MiB UTF-16

    private val blocks = BoundedLruCache<String, ParsedMarkdownBlock>(
        maxEntries = MAX_ENTRIES,
        maxWeight = MAX_CHARS,
        weightOf = { key, _ -> key.length.coerceAtLeast(16) },
    )

    fun get(text: String): ParsedMarkdownBlock? = blocks.get(text)

    fun getOrParse(text: String): ParsedMarkdownBlock = blocks.getOrPut(text) { parseBlock(text) }

    /**
     * Warms [blocks] (and optionally [CodeHighlightCache] for code fences) on a background thread
     * before the blocks reach Compose.
     */
    fun prewarm(blockTexts: List<String>, prewarmCodeDark: Boolean? = null) {
        for (text in blockTexts) {
            val parsed = getOrParse(text)
            if (prewarmCodeDark != null && parsed.mermaidSource == null && parsed.genuiFence == null && parsed.genuiHtmlFence == null) {
                parsed.codeFence?.let { fence ->
                    CodeHighlightCache.prewarm(fence.code, fence.language, prewarmCodeDark)
                }
            }
        }
    }

    fun clearForTests() {
        blocks.clear()
        CodeHighlightCache.clear()
        AnnotatedBlockCache.clear()
    }

    internal fun parseBlock(text: String, isStreamingTail: Boolean = false): ParsedMarkdownBlock {
        val tree = MarkdownParser(flavour = TranscriptGfmFlavour, cancellationToken = CancellationToken.NonCancellable)
            .buildMarkdownTreeFromString(text as CharSequence)
        return parseBlockFromTree(text, tree, isStreamingTail = isStreamingTail)
    }

    internal fun parseBlockFromTree(
        text: String,
        tree: ASTNode,
        isStreamingTail: Boolean = false,
    ): ParsedMarkdownBlock {
        val kind = markdownBlockKind(text)
        val genui = if (kind == MarkdownBlockKind.CodeFence) genuiFenceSource(text, allowUnclosed = isStreamingTail) else null
        val genuiHtml = if (kind == MarkdownBlockKind.CodeFence && genui == null) genuiHtmlFenceSource(text, allowUnclosed = isStreamingTail) else null
        val mermaid = if (kind == MarkdownBlockKind.CodeFence && genui == null && genuiHtml == null) mermaidSource(text) else null
        val tableNode = if (kind == MarkdownBlockKind.Table) findFirstNode(tree, GFMElementTypes.TABLE) else null
        val table = tableNode?.let { extractMarkdownTable(text, it) }
        val codeFence = if (mermaid == null) extractCodeFenceFromTree(text, tree) else null
        val contentType = classifyContentType(
            tree,
            kind,
            isMermaid = mermaid != null,
            isGenui = genui != null,
            isGenuiHtml = genuiHtml != null,
        )
        return ParsedMarkdownBlock(
            text = text,
            kind = kind,
            contentType = contentType,
            node = tree,
            mermaidSource = mermaid,
            table = table,
            codeFence = codeFence,
            isStreamingTail = isStreamingTail,
            genuiFence = genui,
            genuiHtmlFence = genuiHtml,
        )
    }

    private fun classifyContentType(
        tree: ASTNode,
        kind: MarkdownBlockKind,
        isMermaid: Boolean,
        isGenui: Boolean,
        isGenuiHtml: Boolean,
    ): String {
        if (isGenui) return "md-genui"
        if (isGenuiHtml) return "md-genui-html"
        if (isMermaid) return "md-mermaid"
        return when (kind) {
            MarkdownBlockKind.Heading -> "md-heading"
            MarkdownBlockKind.Table -> "md-table"
            MarkdownBlockKind.CodeFence -> "md-code"
            MarkdownBlockKind.Other -> {
                val primary = tree.children.firstOrNull {
                    it.type != MarkdownTokenTypes.EOL && it.type != MarkdownTokenTypes.WHITE_SPACE
                }
                when (primary?.type) {
                    MarkdownElementTypes.PARAGRAPH -> "md-paragraph"
                    MarkdownElementTypes.UNORDERED_LIST -> "md-ulist"
                    MarkdownElementTypes.ORDERED_LIST -> "md-olist"
                    MarkdownElementTypes.BLOCK_QUOTE -> "md-quote"
                    MarkdownElementTypes.CODE_BLOCK -> "md-code"
                    MarkdownTokenTypes.HORIZONTAL_RULE -> "md-rule"
                    else -> "md-other"
                }
            }
        }
    }

    private fun findFirstNode(node: ASTNode, type: org.intellij.markdown.IElementType): ASTNode? {
        if (node.type == type) return node
        for (child in node.children) {
            findFirstNode(child, type)?.let { return it }
        }
        return null
    }

    private fun extractCodeFenceFromTree(content: String, tree: ASTNode): ParsedCodeFence? {
        val fence = findFirstNode(tree, MarkdownElementTypes.CODE_FENCE)
        if (fence != null) {
            val langNode = fence.children.firstOrNull { it.type == MarkdownTokenTypes.FENCE_LANG }
            val language = langNode?.let { content.substring(it.startOffset, it.endOffset).trim() }?.ifEmpty { null }
            val startNode = fence.children.firstOrNull { it.type == MarkdownTokenTypes.CODE_FENCE_START }
            val endNode = fence.children.lastOrNull { it.type == MarkdownTokenTypes.CODE_FENCE_END }
            val bodyStart = (langNode?.endOffset ?: startNode?.endOffset ?: fence.startOffset)
                .let { idx ->
                    var cur = idx
                    if (cur < content.length && content[cur] == '\r') cur++
                    if (cur < content.length && content[cur] == '\n') cur++
                    cur
                }
            val bodyEnd = (endNode?.startOffset ?: fence.endOffset).coerceIn(bodyStart, content.length)
            val body = content.substring(bodyStart, bodyEnd).trimEnd('\n', '\r')
            return ParsedCodeFence(code = body, language = language)
        }
        val indented = findFirstNode(tree, MarkdownElementTypes.CODE_BLOCK) ?: return null
        val raw = content.substring(indented.startOffset, indented.endOffset)
        val unindented = raw.lines().joinToString("\n") { line ->
            when {
                line.startsWith("    ") -> line.drop(4)
                line.startsWith("\t") -> line.drop(1)
                else -> line
            }
        }.trimEnd('\n', '\r')
        return ParsedCodeFence(code = unindented, language = null)
    }
}

/**
 * Process-wide bounded cache for syntax-highlighted code blocks so scrolling past a
 * `LodyMarkdownCodeCard` renders highlighted code synchronously on frame 1 with zero flash.
 */
internal object CodeHighlightCache {
    private data class Key(
        val code: String,
        val language: String?,
        val isDark: Boolean,
        val customThemeHash: Int,
    )

    private val cache = BoundedLruCache<Key, AnnotatedString>(
        maxEntries = 256,
        maxWeight = 2 * 1024 * 1024,
        weightOf = { key, _ -> key.code.length.coerceAtLeast(32) },
    )

    fun get(code: String, language: String?, isDark: Boolean, theme: SyntaxTheme?): AnnotatedString? =
        cache.get(Key(code, language, isDark, theme?.hashCode() ?: 0))

    fun getOrCompute(code: String, language: String?, isDark: Boolean, theme: SyntaxTheme?): AnnotatedString {
        val key = Key(code, language, isDark, theme?.hashCode() ?: 0)
        return cache.getOrPut(key) { buildCodeHighlights(code, language, isDark, theme) }
    }

    fun prewarm(code: String, language: String?, isDark: Boolean) {
        if (code.isEmpty() || code.length > MAX_PREWARM_CODE_CHARS) return
        val key = Key(code, language, isDark, 0)
        if (cache.get(key) == null) {
            cache.put(key, buildCodeHighlights(code, language, isDark, null))
        }
    }

    fun seed(code: String, language: String?, isDark: Boolean, highlighted: AnnotatedString) {
        if (code.isEmpty() || code.length > MAX_PREWARM_CODE_CHARS) return
        cache.put(Key(code, language, isDark, 0), highlighted)
    }

    fun clear() = cache.clear()

    private const val MAX_PREWARM_CODE_CHARS = 32_768
}

/**
 * Cached pre-built inline `AnnotatedString` for paragraphs, headings, and table cells.
 *
 * Strips `SpanStyle.background` into `INLINE_CODE_BG_TAG` string annotations once during build,
 * allowing text blocks without inline code to skip `drawBehind` and `onTextLayout` completely.
 */
@Immutable
internal data class PreparedInlineText(
    val displayText: AnnotatedString,
    val hasInlineCodePill: Boolean,
    val hasLinks: Boolean,
)

internal object AnnotatedBlockCache {
    data class Key(
        val content: String,
        val startOffset: Int,
        val endOffset: Int,
        val styleHash: Int,
        val themeSignature: Long,
    )

    private val cache = BoundedLruCache<Key, PreparedInlineText>(
        maxEntries = 512,
        maxWeight = 2 * 1024 * 1024,
        weightOf = { key, _ -> (key.endOffset - key.startOffset).coerceAtLeast(16) },
    )

    fun getOrBuild(key: Key, build: () -> PreparedInlineText): PreparedInlineText = cache.getOrPut(key, build)

    fun clear() = cache.clear()
}
