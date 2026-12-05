package app.lody.android.chat

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyTheme
import com.mikepenz.markdown.model.MarkdownAnnotator
import com.mikepenz.markdown.model.MarkdownInlineContent
import com.mikepenz.markdown.model.markdownAnnotator
import com.mikepenz.markdown.model.markdownInlineContent
import java.io.ByteArrayOutputStream
import java.net.URI
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.flavours.gfm.lexer._GFMLexer
import org.intellij.markdown.html.entities.EntityConverter
import org.intellij.markdown.lexer.GeneratedLexer
import org.intellij.markdown.lexer.MarkdownLexer

/**
 * A Markdown link that names a file on the session's computer (iOS `ChatFileLink`, web
 * `parseMarkdownAgentFileHref`): a relative or absolute path, optionally with a line anchor
 * (`#L12`, `#L12-L20`, `:L12`, `:12`, `:12:3`). Web links, other schemes, protocol-relative
 * links, fragments and queries are not file links.
 */
internal data class ChatFileLink(val path: String, val line: Int?) {
    val isPreviewable: Boolean get() = ProjectFiles.isPreviewable(path)
    val name: String get() = path.trimEnd('/').substringAfterLast('/')

    companion object {
        private val lineSuffix =
            Regex("""(?:#L([1-9][0-9]*)(?:C[0-9]+)?(?:-L?[0-9]+(?:C[0-9]+)?)?|:L([1-9][0-9]*)(?:C[0-9]+)?|:([1-9][0-9]*)(?::[0-9]+)?)$""")
        private val windowsDrive = Regex("^[A-Za-z]:/")
        private val scheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
        private val fileUrl = Regex("^file://(?:localhost)?/", RegexOption.IGNORE_CASE)

        /**
         * Web `matchWholeFilePath` for inline code: the whole span must be one file path the
         * native preview can open (Markdown, HTML, an image). Native clients have no session
         * file index to confirm relative paths, so a missing file shows the preview's
         * not-found state.
         */
        fun inlineCodePath(code: String): String? {
            val value = code.trim()
            if (value.isEmpty() || value.any { it.isWhitespace() }) return null
            val link = parse(value) ?: return null
            if (!link.isPreviewable) return null
            // `example.com/readme.md` is an unschemed URL, not a file.
            if (ProjectFiles.looksLikeBareDomain(link.path)) return null
            return value
        }

        fun parse(href: String): ChatFileLink? {
            var value = href.trim().replace('\\', '/')
            // `file:///Users/a/report.html` and `file:///C:/a/report.html` name a file on the session's computer.
            fileUrl.find(value)?.let { match ->
                val rest = value.substring(match.range.last + 1)
                value = if (windowsDrive.containsMatchIn(rest)) rest else "/$rest"
            }
            var line: Int? = null
            lineSuffix.find(value)?.let { match ->
                line = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.toIntOrNull()
                value = value.substring(0, match.range.first)
            }
            val windows = windowsDrive.containsMatchIn(value)
            if (value.isEmpty() || value.startsWith("#") || value.startsWith("//")) return null
            if (!windows && scheme.containsMatchIn(value)) return null
            if ('?' in value || '#' in value) return null
            val name = value.substringAfterLast('/')
            val hasExtension = name.lastIndexOf('.') > 0 && !name.endsWith('.')
            if ('/' !in value && !hasExtension) return null
            value = try { java.net.URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") } catch (_: IllegalArgumentException) { value }
            if ('\u0000' in value || value.toByteArray(Charsets.UTF_8).size > 32_768) return null
            return ChatFileLink(value, line)
        }
    }
}

private const val FILE_ICON = "lody-file-link-icon"

/**
 * GFM flavour for transcript Markdown whose inline lexer stops `GFM_AUTOLINK` before any
 * backtick `` ` ``. Upstream `_GFMLexer` swallows a closing backtick into `GFM_AUTOLINK` when
 * non-ASCII punctuation (such as `。`) immediately follows an inline-code URL, preventing
 * `BacktickParser` from forming the `CODE_SPAN`.
 */
internal object TranscriptGfmFlavour : GFMFlavourDescriptor() {
    override fun createInlinesLexer(): MarkdownLexer = MarkdownLexer(BacktickSafeGfmLexer())

