package app.lody.android.chat

import app.lody.android.runtime.SessionMessage
import app.lody.android.runtime.TurnItem
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Pure transcript engine primitives modeled directly on ChatKitCore (`CKFollowState`,
 * `CKScrollMotion`, `CKStreamDeferral`, `CKHeightCache`, `CKRowDiff`, `CKTextReveal`,
 * and `CKHistoryWindow` scroll-idle prepend gating).
 *
 * Kept free of Android/Compose runtime dependencies so every state transition and
 * math invariant is verified deterministically in JVM unit tests.
 */

/**
 * Explicit tail-follow state machine (ChatKitCore `CKFollowState`).
 *
 * Distinguishes an explicit user pause (`pausedByGesture`) from passive unfollowing so
 * programmatic scrolls, layout/IME resizes, and streaming growth never hijack a reader
 * who scrolled up, while settling back at the bottom (`distance <= 1 px`) or tapping
 * Jump-to-Latest restores following cleanly.
 */
internal class TranscriptFollowState(initialFollows: Boolean = true) {
    sealed interface Event {
        data class Send(val queued: Boolean = false) : Event
        data class AnchorableRowArrived(val rowId: String) : Event
        data object ClearAnchor : Event
        data object JumpToBottom : Event
        data class ScrollEnded(val distanceFromBottomPx: Float) : Event
        data class LiveTurnStarted(val distanceFromTailPx: Float, val resumeDistancePx: Float) : Event
        data object Pause : Event
        data object Unfollow : Event
    }

    var follows: Boolean = initialFollows
        private set
    var pausedByGesture: Boolean = !initialFollows
        private set
    var awaitingAnchor: Boolean = false
        private set
    var anchoredRowId: String? = null
        private set

    fun handle(event: Event) {
        when (event) {
            is Event.Send -> {
                if (event.queued) return
                resume()
                awaitingAnchor = true
            }
            is Event.AnchorableRowArrived -> {
                if (!awaitingAnchor) return
                anchoredRowId = event.rowId
                awaitingAnchor = false
                resume()
            }
            Event.ClearAnchor -> anchoredRowId = null
            Event.JumpToBottom -> resume()
            is Event.ScrollEnded -> {
                if (event.distanceFromBottomPx <= 1f) resume()
            }
            is Event.LiveTurnStarted -> {
                if (!follows && !pausedByGesture && event.distanceFromTailPx < event.resumeDistancePx) {
                    follows = true
                }
            }
            Event.Pause -> {
                follows = false
                pausedByGesture = true
                awaitingAnchor = false
            }
            Event.Unfollow -> {
                follows = false
            }
        }
    }

    private fun resume() {
        follows = true
        pausedByGesture = false
    }
}

/**
 * One-shot unread entry anchor state machine.
 *
 * When opening an unread conversation, positions the viewport at the last
 * non-queued user turn instead of the bottom. If the first snapshot came from
 * local cache (`synchronized == false`), allows one re-target when the first
 * synchronized (`live`) snapshot delivers a newer user turn — unless the user
 * has already dragged, toggled, sent, or jumped to latest.
 */
internal class UnreadEntryAnchorTracker(initiallyUnread: Boolean) {
    sealed interface Action {
        data object None : Action
        data class AnchorToUser(val entryId: String) : Action
        data object FallbackToBottom : Action
    }

    var active: Boolean = initiallyUnread
        private set
    var anchoredEntryId: String? = null
        private set
    var cancelled: Boolean = false
        private set
    private var suppressPermissionJump: Boolean = initiallyUnread

    fun resolve(entries: List<ChatEntry>, synchronized: Boolean): Action {
        if (!active || cancelled || entries.isEmpty()) return Action.None
        val lastUserId = entries.lastOrNull {
            it is ChatEntry.User && it.delivery != Delivery.Queued
        }?.id
        if (lastUserId == null) {
            if (synchronized) {
                active = false
                suppressPermissionJump = false
                return Action.FallbackToBottom
            }
            return Action.None
        }
        if (lastUserId == anchoredEntryId) {
            if (synchronized) {
                active = false
            }
            return Action.None
        }
        anchoredEntryId = lastUserId
        if (synchronized) {
            active = false
        }
        return Action.AnchorToUser(lastUserId)
    }

