package app.lody.android.chat

import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamingMarkdownTest {
    @Before
    fun clearCaches() {
        ChatMarkdownStore.clearForTests()
    }
    private val reply = """
        |## Title
        |
        |Some **bold** text.
        |
        |```kotlin
        |val a = 1
        |
        |val b = 2
        |```
        |
        || a | b |
        || - | - |
        || 1 | 2 |
        |
        |- one
        |- two
        |""".trimMargin()

    @Test
    fun splitsTopLevelBlocksAndKeepsFencesWhole() {
        val blocks = MarkdownBlockSplitter.split(reply)
        assertEquals(5, blocks.size)
        assertEquals("## Title", blocks[0])
        assertTrue(blocks[2].startsWith("```kotlin") && blocks[2].contains("val b = 2"))
        assertTrue(blocks[3].startsWith("| a | b |"))
        assertEquals("- one\n- two", blocks[4])
    }

    @Test
    fun earlierBlocksStayStableWhileTheTailGrows() {
        val full = MarkdownBlockSplitter.split(reply)
        val partial = MarkdownBlockSplitter.split(reply.substring(0, reply.indexOf("- two")))
        assertEquals(full.take(4), partial.take(4))
    }

    @Test
    fun repairsOnlyWhileStreamingAndAlwaysRendersTheFinalText() = runTest {
        val repaired = mutableListOf<String>()
        val repair = MarkdownRepair { text -> repaired += text; "$text**" }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val chunks = listOf("**a", "**ab", "**abc")
        val results = flow {
            chunks.forEach { emit(MessageText(it, streaming = true)) }
            emit(MessageText("**abc**", streaming = false))
        }.renderMarkdown(repair, dispatcher = dispatcher).toList()

        val last = results.last()
        assertFalse(last.streaming)
        assertEquals(listOf("**abc**"), last.blocks)
        // Final, complete text is never repaired; streaming text is.
        assertTrue(repaired.isNotEmpty() && repaired.none { it == "**abc**" })
        assertTrue(results.dropLast(1).all { it.streaming })
    }

    @Test
    fun coalescesBurstsToFewerRenders() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = flow {
            repeat(100) { i -> emit(MessageText("x".repeat(i + 1), streaming = true)) }
            emit(MessageText("x".repeat(100), streaming = false))
        }
        val results = source.renderMarkdown(MarkdownRepair.None, dispatcher = dispatcher).toList()
        assertTrue("expected coalescing, got ${results.size} renders", results.size < 10)
        assertEquals("x".repeat(100), results.last().blocks.single())
    }

    @Test
    fun incrementalSessionMatchesFullDocumentRepairAndNeverEvictsFrozenBlocks() = runBlocking {
        val bundle = File(checkNotNull(System.getProperty("markdown.repair")) { "markdown.repair not set" })
        val document = """
            |## Root cause
            |
            |Refreshing fails when **token expiry** hits `AuthSession.refresh()` with `401` and `snake_case_name` stays *Syncing…*.
            |
            |```kotlin
            |suspend fun refresh(user_id: String): Int {
            |    val x = 2 * 3
            |    return x
            |}
            |```
            |
            || File | Change |
            || --- | --- |
            || `AuthSession.kt` | Handle `401` |
            |
            |- [x] Unit test for `401`
            |- [ ] Device check with [design](https://example.com/design)
            |
            |Final paragraph after all blocks.
        """.trimMargin()

        QuickJsMarkdownRepair { bundle.readText() }.use { repair ->
            val session = StreamingMarkdownSession()
            val repairedInputs = mutableListOf<String>()
            val countingRepair = MarkdownRepair { input ->
                repairedInputs += input
                repair.repair(input)
            }

            var pos = 0
            while (pos < document.length) {
                pos = minOf(document.length, pos + 19)
                val prefix = document.substring(0, pos)
                val incremental = session.update(prefix, streaming = true, repair = countingRepair)
                val full = prepareMarkdown(prefix, streaming = true, repair = repair)
                assertEquals("Mismatch at prefix length $pos", full.blocks, incremental.blocks)
                assertEquals(incremental.blocks.size, incremental.parsedBlocks.size)
                assertTrue(incremental.parsedBlocks.last().isStreamingTail)
            }

            // Once earlier blocks freeze, QuickJS repair only sees the bounded tail, never the whole prefix.
            assertTrue(
                "Expected tail repair input (${repairedInputs.last().length}) to stay much shorter than full doc (${document.length})",
                repairedInputs.last().length < document.length / 3,
            )

            // Ephemeral streaming tail prefixes must not pollute ChatMarkdownStore, while frozen blocks stay cached.
            assertNotNull(ChatMarkdownStore.get("## Root cause"))
            assertNull(ChatMarkdownStore.get("Final paragraph afte"))

            val finalBlocks = session.update(document, streaming = false, repair = countingRepair)
            val expectedFinal = prepareMarkdown(document, streaming = false, repair = repair)
            assertEquals(expectedFinal.blocks, finalBlocks.blocks)
            assertFalse(finalBlocks.streaming)
            assertSame(ChatMarkdownStore.get("## Root cause"), finalBlocks.parsedBlocks.first())
            assertFalse(finalBlocks.parsedBlocks.last().isStreamingTail)
        }
    }

    @Test
    fun incrementalSessionResetsCleanlyOnNonPrefixCorrection() = runBlocking {
        val session = StreamingMarkdownSession()
        val first = "## Draft\n\nFirst paragraph.\n\nSecond paragraph."
        val s1 = session.update(first, streaming = true, repair = MarkdownRepair.None)
        assertEquals(3, s1.blocks.size)

        val corrected = "## Revised\n\nReplaced body."
        val s2 = session.update(corrected, streaming = true, repair = MarkdownRepair.None)
        assertEquals(listOf("## Revised", "Replaced body."), s2.blocks)
    }
}