    private class BacktickSafeGfmLexer(
        private val delegate: _GFMLexer = _GFMLexer(),
    ) : GeneratedLexer by delegate {
        override fun advance(): IElementType? {
            val token = delegate.advance() ?: return null
            if (token == GFMTokenTypes.GFM_AUTOLINK) {
                val text = delegate.yytext()
                val backtick = text.indexOf('`')
                if (backtick > 0) {
                    delegate.yypushback(text.length - backtick)
                }
            }
            return token
        }
    }
}

/**
 * Pure URL classification and autolink boundary rules for transcript Markdown:
 * - Whole-span inline code containing an explicit `http://` or `https://` public URL becomes a
 *   tappable link while preserving inline-code chrome.
 * - Bare GFM autolinks truncate before non-ASCII punctuation/separators (matching Web
 *   `splitAutolinkTrailing`) and degrade loopback/unspecified hosts to plain text.
 */
internal object MarkdownWebUrl {
    data class InlineCodeUrl(val label: String, val destination: String)
    data class SplitAutolink(val url: String, val trailing: String)

    private const val DISALLOWED_INLINE_URL_CHARS = "{}<>\"`\\^|"
    private const val TRAILING_ASCII_PUNCTUATION = "]})\"'`.,:;!?"
    private val explicitHttpScheme = Regex("^https?://", RegexOption.IGNORE_CASE)
    private val bareWwwPrefix = Regex("^www\\.", RegexOption.IGNORE_CASE)

    /**
     * Parses a whole inline-code span as an explicit `http://` or `https://` non-loopback URL.
     * Rejects internal whitespace, control characters, unencoded template/delimiter characters,
     * `www.` without a scheme, non-HTTP(S) schemes, invalid ports, and loopback/unspecified hosts.
     */
    fun parseInlineCode(code: String): InlineCodeUrl? {
        val value = code.trim()
        if (value.isEmpty() || !explicitHttpScheme.containsMatchIn(value)) return null
        for (ch in value) {
            if (ch.isWhitespace() || ch.code < 0x20 || ch.code == 0x7F || Character.isISOControl(ch)) return null
            if (ch in DISALLOWED_INLINE_URL_CHARS) return null
        }
        val uri = try { URI(value) } catch (_: Exception) { return null }
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: return null
        if (uri.port != -1 && uri.port !in 1..65535) return null
        if (isLoopbackOrLocalOnlyHost(host)) return null
        return InlineCodeUrl(label = value, destination = normalizeHttpScheme(value))
    }

    /**
     * Splits a bare GFM autolink before the first non-ASCII punctuation or separator character
     * (keeping non-ASCII letters in URL paths such as `/wiki/中文`), then trims unbalanced
     * trailing ASCII punctuation matching Web `splitAutolinkTrailing`.
     */
    fun splitAutolinkTrailing(value: String): SplitAutolink {
        var boundary = -1
        var index = 0
        while (index < value.length) {
            val cp = Character.codePointAt(value, index)
            if (isNonAsciiUrlBoundary(cp)) {
                boundary = index
                break
            }
            index += Character.charCount(cp)
        }
        var url = if (boundary >= 0) value.substring(0, boundary) else value
        var trailing = if (boundary >= 0) value.substring(boundary) else ""

        while (url.isNotEmpty()) {
            val last = url.last()
            if (last == ')' && url.count { it == ')' } <= url.count { it == '(' }) break
            if (last == ']' && url.count { it == ']' } <= url.count { it == '[' }) break
            if (last == '}' && url.count { it == '}' } <= url.count { it == '{' }) break
            if (last !in TRAILING_ASCII_PUNCTUATION) break
            trailing = last + trailing
            url = url.dropLast(1)
        }
        return SplitAutolink(url = url, trailing = trailing)
    }