    /**
     * Suppresses the initial pending-permission auto-jump so an unread opening stays on the last
     * user bubble — unless an inline `switch_mode` plan approval awaits the reader.
     */
    fun consumeInitialPermissionSuppression(hasInlinePlanApproval: Boolean = false): Boolean {
        if (hasInlinePlanApproval) {
            suppressPermissionJump = false
            active = false
            return false
        }
        if (!suppressPermissionJump) return false
        suppressPermissionJump = false
        return !cancelled
    }

    fun cancel() {
        cancelled = true
        active = false
        suppressPermissionJump = false
    }
}

/**
 * Frame-rate-independent scroll convergence math (ChatKitCore `CKScrollMotion` + iOS `ChatStream.commitInterval`).
 *
 * Behaves identically across 60 Hz, 90 Hz, and 120 Hz displays by converging with
 * `1 - exp(-elapsed / response)` and snapping sub-pixel remainders so the choreographer
 * never stalls on pixel-grid rounding.
 */
internal object TranscriptScrollMotion {
    const val RESUME_DISTANCE_DP: Float = 80f
    const val FOLLOW_RESPONSE_SECONDS: Double = 0.10
    const val SEND_DURATION_SECONDS: Double = 0.25

    fun advance(
        current: Double,
        target: Double,
        elapsedSeconds: Double,
        responseSeconds: Double = FOLLOW_RESPONSE_SECONDS,
        minimumStepPx: Double = 1.0,
    ): Double {
        val dt = max(0.0, elapsedSeconds)
        val factor = 1.0 - exp(-dt / responseSeconds)
        val next = current + (target - current) * factor
        if (dt > 0.0 && abs(next - current) < minimumStepPx) return target
        return if (abs(target - next) <= 0.5) target else next
    }

    fun sendProgress(elapsedSeconds: Double): Double {
        val progress = min(1.0, max(0.0, elapsedSeconds / SEND_DURATION_SECONDS))
        return 1.0 - (1.0 - progress).pow(3)
    }

    /**
     * Adaptive streaming commit cadence (iOS `ChatStream.commitInterval`):
     * 48 ms for short tails, scaling smoothly up to 96 ms as a streaming message grows
     * so large replies do not thrash main-thread layout at 60–120 Hz.
     */
    fun commitIntervalMs(tailLength: Int): Long {
        val safeLength = tailLength.coerceAtLeast(0)
        return min(96.0, 48.0 * (1.0 + safeLength.toDouble() / 256.0)).toLong()
    }
}

/**
 * Pure coordinate helpers for the bottom-anchored (`reverseLayout = true`) transcript `LazyColumn`.
 *
 * Index `0` is the tail (`transcript-end`), indices increase upward into older history, item
 * `offset` increases upward from `0` at the bottom content edge (`contentPadding.bottom`), and
 * `visibleHeightPx = viewportEndOffset - afterContentPadding` is the top content edge below the
 * floating header (`contentPadding.top`).
 */
internal object BottomAnchoredTranscriptGeometry {
    /**
     * Distance in pixels between the current scroll position and the tail (index `0`).
     * Returns `0f` when `!canScrollBackward` or the list is empty.
     */
    fun distanceFromBottomPx(
        canScrollBackward: Boolean,
        totalItemsCount: Int,
        firstVisibleItemIndex: Int,
        firstVisibleItemScrollOffset: Int,
        tailItemOffset: Int?,
        endAnchorHeightPx: Int = 0,
    ): Float {
        if (!canScrollBackward || totalItemsCount <= 0) return 0f
        if (firstVisibleItemIndex == 0) {
            return firstVisibleItemScrollOffset.coerceAtLeast(0).toFloat()
        }
        if (tailItemOffset != null) {
            return (-tailItemOffset).coerceAtLeast(0).toFloat()
        }
        if (firstVisibleItemIndex == 1 && endAnchorHeightPx > 0) {
            return (endAnchorHeightPx + firstVisibleItemScrollOffset.coerceAtLeast(0)).toFloat()
        }
        return Float.MAX_VALUE
    }

