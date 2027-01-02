package app.lody.android.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownRenderingTest {
    private val flavour = GFMFlavourDescriptor()

    private fun parseGfm(markdown: String): ASTNode =
        MarkdownParser(flavour = flavour, cancellationToken = CancellationToken.NonCancellable)
            .buildMarkdownTreeFromString(markdown as CharSequence)

    private fun findFirst(node: ASTNode, type: org.intellij.markdown.IElementType): ASTNode? {
        if (node.type == type) return node
        for (child in node.children) {
            findFirst(child, type)?.let { return it }
        }
        return null
    }

    @Test
    fun goFenceKeepsQuotedCommentMarkersSeparateFromFollowingCode() {
        val code = """
            if marker == '#' {
                continue
            }
            if marker != '.' {
                return "https://example.org/#section"
            }
            // don't parse '#'
            quote := '\'' /* " */
            raw := `first
            // second`
            for item := range items {
        """.trimIndent()
        val fence = requireNotNull(ChatMarkdownStore.parseBlock("```go\n$code\n```").codeFence)
        val literal = SpanStyle(color = Color.Green)
        val lineComment = SpanStyle(color = Color.Gray)
        val blockComment = SpanStyle(color = Color.Blue)
        val builder = AnnotatedString.Builder().apply { append(fence.code) }
        val source = builder.highlightGoLiteralsAndComments(fence.code, literal, lineComment, blockComment)
        val rendered = builder.toAnnotatedString()

        assertEquals(code, rendered.text)
        assertEquals(
            listOf(
                "'#'" to literal,
                "'.'" to literal,
                "\"https://example.org/#section\"" to literal,
                "// don't parse '#'" to lineComment,
                "'\\''" to literal,
                "/* \" */" to blockComment,
                "`first\n// second`" to literal,
            ),
            rendered.spanStyles.map { code.substring(it.start, it.end) to it.item },
        )
        // The keyword pass must see the original offsets and no quotes or comment markers.
        assertEquals(code.length, source.length)
        assertEquals(code.indexOf("continue"), source.indexOf("continue"))
        assertEquals(code.indexOf("range"), source.indexOf("range"))
        assertFalse(source.any { it in "'\"`#/" })
    }

    @Test
    fun extractMarkdownTableParsesAlignmentsRowsAndPadsRaggedCells() {
        val md = """
            | Artifact | Status | Count |
            | :--- | :---: | ---: |
            | `artboard/my-room-v249` | OK | 41 |
            | `artboard/soofun-game-interactions` | Partial
        """.trimIndent()
        val root = parseGfm(md)
        val tableNode = findFirst(root, GFMElementTypes.TABLE)
        assertNotNull(tableNode)

        val parsed = extractMarkdownTable(md, tableNode!!)
        assertNotNull(parsed)
        parsed!!

        assertEquals(3, parsed.columnCount)
        assertEquals(
            listOf(
                MarkdownTableAlignment.Start,
                MarkdownTableAlignment.Center,
                MarkdownTableAlignment.End,
            ),
            parsed.alignments,
        )
        assertEquals(3, parsed.header.size)
        assertTrue(parsed.header.all { it != null })
        assertEquals(2, parsed.rows.size)
        assertEquals(3, parsed.rows[1].size)
        assertNotNull(parsed.rows[1][0])
        assertNotNull(parsed.rows[1][1])
        assertNull(parsed.rows[1][2])
    }

    @Test
    fun extractMarkdownTableReturnsNullForNonTableNode() {
        val md = "Just a paragraph with `inline` code."
        val root = parseGfm(md)
        assertNull(extractMarkdownTable(md, root))
    }

    @Test
    fun tableCellContainsImageDetectsNestedImageNodes() {
        val md = """
            | A | B |
            | - | - |
            | ![alt](img.png) | plain |
        """.trimIndent()
        val root = parseGfm(md)
        val tableNode = findFirst(root, GFMElementTypes.TABLE)
        assertNotNull(tableNode)

        val parsed = extractMarkdownTable(md, tableNode!!)!!
        assertTrue(parsed.rows[0][0]!!.containsImage())
        assertFalse(parsed.rows[0][1]!!.containsImage())
        assertFalse(parsed.header[0]!!.containsImage())
    }

    @Test
    fun annotatedStringCarriesLinkAnnotationsDetectsInteractiveLinks() {
        val plain = buildAnnotatedString { append("plain cell") }
        assertFalse(plain.carriesLinkAnnotations())

        val linked = buildAnnotatedString {
            withLink(LinkAnnotation.Url("file:///tmp/notes.md")) { append("notes.md") }
        }
        assertTrue(linked.carriesLinkAnnotations())
    }

    @Test
    fun computeTableColumnWidthsCapsWideTwoColumnTableSoCellsWrapAndScroll() {
        val widths = computeTableColumnWidths(
            columnNaturalWidthsPx = intArrayOf(650, 520),
            containerWidthPx = 360,
            minColWidthPx = 56,
            maxColWidthPx = 220,
            dividerWidthPx = 1,
        )
        assertArrayEquals(intArrayOf(220, 220), widths)
        assertTrue(widths.sum() + 1 > 360)
    }

    @Test
    fun computeTableColumnWidthsExpandsNarrowTableAndPrioritizesCappedColumns() {
        val narrow = computeTableColumnWidths(
            columnNaturalWidthsPx = intArrayOf(90, 110),
            containerWidthPx = 360,
            minColWidthPx = 56,
            maxColWidthPx = 220,
            dividerWidthPx = 1,
        )
        assertEquals(360, narrow.sum() + 1)
        assertTrue(narrow[1] > narrow[0])

        val mixed = computeTableColumnWidths(
            columnNaturalWidthsPx = intArrayOf(70, 320),
            containerWidthPx = 360,
            minColWidthPx = 56,
            maxColWidthPx = 220,
            dividerWidthPx = 1,
        )
        // Column 0 stays at its natural 70px; Column 1 receives the surplus up to 289px (220 + 69).
        assertArrayEquals(intArrayOf(70, 289), mixed)
        assertEquals(360, mixed.sum() + 1)
    }

    @Test
    fun computeTableColumnWidthsEnforcesMinimumFloor() {
        val widths = computeTableColumnWidths(
            columnNaturalWidthsPx = intArrayOf(12, 200, 200, 200),
            containerWidthPx = 360,
            minColWidthPx = 56,
            maxColWidthPx = 220,
            dividerWidthPx = 1,
        )
        assertEquals(56, widths[0])
        assertEquals(200, widths[1])
    }

    @Test
    fun extractInlineCodeTextFollowsCommonMarkRulesWithoutInjectingSpaces() {
        val samples = listOf(
            "`git merge --ff-only`" to "git merge --ff-only",
            "`` `nested` ``" to "`nested`",
            "` foo `" to "foo",
            "`  foo  `" to " foo ",
            "`C:\\\\Users\\\\a`" to "C:\\\\Users\\\\a",
            "`line1\nline2\r\nline3`" to "line1 line2 line3",
        )
        for ((markdown, expected) in samples) {
            val tree = parseGfm(markdown)
            val node = findFirst(tree, MarkdownElementTypes.CODE_SPAN)
            assertNotNull("Missing CODE_SPAN for $markdown", node)
            assertEquals(expected, extractInlineCodeText(markdown, node!!))
        }
    }

    @Test
    fun markdownBlockKindAndSpacingApplyHeadingAndCardRhythm() {
        val blocks = listOf(
            "## Heading one",
            "First paragraph.",
            "### Heading two",
            "| A | B |\n| - | - |\n| 1 | 2 |",
            "```kotlin\nval x = 1\n```",
            "Closing paragraph.",
        )

        assertEquals(MarkdownBlockKind.Heading, markdownBlockKind(blocks[0]))
        assertEquals(MarkdownBlockKind.Other, markdownBlockKind(blocks[1]))
        assertEquals(MarkdownBlockKind.Heading, markdownBlockKind(blocks[2]))
        assertEquals(MarkdownBlockKind.Table, markdownBlockKind(blocks[3]))
        assertEquals(MarkdownBlockKind.CodeFence, markdownBlockKind(blocks[4]))
        assertEquals(MarkdownBlockKind.Other, markdownBlockKind(blocks[5]))
        assertEquals(MarkdownBlockKind.Heading, markdownBlockKind("Setext Title\n==="))
        assertEquals(MarkdownBlockKind.Other, markdownBlockKind("| foo | bar |\n| baz | qux |"))
        assertEquals(MarkdownBlockKind.Other, markdownBlockKind("---"))

        // First heading: no top gap, tight 4dp gap below toward its paragraph.
        assertEquals(MarkdownBlockSpacing(topDp = 0, bottomDp = 4), markdownBlockSpacing(blocks, 0))
        // Paragraph between blocks: 8dp bottom.
        assertEquals(MarkdownBlockSpacing(topDp = 0, bottomDp = 8), markdownBlockSpacing(blocks, 1))
        // Subsequent heading: 8dp top gap (16dp total after paragraph), 4dp bottom gap.
        assertEquals(MarkdownBlockSpacing(topDp = 8, bottomDp = 4), markdownBlockSpacing(blocks, 2))
        // Table and code cards: 4dp top, 12dp bottom.
        assertEquals(MarkdownBlockSpacing(topDp = 4, bottomDp = 12), markdownBlockSpacing(blocks, 3))
        assertEquals(MarkdownBlockSpacing(topDp = 4, bottomDp = 12), markdownBlockSpacing(blocks, 4))
        // Last block keeps trailingBottomDp.
        assertEquals(MarkdownBlockSpacing(topDp = 0, bottomDp = 12), markdownBlockSpacing(blocks, 5))
    }

    @Test
    fun codeLineCountAndLineNumbersMatchDisplayedLines() {
        assertEquals(1, codeLineCount(""))
        assertEquals(1, codeLineCount("val x = 1"))
        assertEquals(3, codeLineCount("a\nb\nc"))
        assertEquals(3, codeLineCount("a\nb\n"))
        assertEquals("1", buildCodeLineNumbers(1))
        assertEquals("1\n2\n3", buildCodeLineNumbers(3))
    }

    @Test
    fun isMarkdownCheckboxCheckedRecognizesUpperAndLowercaseMarkers() {
        val md = """
            - [ ] Todo item
            - [x] Done lower
            - [X] Done upper
        """.trimIndent()
        val root = parseGfm(md)
        val checkboxes = mutableListOf<ASTNode>()
        fun collect(node: ASTNode) {
            if (node.type == GFMTokenTypes.CHECK_BOX) checkboxes.add(node)
            for (child in node.children) collect(child)
        }
        collect(root)
        assertEquals(3, checkboxes.size)
        assertFalse(isMarkdownCheckboxChecked(md, checkboxes[0]))
        assertTrue(isMarkdownCheckboxChecked(md, checkboxes[1]))
        assertTrue(isMarkdownCheckboxChecked(md, checkboxes[2]))
    }

    @Test
    fun newMarkdownStringKeysMatchAcrossAllSupportedLocales() {
        val expectedKeys = setOf(
            "chat_markdown_table",
            "chat_markdown_code",
            "chat_table_copy",
            "chat_table_open",
            "chat_table_close",
            "chat_code_copy",
            "chat_code_open",
            "chat_code_close",
        )
        val locales = listOf(
            "values",
            "values-b+zh+Hans",
            "values-b+zh+Hant",
            "values-ja",
            "values-ko",
            "values-es",
            "values-fr",
            "values-ru",
        )
        val resRoot = if (File("src/main/res").isDirectory) File("src/main/res") else File("app/src/main/res")
        for (locale in locales) {
            val file = File(resRoot, "$locale/strings.xml")
            assertTrue("Missing locale file: ${file.path}", file.isFile)
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val nodes = doc.documentElement.childNodes
            val found = mutableMapOf<String, String>()
            for (i in 0 until nodes.length) {
                val node = nodes.item(i)
                val name = node.attributes?.getNamedItem("name")?.nodeValue ?: continue
                if (name in expectedKeys) {
                    found[name] = node.textContent.orEmpty()
                }
            }
            assertEquals("Missing keys in $locale", expectedKeys, found.keys)
            for ((key, value) in found) {
                assertTrue("Blank translation for $key in $locale", value.isNotBlank())
            }
        }
    }
}
