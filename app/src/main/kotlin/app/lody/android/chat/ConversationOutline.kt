package app.lody.android.chat

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.lody.android.runtime.TurnItem
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/** Pure model, memoized round builder, active-round resolver, and scrub geometry for the outline rail. */

internal const val OUTLINE_MIN_USER_ROUNDS = 4
internal const val OUTLINE_TITLE_MAX_LENGTH = 72
internal const val OUTLINE_PREVIEW_MAX_LENGTH = 240
internal const val OUTLINE_SUMMARY_SOURCE_WINDOW = 960
internal const val OUTLINE_WEIGHT_LIGHT = 700
internal const val OUTLINE_WEIGHT_MEDIUM = 1_500
internal const val OUTLINE_WEIGHT_HEAVY = 3_000
internal const val OUTLINE_PROSE_LIMIT = 5_280
internal const val OUTLINE_ANCHOR_TOLERANCE_PX = 24

data class ConversationOutlineEntry(
    /** Stable round identifier: the entry ID where the round begins. */
    val key: String,
    /** Entry ID to locate in `KeyOrder` when jumping to the start of this round. */
    val entryId: String,
    /** 1-based ordinal in chronological order. */
    val roundNumber: Int,
    /** User's opening words (Markdown stripped, whitespace collapsed); empty if unavailable. */
    val title: String,
    /** Agent's opening prose summary; empty while the round has produced no prose. */
    val preview: String,
    /** True when a leading round began with an assistant turn before any user message. */
    val startsWithAgent: Boolean,
    /** Visual density bucket `0..3` derived from prose length (excluding tool payloads). */
    val weight: Int,
)

/** Pairs a chronological outline entry with its reversed LazyColumn row index. */
internal data class ConversationOutlineAnchor(
    val outlineIndex: Int,
    val rowIndex: Int,
)

/** Minimal layout metrics for one visible row in the bottom-anchored (`reverseLayout = true`) list. */
internal data class OutlineVisibleRow(
    val index: Int,
    val offsetPx: Int,
    val sizePx: Int,
)

/**
 * Visibility state machine for the transient right-edge rail, matching `ProjectIndexVisibility`:
 * losing availability immediately discards any pending linger without resurrecting on return.
 */
internal data class ConversationOutlineVisibility(
    val shown: Boolean = false,
    val scrolling: Boolean = false,
    val touching: Boolean = false,
    val persistent: Boolean = false,
) {
    val lingering: Boolean get() = shown && !scrolling && !touching && !persistent

    fun update(
        available: Boolean,
        scrolling: Boolean = this.scrolling,
        touching: Boolean = this.touching,
        persistent: Boolean = this.persistent,
    ): ConversationOutlineVisibility =
        if (!available) ConversationOutlineVisibility()
        else ConversationOutlineVisibility(
            shown = persistent || shown || scrolling || touching,
            scrolling = scrolling,
            touching = touching,
            persistent = persistent,
        )

    fun hide(): ConversationOutlineVisibility = if (lingering) copy(shown = false) else this
}

internal object ConversationOutline {
    fun countUserDrivenRounds(entries: List<ConversationOutlineEntry>): Int =
        entries.count { !it.startsWithAgent }

    fun weightForLength(length: Int): Int = when {
        length >= OUTLINE_WEIGHT_HEAVY -> 3
        length >= OUTLINE_WEIGHT_MEDIUM -> 2
        length >= OUTLINE_WEIGHT_LIGHT -> 1
        else -> 0
    }

    /** Truncates by Unicode code point so surrogate pairs (e.g. emoji) are never split. */
    fun truncateCodePoints(value: String, maxCodePoints: Int): String {
        if (maxCodePoints <= 0) return ""
        if (value.length <= maxCodePoints) return value
        val total = value.codePointCount(0, value.length)
        if (total <= maxCodePoints) return value
        val cut = value.offsetByCodePoints(0, maxCodePoints)
        return value.substring(0, cut).trimEnd() + "…"
    }

