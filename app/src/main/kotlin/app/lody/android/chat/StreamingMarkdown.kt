package app.lody.android.chat

import androidx.compose.runtime.Immutable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.parser.MarkdownParser

/** One message's text as it arrives; `streaming` is false once the reply completes. */
data class MessageText(val text: String, val streaming: Boolean)

/**
 * A message split into top-level Markdown blocks. Blocks are rendered as separate list
 * items, so while a reply streams only the growing tail block re-renders (iOS
 * `ChatMarkdownStore` reuses unchanged blocks the same way).
 */
@Immutable
data class MarkdownBlocks(
    val blocks: List<String>,
    val streaming: Boolean,
    val repairMicros: Long = 0,
    val splitMicros: Long = 0,
)

object MarkdownBlockSplitter {
    private val flavour = TranscriptGfmFlavour
    private val separators = setOf(MarkdownTokenTypes.EOL, MarkdownTokenTypes.WHITE_SPACE)

    /**
     * Top-level blocks in source order. Link reference definitions stay their own block,
     * so references across blocks do not resolve; agent replies rarely use them.
     */
    fun split(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val tree = MarkdownParser(flavour).buildMarkdownTreeFromString(text)
        return tree.children
            .filter { it.type !in separators }
            .map { text.substring(it.startOffset, it.endOffset) }
            .filter { it.isNotBlank() }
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
): MarkdownBlocks {
    val repairStart = System.nanoTime()
    val source = if (streaming) repair.repair(text) else text
    val splitStart = System.nanoTime()
    val blocks = MarkdownBlockSplitter.split(source)
    ChatMarkdownStore.prewarm(blocks, prewarmCodeDark = prewarmCodeDark)
    val end = System.nanoTime()
    return MarkdownBlocks(
        blocks = blocks,
        streaming = streaming,
        repairMicros = (splitStart - repairStart) / 1_000,
        splitMicros = (end - splitStart) / 1_000,
    )
}

/**
 * The streaming pipeline: coalesce chunks to at most one render per [frame] (the latest
 * text always renders, including the final one), repair only while streaming, then split
 * into blocks and warm [ChatMarkdownStore] off the main thread.
 */
fun Flow<MessageText>.renderMarkdown(
    repair: MarkdownRepair,
    frame: Duration = 33.milliseconds,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    prewarmCodeDark: Boolean? = null,
): Flow<MarkdownBlocks> = conflate()
    .transform { value ->
        emit(value)
        if (value.streaming) delay(frame)
    }
    .map { message ->
        prepareMarkdown(
            text = message.text,
            streaming = message.streaming,
            repair = repair,
            prewarmCodeDark = prewarmCodeDark,
        )
    }
    .flowOn(dispatcher)
