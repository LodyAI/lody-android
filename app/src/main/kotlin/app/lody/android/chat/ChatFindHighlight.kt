package app.lody.android.chat

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.lody.android.designsystem.LodyTheme
import kotlin.math.roundToInt

/** Compose inline-content annotation tag used by `appendInlineContent` (e.g. file-link glyphs). */
private const val INLINE_CONTENT_ANNOTATION_TAG = "androidx.compose.foundation.text.inlineContent"

/**
 * Owns in-conversation Find state for one [ChatScreen] scope without forcing top-level
 * recomposition during streaming ticks.
 */
@Stable
class ChatFindController(initialQuery: String = "") {
    private val normalizedInitial = initialQuery.trim()

    var open by mutableStateOf(normalizedInitial.isNotEmpty())
        private set
    var query by mutableStateOf(normalizedInitial)
        private set
    var focusSerial by mutableIntStateOf(if (normalizedInitial.isNotEmpty()) 1 else 0)
        private set
    var focusKeyboard by mutableStateOf(false)
        private set
    internal var index by mutableStateOf(ChatFindIndex.Empty)
        private set
    internal var selection by mutableStateOf<ChatFindMatch?>(null)
        private set
    var jumpSerial by mutableIntStateOf(0)
        private set
    var needsInitialJump by mutableStateOf(normalizedInitial.isNotEmpty())
        private set
    var partial by mutableStateOf(false)

    val trimmedQuery: String get() = query.trim()
    val totalMatches: Int get() = index.matches.size
    val currentDisplayIndex: Int
        get() = selection?.let { index.matches.indexOf(it) }?.takeIf { it >= 0 }?.plus(1) ?: 0

    fun openFind(initialQuery: String = "", keyboard: Boolean = true) {
        open = true
        query = initialQuery
        focusKeyboard = keyboard
        focusSerial++
        selection = null
        needsInitialJump = true
    }

    fun updateQuery(next: String) {
        if (query == next) return
        query = next
        selection = null
        needsInitialJump = true
    }

    fun close() {
        if (!open) return
        open = false
        query = ""
        focusKeyboard = false
        index = ChatFindIndex.Empty
        selection = null
        needsInitialJump = false
    }

    internal fun applyIndex(nextIndex: ChatFindIndex, hasEntries: Boolean) {
        index = nextIndex
        val nextSelection = ChatFind.reconcileSelection(nextIndex.matches, selection)
        selection = nextSelection
        if (needsInitialJump && hasEntries) {
            needsInitialJump = false
            if (nextSelection != null) jumpSerial++
        }
    }

    fun move(direction: Int) {
        val next = ChatFind.moveSelection(index.matches, selection, direction) ?: return
        selection = next
        needsInitialJump = false
        jumpSerial++
    }
}

/**
 * Snapshot passed down through [LocalTranscriptFindState] only while Find is open and has a
 * non-blank query; null during ordinary reading so transcript rows pay zero Find cost.
 */
@Stable
internal data class TranscriptFindState(
    val index: ChatFindIndex,
    val activeMatch: ChatFindMatch?,
    val jumpSerial: Int,
) {
    fun blockContext(blockKey: String): BlockFindContext? {
        if (blockKey !in index.matchedBlocks) return null
        val activeOrdinal = activeMatch?.takeIf { it.blockKey == blockKey }?.ordinalInBlock
        return BlockFindContext(
            blockKey = blockKey,
            query = index.query,
            leafOrdinalOffsets = index.leafOrdinalOffsets[blockKey].orEmpty(),
            activeOrdinalInBlock = activeOrdinal,
            activeMatch = activeMatch?.takeIf { it.blockKey == blockKey },
            jumpSerial = jumpSerial,
        )
    }
}

/** Per-block Find highlight context provided to leaf text renderers only when the block matches. */
@Stable
internal data class BlockFindContext(
    val blockKey: String,
    val query: String,
    val leafOrdinalOffsets: Map<Long, Int>,
    val activeOrdinalInBlock: Int?,
    val activeMatch: ChatFindMatch?,
    val jumpSerial: Int,
) {
    fun activeLocalIndex(leafKey: Long, matchCount: Int): Int? {
        val active = activeOrdinalInBlock ?: return null
        val offset = leafOrdinalOffsets[leafKey] ?: return null
        val local = active - offset
        return local.takeIf { it in 0 until matchCount }
    }
}

/** Holds the enclosing LazyColumn item's [LayoutCoordinates] for active-match offset reporting. */
@Stable
internal class FindRowAnchor {
    var coords: LayoutCoordinates? = null
}

/**
 * Reports the active Find match's vertical `(topInRowPx, heightPx)` inside its enclosing
 * LazyColumn row so `ChatTranscript` centers the exact matching line on screen.
 */