    /**
     * Resolves a split bare GFM autolink candidate to its destination URL, or returns `null` when
     * it has no valid host or targets a loopback/unspecified host (so it degrades to plain text).
     */
    fun resolveAutolink(url: String): String? {
        if (explicitHttpScheme.containsMatchIn(url)) {
            val host = extractHttpHost(url) ?: return null
            if (isLoopbackOrLocalOnlyHost(host)) return null
            return normalizeHttpScheme(url)
        }
        if (bareWwwPrefix.containsMatchIn(url)) {
            val rawAuthority = url.substringBefore('/').substringBefore('?').substringBefore('#')
            if ('\\' in rawAuthority) return null
            val host = extractAuthorityHost(rawAuthority) ?: return null
            if (host.startsWith('.') || ".." in host || host.trimEnd('.').equals("www", ignoreCase = true)) return null
            if (isLoopbackOrLocalOnlyHost(host)) return null
            return "http://$url"
        }
        return url
    }

    fun shouldDegradeAngleAutolink(url: String): Boolean {
        val value = url.trim()
        if (!explicitHttpScheme.containsMatchIn(value)) return false
        return resolveAutolink(value) == null
    }

    /**
     * Syntactically classifies loopback and unspecified local-only hosts without DNS lookup:
     * `localhost`, `*.localhost` (including trailing dots), `127.0.0.0/8` (including shorthand,
     * octal, hexadecimal, and integer IPv4), `0.0.0.0`, `::1`, `::`, IPv4-mapped
     * `::ffff:127.0.0.0/104` / `::ffff:0.0.0.0`, and IPv4-compatible `::127.0.0.0/104`.
     * Bracketed non-IPv6 hosts, malformed IPv6 literals, and malformed percent-encodings fail closed.
     */
    fun isLoopbackOrLocalOnlyHost(rawHost: String): Boolean {
        val trimmed = rawHost.trim()
        if (trimmed.isEmpty()) return true
        val isBracketed = trimmed.startsWith('[') && trimmed.endsWith(']')
        val unbracketed = if (isBracketed) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            trimmed
        }
        if (isBracketed || ':' in unbracketed) {
            val withoutZone = unbracketed.substringBefore('%')
            val bytes = parseIpv6Bytes(withoutZone) ?: return true
            return isLoopbackOrUnspecifiedIpv6(bytes)
        }
        val decoded = percentDecodeHost(unbracketed) ?: return true
        val normalized = decoded.lowercase().trimEnd('.')
        if (normalized.isEmpty()) return true
        if (normalized == "localhost" || normalized.endsWith(".localhost")) return true
        val ipv4 = parseIpv4Host(normalized) ?: return false
        return ipv4[0] == 127 || (ipv4[0] == 0 && ipv4[1] == 0 && ipv4[2] == 0 && ipv4[3] == 0)
    }