    /**
     * Scroll delta (`state.scrollBy(delta)`) that aligns a row's top edge (`offset + size`)
     * flush with [visibleHeightPx] (just below the floating header). Positive delta scrolls
     * toward older history (decreasing `offset`); negative delta scrolls toward the tail
     * (increasing `offset`, clamping naturally at index `0` when the reply fits on screen).
     */
    fun alignTopScrollDeltaPx(
        rowOffsetPx: Int,
        rowSizePx: Int,
        visibleHeightPx: Int,
    ): Float {
        val desiredOffset = visibleHeightPx - rowSizePx
        return (rowOffsetPx - desiredOffset).toFloat()
    }

    /** True when the reader is within [thresholdItems] of the oldest (top-most) item. */
    fun nearOlderHistoryEdge(
        totalItemsCount: Int,
        topmostVisibleIndex: Int?,
        thresholdItems: Int = 3,
    ): Boolean {
        if (totalItemsCount <= 0 || topmostVisibleIndex == null) return false
        return topmostVisibleIndex >= totalItemsCount - thresholdItems
    }

    /** True when a row lies completely inside the visible content area `[0, visibleHeightPx]`. */
    fun isFullyVisible(
        rowOffsetPx: Int,
        rowSizePx: Int,
        visibleHeightPx: Int,
    ): Boolean = rowOffsetPx >= 0 && rowOffsetPx + rowSizePx <= visibleHeightPx

    /**
     * Computes the synchronous pre-draw scroll correction that restores [anchor]'s top edge
     * (`offset + size`) to its pre-change screen position in `reverseLayout = true`.
     *
     * - When the anchored row is still visible, returns [AnchorCorrection.ShiftBy] with
     *   `delta = currentTopEdge - anchor.topEdgePx` (positive scrolls toward older history,
     *   decreasing `offset`; negative scrolls toward the tail, increasing `offset`), or
     *   [AnchorCorrection.Settled] when already aligned.
     * - When the anchored row left the visible window, returns [AnchorCorrection.JumpToItem]:
     *   if `anchor.offsetPx <= 0`, snaps directly to `-anchor.offsetPx`; otherwise snaps to `0`
     *   so the immediately following pre-draw pass shifts it into place before drawing.
     */
    fun anchorCorrection(
        anchor: BottomAnchoredRowAnchor,
        currentIndex: Int,
        currentOffsetPx: Int?,
        currentSizePx: Int?,
    ): AnchorCorrection {
        if (currentIndex < 0) return AnchorCorrection.Settled
        if (currentOffsetPx != null && currentSizePx != null) {
            val delta = (currentOffsetPx + currentSizePx) - anchor.topEdgePx
            return if (delta == 0) AnchorCorrection.Settled else AnchorCorrection.ShiftBy(delta.toFloat())
        }
        val scrollOffset = if (anchor.offsetPx <= 0) -anchor.offsetPx else 0
        return AnchorCorrection.JumpToItem(index = currentIndex, scrollOffsetPx = scrollOffset)
    }
}

/**
 * Captured top-edge viewport anchor for a row in the bottom-anchored (`reverseLayout = true`)
 * transcript. [topEdgePx] is `offsetPx + sizePx` (distance from the bottom content edge to the
 * row's top edge), keeping a toggled row pinned at its screen Y both when sibling rows open or
 * close below it and when the row itself changes height (e.g. `PlanCard`).
 */
internal data class BottomAnchoredRowAnchor(
    val key: Any,
    val offsetPx: Int,
    val sizePx: Int,
) {
    val topEdgePx: Int get() = offsetPx + sizePx
}

/** Synchronous pre-draw correction plan for [BottomAnchoredRowAnchor]. */
internal sealed interface AnchorCorrection {
    data object Settled : AnchorCorrection
    data class ShiftBy(val deltaPx: Float) : AnchorCorrection
    data class JumpToItem(val index: Int, val scrollOffsetPx: Int) : AnchorCorrection
}