@Stable
internal class FindActiveMatchBounds {
    private var match: ChatFindMatch? = null
    private var topPx: Int = 0
    private var heightPx: Int = 0

    fun record(target: ChatFindMatch, topInRowPx: Int, heightPx: Int) {
        match = target
        topPx = topInRowPx
        this.heightPx = heightPx
    }

    fun read(target: ChatFindMatch): Pair<Int, Int>? =
        if (match == target && heightPx > 0) topPx to heightPx else null

    fun clear() {
        match = null
        topPx = 0
        heightPx = 0
    }
}

internal val LocalTranscriptFindState = compositionLocalOf<TranscriptFindState?> { null }
internal val LocalBlockFindContext = compositionLocalOf<BlockFindContext?> { null }
internal val LocalFindExpandUserTarget = compositionLocalOf<Pair<String, Int>?> { null }
internal val LocalFindExpandPlanKey = compositionLocalOf<String?> { null }
internal val LocalFindRowAnchor = staticCompositionLocalOf<FindRowAnchor?> { null }
internal val LocalFindActiveMatchBounds = staticCompositionLocalOf<FindActiveMatchBounds?> { null }

/**
 * Extracts synthetic inline-content icon ranges (and the single trailing spacer inserted by
 * `FileLinks`) from [text] so Find matches ignore file-icon placeholders and match prose 1-to-1.
 */
internal fun excludedInlineContentRanges(text: AnnotatedString): List<TextMatchRange> {
    val annotations = text.getStringAnnotations(INLINE_CONTENT_ANNOTATION_TAG, 0, text.length)
    if (annotations.isEmpty()) return emptyList()
    val raw = text.text
    return annotations.map { range ->
        val end = if (range.end < raw.length && raw[range.end] == ' ') range.end + 1 else range.end
        TextMatchRange(range.start, end)
    }
}

/**
 * Computes rendered match segment lists for [text] against [query], skipping synthetic inline
 * content placeholders.
 */
internal fun findRenderedMatches(text: AnnotatedString, query: String): List<List<TextMatchRange>> =
    TextSearch.rangesExcluding(text.text, query, excludedInlineContentRanges(text))

/**
 * Draws iOS-matched Find highlights (`systemBlue` 13% inactive fill, 28% active fill + 1 dp stroke,
 * 2 dp corner radius) directly over [layout] geometry without mutating text spans or caches.
 */
internal fun DrawScope.drawFindHighlights(
    layout: TextLayoutResult,
    matches: List<List<TextMatchRange>>,
    activeIndex: Int?,
    accentColor: Color,
) {
    if (matches.isEmpty()) return
    val textLen = layout.layoutInput.text.length
    if (textLen <= 0 || layout.lineCount <= 0) return
    val corner = CornerRadius(2.dp.toPx(), 2.dp.toPx())
    val inactiveFill = accentColor.copy(alpha = 0.13f)
    val activeFill = accentColor.copy(alpha = 0.28f)
    val activeStroke = Stroke(width = 1.dp.toPx())

    matches.forEachIndexed { matchIdx, segments ->
        val selected = matchIdx == activeIndex
        val fill = if (selected) activeFill else inactiveFill
        for (segment in segments) {
            val segStart = segment.start.coerceIn(0, textLen)
            val segEnd = segment.end.coerceIn(segStart, textLen)
            if (segEnd <= segStart) continue
            val firstLine = layout.getLineForOffset(segStart).coerceIn(0, layout.lineCount - 1)
            val lastLine = layout.getLineForOffset(segEnd - 1).coerceIn(firstLine, layout.lineCount - 1)
            for (line in firstLine..lastLine) {
                val lineStart = maxOf(segStart, layout.getLineStart(line))
                val lineEnd = minOf(segEnd, layout.getLineEnd(line, visibleEnd = true))
                if (lineEnd <= lineStart) continue
                val startBox = layout.getBoundingBox(lineStart)
                val endBox = layout.getBoundingBox(lineEnd - 1)
                val left = minOf(startBox.left, endBox.left)
                val right = maxOf(startBox.right, endBox.right)
                val top = layout.getLineTop(line)
                val bottom = layout.getLineBottom(line)
                if (right <= left || bottom <= top) continue
                val topLeft = Offset(left, top)
                val size = Size(right - left, bottom - top)
                drawRoundRect(color = fill, topLeft = topLeft, size = size, cornerRadius = corner)
                if (selected) {
                    drawRoundRect(
                        color = accentColor,
                        topLeft = topLeft,
                        size = size,
                        cornerRadius = corner,
                        style = activeStroke,
                    )
                }
            }
        }
    }
}

/**
 * Computes the active match's local bounding rectangle `(left, top, right, bottom)` in pixels
 * inside [layout], or null if [activeIndex] is out of bounds.
 */