    private fun percentDecodeHost(raw: String): String? {
        if ('%' !in raw) return raw
        val out = ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '%') {
                if (i + 2 >= raw.length) return null
                val hi = Character.digit(raw[i + 1], 16)
                val lo = Character.digit(raw[i + 2], 16)
                if (hi < 0 || lo < 0) return null
                out.write((hi shl 4) or lo)
                i += 3
            } else {
                val next = raw.indexOf('%', i).let { if (it < 0) raw.length else it }
                val chunk = raw.substring(i, next).toByteArray(Charsets.UTF_8)
                out.write(chunk, 0, chunk.size)
                i = next
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun normalizeHttpScheme(url: String): String {
        val colon = url.indexOf(':')
        if (colon <= 0) return url
        val scheme = url.substring(0, colon)
        val lowered = scheme.lowercase()
        return if (scheme == lowered) url else lowered + url.substring(colon)
    }

    private fun extractHttpHost(url: String): String? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return null
        val rawAuthority = url.substring(schemeEnd + 3)
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
        if ('\\' in rawAuthority) return null
        val uriHost = try {
            val uri = URI(url)
            if (uri.port != -1 && uri.port !in 1..65535) return null
            uri.host?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
        if (uriHost != null) return uriHost
        return extractAuthorityHost(rawAuthority)
    }

    private fun extractAuthorityHost(authority: String): String? {
        if (authority.isEmpty()) return null
        val hostPort = authority.substringAfterLast('@')
        if (hostPort.isEmpty()) return null
        if (hostPort.startsWith('[')) {
            val close = hostPort.indexOf(']')
            if (close <= 1) return null
            val rest = hostPort.substring(close + 1)
            if (rest.isNotEmpty() && !isValidOptionalPort(rest)) return null
            return hostPort.substring(0, close + 1)
        }
        val colon = hostPort.indexOf(':')
        if (colon < 0) return hostPort
        if (hostPort.indexOf(':', colon + 1) >= 0) return null
        if (!isValidOptionalPort(hostPort.substring(colon))) return null
        return hostPort.substring(0, colon).takeIf { it.isNotEmpty() }
    }

    private fun isValidOptionalPort(colonPort: String): Boolean {
        if (!colonPort.startsWith(':')) return false
        val digits = colonPort.substring(1)
        if (digits.isEmpty()) return true
        if (!digits.all { it in '0'..'9' }) return false
        val port = digits.toIntOrNull() ?: return false
        return port in 1..65535
    }

    private fun isNonAsciiUrlBoundary(codePoint: Int): Boolean {
        if (codePoint <= 0x7F) return false
        return when (Character.getType(codePoint).toByte()) {
            Character.DASH_PUNCTUATION,
            Character.START_PUNCTUATION,
            Character.END_PUNCTUATION,
            Character.CONNECTOR_PUNCTUATION,
            Character.OTHER_PUNCTUATION,
            Character.INITIAL_QUOTE_PUNCTUATION,
            Character.FINAL_QUOTE_PUNCTUATION,
            Character.SPACE_SEPARATOR,
            Character.LINE_SEPARATOR,
            Character.PARAGRAPH_SEPARATOR,
            -> true
            else -> false
        }
    }

    private fun parseIpv4Part(part: String): Long? {
        if (part.isEmpty()) return null
        return when {
            part.startsWith("0x") || part.startsWith("0X") -> {
                val hex = part.substring(2)
                if (hex.isEmpty()) 0L
                else if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) null
                else hex.toLongOrNull(16)
            }
            part.length > 1 && part.startsWith('0') -> {
                if (!part.all { it in '0'..'7' }) null else part.toLongOrNull(8)
            }
            else -> {
                if (!part.all { it in '0'..'9' }) null else part.toLongOrNull(10)
            }
        }
    }

