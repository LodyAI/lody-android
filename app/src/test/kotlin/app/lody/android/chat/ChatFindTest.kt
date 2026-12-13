package app.lody.android.chat

import app.lody.android.runtime.MessageQuoteBlock
import app.lody.android.runtime.TurnItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatFindTest {
    private val who = TurnIdentity("User")

    private fun mdBlocks(vararg blocks: String, streaming: Boolean = false): MarkdownBlocks =
        MarkdownBlocks(
            blocks = blocks.toList(),
            streaming = streaming,
            parsedBlocks = blocks.map { ChatMarkdownStore.parseBlock(it, isStreamingTail = streaming) },
        )

    @Test
    fun textSearchMatchesCaseAndDiacriticsInsensitivelyAndPreservesFullSpan() {
        val text = "Café, CAFE, and Cafe\u0301!"
        val ranges = TextSearch.ranges(text, "cafe")
        assertEquals(
            listOf(
                TextMatchRange(0, 4),
                TextMatchRange(6, 10),
                TextMatchRange(16, 21),
            ),
            ranges,
        )
        assertEquals("Café", text.substring(ranges[0].start, ranges[0].end))
        assertEquals("CAFE", text.substring(ranges[1].start, ranges[1].end))
        assertEquals("Cafe\u0301", text.substring(ranges[2].start, ranges[2].end))
    }

    @Test
    fun textSearchIsNonOverlappingTrimsQueryAndHandlesCjkWithEmoji() {
        assertEquals(emptyList<TextMatchRange>(), TextSearch.ranges("hello", "   "))
        assertEquals(
            listOf(TextMatchRange(0, 2), TextMatchRange(2, 4)),
            TextSearch.ranges("aaaaa", "  aa  "),
        )
        val mixed = "🔍 查找对话，再次查找"
        val hits = TextSearch.ranges(mixed, "查找")
        assertEquals(2, hits.size)
        assertEquals("查找", mixed.substring(hits[0].start, hits[0].end))
        assertEquals("查找", mixed.substring(hits[1].start, hits[1].end))
    }

    @Test
    fun textSearchExcludingSkipsSyntheticFileIconsAndSplitsHighlightSegments() {
        val displayed = "See \uD83D\uDCC4 notes.md"
        // `\uD83D\uDCC4 ` occupies UTF-16 indices [4, 7).
        val excluded = listOf(TextMatchRange(4, 7))
        assertTrue(TextSearch.rangesExcluding(displayed, "\uD83D\uDCC4", excluded).isEmpty())

        val matches = TextSearch.rangesExcluding(displayed, "See notes.md", excluded)
        assertEquals(1, matches.size)
        assertEquals(
            listOf(TextMatchRange(0, 4), TextMatchRange(7, 15)),
            matches[0],
        )
        assertEquals("See ", displayed.substring(matches[0][0].start, matches[0][0].end))
        assertEquals("notes.md", displayed.substring(matches[0][1].start, matches[0][1].end))
    }

    @Test
    fun markdownPlainTextStripsSyntaxUrlsAndMermaidWhileKeepingCodeAndTables() {
        val linkBlock = ChatMarkdownStore.parseBlock("See **[Click here](https://example.com/hidden-needle)** and `inlineNeedle`.")
        val linkPlain = MarkdownPlainText.plainText(linkBlock)
        assertTrue(linkPlain.contains("Click here"))
        assertTrue(linkPlain.contains("inlineNeedle"))
        assertTrue(!linkPlain.contains("hidden-needle"))
        assertTrue(!linkPlain.contains("**"))

        val codeBlock = ChatMarkdownStore.parseBlock("```kotlin\nval needle = 42\n```")
        val codeLeaves = MarkdownPlainText.leaves(codeBlock)
        assertEquals(1, codeLeaves.size)
        assertEquals(MarkdownPlainText.CODE_LEAF_KEY, codeLeaves[0].leafKey)
        assertEquals("val needle = 42", codeLeaves[0].text)
        assertTrue(TextSearch.ranges(codeLeaves[0].text, "kotlin").isEmpty())

        val mermaidBlock = ChatMarkdownStore.parseBlock("```mermaid\ngraph TD\nA[needle] --> B\n```")
        assertTrue(MarkdownPlainText.leaves(mermaidBlock).isEmpty())

        val tableBlock = ChatMarkdownStore.parseBlock(
            """
            | Name | Notes |
            | --- | --- |
            | Alpha | needle one |
            | Beta | needle two |
            """.trimIndent(),
        )
        val tableLeaves = MarkdownPlainText.leaves(tableBlock)
        assertEquals(6, tableLeaves.size)
        assertEquals(2, tableLeaves.sumOf { TextSearch.ranges(it.text, "needle").size })
        assertEquals(6, tableLeaves.map { it.leafKey }.toSet().size)
    }

    @Test
    fun buildIndexRespectsFoldedWorkClosedThoughtsAndMultiBlockRunScrollKeys() {
        val thought = TurnItem.Thought("th1", "early needle in thought")
        val tool = TurnItem.Tool("tl1", "read", "Read", "completed", path = "needle.kt")
        val earlyText = TurnItem.Text("tx1", "folded needle text")
        val laterTool = TurnItem.Tool("tl2", "execute", "Run", "completed", path = "needle.sh")
        val answerText = TurnItem.Text("tx2", "first para needle\n\nsecond para needle")
        val plan = TurnItem.ProposedPlan("pl1", "plan needle step", streaming = false)

        val assistant = ChatEntry.Assistant(
            id = "a1",
            layout = TurnLayout.build("a1", listOf(thought, tool, earlyText, laterTool, answerText, plan), finished = true),
            prose = mapOf(
                "th1" to mdBlocks("early needle in thought"),
                "tx1" to mdBlocks("folded needle text"),
                "tx2" to mdBlocks("first para needle", "second para needle"),
                "pl1" to mdBlocks("plan needle step"),
            ),
            who = who,
            working = false,
        )
        val user = ChatEntry.User(id = "u1", text = "user needle", who = who)
        val entries = listOf(user, assistant)

        // Default state: worked fold and activity group are closed. Only user, visible answer, and plan match.
        val closedIndex = ChatFind.buildIndex(entries, open = emptyMap(), query = "needle", quotableEnabled = true)
        assertEquals(4, closedIndex.matches.size)
        assertEquals(
            ChatFindMatch(
                blockKey = "u1",
                scrollRowKey = "u1",
                ordinalInBlock = 0,
                expandUserEntryId = "u1",
            ),
            closedIndex.matches[0],
        )
        // Finished multi-block quotable answer shares `markdown-run` scrollRowKey `#0` while keeping distinct blockKeys.
        assertEquals("a1:content:tx2#0", closedIndex.matches[1].blockKey)
        assertEquals("a1:content:tx2#0", closedIndex.matches[1].scrollRowKey)
        assertEquals("a1:content:tx2#1", closedIndex.matches[2].blockKey)
        assertEquals("a1:content:tx2#0", closedIndex.matches[2].scrollRowKey)
        // Plan match carries expandPlanKey so clamped plans auto-expand on jump.
        assertEquals("a1:content:pl1#0", closedIndex.matches[3].blockKey)
        assertEquals("a1:content:pl1", closedIndex.matches[3].scrollRowKey)
        assertEquals("a1:content:pl1", closedIndex.matches[3].expandPlanKey)

        // Opening the worked fold reveals folded prose (`tx1`) but keeps the activity group closed.
        val workedOpen = ChatFind.buildIndex(
            entries,
            open = mapOf("a1#worked" to true),
            query = "needle",
            quotableEnabled = true,
        )
        assertEquals(5, workedOpen.matches.size)
        assertEquals("a1:content:tx1#0", workedOpen.matches[1].blockKey)

        // Opening both the worked fold and its activity group reveals the thought (`th1`), still skipping tool rows.
        val activityKey = assistant.layout.folding.filterIsInstance<TurnLayout.Activity>().first().key
        val allOpen = ChatFind.buildIndex(
            entries,
            open = mapOf("a1#worked" to true, activityKey to true),
            query = "needle",
            quotableEnabled = true,
        )
        assertEquals(6, allOpen.matches.size)
        assertEquals("$activityKey:th1#0", allOpen.matches[1].blockKey)
    }

    @Test
    fun buildIndexIncludesCarriedSwitchModePlanAndQuotedUserSegments() {
        val switchTool = TurnItem.Tool(
            id = "sw1",
            kind = "switch_mode",
            title = "Exit plan mode",
            status = "completed",
            plan = "carried needle plan",
        )
        val assistant = ChatEntry.Assistant(
            id = "a2",
            layout = TurnLayout.build("a2", listOf(switchTool), finished = true),
            prose = mapOf("sw1" to mdBlocks("carried needle plan")),
            who = who,
            working = false,
        )
        val wireQuote = "<message-quote>\n> quoted needle\n</message-quote>"
        val userText = "intro needle\n\n$wireQuote\n\ncomment needle"
        val quoteStart = userText.indexOf(wireQuote)
        val user = ChatEntry.User(
            id = "u2",
            text = userText,
            who = who,
            quotes = listOf(
                MessageQuoteBlock(
                    start = quoteStart,
                    end = quoteStart + wireQuote.length,
                    snapshot = "quoted needle",
                ),
            ),
        )

        val index = ChatFind.buildIndex(listOf(user, assistant), open = emptyMap(), query = "needle")
        assertEquals(4, index.matches.size)
        assertEquals(listOf(0, 1, 2), index.matches.take(3).map { it.ordinalInBlock })
        assertEquals(mapOf(0L to 0, 1L to 1, 2L to 2), index.leafOrdinalOffsets["u2"])
        assertEquals("a2:content:sw1", index.matches[3].expandPlanKey)
        assertEquals("a2:content:sw1", index.matches[3].scrollRowKey)
    }

    @Test
    fun selectionReconcilesToLatestOrPreservesExistingAndWrapsOnMove() {
        val m0 = ChatFindMatch("r0", "r0", 0)
        val m1 = ChatFindMatch("r1", "r1", 0)
        val m2 = ChatFindMatch("r2", "r2", 0)
        val list = listOf(m0, m1, m2)

        // Fresh query defaults to newest (last) match, matching iOS `findMatches.last`.
        assertEquals(m2, ChatFind.reconcileSelection(list, null))
        // Existing selection survives transcript updates while still present.
        assertEquals(m1, ChatFind.reconcileSelection(list, m1))
        // Removed selection falls back to latest.
        assertEquals(m2, ChatFind.reconcileSelection(list, ChatFindMatch("gone", "gone", 0)))
        assertNull(ChatFind.reconcileSelection(emptyList(), m1))

        // Previous (-1) walks upward toward older matches and wraps to newest.
        assertEquals(m1, ChatFind.moveSelection(list, m2, -1))
        assertEquals(m0, ChatFind.moveSelection(list, m1, -1))
        assertEquals(m2, ChatFind.moveSelection(list, m0, -1))

        // Next (+1) walks downward toward newer matches and wraps to oldest.
        assertEquals(m0, ChatFind.moveSelection(list, m2, 1))
        assertEquals(m1, ChatFind.moveSelection(list, m0, 1))
    }
}