internal fun activeMatchRectInLayout(
    layout: TextLayoutResult,
    matches: List<List<TextMatchRange>>,
    activeIndex: Int,
): ActiveMatchMetrics? {
    val segments = matches.getOrNull(activeIndex) ?: return null
    val firstSeg = segments.firstOrNull() ?: return null
    val textLen = layout.layoutInput.text.length
    if (textLen <= 0 || layout.lineCount <= 0) return null
    val start = firstSeg.start.coerceIn(0, textLen - 1)
    val end = (firstSeg.end - 1).coerceIn(start, textLen - 1)
    val firstLine = layout.getLineForOffset(start).coerceIn(0, layout.lineCount - 1)
    val lastLine = layout.getLineForOffset(end).coerceIn(firstLine, layout.lineCount - 1)
    val startBox = layout.getBoundingBox(start)
    val endBox = layout.getBoundingBox(end)
    return ActiveMatchMetrics(
        leftPx = minOf(startBox.left, endBox.left),
        rightPx = maxOf(startBox.right, endBox.right),
        topPx = layout.getLineTop(firstLine),
        bottomPx = layout.getLineBottom(lastLine),
    )
}

internal data class ActiveMatchMetrics(
    val leftPx: Float,
    val rightPx: Float,
    val topPx: Float,
    val bottomPx: Float,
)

/**
 * Resolves Find highlight state for one leaf text composable (`MarkdownBasicText`,
 * `LodyMarkdownCodeCard`, `ReferenceText`, `QuoteSnapshot`) and reports the active match's
 * row-relative vertical bounds + optional horizontal reveal scroll.
 */
@Composable
internal fun rememberLeafFindHighlight(
    text: AnnotatedString,
    leafKey: Long,
    layout: TextLayoutResult?,
    horizontalScroll: ScrollState? = null,
    horizontalOriginPx: () -> Float = { 0f },
): LeafFindHighlight {
    val ctx = LocalBlockFindContext.current
    if (ctx == null) return LeafFindHighlight.None
    val matches = remember(text, ctx.query) { findRenderedMatches(text, ctx.query) }
    if (matches.isEmpty()) return LeafFindHighlight.None
    val activeLocal = ctx.activeLocalIndex(leafKey, matches.size)
    val rowAnchor = LocalFindRowAnchor.current
    val bounds = LocalFindActiveMatchBounds.current
    val activeMatch = if (activeLocal != null) ctx.activeMatch else null
    var leafCoords by remember(activeMatch) { mutableStateOf<LayoutCoordinates?>(null) }
    val density = LocalDensity.current

    if (activeLocal != null && activeMatch != null && layout != null) {
        val metrics = remember(layout, matches, activeLocal) {
            activeMatchRectInLayout(layout, matches, activeLocal)
        }
        val rowCoords = rowAnchor?.coords
        val coords = leafCoords
        if (metrics != null && rowCoords != null && coords != null && rowCoords.isAttached && coords.isAttached && bounds != null) {
            val topInRow = rowCoords.localPositionOf(coords, Offset(0f, metrics.topPx)).y.roundToInt()
            val height = (metrics.bottomPx - metrics.topPx).roundToInt().coerceAtLeast(1)
            bounds.record(activeMatch, topInRow, height)
        }
        if (metrics != null && horizontalScroll != null) {
            val revealPadPx = with(density) { 24.dp.toPx() }
            LaunchedEffect(ctx.jumpSerial, activeMatch, metrics) {
                val targetLeft = (horizontalOriginPx() + metrics.leftPx - revealPadPx).roundToInt()
                    .coerceIn(0, horizontalScroll.maxValue)
                horizontalScroll.scrollTo(targetLeft)
            }
        }
    }

    val accentColor = LodyTheme.colors.accentDefault
    val trackModifier = if (activeLocal != null && bounds != null) {
        Modifier.onGloballyPositioned { leafCoords = it }
    } else {
        Modifier
    }
    return LeafFindHighlight(
        active = true,
        matches = matches,
        activeLocalIndex = activeLocal,
        accentColor = accentColor,
        trackModifier = trackModifier,
    )
}

@Stable
internal data class LeafFindHighlight(
    val active: Boolean,
    val matches: List<List<TextMatchRange>>,
    val activeLocalIndex: Int?,
    val accentColor: Color,
    val trackModifier: Modifier,
) {
    fun drawModifier(layout: TextLayoutResult?): Modifier {
        if (!active) return Modifier
        return trackModifier.drawBehind {
            layout?.let { drawFindHighlights(it, matches, activeLocalIndex, accentColor) }
        }
    }

    companion object {
        val None = LeafFindHighlight(
            active = false,
            matches = emptyList(),
            activeLocalIndex = null,
            accentColor = Color.Unspecified,
            trackModifier = Modifier,
        )
    }
}