    internal fun collapseWhitespace(value: String): String {
        val sb = StringBuilder(value.length)
        var inSpace = false
        for (i in 0 until value.length) {
            val ch = value[i]
            if (ch.isWhitespace()) {
                if (sb.isNotEmpty() && !inSpace) {
                    sb.append(' ')
                    inSpace = true
                }
            } else {
                sb.append(ch)
                inSpace = false
            }
        }
        val end = sb.length
        return if (end > 0 && sb[end - 1] == ' ') sb.substring(0, end - 1) else sb.toString()
    }

    internal fun cleanMarkdownPrefix(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val clipped = if (raw.length > OUTLINE_SUMMARY_SOURCE_WINDOW) {
            raw.substring(0, OUTLINE_SUMMARY_SOURCE_WINDOW)
        } else {
            raw
        }
        val plain = MarkdownPlainText.plainText(clipped)
        return collapseWhitespace(plain.ifBlank { clipped })
    }

    /** Resolves active outline round in bottom-anchored (`reverseLayout = true`) list. */
    fun resolveActiveIndex(
        anchors: List<ConversationOutlineAnchor>,
        visibleRows: List<OutlineVisibleRow>,
        visibleHeightPx: Int,
        isAtBottom: Boolean,
        tolerancePx: Int = OUTLINE_ANCHOR_TOLERANCE_PX,
    ): Int {
        if (anchors.isEmpty()) return -1
        if (isAtBottom) return anchors.last().outlineIndex
        if (visibleRows.isEmpty() || visibleHeightPx <= 0) return anchors.first().outlineIndex

        var minVisibleIdx = Int.MAX_VALUE
        var maxVisibleIdx = Int.MIN_VALUE
        for (row in visibleRows) {
            if (row.index < minVisibleIdx) minVisibleIdx = row.index
            if (row.index > maxVisibleIdx) maxVisibleIdx = row.index
        }
        val thresholdPx = visibleHeightPx - tolerancePx

        fun hasStarted(anchor: ConversationOutlineAnchor): Boolean {
            if (anchor.rowIndex > maxVisibleIdx) return true
            if (anchor.rowIndex < minVisibleIdx) return false
            val row = visibleRows.firstOrNull { it.index == anchor.rowIndex } ?: return false
            return (row.offsetPx + row.sizePx) >= thresholdPx
        }

        var low = 0
        var high = anchors.lastIndex
        var found = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (hasStarted(anchors[mid])) {
                found = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return anchors[if (found == -1) 0 else found].outlineIndex
    }

    /** Reuses [previous] when structurally equal so Compose skips tick recomposition at token rate. */
    fun reuseOutline(
        previous: List<ConversationOutlineEntry>,
        next: List<ConversationOutlineEntry>,
    ): List<ConversationOutlineEntry> = if (previous == next) previous else next
}

/**
 * Per-conversation memoized outline builder using a generational [IdentityHashMap] so settled
 * turns cost one O(1) reference lookup per streamed token while never retaining evicted entries.
 */
internal class ConversationOutlineBuilder {
    private data class Digest(
        val title: String,
        val preview: String,
        val proseLength: Int,
    )

    private var prevCache = IdentityHashMap<ChatEntry, Digest>()
    private var prevOutline: List<ConversationOutlineEntry> = emptyList()