/**
 * Synchronous pre-draw anchor restorer for disclosure toggles and history prepends in the
 * bottom-anchored (`reverseLayout = true`) transcript.
 *
 * Runs inside `ViewTreeObserver.OnPreDrawListener` after `LazyColumn` measures the updated item
 * list and BEFORE the frame draws:
 * - When the anchored row remains visible, shifts it back synchronously with `dispatchRawDelta`
 *   so frame 1 draws at the exact restored position with zero jump and zero scrollbar flash.
 * - When the row was pushed outside the visible window (a tall expand or a collapse that removed
 *   `firstVisibleItemIndex`), calls `requestScrollToItem` + `requestLayout` and returns `false`
 *   to cancel the intermediate draw pass; the immediate re-traversal shifts it to `topEdgePx`
 *   before any frame reaches the display.
 */
internal class TranscriptAnchorRestorer {
    private class Pending(
        val anchor: BottomAnchoredRowAnchor,
        val expectedGeneration: Int,
        val expectListRebuild: Boolean,
        var waitFrames: Int = MAX_WAIT_FRAMES,
        var remainingJumps: Int = MAX_JUMPS,
    )

    data class RowMetrics(val offsetPx: Int, val sizePx: Int)

    private var pending: Pending? = null

    val isArmed: Boolean get() = pending != null

    fun arm(
        anchor: BottomAnchoredRowAnchor,
        currentGeneration: Int,
        expectListRebuild: Boolean,
        requestLayout: () -> Unit,
    ) {
        pending = Pending(
            anchor = anchor,
            expectedGeneration = currentGeneration + 1,
            expectListRebuild = expectListRebuild,
        )
        requestLayout()
    }

    fun clear() {
        pending = null
    }

    /**
     * Evaluates the current layout before draw. Returns `true` to draw this frame, or `false` to
     * cancel this draw pass while a synchronous `requestScrollToItem` re-traverses.
     */
    fun onPreDraw(
        currentGeneration: Int,
        indexOf: (Any) -> Int,
        visibleRow: (Any) -> RowMetrics?,
        dispatchRawDelta: (Float) -> Float,
        requestScrollToItem: (index: Int, scrollOffsetPx: Int) -> Unit,
        requestLayout: () -> Unit,
    ): Boolean {
        val active = pending ?: return true
        val now = visibleRow(active.anchor.key)
        val ready = if (active.expectListRebuild) {
            currentGeneration >= active.expectedGeneration
        } else {
            currentGeneration >= active.expectedGeneration ||
                (now != null && (now.offsetPx + now.sizePx != active.anchor.topEdgePx || now.sizePx != active.anchor.sizePx))
        }
        if (!ready) {
            if (active.waitFrames > 0) {
                active.waitFrames--
                requestLayout()
            } else {
                pending = null
            }
            return true
        }
        val index = indexOf(active.anchor.key)
        if (index < 0) {
            pending = null
            return true
        }
        return when (
            val correction = BottomAnchoredTranscriptGeometry.anchorCorrection(
                anchor = active.anchor,
                currentIndex = index,
                currentOffsetPx = now?.offsetPx,
                currentSizePx = now?.sizePx,
            )
        ) {
            AnchorCorrection.Settled -> {
                pending = null
                true
            }
            is AnchorCorrection.ShiftBy -> {
                var remainingDelta = correction.deltaPx
                var attempts = 0
                while (attempts < MAX_SHIFT_ATTEMPTS && abs(remainingDelta) >= 1f) {
                    val consumed = dispatchRawDelta(remainingDelta)
                    if (abs(consumed) < 0.5f) break
                    val updated = visibleRow(active.anchor.key) ?: break
                    remainingDelta = ((updated.offsetPx + updated.sizePx) - active.anchor.topEdgePx).toFloat()
                    attempts++
                }
                pending = null
                true
            }
            is AnchorCorrection.JumpToItem -> {
                if (active.remainingJumps <= 0) {
                    pending = null
                    return true
                }
                active.remainingJumps--
                requestScrollToItem(correction.index, correction.scrollOffsetPx)
                requestLayout()
                false
            }
        }
    }

    private companion object {
        const val MAX_WAIT_FRAMES = 2
        const val MAX_JUMPS = 2
        const val MAX_SHIFT_ATTEMPTS = 2
    }
}

/**
 * Viewport anchor captured before a prepend or disclosure toggle (ChatKitCore `CKScrollAnchor`).
 *
 * [offsetPx] is the item's top offset relative to the LazyColumn's content start
 * (`LazyListItemInfo.offset`). Restoring puts [rowKey] back at [offsetPx].
 */