    private fun parseIpv4Host(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.isEmpty() || parts.size > 4) return null
        val values = LongArray(parts.size)
        for (i in parts.indices) {
            values[i] = parseIpv4Part(parts[i]) ?: return null
        }
        return when (values.size) {
            1 -> {
                val v = values[0]
                if (v !in 0L..0xFFFFFFFFL) null
                else intArrayOf(((v ushr 24) and 0xFF).toInt(), ((v ushr 16) and 0xFF).toInt(), ((v ushr 8) and 0xFF).toInt(), (v and 0xFF).toInt())
            }
            2 -> {
                if (values[0] !in 0L..255L || values[1] !in 0L..0xFFFFFFL) null
                else intArrayOf(values[0].toInt(), ((values[1] ushr 16) and 0xFF).toInt(), ((values[1] ushr 8) and 0xFF).toInt(), (values[1] and 0xFF).toInt())
            }
            3 -> {
                if (values[0] !in 0L..255L || values[1] !in 0L..255L || values[2] !in 0L..0xFFFFL) null
                else intArrayOf(values[0].toInt(), values[1].toInt(), ((values[2] ushr 8) and 0xFF).toInt(), (values[2] and 0xFF).toInt())
            }
            else -> {
                if (values.any { it !in 0L..255L }) null
                else intArrayOf(values[0].toInt(), values[1].toInt(), values[2].toInt(), values[3].toInt())
            }
        }
    }

    private fun parseStrictIpv4(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val octets = IntArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
            if (part.length > 1 && part.startsWith('0')) return null
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            octets[i] = value
        }
        return octets
    }

    private fun parseIpv6Bytes(raw: String): ByteArray? {
        if (raw.isEmpty() || raw.length > 45) return null
        val doubleColonIndex = raw.indexOf("::")
        if (doubleColonIndex >= 0 && raw.indexOf("::", doubleColonIndex + 2) >= 0) return null

        fun parseGroups(part: String, allowIpv4Tail: Boolean): List<Int>? {
            if (part.isEmpty()) return emptyList()
            val segments = part.split(':')
            val groups = ArrayList<Int>(segments.size + 1)
            for (i in segments.indices) {
                val seg = segments[i]
                if (seg.isEmpty()) return null
                if (allowIpv4Tail && i == segments.lastIndex && '.' in seg) {
                    val ipv4 = parseStrictIpv4(seg) ?: return null
                    groups += ((ipv4[0] shl 8) or ipv4[1])
                    groups += ((ipv4[2] shl 8) or ipv4[3])
                } else {
                    if (seg.length > 4 || !seg.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
                    groups += seg.toInt(16)
                }
            }
            return groups
        }

        val allGroups = if (doubleColonIndex >= 0) {
            val left = parseGroups(raw.substring(0, doubleColonIndex), allowIpv4Tail = false) ?: return null
            val right = parseGroups(raw.substring(doubleColonIndex + 2), allowIpv4Tail = true) ?: return null
            val missing = 8 - left.size - right.size
            if (missing < 1) return null
            buildList(8) {
                addAll(left)
                repeat(missing) { add(0) }
                addAll(right)
            }
        } else {
            val groups = parseGroups(raw, allowIpv4Tail = true) ?: return null
            if (groups.size != 8) return null
            groups
        }

        val bytes = ByteArray(16)
        for (i in 0 until 8) {
            bytes[i * 2] = ((allGroups[i] ushr 8) and 0xFF).toByte()
            bytes[i * 2 + 1] = (allGroups[i] and 0xFF).toByte()
        }
        return bytes
    }

    private fun isLoopbackOrUnspecifiedIpv6(bytes: ByteArray): Boolean {
        val leadingTenZero = (0 until 10).all { bytes[it] == 0.toByte() }
        if (!leadingTenZero) return false
        val b10 = bytes[10].toInt() and 0xFF
        val b11 = bytes[11].toInt() and 0xFF
        val b12 = bytes[12].toInt() and 0xFF
        val b13 = bytes[13].toInt() and 0xFF
        val b14 = bytes[14].toInt() and 0xFF
        val b15 = bytes[15].toInt() and 0xFF
        if (b10 == 0 && b11 == 0) {
            // `::` (unspecified), `::1` (loopback), or IPv4-compatible `::127.0.0.0/104`.
            if (b12 == 0 && b13 == 0 && b14 == 0 && (b15 == 0 || b15 == 1)) return true
            if (b12 == 127) return true
        }
        if (b10 == 0xFF && b11 == 0xFF) {
            // IPv4-mapped `::ffff:127.0.0.0/104` or `::ffff:0.0.0.0`.
            if (b12 == 127) return true
            if (b12 == 0 && b13 == 0 && b14 == 0 && b15 == 0) return true
        }
        return false
    }
}

private fun ASTNode.insideLink(): Boolean {
    var current: ASTNode? = this
    var root: ASTNode = this
    while (current != null) {
        if (current !== this && (
                current.type == MarkdownElementTypes.INLINE_LINK ||
                    current.type == MarkdownElementTypes.FULL_REFERENCE_LINK ||
                    current.type == MarkdownElementTypes.SHORT_REFERENCE_LINK ||
                    current.type == MarkdownElementTypes.LINK_TEXT
            )
        ) {
            return true
        }
        root = current
        current = current.parent
    }
    // mikepenz `appendMarkdownLink` / `appendMarkdownReference` pass link labels through
    // `mapAutoLinkToType()`, which clones `CompositeASTNode` children detached from `MARKDOWN_FILE`.
    return root.type != MarkdownElementTypes.MARKDOWN_FILE
}

private fun ASTNode.insideCodeSpan(): Boolean =
    generateSequence(parent) { it.parent }.any { it.type == MarkdownElementTypes.CODE_SPAN }