    fun build(entries: List<ChatEntry>): List<ConversationOutlineEntry> {
        if (entries.isEmpty()) {
            prevCache = IdentityHashMap()
            prevOutline = emptyList()
            return emptyList()
        }

        val nextCache = IdentityHashMap<ChatEntry, Digest>(entries.size)
        val result = ArrayList<ConversationOutlineEntry>()

        var openKey: String? = null
        var openEntryId: String? = null
        var openTitle = ""
        var openPreview = ""
        var openStartsWithAgent = false
        var openProseLength = 0
        var openHasPreview = false

        fun flushOpen() {
            val key = openKey ?: return
            val entryId = openEntryId ?: return
            result += ConversationOutlineEntry(
                key = key,
                entryId = entryId,
                roundNumber = result.size + 1,
                title = openTitle,
                preview = openPreview,
                startsWithAgent = openStartsWithAgent,
                weight = ConversationOutline.weightForLength(openProseLength),
            )
            openKey = null
            openEntryId = null
            openTitle = ""
            openPreview = ""
            openStartsWithAgent = false
            openProseLength = 0
            openHasPreview = false
        }

        for (entry in entries) {
            when (entry) {
                is ChatEntry.User -> {
                    val digest = digestFor(entry, nextCache)
                    flushOpen()
                    openKey = entry.id
                    openEntryId = entry.id
                    openTitle = digest.title
                    openStartsWithAgent = false
                    openProseLength = digest.proseLength
                }
                is ChatEntry.Assistant -> {
                    val digest = digestFor(entry, nextCache)
                    if (openKey == null) {
                        openKey = entry.id
                        openEntryId = entry.id
                        openTitle = ""
                        openStartsWithAgent = true
                    }
                    openProseLength = (openProseLength + digest.proseLength).coerceAtMost(OUTLINE_PROSE_LIMIT)
                    if (!openHasPreview && digest.preview.isNotEmpty()) {
                        openPreview = digest.preview
                        openHasPreview = true
                    }
                }
                is ChatEntry.Operations, is ChatEntry.SettledCard, is ChatEntry.SettledNotice -> Unit
            }
        }
        flushOpen()

        prevCache = nextCache
        val stable = ConversationOutline.reuseOutline(prevOutline, result)
        prevOutline = stable
        return stable
    }

    private fun digestFor(entry: ChatEntry, nextCache: IdentityHashMap<ChatEntry, Digest>): Digest {
        prevCache[entry]?.let { cached ->
            nextCache[entry] = cached
            return cached
        }
        val computed = when (entry) {
            is ChatEntry.User -> computeUserDigest(entry)
            is ChatEntry.Assistant -> computeAssistantDigest(entry)
            else -> Digest("", "", 0)
        }
        nextCache[entry] = computed
        return computed
    }

    private fun computeUserDigest(entry: ChatEntry.User): Digest {
        val raw = if (entry.quotes.isEmpty()) {
            entry.text
        } else {
            val segments = MessageQuotes.segments(entry.text, entry.references, entry.quotes)
            val plainText = segments
                .filterIsInstance<MessageQuotes.Segment.Plain>()
                .map { it.text.trim() }
                .filter { it.isNotEmpty() }
                .joinToString(" ")
            plainText.ifEmpty {
                segments.filterIsInstance<MessageQuotes.Segment.Quote>()
                    .firstOrNull()?.let { MessageQuotes.preview(it.snapshot) }.orEmpty()
            }
        }
        val cleaned = ConversationOutline.collapseWhitespace(
            if (raw.length > OUTLINE_SUMMARY_SOURCE_WINDOW) raw.substring(0, OUTLINE_SUMMARY_SOURCE_WINDOW) else raw,
        )
        return Digest(
            title = ConversationOutline.truncateCodePoints(cleaned, OUTLINE_TITLE_MAX_LENGTH),
            preview = ConversationOutline.truncateCodePoints(cleaned, OUTLINE_PREVIEW_MAX_LENGTH),
            proseLength = raw.length.coerceAtMost(OUTLINE_PROSE_LIMIT),
        )
    }