internal data class TranscriptScrollAnchor(
    val rowKey: Any,
    val offsetPx: Int,
)

/**
 * Hysteresis-guarded offscreen streaming deferral (ChatKitCore `CKStreamDeferral`).
 *
 * When the reader scrolls up to read history (`!following`), streaming prose rows whose
 * bounding box lies more than `FREEZE_MARGIN_DP` outside the viewport are frozen so
 * high-frequency token updates at the tail never churn layout or steal frame budget.
 * Scrolling back within `RESUME_MARGIN_DP` (or resuming follow) catches up cleanly.
 */
internal class TranscriptStreamDeferral {
    data class RowBounds(
        val groupId: String,
        val topPx: Int,
        val bottomPx: Int,
        val deferrable: Boolean,
    )

    data class Update(
        val deferred: Set<String>,
        val newlyFrozen: Set<String>,
        val newlyResumed: Set<String>,
    )

    private val _deferred = LinkedHashSet<String>()
    val deferred: Set<String> get() = _deferred

    fun update(
        streamingGroups: Set<String>,
        visibleDeferrableRows: List<RowBounds>,
        viewportTopPx: Int,
        viewportBottomPx: Int,
        freezeMarginPx: Int,
        resumeMarginPx: Int,
        following: Boolean,
    ): Update {
        val byGroup = visibleDeferrableRows.filter { it.deferrable }.groupBy { it.groupId }
        val newlyFrozen = LinkedHashSet<String>()
        val newlyResumed = LinkedHashSet<String>()
        val candidates = LinkedHashSet<String>().apply {
            addAll(streamingGroups)
            addAll(_deferred)
        }
        for (group in candidates) {
            if (group !in streamingGroups) {
                if (_deferred.remove(group)) newlyResumed += group
                continue
            }
            val margin = if (group in _deferred) resumeMarginPx else freezeMarginPx
            val nearTop = viewportTopPx - margin
            val nearBottom = viewportBottomPx + margin
            val rows = byGroup[group].orEmpty()
            // In LazyColumn, rows outside the composed viewport are absent from visibleItemsInfo.
            val offscreen = rows.isEmpty() || rows.all { it.bottomPx < nearTop || it.topPx > nearBottom }
            if (!following && offscreen) {
                if (_deferred.add(group)) newlyFrozen += group
            } else if (_deferred.remove(group)) {
                newlyResumed += group
            }
        }
        return Update(
            deferred = _deferred.toSet(),
            newlyFrozen = newlyFrozen,
            newlyResumed = newlyResumed,
        )
    }

    fun clear() {
        _deferred.clear()
    }

    companion object {
        const val FREEZE_MARGIN_DP: Float = 80f
        const val RESUME_MARGIN_DP: Float = 160f

        /**
         * Applies frozen snapshots for deferred streaming assistant entries while never hiding
         * newly arrived permission requests, failures, notices, or turn completion (mirroring
         * iOS `ChatStream.deferringMarkdown`).
         */
        fun applyDeferral(
            entries: List<ChatEntry>,
            deferredIds: Set<String>,
            frozenSnapshots: Map<String, ChatEntry.Assistant>,
        ): List<ChatEntry> {
            if (deferredIds.isEmpty() || frozenSnapshots.isEmpty()) return entries
            var changed = false
            val result = entries.map { entry ->
                if (entry is ChatEntry.Assistant && entry.working && entry.id in deferredIds) {
                    val frozen = frozenSnapshots[entry.id]
                    val hasNewAttention = entry.layout.blocks.any {
                        it is TurnLayout.Activity && it.attention
                    } || entry.layout.planAwaiting
                    if (frozen != null && !hasNewAttention) {
                        changed = true
                        frozen
                    } else {
                        entry
                    }
                } else {
                    entry
                }
            }
            return if (changed) result else entries
        }
    }
}

/**
 * Width- and version-keyed row height cache (ChatKitCore `CKHeightCache`).
 *
 * Retains one measured height per row ID across scroll recycling and prunes entries
 * for removed rows so memory stays bounded.
 */
internal data class TranscriptHeightKey(
    val id: Any,
    val version: Int,
    val widthPx: Int,
    val previousKind: String = "",
)

