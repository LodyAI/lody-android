package app.lody.android.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.CompositeASTNode
import org.intellij.markdown.ast.LeafASTNode
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.html.entities.EntityConverter
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileLinksTest {
    private val linkColor = Color(0xFF186B95)
    private val inlineCodeBg = Color(0x12000000)
    private val darkLinkColor = Color(0xFF7EC4E7)
    private val darkInlineCodeBg = Color(0x1FFFFFFF)
    private val codeFont = FontFamily.Monospace

    private fun render(
        markdown: String,
        link: Color = linkColor,
        codeBg: Color = inlineCodeBg,
        font: FontFamily? = codeFont,
        referenceLinks: Map<String, String> = emptyMap(),
    ): AnnotatedString {
        val codeStyle = SpanStyle(fontFamily = font, background = codeBg)
        val linkedCodeStyle = SpanStyle(fontFamily = font)
        val annotator = TranscriptMarkdownNodeAnnotator(
            linkColor = link,
            inlineCodeStyle = codeStyle,
            onInlineCode = { code, insideLink ->
                pushStyle(if (insideLink) linkedCodeStyle else codeStyle)
                append(code)
                pop()
                true
            },
        )
        val linkStyle = TextLinkStyles(style = SpanStyle(color = link))
        val tree = MarkdownParser(
            flavour = TranscriptGfmFlavour,
            cancellationToken = CancellationToken.NonCancellable,
        ).buildMarkdownTreeFromString(markdown as CharSequence)

        fun ASTNode.unescaped(): String =
            EntityConverter.replaceEntities(getTextInNode(markdown), processEntities = false, processEscapes = true)

        // Mirrors mikepenz `mapAutoLinkToType`: clones `LINK_TEXT` children detached from `MARKDOWN_FILE`
        // so `insideLink()` is exercised under the exact detached-node tree produced at runtime.
        fun detach(node: ASTNode): ASTNode =
            if (node.children.isEmpty()) {
                LeafASTNode(node.type, node.startOffset, node.endOffset)
            } else {
                CompositeASTNode(node.type, node.children.map(::detach))
            }

        fun AnnotatedString.Builder.walkChildren(nodes: List<ASTNode>) {
            for (child in nodes) {
                if (annotator.annotate(this, markdown, child)) continue
                when (child.type) {
                    MarkdownElementTypes.CODE_FENCE, MarkdownElementTypes.CODE_BLOCK -> Unit

                    MarkdownElementTypes.CODE_SPAN -> {
                        val inner = child.children.filter { it.type != MarkdownTokenTypes.BACKTICK }
                        withStyle(codeStyle) { walkChildren(inner) }
                    }

                    MarkdownElementTypes.INLINE_LINK -> {
                        val dest = child.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)
                            ?.unescaped()?.removePrefix("<")?.removeSuffix(">")
                            .orEmpty()
                        val label = child.findChildOfType(MarkdownElementTypes.LINK_TEXT)
                        val labelChildren = label?.children
                            ?.filter { it.type != MarkdownTokenTypes.LBRACKET && it.type != MarkdownTokenTypes.RBRACKET }
                            ?.map(::detach)
                            .orEmpty()
                        if (dest.isNotEmpty()) {
                            withLink(LinkAnnotation.Url(dest, linkStyle)) { walkChildren(labelChildren) }
                        } else {
                            walkChildren(labelChildren)
                        }
                    }

                    MarkdownElementTypes.FULL_REFERENCE_LINK, MarkdownElementTypes.SHORT_REFERENCE_LINK -> {
                        val labelNode = child.findChildOfType(MarkdownElementTypes.LINK_LABEL)
                        val key = labelNode?.getTextInNode(markdown)?.toString()
                        val dest = key?.let(referenceLinks::get)
                        val textNode = child.findChildOfType(MarkdownElementTypes.LINK_TEXT)
                        val labelChildren = textNode?.children
                            ?.filter { it.type != MarkdownTokenTypes.LBRACKET && it.type != MarkdownTokenTypes.RBRACKET }
                            ?.map(::detach)
                            .orEmpty()
                        if (!dest.isNullOrEmpty()) {
                            withLink(LinkAnnotation.Url(dest, linkStyle)) { walkChildren(labelChildren) }
                        } else {
                            walkChildren(labelChildren)
                        }
                    }

                    GFMTokenTypes.GFM_AUTOLINK -> {
                        val dest = child.unescaped()
                        withLink(LinkAnnotation.Url(dest, linkStyle)) { append(dest) }
                    }

                    MarkdownElementTypes.AUTOLINK -> {
                        val target = child.children.firstOrNull { it.type.name == MarkdownElementTypes.AUTOLINK.name } ?: child
                        val dest = target.unescaped()
                        withLink(LinkAnnotation.Url(dest, linkStyle)) { append(dest) }
                    }

                    MarkdownTokenTypes.EMAIL_AUTOLINK -> {
                        val addr = child.unescaped()
                        withLink(LinkAnnotation.Url("mailto:$addr", linkStyle)) { append(addr) }
                    }

                    MarkdownElementTypes.STRONG, MarkdownElementTypes.EMPH -> {
                        walkChildren(child.children.filter { it.type != MarkdownTokenTypes.EMPH })
                    }

                    GFMElementTypes.STRIKETHROUGH -> {
                        walkChildren(child.children.filter { it.type != GFMTokenTypes.TILDE })
                    }

                    else -> {
                        if (child.children.isNotEmpty()) {
                            walkChildren(child.children)
                        } else {
                            append(child.unescaped())
                        }
                    }
                }
            }
        }

        return buildAnnotatedString { walkChildren(tree.children) }
    }

    private fun AnnotatedString.links(): List<Triple<String, String, TextLinkStyles?>> =
        getLinkAnnotations(0, length).map { range ->
            val urlAnnotation = range.item as LinkAnnotation.Url
            Triple(text.substring(range.start, range.end), urlAnnotation.url, urlAnnotation.styles)
        }

    private fun AnnotatedString.pillBackgroundsForLinks(): List<Color> =
        getLinkAnnotations(0, length).map { linkRange ->
            spanStyles.firstOrNull {
                it.start <= linkRange.start && it.end >= linkRange.end && it.item.background != Color.Unspecified
            }?.item?.background ?: Color.Unspecified
        }

    @Test
    fun inlineCodePublicHttpAndHttpsUrlsBecomeStyledLinks() {
        val cases = listOf(
            "`https://example.com/docs`" to ("https://example.com/docs" to "https://example.com/docs"),
            "`http://example.com`" to ("http://example.com" to "http://example.com"),
            "`HTTPS://Example.com/Path`" to ("HTTPS://Example.com/Path" to "https://Example.com/Path"),
            "`  https://example.com/trimmed  `" to ("https://example.com/trimmed" to "https://example.com/trimmed"),
            "``https://example.com/double``" to ("https://example.com/double" to "https://example.com/double"),
            "`` https://example.com/spaced ``" to ("https://example.com/spaced" to "https://example.com/spaced"),
            "```https://example.com/triple```" to ("https://example.com/triple" to "https://example.com/triple"),
            "`https://zh.example.com/wiki/中文?q=测试&a=1#章节`" to
                ("https://zh.example.com/wiki/中文?q=测试&a=1#章节" to "https://zh.example.com/wiki/中文?q=测试&a=1#章节"),
            "`https://github.com/LodyAI/Lody/pull/42`" to
                ("https://github.com/LodyAI/Lody/pull/42" to "https://github.com/LodyAI/Lody/pull/42"),
            "`https://example.com/README.md`" to
                ("https://example.com/README.md" to "https://example.com/README.md"),
            "`https://[2001:db8::1]/status`" to
                ("https://[2001:db8::1]/status" to "https://[2001:db8::1]/status"),
            "`http://localhost.example.com/ok`" to
                ("http://localhost.example.com/ok" to "http://localhost.example.com/ok"),
            "`http://128.0.0.1/ok`" to ("http://128.0.0.1/ok" to "http://128.0.0.1/ok"),
            "`http://[::ffff:8.8.8.8]/ok`" to ("http://[::ffff:8.8.8.8]/ok" to "http://[::ffff:8.8.8.8]/ok"),
        )

        for ((markdown, expected) in cases) {
            val rendered = render(markdown)
            assertEquals("no synthetic padding spaces for $markdown", expected.first, rendered.text)
            val links = rendered.links()
            assertEquals("expected one link for $markdown", 1, links.size)
            val (label, destination, styles) = links.single()
            assertEquals("label for $markdown", expected.first, label)
            assertEquals("destination for $markdown", expected.second, destination)
            val spanStyle = styles?.style
            assertEquals("link color for $markdown", linkColor, spanStyle?.color)
            assertEquals("code font for $markdown", codeFont, spanStyle?.fontFamily)
            assertEquals("link annotation keeps background unspecified for pill painter ($markdown)", Color.Unspecified, spanStyle?.background)
            assertEquals("pill span background for $markdown", inlineCodeBg, rendered.pillBackgroundsForLinks().single())
        }

        // GitHub PR URL in inline code still routes to native PR sheet via PullRequestLink.
        val prUrl = render("`https://github.com/LodyAI/Lody/pull/42`").links().single().second
        assertNull(ChatFileLink.parse(prUrl))
        assertEquals(PullRequestLink("LodyAI/Lody", 42), PullRequestLink.resolve(prUrl))

        // Theme tokens propagate into the rebuilt annotator without stale colors.
        val darkRendered = render("`https://example.com`", link = darkLinkColor, codeBg = darkInlineCodeBg)
        val darkStyle = darkRendered.links().single().third?.style
        assertEquals(darkLinkColor, darkStyle?.color)
        assertEquals(Color.Unspecified, darkStyle?.background)
        assertEquals(darkInlineCodeBg, darkRendered.pillBackgroundsForLinks().single())
    }

    @Test
    fun inlineCodeMixedTextTemplatesDisallowedSchemesAndFilePathsFollowContract() {
        val unlinkedCode = listOf(
            "`curl https://example.com`",
            "`www.example.com`",
            "`www.ts`",
            "`https://example.com/\${id}`",
            "`https://example.com/{id}`",
            "`https://example.com/<token>`",
            "`https://example.com/\"quoted\"`",
            "`` `https://example.com` ``",
            "`<https://example.com>`",
            "`https://example.com/\u0000x`",
            "`https://example.com/\u0007x`",
            "`javascript:alert(1)`",
            "`file:///tmp/report.txt`",
            "`ftp://example.com/archive.tar.gz`",
            "`mailto:dev@example.com`",
            "`<dev@example.com>`",
            "`https://example.com:99999/bad-port`",
            "`https://example.com:0/bad-port`",
        )
        for (markdown in unlinkedCode) {
            val rendered = render(markdown)
            assertTrue("expected no link for $markdown, got ${rendered.links()}", rendered.links().isEmpty())
        }

        // Markdown file paths in inline code keep the file-link path (with file glyph, not inline-code bg).
        val fileCases = listOf(
            "`www.md`" to "www.md",
            "`docs/guide.md`" to "docs/guide.md",
            "`README.md#L12`" to "README.md#L12",
            "`file:///Users/dev/notes.md`" to "file:///Users/dev/notes.md",
        )
        for ((markdown, expectedPath) in fileCases) {
            val rendered = render(markdown)
            val links = rendered.links()
            assertEquals("expected file link for $markdown", 1, links.size)
            assertEquals(expectedPath, links.single().second)
            assertEquals(linkColor, links.single().third?.style?.color)
            assertEquals(Color.Unspecified, links.single().third?.style?.background)
            assertTrue(rendered.text.contains(expectedPath))
        }
    }

    @Test
    fun loopbackUrlsLinkLikeCapacitorAndExplicitLinksStayClickable() {
        val loopbackUrls = listOf(
            "http://localhost:3000/dashboard",
            "http://sub.localhost:3000/dashboard",
            "http://localhost./dashboard",
            "http://sub.localhost./dashboard",
            "http://127.0.0.1:8080/x",
            "http://127.1.2.3/x",
            "http://127.0.0.0/x",
            "http://127.255.255.255/x",
            "http://127.1/x",
            "http://0177.0.0.1/x",
            "http://0x7f000001/x",
            "http://0x7f.0x.0x.0x1/x",
            "http://2130706433/x",
            "http://0/x",
            "http://[::1]:8080/x",
            "http://[0:0:0:0:0:0:0:1]:8080/x",
            "http://[::127.0.0.1]/x",
            "http://[::ffff:127.0.0.1]/x",
            "http://[::ffff:0177.0.0.1]/x",
            "http://[::ffff:127.1]/x",
            "http://[::ffff:7f00:1]/x",
            "http://[::ffff:0.0.0.0]/x",
            "http://[::ffff:0:0]/x",
            "http://0.0.0.0:3000/x",
            "http://[::]:3000/x",
            "http://user@localhost:3000/x",
            "http://user:pass@127.0.0.1:8080/x",
        )

        for (url in loopbackUrls) {
            val inlineRendered = render("`$url`")
            assertEquals("expected one inline-code link for `$url`", listOf(url), inlineRendered.links().map { it.second })
            assertTrue(inlineRendered.text.contains(url))

            val angleRendered = render("<$url>")
            assertEquals("expected one angle link for <$url>", listOf(url), angleRendered.links().map { it.second })
            assertEquals(url, angleRendered.text)
        }

        val bareSentence = render("访问 http://localhost:27320/artboard/1 和 http://127.0.0.1:8080/x")
        assertEquals(
            listOf("http://localhost:27320/artboard/1", "http://127.0.0.1:8080/x"),
            bareSentence.links().map { it.second },
        )
        assertEquals("访问 http://localhost:27320/artboard/1 和 http://127.0.0.1:8080/x", bareSentence.text)

        val bareZero = render("本地 http://0.0.0.0:3000/x 与 http://sub.localhost/a 和 http://localhost./b 与 http://127.1.2.3/c")
        assertEquals(4, bareZero.links().size)
        assertEquals("本地 http://0.0.0.0:3000/x 与 http://sub.localhost/a 和 http://localhost./b 与 http://127.1.2.3/c", bareZero.text)

        val bareLoopbackCjkTail = render("访问 http://localhost:27320/artboard/1。然后")
        assertEquals(listOf("http://localhost:27320/artboard/1"), bareLoopbackCjkTail.links().map { it.second })
        assertEquals("访问 http://localhost:27320/artboard/1。然后", bareLoopbackCjkTail.text)

        val bareWwwLoopback = render("访问 www.localhost/dashboard。然后")
        assertEquals("www.localhost must link like Capacitor", listOf("http://www.localhost/dashboard"), bareWwwLoopback.links().map { it.second })
        assertEquals("访问 www.localhost/dashboard。然后", bareWwwLoopback.text)

        // The message shape reported by the user: a loopback URL directly after CJK punctuation.
        val cjkAdjacent = render("（对应链接：http://localhost:27319/html/UUszjIMkSkkVH319tnlBJ）。")
        assertEquals(
            listOf("http://localhost:27319/html/UUszjIMkSkkVH319tnlBJ"),
            cjkAdjacent.links().map { it.second },
        )
        assertEquals("（对应链接：http://localhost:27319/html/UUszjIMkSkkVH319tnlBJ）。", cjkAdjacent.text)

        // Malformed ports and backslash authorities still fail closed.
        val malformedAngleLoopbacks = listOf(
            "<http://localhost:0/x>",
            "<http://localhost:99999/x>",
            "<http://127.0.0.1:0/x>",
            "<http://localhost:abc/x>",
            "<http://[::1]:0/x>",
            "<http://localhost\\x>",
            "<http://127.0.0.1\\x>",
            "<http://[::1]\\x>",
            "<https://example.org\\demo>",
        )
        for (sample in malformedAngleLoopbacks) {
            val rendered = render(sample)
            assertTrue("expected fail-closed no link for $sample, got ${rendered.links()}", rendered.links().isEmpty())
        }
        assertNull(MarkdownWebUrl.resolveAutolink("www.example.org\\demo"))
        assertNull(MarkdownWebUrl.resolveAutolink("www.localhost\\demo"))
        // Percent-encoded hosts have no parseable host, so the fallback authority links them, as
        // Capacitor's plain URL pattern does.
        assertEquals("http://local%68ost:3000/a", MarkdownWebUrl.resolveAutolink("http://local%68ost:3000/a"))
        assertEquals(
            listOf("http://local%68ost:3000/a"),
            render("`http://local%68ost:3000/a`").links().map { it.second },
        )
        // Bracketed non-IPv6 authorities also link, because Capacitor's pattern has no host check.
        assertEquals(
            listOf("https://[example.org]/doc"),
            render("<https://[example.org]/doc>").links().map { it.second },
        )
        assertEquals(
            listOf("https://[2001:db8::1%25eth0]/status"),
            render("<https://[2001:db8::1%25eth0]/status>").links().map { it.second },
        )

        val bareHexZeroLoopback = render("访问 http://0x7f.0x.0x.0x1/x 结束")
        assertEquals(listOf("http://0x7f.0x.0x.0x1/x"), bareHexZeroLoopback.links().map { it.second })

        // Scheme B2: explicit authored link keeps its LinkAnnotation unchanged.
        val explicit = render("[管理后台](http://localhost:3000)")
        assertEquals(1, explicit.links().size)
        assertEquals("管理后台", explicit.links().single().first)
        assertEquals("http://localhost:3000", explicit.links().single().second)
    }

    @Test
    fun authoredLinksNeverProduceNestedLinks() {
        val nestedCases = listOf(
            "[`https://a.com`](https://b.com)" to "https://b.com",
            "[**`https://a.com`**](https://b.com)" to "https://b.com",
            "[*`docs/a.md`*](https://b.com)" to "https://b.com",
            "[<https://a.com>](https://b.com)" to "https://b.com",
            "[**<https://a.com>**](https://b.com)" to "https://b.com",
            "[https://example.com/a。然后](https://target.example.com)" to "https://target.example.com",
            "[http://localhost:3000](https://target.example.com)" to "https://target.example.com",
        )
        for ((markdown, expectedDestination) in nestedCases) {
            val rendered = render(markdown)
            val links = rendered.links()
            assertEquals("expected exactly one outer link for $markdown, got $links", 1, links.size)
            assertEquals("outer destination for $markdown", expectedDestination, links.single().second)
        }
        assertEquals(
            "https://example.com/a。然后",
            render("[https://example.com/a。然后](https://target.example.com)").text,
        )

        // Unresolved reference links and empty-destination links must not emit stray inner autolinks.
        val strayLinkInputs = listOf(
            "[**http://localhost:3000**][missing]",
            "[*http://127.0.0.1:8080*][missing]",
            "[**https://example.com/a。然后**][missing]",
            "[**http://localhost:3000**]()",
            "[<http://localhost:3000>]()",
            "[**<http://localhost:3000>**][missing]",
            "[**<dev@example.com>**][missing]",
        )
        for (sample in strayLinkInputs) {
            val rendered = render(sample)
            assertTrue("expected no stray links for $sample, got ${rendered.links()}", rendered.links().isEmpty())
        }

        // Standalone emphasis around inline code (not inside a link) still links normally.
        val boldInlineCode = render("**`https://example.com/bold`**")
        assertEquals(1, boldInlineCode.links().size)
        assertEquals("https://example.com/bold", boldInlineCode.links().single().second)

        // Reference links with inline code labels also avoid nested links.
        val resolvedRef = render("[`https://a.com`][ref]", referenceLinks = mapOf("[ref]" to "https://b.com"))
        assertEquals(1, resolvedRef.links().size)
        assertEquals("https://b.com", resolvedRef.links().single().second)

        val unresolvedRef = render("[`https://a.com`][missing]")
        assertTrue("unresolved reference link label must not produce stray links", unresolvedRef.links().isEmpty())
    }

    @Test
    fun bareGfmAutolinksTruncateChinesePunctuationAndPreservePathsAndBalancedBrackets() {
        val cases = listOf(
            "见 https://example.com/a。然后" to ("见 https://example.com/a。然后" to "https://example.com/a"),
            "见 https://example.com/a，然后" to ("见 https://example.com/a，然后" to "https://example.com/a"),
            "见 https://example.com/a）后" to ("见 https://example.com/a）后" to "https://example.com/a"),
            "（https://example.com/a）" to ("（https://example.com/a）" to "https://example.com/a"),
            "见 https://example.com/a。**重点**" to ("见 https://example.com/a。**重点**" to "https://example.com/a"),
            "见 https://zh.example.com/wiki/中文 页面" to
                ("见 https://zh.example.com/wiki/中文 页面" to "https://zh.example.com/wiki/中文"),
            "https://example.com/path(1)" to ("https://example.com/path(1)" to "https://example.com/path(1)"),
            "https://example.com/a(1)" to ("https://example.com/a(1)" to "https://example.com/a(1)"),
            "(https://example.com/path)" to ("(https://example.com/path)" to "https://example.com/path"),
            "见 https://example.com/a)。然后" to ("见 https://example.com/a)。然后" to "https://example.com/a"),
            "见 https://example.com/a(1)。然后" to ("见 https://example.com/a(1)。然后" to "https://example.com/a(1)"),
            "**见 https://example.com/a。然后**" to ("见 https://example.com/a。然后" to "https://example.com/a"),
        )

        for ((markdown, expected) in cases) {
            val rendered = render(markdown)
            assertEquals("full text for $markdown", expected.first, rendered.text)
            val links = rendered.links()
            assertEquals("expected one link for $markdown, got $links", 1, links.size)
            assertEquals("link label for $markdown", expected.second, links.single().first)
            assertEquals("link destination for $markdown", expected.second, links.single().second)
        }

        // Bare `www.` GFM autolinks truncate CJK punctuation and emit an explicit `http://` destination
        // so Android's `ACTION_VIEW` UriHandler and `PullRequestLink` open them.
        val bareWww = render("见 www.example.com/a。然后")
        assertEquals("见 www.example.com/a。然后", bareWww.text)
        assertEquals(1, bareWww.links().size)
        assertEquals("www.example.com/a", bareWww.links().single().first)
        assertEquals("http://www.example.com/a", bareWww.links().single().second)

        val bareWwwPr = render("见 www.github.com/LodyAI/Lody/pull/42。然后")
        assertEquals("见 www.github.com/LodyAI/Lody/pull/42。然后", bareWwwPr.text)
        assertEquals("http://www.github.com/LodyAI/Lody/pull/42", bareWwwPr.links().single().second)
        assertEquals(PullRequestLink("LodyAI/Lody", 42), PullRequestLink.resolve(bareWwwPr.links().single().second))

        // CJK punctuation immediately following inline-code spans must preserve full CODE_SPAN
        // semantics (whole-span check, monospace + inline-code pill background, no literal backticks).
        val cjkAfterCodeDoc = render("见 `https://example.com/doc`。")
        assertFalse("backticks must not leak into visible text: ${cjkAfterCodeDoc.text}", '`' in cjkAfterCodeDoc.text)
        assertEquals("见 https://example.com/doc。", cjkAfterCodeDoc.text)
        assertEquals(1, cjkAfterCodeDoc.links().size)
        val cjkDocLink = cjkAfterCodeDoc.links().single()
        assertEquals("https://example.com/doc", cjkDocLink.first)
        assertEquals("https://example.com/doc", cjkDocLink.second)
        assertEquals(linkColor, cjkDocLink.third?.style?.color)
        assertEquals(codeFont, cjkDocLink.third?.style?.fontFamily)
        assertEquals(Color.Unspecified, cjkDocLink.third?.style?.background)
        assertEquals(inlineCodeBg, cjkAfterCodeDoc.pillBackgroundsForLinks().single())

        val cjkAfterCodePr = render("请看 `https://github.com/LodyAI/Lody/pull/42`。")
        assertFalse("backticks must not leak for PR inline code: ${cjkAfterCodePr.text}", '`' in cjkAfterCodePr.text)
        assertEquals(1, cjkAfterCodePr.links().size)
        val cjkPrLink = cjkAfterCodePr.links().single()
        assertEquals("https://github.com/LodyAI/Lody/pull/42", cjkPrLink.second)
        assertEquals(codeFont, cjkPrLink.third?.style?.fontFamily)
        assertEquals(inlineCodeBg, cjkAfterCodePr.pillBackgroundsForLinks().single())
        assertEquals(PullRequestLink("LodyAI/Lody", 42), PullRequestLink.resolve(cjkPrLink.second))

        val mixedCmdBeforeCjk = render("见 `curl https://example.com/doc`。")
        assertFalse("backticks must not leak for mixed command: ${mixedCmdBeforeCjk.text}", '`' in mixedCmdBeforeCjk.text)
        assertTrue("mixed command inline code must stay unlinked, got ${mixedCmdBeforeCjk.links()}", mixedCmdBeforeCjk.links().isEmpty())

        val loopbackCodeBeforeCjk = render("见 `http://localhost:3000/a`。")
        assertFalse("backticks must not leak for loopback inline code: ${loopbackCodeBeforeCjk.text}", '`' in loopbackCodeBeforeCjk.text)
        assertEquals(listOf("http://localhost:3000/a"), loopbackCodeBeforeCjk.links().map { it.second })

        val doubleBacktickBeforeCjk = render("见 ``https://example.com/doc``。")
        assertFalse('`' in doubleBacktickBeforeCjk.text)
        assertEquals(1, doubleBacktickBeforeCjk.links().size)
        assertEquals("https://example.com/doc", doubleBacktickBeforeCjk.links().single().second)
        assertEquals(inlineCodeBg, doubleBacktickBeforeCjk.pillBackgroundsForLinks().single())

        val twoAdjacentCodeUrls = render("见 `https://example.com/a`和`https://example.com/b`。")
        assertFalse('`' in twoAdjacentCodeUrls.text)
        assertEquals(
            listOf("https://example.com/a", "https://example.com/b"),
            twoAdjacentCodeUrls.links().map { it.second },
        )
        assertTrue(twoAdjacentCodeUrls.pillBackgroundsForLinks().all { it == inlineCodeBg })

        val parenCodeBeforeCjk = render("见 `https://example.com/a)`。")
        assertFalse('`' in parenCodeBeforeCjk.text)
        assertEquals("https://example.com/a)", parenCodeBeforeCjk.links().single().second)
        assertEquals(inlineCodeBg, parenCodeBeforeCjk.pillBackgroundsForLinks().single())
    }

    @Test
    fun fencedCodeBlocksAndEscapedTextStayUnaffected() {
        val fenced = "```\nhttps://example.com\nhttp://localhost:3000\n```"
        val parser = MarkdownParser(flavour = TranscriptGfmFlavour, cancellationToken = CancellationToken.NonCancellable)
        val tree = parser.buildMarkdownTreeFromString(fenced as CharSequence)
        assertTrue(tree.children.any { it.type == MarkdownElementTypes.CODE_FENCE })
        assertTrue(render(fenced).links().isEmpty())

        val escapedScheme = render("https\\://example.com")
        assertEquals("https://example.com", escapedScheme.text)
        assertTrue(escapedScheme.links().isEmpty())

        val escapedLoopback = render("\\`http://localhost:3000\\`")
        assertEquals("`http://localhost:3000`", escapedLoopback.text)
        assertEquals(listOf("http://localhost:3000"), escapedLoopback.links().map { it.second })

        val escapedPublic = render("\\`https://example.com\\`")
        assertEquals("`https://example.com`", escapedPublic.text)
        assertEquals(1, escapedPublic.links().size)
        // Not a CODE_SPAN, so it renders as a plain link without inline-code pill background.
        assertEquals(Color.Unspecified, escapedPublic.pillBackgroundsForLinks().single())
    }

    @Test
    fun themeTokensPropagateIndependentlyIntoNodeAnnotator() {
        val steps = listOf(
            Triple(linkColor, inlineCodeBg, FontFamily.Monospace),
            Triple(linkColor, darkInlineCodeBg, FontFamily.Monospace),
            Triple(linkColor, darkInlineCodeBg, FontFamily.Serif),
            Triple(darkLinkColor, darkInlineCodeBg, FontFamily.Serif),
        )
        for ((link, bg, font) in steps) {
            val rendered = render("`https://example.org/doc`", link = link, codeBg = bg, font = font)
            val style = requireNotNull(rendered.links().single().third?.style)
            val pillBg = rendered.pillBackgroundsForLinks().single()
            assertEquals(Color.Unspecified, style.background)
            assertEquals(Triple(link, bg, font), Triple(style.color, pillBg, style.fontFamily))
        }
    }

    // Bare prose paths and whole inline-code paths, as web `remarkLinkifyFilePaths`.

    @Test
    fun wholeInlineCodeIsAPathOnlyWhenItCanBePreviewed() {
        assertEquals("/tmp/lody-crop/v2_sheet_crop.png", ChatFileLink.inlineCodePath("/tmp/lody-crop/v2_sheet_crop.png"))
        assertEquals("docs/shot.PNG", ChatFileLink.inlineCodePath("docs/shot.PNG"))
        assertEquals("README.md", ChatFileLink.inlineCodePath("README.md"))
        assertEquals("index.html", ChatFileLink.inlineCodePath("index.html"))
        // A code snippet or a source file is not a previewable file link.
        assertNull(ChatFileLink.inlineCodePath("src/main.kt"))
        // A command with a space is never one path.
        assertNull(ChatFileLink.inlineCodePath("open /tmp/a.png"))
        // An unschemed URL is not a file.
        assertNull(ChatFileLink.inlineCodePath("example.com/readme.md"))
    }

    @Test
    fun prosePathsBecomeLinksUpToCjkPunctuation() {
        val text = "截图：/tmp/lody-crop/v2_sheet_crop.png（局部）、/tmp/lody-crop/v2_sheet.png（整屏）— 真实会话「排查移动端Roost会话同步与发送失败」，21:14 截取。可以看到竖条在「录。」结尾就停了，下面整片空白。"
        assertEquals(
            listOf(
                TextPathSegment.Text("截图："),
                TextPathSegment.Path("/tmp/lody-crop/v2_sheet_crop.png"),
                TextPathSegment.Text("（局部）、"),
                TextPathSegment.Path("/tmp/lody-crop/v2_sheet.png"),
                TextPathSegment.Text("（整屏）— 真实会话「排查移动端Roost会话同步与发送失败」，21:14 截取。可以看到竖条在「录。」结尾就停了，下面整片空白。"),
            ),
            ProjectFiles.textSegments(text),
        )
    }

    @Test
    fun proseKeepsRelativePathsAndStripsSentencePunctuation() {
        assertEquals(
            listOf(
                TextPathSegment.Text("See "),
                TextPathSegment.Path("docs/report.md"),
                TextPathSegment.Text("."),
            ),
            ProjectFiles.textSegments("See docs/report.md."),
        )
        assertEquals(
            listOf(TextPathSegment.Path("./assets/logo.webp")),
            ProjectFiles.textSegments("./assets/logo.webp"),
        )
    }

    @Test
    fun proseLeavesAmbiguousWordsUrlsAndUnpreviewableFilesAlone() {
        for (text in listOf(
            "and/or",
            "Math.max and Node.js",
            "https://example.com/a.png",
            "example.com/a.png",
            "/tmp/script.kt",
            "12:30",
        )) {
            assertEquals(text, listOf(TextPathSegment.Text(text)), ProjectFiles.textSegments(text))
        }
    }

    @Test
    fun proseCandidatesNeedATokenBoundary() {
        assertEquals(
            listOf(
                TextPathSegment.Text("see "),
                TextPathSegment.Path("~/notes/todo.md"),
            ),
            ProjectFiles.textSegments("see ~/notes/todo.md"),
        )
        for (text in listOf(
            "\$HOME/docs/report.md",
            "~user/docs/a.md",
            "open localhost:3000/index.html",
            "ssh://user@host:22/path.png",
            "user@example.com/x/readme.md",
        )) {
            assertEquals(text, listOf(TextPathSegment.Text(text)), ProjectFiles.textSegments(text))
        }
    }

    @Test
    fun proseKeepsNonAsciiPathSegmentsTogether() {
        val cjkPath = "/Users/我/截图/v2.png"
        assertEquals(cjkPath, listOf(TextPathSegment.Text(cjkPath)), ProjectFiles.textSegments(cjkPath))
        // A CJK character that ends prose is still a boundary for an absolute path.
        assertEquals(
            listOf(TextPathSegment.Text("见"), TextPathSegment.Path("/tmp/a.png")),
            ProjectFiles.textSegments("见/tmp/a.png"),
        )
    }

    @Test
    fun heicAndAvifPreviewWhereThePlatformCanDecodeThem() {
        assertTrue(ProjectFiles.isImage("IMG_1.HEIC", sdkInt = 28))
        assertTrue(ProjectFiles.isImage("IMG_1.heif", sdkInt = 33))
        assertFalse(ProjectFiles.isImage("IMG_1.HEIC", sdkInt = 27))
        assertTrue(ProjectFiles.isImage("shot.avif", sdkInt = 31))
        assertFalse(ProjectFiles.isImage("shot.avif", sdkInt = 30))
    }

    @Test
    fun imagesPreviewAlongsideMarkdownAndHtml() {
        assertTrue(ProjectFiles.isImage("/tmp/lody-crop/v2_sheet_crop.png"))
        assertTrue(ProjectFiles.isImage("a/b/PHOTO.JPEG"))
        assertTrue(ProjectFiles.isPreviewable("/tmp/lody-crop/v2_sheet.png"))
        assertTrue(ProjectFiles.isPreviewable("index.html"))
        assertFalse(ProjectFiles.isPreviewable("src/main.kt"))
    }

    @Test
    fun markdownLinksInsideAPreviewResolveToImagesToo() {
        assertEquals("/tmp/lody-crop/v2_sheet.png", ProjectFiles.linkedFile("/tmp/notes/readme.md", "../lody-crop/v2_sheet.png"))
        assertEquals("docs/shot.png", ProjectFiles.linkedFile("docs/index.md", "shot.png"))
        assertNull(ProjectFiles.linkedFile("docs/index.md", "src/main.kt"))
    }

    @Test
    fun annotatorLinksABareProsePathIntoItsFile() {
        val rendered = render("截图：/tmp/lody-crop/v2_sheet_crop.png（局部）")
        assertEquals(listOf("/tmp/lody-crop/v2_sheet_crop.png"), rendered.links().map { it.second })
        assertTrue(rendered.text.contains("截图："))
        assertTrue(rendered.text.contains("（局部）"))
    }

    @Test
    fun annotatorLinksWholePreviewableInlineCodeOnly() {
        val image = render("`/tmp/lody-crop/v2_sheet.png`")
        assertEquals(listOf("/tmp/lody-crop/v2_sheet.png"), image.links().map { it.second })

        val source = render("`src/main.kt`")
        assertTrue(source.links().isEmpty())
    }

    @Test
    fun annotatorLinksPathsAfterABoldLabel() {
        val rendered = render("**截图：**/tmp/lody-crop/v2_sheet_crop.png（局部）、/tmp/lody-crop/v2_sheet.png（整屏）")
        assertEquals(
            listOf("/tmp/lody-crop/v2_sheet_crop.png", "/tmp/lody-crop/v2_sheet.png"),
            rendered.links().map { it.second },
        )
    }

    @Test
    fun annotatorLeavesAnAuthoredLinkPathInsideTheLink() {
        val rendered = render("[docs/readme.md](https://example.com)")
        assertTrue(rendered.links().none { it.second == "docs/readme.md" })
        assertTrue(rendered.text.contains("docs/readme.md"))
    }

    @Test
    fun markdownImageSyntaxClassifiesLocalImagesVideosAndDowngradesOtherFilesToLinks() {
        val parser = org.intellij.markdown.parser.MarkdownParser(TranscriptGfmFlavour)

        fun firstImageNode(markdown: String): org.intellij.markdown.ast.ASTNode {
            val tree = parser.buildMarkdownTreeFromString(markdown)
            fun find(node: org.intellij.markdown.ast.ASTNode): org.intellij.markdown.ast.ASTNode? {
                if (node.type == org.intellij.markdown.MarkdownElementTypes.IMAGE) return node
                return node.children.firstNotNullOfOrNull(::find)
            }
            return requireNotNull(find(tree)) { "No IMAGE node in $markdown" }
        }

        val imageMd = "![PR 面板首屏](/Users/leon/Downloads/lody-android-pr-3556/overview.png)"
        val imageTarget = classifyMarkdownImage(imageMd, firstImageNode(imageMd), sdkInt = 34)
        assertEquals(
            InlineMediaTarget(
                kind = InlineMediaKind.Image,
                path = "/Users/leon/Downloads/lody-android-pr-3556/overview.png",
                alt = "PR 面板首屏",
                rawDestination = "/Users/leon/Downloads/lody-android-pr-3556/overview.png",
            ),
            imageTarget,
        )

        val videoMd = "![演示视频](/tmp/demo.mp4)"
        val videoTarget = classifyMarkdownImage(videoMd, firstImageNode(videoMd), sdkInt = 34)
        assertEquals(
            InlineMediaTarget(
                kind = InlineMediaKind.Video,
                path = "/tmp/demo.mp4",
                alt = "演示视频",
                rawDestination = "/tmp/demo.mp4",
            ),
            videoTarget,
        )

        val pdfMd = "![设计文档](/tmp/spec.pdf)"
        assertNull(classifyMarkdownImage(pdfMd, firstImageNode(pdfMd), sdkInt = 34))
        val renderedPdf = render(pdfMd)
        assertEquals(listOf("/tmp/spec.pdf"), renderedPdf.links().map { it.second })
        assertTrue(renderedPdf.text.contains("设计文档"))

        val zipMd = "![](/tmp/archive.zip)"
        assertNull(classifyMarkdownImage(zipMd, firstImageNode(zipMd), sdkInt = 34))
        val renderedZip = render(zipMd)
        assertEquals(listOf("/tmp/archive.zip"), renderedZip.links().map { it.second })
        assertTrue(renderedZip.text.contains("archive.zip"))

        val webImageMd = "![logo](https://example.com/logo.png)"
        assertNull(classifyMarkdownImage(webImageMd, firstImageNode(webImageMd), sdkInt = 34))
    }
}