    private fun computeAssistantDigest(entry: ChatEntry.Assistant): Digest {
        var firstText: String? = null
        var firstPlanFallback: String? = null
        var proseLength = 0

        fun resolvedText(itemId: String, primary: String): String =
            primary.ifBlank { entry.prose[itemId]?.blocks?.joinToString("\n\n").orEmpty() }

        for (block in entry.layout.blocks) {
            when (block) {
                is TurnLayout.Content -> when (val item = block.item) {
                    is TurnItem.Text -> {
                        val text = resolvedText(item.id, item.text)
                        if (firstText == null && text.isNotBlank()) firstText = text
                        proseLength = (proseLength + text.length).coerceAtMost(OUTLINE_PROSE_LIMIT)
                    }
                    is TurnItem.Thought -> {
                        val text = resolvedText(item.id, item.text)
                        proseLength = (proseLength + text.length).coerceAtMost(OUTLINE_PROSE_LIMIT)
                    }
                    is TurnItem.ProposedPlan -> {
                        val text = resolvedText(item.id, item.markdown)
                        if (firstPlanFallback == null && text.isNotBlank()) firstPlanFallback = text
                        proseLength = (proseLength + text.length).coerceAtMost(OUTLINE_PROSE_LIMIT)
                    }
                    is TurnItem.Tool -> {
                        val carried = item.plan?.takeIf {
                            item.kind == "switch_mode" && !entry.layout.separatePlan && it.isNotBlank()
                        }
                        if (carried != null) {
                            if (firstPlanFallback == null) firstPlanFallback = carried
                            proseLength = (proseLength + carried.length).coerceAtMost(OUTLINE_PROSE_LIMIT)
                        }
                    }
                    else -> Unit
                }
                is TurnLayout.Activity -> {
                    for (step in block.items) {
                        if (step is TurnItem.Thought) {
                            val text = resolvedText(step.id, step.text)
                            proseLength = (proseLength + text.length).coerceAtMost(OUTLINE_PROSE_LIMIT)
                        }
                    }
                }
            }
        }

        val cleaned = ConversationOutline.cleanMarkdownPrefix(firstText ?: firstPlanFallback)
        return Digest(
            title = ConversationOutline.truncateCodePoints(cleaned, OUTLINE_TITLE_MAX_LENGTH),
            preview = ConversationOutline.truncateCodePoints(cleaned, OUTLINE_PREVIEW_MAX_LENGTH),
            proseLength = proseLength,
        )
    }
}

/**
 * Pure tick geometry, Gaussian scrub magnification, and landmark downsampling for the right rail.
 */
internal object ConversationOutlineGeometry {
    // Desktop-aligned bare ticks scaled to fit cleanly inside mobile's 16 dp right margin.
    val TICK_WIDTHS_DP = floatArrayOf(7f, 9f, 11f, 13f)
    const val ACTIVE_TICK_WIDTH_DP = 16f
    const val BELL_PEAK_WIDTH_DP = 32f
    private const val BELL_BASE_WIDTH_DP = 12f
    private const val BELL_SIGMA = 1.8f
    const val BELL_RADIUS = 4

    const val TICK_LINE_HEIGHT_DP = 2f
    const val TICK_PITCH_DP = 8.5f
    const val RAIL_HIT_WIDTH_DP = 44f
    const val RAIL_VERTICAL_PADDING_DP = 8f
    const val RAIL_EDGE_INSET_DP = 4f
    const val RAIL_MAX_HEIGHT_RATIO = 0.50f
    const val RAIL_MAX_HEIGHT_DP = 320f
    const val PERSISTENT_PANE_MIN_WIDTH_DP = 520f

    /** Unfolded wide/book panes keep bare ticks gently visible like Desktop; compact phones auto-hide. */
    fun shouldKeepRailPersistent(paneWidthDp: Float, isRegularLayout: Boolean): Boolean =
        isRegularLayout && paneWidthDp >= PERSISTENT_PANE_MIN_WIDTH_DP

    private val bellByDistance = FloatArray(BELL_RADIUS + 1) { d ->
        exp(-(d * d).toDouble() / (2.0 * BELL_SIGMA * BELL_SIGMA)).toFloat()
    }

    fun restingWidthDp(weight: Int): Float =
        TICK_WIDTHS_DP[weight.coerceIn(0, TICK_WIDTHS_DP.lastIndex)]