internal class TranscriptHeightCache {
    private val entries = HashMap<Any, Pair<TranscriptHeightKey, Int>>()

    fun get(key: TranscriptHeightKey): Int? {
        val entry = entries[key.id] ?: return null
        return if (entry.first == key) entry.second else null
    }

    fun put(key: TranscriptHeightKey, heightPx: Int) {
        if (heightPx <= 0) return
        entries[key.id] = key to heightPx
    }

    fun prune(retainingIds: Set<Any>) {
        entries.keys.retainAll(retainingIds)
    }

    fun clear() {
        entries.clear()
    }

    val size: Int get() = entries.size
}

/**
 * Neighbor-aware row diffing (ChatKitCore `CKRowDiff`).
 */
internal interface DiffableTranscriptRow {
    val id: Any
    val neighbourKey: String
}

internal object TranscriptRowDiff {
    data class Changes(
        val inserted: List<Any>,
        val deleted: List<Any>,
        val reconfigured: List<Any>,
    )

    fun <T : DiffableTranscriptRow> compute(previous: List<T>, next: List<T>): Changes {
        val before = index(previous)
        val after = index(next)
        val inserted = next.mapNotNull { row -> row.id.takeIf { it !in before } }
        val deleted = previous.mapNotNull { row -> row.id.takeIf { it !in after } }
        val reconfigured = next.mapNotNull { row ->
            val old = before[row.id] ?: return@mapNotNull null
            val currentAbove = after[row.id]?.second ?: ""
            if (old.first != row || old.second != currentAbove) row.id else null
        }
        return Changes(inserted = inserted, deleted = deleted, reconfigured = reconfigured)
    }

    private fun <T : DiffableTranscriptRow> index(rows: List<T>): Map<Any, Pair<T, String>> {
        val result = HashMap<Any, Pair<T, String>>(rows.size)
        var above = ""
        for (row in rows) {
            if (row.id !in result) result[row.id] = row to above
            above = row.neighbourKey
        }
        return result
    }
}

/**
 * Scroll-idle history prepend gate (ChatKitCore `CKHistoryWindow` commit gating).
 *
 * Detects when older turns are prepended ahead of the current transcript window. While the
 * user is actively dragging or flinging (`scrollMoving == true`), holds the prepend so
 * LazyColumn never shifts indices mid-fling; once scroll settles, commits the prepended
 * entries so the host can restore [TranscriptScrollAnchor] without a visible jump.
 */
internal object HistoryPrependDetector {
    /**
     * Returns true when [next] begins with newly prepended older entries ahead of [previous]'s
     * first entry (the existing first entry still exists at an index > 0 in [next]).
     */
    fun isPrepend(previous: List<ChatEntry>, next: List<ChatEntry>): Boolean {
        val firstPrevId = previous.firstOrNull()?.id ?: return false
        if (next.size <= previous.size) return false
        if (next.firstOrNull()?.id == firstPrevId) return false
        return next.indexOfFirst { it.id == firstPrevId } > 0
    }
}

/**
 * Presentation-only adaptive reveal pacing for one streaming text block (ChatKitCore `CKTextReveal`).
 *
 * Drains incoming token bursts smoothly within ~180 ms regardless of message length, snaps
 * immediately on idle (>= 450 ms), large backlogs (> 2048 chars), completion, or non-prefix
 * corrections, and never splits UTF-16 surrogate pairs.
 */
internal class TranscriptTextReveal {
    var source: String = ""
        private set
    var shown: String = ""
        private set

    private var pendingStart: Int = 0
    private var lastInputSeconds: Double? = null
    private var lastAdvanceSeconds: Double = 0.0
    private var arrivalRate: Double = MIN_RATE_CHARS_PER_SEC

    val hasPending: Boolean get() = pendingStart < source.length

    fun receive(text: String, animate: Boolean, atSeconds: Double) {
        if (text == source) {
            if (!animate) finish()
            return
        }
        if (!animate || !text.startsWith(source)) {
            source = text
            finish()
            lastInputSeconds = null
            arrivalRate = MIN_RATE_CHARS_PER_SEC
            return
        }
        val appendedCount = text.length - source.length
        val prevInput = lastInputSeconds
        if (prevInput != null) {
            val rate = appendedCount.toDouble() / max(0.016, atSeconds - prevInput)
            arrivalRate += (rate - arrivalRate) * 0.35
        }
        if (!hasPending) {
            lastAdvanceSeconds = atSeconds
        }
        lastInputSeconds = atSeconds
        source = text
    }