private fun ASTNode.insideCodeBlock(): Boolean =
    generateSequence(parent) { it.parent }.any {
        it.type == MarkdownElementTypes.CODE_BLOCK || it.type == MarkdownElementTypes.CODE_FENCE
    }

private fun ASTNode.unescapedText(content: String): String =
    EntityConverter.replaceEntities(getTextInNode(content), processEntities = false, processEscapes = true)

/**
 * Node-level annotator shared by [transcriptMarkdownAnnotator] and JVM 17 unit tests (which cannot
 * load `com.mikepenz.markdown.*` bytecode compiled for JVM 21):
 * - Whole-span inline code that is a Markdown file path draws as a file link; whole-span inline
 *   code that is an explicit public `http(s)://` URL draws as a tappable link keeping inline-code
 *   monospace and background; other inline code suppresses inner autolink tokens.
 * - Bare GFM autolinks split trailing non-ASCII punctuation and unbalanced ASCII punctuation, and
 *   both bare GFM and `<...>` autolinks degrade loopback/unspecified hosts to plain text.
 * - Explicit inline file links draw with the file glyph and link colour.
 */
internal class TranscriptMarkdownNodeAnnotator(
    linkColor: Color,
    private val inlineCodeStyle: SpanStyle,
    private val onInlineCode: (AnnotatedString.Builder.(code: String, insideLink: Boolean) -> Boolean)? = null,
) {
    private val linkStyle = TextLinkStyles(style = SpanStyle(color = linkColor))
    // Keep background on the outer SpanStyle so `LodyInlineCodeSpanPainter` draws the rounded pill
    // and strips `SpanStyle.background` without leaving a square background inside `LinkAnnotation`.
    private val inlineCodeLinkStyle = TextLinkStyles(
        style = inlineCodeStyle.copy(color = linkColor, background = Color.Unspecified),
    )

    fun annotate(builder: AnnotatedString.Builder, content: String, child: ASTNode): Boolean = with(builder) {
        when (child.type) {
            MarkdownElementTypes.CODE_SPAN -> {
                val insideLink = child.insideLink()
                val code = extractInlineCodeText(content, child)
                if (!insideLink) {
                    val path = ChatFileLink.inlineCodePath(code)
                    if (path != null) {
                        withLink(LinkAnnotation.Url(path, linkStyle)) {
                            appendInlineContent(FILE_ICON, "\uD83D\uDCC4")
                            append(" ")
                            append(code.trim())
                        }
                        return true
                    }
                    val webUrl = MarkdownWebUrl.parseInlineCode(code)
                    if (webUrl != null) {
                        withStyle(inlineCodeStyle) {
                            withLink(LinkAnnotation.Url(webUrl.destination, inlineCodeLinkStyle)) {
                                append(webUrl.label)
                            }
                        }
                        return true
                    }
                }
                onInlineCode?.invoke(this, code, insideLink) == true
            }

            GFMTokenTypes.GFM_AUTOLINK -> {
                if (child.insideCodeSpan()) {
                    append(child.getTextInNode(content).toString())
                    return true
                }
                if (child.parent?.type == MarkdownElementTypes.LINK_TEXT || child.insideLink()) {
                    append(child.unescapedText(content))
                    return true
                }
                val raw = child.unescapedText(content)
                val (url, trailing) = MarkdownWebUrl.splitAutolinkTrailing(raw)
                val resolved = url.takeIf { it.isNotEmpty() }?.let(MarkdownWebUrl::resolveAutolink)
                if (resolved == null) {
                    append(raw)
                    return true
                }
                if (trailing.isEmpty() && resolved == raw) {
                    return false
                }
                withLink(LinkAnnotation.Url(resolved, linkStyle)) {
                    append(url)
                }
                if (trailing.isNotEmpty()) append(trailing)
                true
            }

            MarkdownElementTypes.AUTOLINK -> {
                if (child.insideCodeSpan()) {
                    append(child.getTextInNode(content).toString())
                    return true
                }
                val targetNode = child.children.firstOrNull { it.type.name == MarkdownElementTypes.AUTOLINK.name } ?: child
                val destination = targetNode.unescapedText(content)
                if (child.insideLink() || MarkdownWebUrl.shouldDegradeAngleAutolink(destination)) {
                    append(destination)
                    return true
                }
                false
            }

            MarkdownTokenTypes.EMAIL_AUTOLINK -> {
                if (child.insideCodeSpan()) {
                    append(child.getTextInNode(content).toString())
                    return true
                }
                if (child.parent?.type == MarkdownElementTypes.LINK_TEXT || child.insideLink()) {
                    append(child.unescapedText(content))
                    return true
                }
                false
            }

            // A bare path in prose ("截图：/tmp/a.png（局部）") links like web's
            // `splitTextIntoFilePathSegments`; URLs are already the renderer's own links.
            MarkdownTokenTypes.TEXT -> {
                if (child.insideLink() || child.insideCodeSpan() || child.insideCodeBlock()) return false
                val segments = ProjectFiles.textSegments(child.unescapedText(content))
                if (segments.none { it is TextPathSegment.Path }) return false
                segments.forEach { segment ->
                    when (segment) {
                        is TextPathSegment.Text -> append(segment.value)
                        is TextPathSegment.Path -> withLink(LinkAnnotation.Url(segment.path, linkStyle)) {
                            appendInlineContent(FILE_ICON, "📄")
                            append(" ")
                            append(segment.path)
                        }
                    }
                }
                true
            }

            MarkdownElementTypes.INLINE_LINK -> {
                val destination = child.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)?.getTextInNode(content)?.toString()
                    ?.removePrefix("<")?.removeSuffix(">") ?: return false
                val target = ChatFileLink.parse(destination) ?: return false
                val label = child.findChildOfType(MarkdownElementTypes.LINK_TEXT)?.getTextInNode(content)?.toString()
                    ?.removePrefix("[")?.removeSuffix("]")?.replace("`", "")?.trim()
                    .orEmpty().ifEmpty { target.name }
                withLink(LinkAnnotation.Url(destination, linkStyle)) {
                    appendInlineContent(FILE_ICON, "\uD83D\uDCC4")
                    append(" ")
                    append(label)
                }
                true
            }

            else -> false
        }
    }
}

