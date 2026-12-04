package app.lody.android.chat

import app.lody.android.runtime.MessageQuoteBlock
import app.lody.android.runtime.MessageReference
import app.lody.android.runtime.RuntimeEvent
import app.lody.android.runtime.RuntimeProtocol
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionQuoteParsingTest {

    /** The session envelope upstream sends: user text items already presented with their quotes. */
    private fun userMessage(vararg items: String) = RuntimeProtocol.event(
        JSONObject()
            .put("type", "session")
            .put("sessionId", "s1")
            .put(
                "session",
                JSONObject().put("v", 1).put("status", "live").put("entries", org.json.JSONArray().put(
                    JSONObject().put("id", "u1").put("role", "user")
                        .put("items", org.json.JSONArray().apply { items.forEach { put(JSONObject(it)) } }),
                )).toString(),
            ),
    ).let { (it as RuntimeEvent.SessionUpdated).snapshot.messages.single() }

    @Test
    fun upstreamQuoteSpanShowsAsAQuoteBlockRatherThanAReferenceChip() {
        // Upstream `presentMessageText` replaces the block with its snapshot and emits a
        // `message_quote` reference at the same range; the snapshot is `quote`.
        val message = userMessage(
            """
            {
              "type": "text",
              "text": "Quoted passage\n\ncomment",
              "references": [{
                "start": 0, "end": 14, "kind": "message_quote",
                "label": "[Quoted passage]", "quoteVersion": 1,
                "quote": "Quoted passage"
              }]
            }
            """.trimIndent(),
        )

        assertEquals(emptyList<MessageReference>(), message.references)
        assertEquals(listOf(MessageQuoteBlock(0, 14, "Quoted passage")), message.quotes)
    }

    @Test
    fun aQuoteSpanWithoutTheQuoteFieldStillReadsTheWireBlock() {
        // Older presented text keeps the snapshot as the wire block itself: the span carries
        // `kind` and `quoteVersion` but no `quote`, so the block's text is the only snapshot.
        val block = "<message-quote>\nQuoted message (context):\n> first\n> \n> third\n</message-quote>"
        val item = JSONObject()
            .put("type", "text")
            .put("text", "$block\n\ncomment")
            .put(
                "references",
                org.json.JSONArray().put(
                    JSONObject().put("start", 0).put("end", block.length)
                        .put("kind", "message_quote").put("label", "[first]").put("quoteVersion", 1),
                ),
            )
        val message = userMessage(item.toString())

        assertEquals(emptyList<MessageReference>(), message.references)
        assertEquals(listOf(MessageQuoteBlock(0, block.length, "first\n\nthird")), message.quotes)
    }

    @Test
    fun aQuoteSpanCarryingThePresentedSnapshotStillReadsAsAQuote() {
        // Presented text replaces the block with the snapshot; a projection that drops `quote`
        // still marks the snapshot's range, which is all the reader needs.
        val message = userMessage(
            """
            {
              "type": "text",
              "text": "Quoted passage\n\ncomment",
              "references": [{
                "start": 0, "end": 14, "kind": "message_quote",
                "label": "[Quoted passage]", "quoteVersion": 1
              }]
            }
            """.trimIndent(),
        )

        assertEquals(emptyList<MessageReference>(), message.references)
        assertEquals(listOf(MessageQuoteBlock(0, 14, "Quoted passage")), message.quotes)
    }

    @Test
    fun aQuoteSpanWithoutQuoteVersionStaysAReference() {
        val block = "<message-quote>\nQuoted message (context):\n> first\n</message-quote>"
        val item = JSONObject()
            .put("type", "text")
            .put("text", block)
            .put(
                "references",
                org.json.JSONArray().put(
                    JSONObject().put("start", 0).put("end", block.length).put("kind", "message_quote"),
                ),
            )
        val message = userMessage(item.toString())

        assertEquals(listOf(MessageReference(0, block.length)), message.references)
        assertEquals(emptyList<MessageQuoteBlock>(), message.quotes)
    }

    @Test
    fun textAfterAProposedPlanKeepsItsReferenceOffsets() {
        val message = userMessage(
            """{"type":"proposed_plan","markdown":"plan text","status":"pending"}""",
            """{"type":"text","text":"see @foo","references":[{"start":4,"end":8,"kind":"mention"}]}""",
        )

        // The joined text is "plan text\n\nsee @foo": the text item starts at 11, so 4..8 is 15..19.
        assertEquals(listOf(MessageReference(15, 19)), message.references)
    }

    @Test
    fun quoteBlocksFromTheRuntimeAdaptationAndOtherReferencesKeepTheirOffsets() {
        val message = userMessage(
            """
            {
              "type": "text",
              "text": "first item",
              "references": [{"start": 0, "end": 5, "kind": "mention"}],
              "quotes": [{"start": 6, "end": 10, "snapshot": "item"}]
            }
            """.trimIndent(),
            """
            {
              "type": "text",
              "text": "second item",
              "references": [{"start": 0, "end": 6, "kind": "mention"}]
            }
            """.trimIndent(),
        )

        // The joined text is "first item\n\nsecond item": the second item starts at offset 12.
        assertEquals(listOf(MessageReference(0, 5), MessageReference(12, 18)), message.references)
        assertEquals(listOf(MessageQuoteBlock(6, 10, "item")), message.quotes)
    }
}