    fun advance(atSeconds: Double) {
        if (!hasPending) return
        val elapsed = min(0.12, max(0.0, atSeconds - lastAdvanceSeconds))
        if (elapsed <= 0.0) return
        lastAdvanceSeconds = atSeconds
        val backlog = source.length - pendingStart
        val speed = max(MIN_RATE_CHARS_PER_SEC, max(arrivalRate * 1.1, backlog.toDouble() / 0.18))
        var batch = max(1, (speed * elapsed).toInt())
        val idleTime = atSeconds - (lastInputSeconds ?: atSeconds)
        if (idleTime >= 0.45 || backlog > 2048) batch = backlog
        var end = min(source.length, pendingStart + batch)
        // Never split a UTF-16 surrogate pair.
        if (end < source.length && Character.isHighSurrogate(source[end - 1]) && Character.isLowSurrogate(source[end])) {
            end++
        }
        pendingStart = end
        shown = if (pendingStart >= source.length) source else source.substring(0, pendingStart)
    }

    fun finish() {
        shown = source
        pendingStart = source.length
    }

    private companion object {
        const val MIN_RATE_CHARS_PER_SEC = 38.0
    }
}

/**
 * Presentation-only pacing for a transcript's streaming prose (iOS `ChatStream`).
 *
 * Only the assistant turn's prose tail (its last item, when that is text or a thought) reveals
 * through [TranscriptTextReveal]; everything else, the first snapshot and non-animated updates
 * show as received. While a reveal drains, the turn still reads as streaming, so completion
 * folding waits for the visible tail rather than the network update.
 */
internal class TranscriptStreamPacer {
    private val reveals = HashMap<Pair<String, String>, TranscriptTextReveal>()
    private var targets: List<SessionMessage> = emptyList()
    private var initialized = false

    val hasPending: Boolean get() = reveals.values.any { it.hasPending }

    fun receive(messages: List<SessionMessage>, animate: Boolean, atSeconds: Double) {
        val wasStreaming = targets.asSequence().filter { it.streaming }.map { it.id }.toSet()
        val retained = HashSet<Pair<String, String>>()
        for (message in messages) {
            if (message.role != "assistant") continue
            val tail = message.items.lastOrNull()?.takeIf { it is TurnItem.Text || it is TurnItem.Thought }?.id
            for (item in message.items) {
                val text = when (item) {
                    is TurnItem.Text -> item.text
                    is TurnItem.Thought -> item.text
                    else -> continue
                }
                val key = message.id to item.id
                retained += key
                val reveal = reveals.getOrPut(key) { TranscriptTextReveal() }
                val live = message.streaming || message.id in wasStreaming || reveal.hasPending
                reveal.receive(text, animate = initialized && animate && item.id == tail && live, atSeconds = atSeconds)
            }
        }
        reveals.keys.retainAll(retained)
        targets = messages
        initialized = initialized || messages.isNotEmpty() || !animate
    }

    fun advance(atSeconds: Double) {
        for (reveal in reveals.values) reveal.advance(atSeconds)
    }

    fun finish() {
        for (reveal in reveals.values) reveal.finish()
    }

    /** The tail's revealed text length, for [TranscriptScrollMotion.commitIntervalMs]. */
    val tailLength: Int get() = reveals.values.filter { it.hasPending }.maxOfOrNull { it.shown.length } ?: 0

    fun presentation(): List<SessionMessage> = targets.map { message ->
        if (message.role != "assistant") return@map message
        var pending = false
        val items = message.items.map { item ->
            val reveal = reveals[message.id to item.id] ?: return@map item
            if (reveal.hasPending) pending = true
            if (reveal.shown == reveal.source) return@map item
            when (item) {
                is TurnItem.Text -> item.copy(text = reveal.shown)
                is TurnItem.Thought -> item.copy(text = reveal.shown)
                else -> item
            }
        }
        if (!pending) message else message.copy(items = items, streaming = true)
    }
}