internal fun transcriptMarkdownAnnotator(
    linkColor: Color,
    inlineCodeStyle: SpanStyle,
    onInlineCode: (AnnotatedString.Builder.(code: String, insideLink: Boolean) -> Boolean)? = null,
): MarkdownAnnotator {
    val nodeAnnotator = TranscriptMarkdownNodeAnnotator(
        linkColor = linkColor,
        inlineCodeStyle = inlineCodeStyle,
        onInlineCode = onInlineCode,
    )
    return markdownAnnotator { content, child ->
        nodeAnnotator.annotate(this, content, child)
    }
}

/** Transcript Markdown draws file links like web `AgentFileLink`; see [transcriptMarkdownAnnotator]. */
@Composable
internal fun rememberFileLinkMarkdown(
    inlineCodeStyle: SpanStyle? = null,
    onInlineCode: (AnnotatedString.Builder.(code: String, insideLink: Boolean) -> Boolean)? = null,
): Pair<MarkdownAnnotator, MarkdownInlineContent> {
    val colors = LodyTheme.colors
    val linkColor = colors.textLink
    val resolvedInlineCodeStyle = inlineCodeStyle ?: SpanStyle(
        fontFamily = LodyTheme.typography.code.fontFamily,
        background = colors.codeInlineBg,
    )
    val (annotator, icons) = remember(linkColor, resolvedInlineCodeStyle, onInlineCode) {
        val annotator = transcriptMarkdownAnnotator(
            linkColor = linkColor,
            inlineCodeStyle = resolvedInlineCodeStyle,
            onInlineCode = onInlineCode,
        )
        val icon = InlineTextContent(Placeholder(1.1.em, 1.em, PlaceholderVerticalAlign.TextCenter)) {
            Icon(LodyIcons.File, contentDescription = null, tint = linkColor, modifier = Modifier.fillMaxSize())
        }
        annotator to mapOf(FILE_ICON to icon)
    }
    return annotator to markdownInlineContent(icons)
}