    /** Blends the Gaussian bell into resting width so the scrubbed tick is strictly longest. */
    fun tickWidthDp(restingWidthDp: Float, distance: Float): Float {
        val absDist = abs(distance)
        if (absDist > BELL_RADIUS) return restingWidthDp
        val low = absDist.toInt().coerceIn(0, BELL_RADIUS)
        val high = (low + 1).coerceAtMost(BELL_RADIUS)
        val frac = absDist - low
        val bell = bellByDistance[low] * (1f - frac) + bellByDistance[high] * frac
        if (bell <= 0f) return restingWidthDp
        val target = BELL_BASE_WIDTH_DP + (BELL_PEAK_WIDTH_DP - BELL_BASE_WIDTH_DP) * bell
        return restingWidthDp * (1f - bell) + target * bell
    }

    /** Selects up to [maxTicks] evenly spaced round indices, always preserving first and last. */
    fun landmarks(totalCount: Int, maxTicks: Int): List<Int> {
        if (totalCount <= 0 || maxTicks <= 0) return emptyList()
        if (totalCount <= maxTicks) return List(totalCount) { it }
        if (maxTicks == 1) return listOf(0)
        return List(maxTicks) { slot ->
            ((slot.toFloat() / (maxTicks - 1).toFloat()) * (totalCount - 1)).roundToInt()
                .coerceIn(0, totalCount - 1)
        }
    }

    /** Maps a vertical pointer position inside the rail to any round in `0 until totalCount`. */
    fun scrubRoundIndex(
        yPx: Float,
        verticalPaddingPx: Float,
        railHeightPx: Float,
        totalCount: Int,
    ): Int {
        if (totalCount <= 1) return 0
        val usableHeight = (railHeightPx - verticalPaddingPx * 2f).coerceAtLeast(1f)
        val fraction = ((yPx - verticalPaddingPx) / usableHeight).coerceIn(0f, 1f)
        return (fraction * (totalCount - 1)).roundToInt().coerceIn(0, totalCount - 1)
    }

    /** Normalized `[0f, 1f]` track position of [roundIndex] for smooth active-bar interpolation. */
    fun normalizedPosition(roundIndex: Int, totalCount: Int): Float =
        if (totalCount <= 1) 0f else roundIndex.coerceIn(0, totalCount - 1).toFloat() / (totalCount - 1).toFloat()
}

/**
 * Isolated state holder bridging [ChatTranscript] and the floating outline rail / bottom sheet so
 * scroll ticks and outline updates never recompose top-level `ChatScreen`.
 */
@Stable
class ConversationOutlineController {
    var entries by mutableStateOf<List<ConversationOutlineEntry>>(emptyList())
        internal set
    var activeIndex by mutableIntStateOf(-1)
        internal set
    var sheetOpen by mutableStateOf(false)
        private set
    var jumpTargetEntryId by mutableStateOf<String?>(null)
        private set
    var jumpSerial by mutableIntStateOf(0)
        private set

    val userRoundCount: Int
        get() = ConversationOutline.countUserDrivenRounds(entries)

    val available: Boolean
        get() = userRoundCount >= OUTLINE_MIN_USER_ROUNDS

    fun updateEntries(next: List<ConversationOutlineEntry>) {
        if (entries !== next) entries = next
        if (entries.isEmpty()) {
            activeIndex = -1
        } else if (activeIndex >= entries.size) {
            activeIndex = entries.lastIndex
        }
    }

    fun updateActiveIndex(next: Int) {
        if (activeIndex != next) activeIndex = next
    }

    fun requestJump(entry: ConversationOutlineEntry) {
        val index = entries.indexOfFirst { it.key == entry.key }
        if (index >= 0) activeIndex = index
        jumpTargetEntryId = entry.entryId
        jumpSerial++
    }

    fun requestJumpAt(index: Int) {
        val entry = entries.getOrNull(index) ?: return
        requestJump(entry)
    }

    fun openSheet() {
        if (available) sheetOpen = true
    }

    fun closeSheet() {
        sheetOpen = false
    }
}
