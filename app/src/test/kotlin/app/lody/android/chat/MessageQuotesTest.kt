package app.lody.android.chat

import app.lody.android.runtime.MessageQuoteCard
import app.lody.android.runtime.TurnItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageQuotesTest {
    @Test fun commentsAttachToTheirQuoteWhileSeparateBlocksStayApart() {
        val (text, blocks) = MessageQuotes.compose("Intro", listOf(
            MessageQuoteCard("a", "first passage", "first comment"),
            MessageQuoteCard("b", "second passage", ""),
            MessageQuoteCard("c", "third passage", "last comment"),
        ))
        assertEquals(
            listOf(
                MessageQuotes.Segment.Plain("Intro", emptyList(), comment = false),
                MessageQuotes.Segment.Quote("first passage"),
                MessageQuotes.Segment.Plain("first comment", emptyList(), comment = true),
                MessageQuotes.Segment.Quote("second passage"),
                MessageQuotes.Segment.Quote("third passage"),
                MessageQuotes.Segment.Plain("last comment", emptyList(), comment = true),
            ),
            MessageQuotes.segments(text, emptyList(), blocks),
        )
    }

    @Test fun previewKeepsAWrappedParagraphWhole() {
        // iOS truncates by source lines, not visual lines: one paragraph may wrap freely.
        val passage = (1..10).joinToString(" ") { "word" }
        assertEquals(passage, MessageQuotes.preview(passage))
    }

    @Test fun previewKeepsThreeSourceLines() {
        val passage = (1..5).joinToString("\n") { "line $it" }
        assertEquals("line 1\nline 2\nline 3…", MessageQuotes.preview(passage))
    }

    @Test fun previewCapsAt240Characters() {
        val passage = "a".repeat(300)
        assertEquals("a".repeat(240) + "…", MessageQuotes.preview(passage))
    }

    @Test fun previewCountsSwiftCharactersSoEmojiStayWhole() {
        // iOS `String.prefix(240)` counts grapheme clusters, not UTF-16 units; an emoji pair
        // must never be cut in half.
        val passage = "😀".repeat(300)
        assertEquals("😀".repeat(240) + "…", MessageQuotes.preview(passage))
    }

    @Test fun previewKeepsCombiningMarksWithTheirBaseCharacter() {
        val passage = "é".repeat(300)
        assertEquals("é".repeat(240) + "…", MessageQuotes.preview(passage))
    }

    @Test fun previewKeepsALineBreakBeforeTheEllipsis() {
        // iOS trims only `.whitespaces`, so a cut landing on a newline keeps it and puts "…" on
        // the next line; Kotlin's `trimEnd()` would glue the ellipsis to the line above.
        val passage = "a".repeat(239) + "\n" + "tail"
        assertEquals("a".repeat(239) + "\n…", MessageQuotes.preview(passage))
    }

    @Test fun previewTrimsUnicodeWhitespaceBeforeTheEllipsis() {
        // Swift `.whitespaces` is tab plus Unicode space separators (U+00A0, U+2000…), not only ASCII.
        val passage = "a".repeat(239) + "\u00A0" + "tail"
        assertEquals("a".repeat(239) + "…", MessageQuotes.preview(passage))
    }

    @Test fun quoteTextWidthNeverGoesNegative() {
        // A window narrower than the bar must still measure with a valid constraint.
        assertEquals(0, MessageQuotes.quoteTextWidth(textWidth = 10, barWidth = 20))
        assertEquals(80, MessageQuotes.quoteTextWidth(textWidth = 100, barWidth = 20))
    }

    @Test fun collapsedLineCapsShareOneSixLineBudget() {
        // iOS clips the whole user label to six lines, so a quote and its comment spend the same budget.
        assertEquals(listOf(4, 2, null), MessageQuotes.collapsedLineCaps(listOf(4, 4, 4)))
        assertEquals(listOf(6, null), MessageQuotes.collapsedLineCaps(listOf(8, 2)))
    }

    @Test fun collapsedLineCapsKeepContentThatFits() {
        assertEquals(listOf(2, 3), MessageQuotes.collapsedLineCaps(listOf(2, 3)))
    }

    @Test fun segmentsPreservesMentionsTouchingEdgeWhitespace() {
        val quoteStart = " @file ".length
        val text = " @file Quoted passage"
        val refs = listOf(app.lody.android.runtime.MessageReference(0, 7))
        val quotes = listOf(app.lody.android.runtime.MessageQuoteBlock(quoteStart, text.length, "Quoted passage"))
        assertEquals(
            listOf(
                MessageQuotes.Segment.Plain(" @file ", listOf(app.lody.android.runtime.MessageReference(0, 7)), comment = false),
                MessageQuotes.Segment.Quote("Quoted passage"),
            ),
            MessageQuotes.segments(text, refs, quotes),
        )
    }

    @Test fun findSourceMatchesAssistantFoldedWorkMultiBlockAndSkipsEarlierUserQuotes() {
        val who = TurnIdentity("User")
        val finalMarkdown = "First **paragraph** of answer.\n\nFinal visible answer with [a guide](https://example.com)."
        val foldedItems = listOf(
            TurnItem.Text("t-early", "Early **progress** note before tool calls."),
            TurnItem.Tool("tool-1", "read", "Read file", "completed"),
            TurnItem.Text("t-final", finalMarkdown),
        )
        val assistant = ChatEntry.Assistant(
            id = "a-1",
            layout = TurnLayout.build("a-1", foldedItems, finished = true),
            prose = mapOf(
                "t-early" to MarkdownBlocks(MarkdownBlockSplitter.split("Early **progress** note before tool calls."), streaming = false),
                "t-final" to MarkdownBlocks(MarkdownBlockSplitter.split(finalMarkdown), streaming = false),
            ),
            who = who,
        )
        val (userText, quoteBlocks) = MessageQuotes.compose(
            "Re-asking about the guide",
            listOf(MessageQuoteCard("q-1", "Final visible answer with a guide", "Check this")),
        )
        val user1 = ChatEntry.User("u-1", userText, who, quotes = quoteBlocks)
        val user2 = ChatEntry.User("u-2", "Second follow-up", who)
        val entries = listOf<ChatEntry>(assistant, user1, user2)

        // Plain-text quote matches formatted Markdown in block #1 of a-1 (pointing scrollRowKey to
        // markdown-run #0) and skips u-1's earlier quote block.
        assertEquals(
            MessageQuotes.SourceTarget(
                rowKey = "a-1:content:t-final#1",
                expandWorkedKey = null,
                scrollRowKey = "a-1:content:t-final#0",
            ),
            MessageQuotes.findSource(entries, beforeEntryId = "u-2", snapshot = "Final visible answer with a guide"),
        )

        // Cross-paragraph quote highlights the whole markdown run and scrolls to its #0 row.
        assertEquals(
            MessageQuotes.SourceTarget(
                rowKey = "a-1:content:t-final",
                expandWorkedKey = null,
                scrollRowKey = "a-1:content:t-final#0",
            ),
            MessageQuotes.findSource(
                entries,
                beforeEntryId = "u-2",
                snapshot = "First paragraph of answer.\n\nFinal visible answer with a guide",
            ),
        )

        // Passage folded inside "Worked for …" reports its disclosure key so the UI expands it first.
        assertEquals(
            MessageQuotes.SourceTarget("a-1:content:t-early#0", expandWorkedKey = "a-1#worked"),
            MessageQuotes.findSource(entries, beforeEntryId = "u-2", snapshot = "Early progress note before tool calls."),
        )

        // User prose outside quote blocks still resolves to u-1.
        assertEquals(
            MessageQuotes.SourceTarget("u-1", expandWorkedKey = null),
            MessageQuotes.findSource(entries, beforeEntryId = "u-2", snapshot = "Re-asking about the guide"),
        )

        assertNull(MessageQuotes.findSource(entries, beforeEntryId = "u-2", snapshot = "Missing passage"))
    }
}
