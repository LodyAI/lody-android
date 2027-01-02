package app.lody.android.home

import kotlin.math.abs
import kotlin.math.sign

/** Tracks the list's scroll direction so the compact bar can restore on the way back. */
internal class HomeBarScrollState {
    var collapsed = false
        private set

    /** Signed distance travelled in the current scroll direction. */
    private var travel = 0f
    private var lastIndex = -1
    private var lastOffset = 0
    private var lastSize = 0
    private var ignoringJump = false

    /**
     * Collapse after [threshold] of downward scrolling and restore after the same
     * amount upward, as the Capacitor dock does. [direction] is the list's real
     * scroll direction (+1 down, -1 up, 0 unknown) and [itemSize] the first
     * visible row's measured size, which turns a boundary crossing into the
     * distance actually travelled. An index change against [direction] is a
     * content reorder. Samples taken while the list is not scrolling only refresh
     * the baseline, so a catalog refresh while idle is not replayed on the next
     * drag. Travel carries across gestures in the same direction, as the
     * Capacitor dock does.
     */
    fun update(
        index: Int,
        offset: Int,
        scrolling: Boolean,
        direction: Int,
        itemSize: Int,
        threshold: Float,
    ) {
        val atTop = index == 0 && offset <= TOP_SLACK_PX
        val previousIndex = lastIndex
        val previousOffset = lastOffset
        val previousSize = lastSize
        lastIndex = index
        lastOffset = offset
        lastSize = itemSize
        if (!scrolling || atTop) ignoringJump = false
        if (atTop) {
            travel = 0f
            collapsed = false
            return
        }
        if (ignoringJump || !scrolling || direction == 0 || previousIndex < 0) return
        val indexDelta = index - previousIndex
        val distance = when {
            indexDelta == 0 -> (offset - previousOffset).toFloat()
            // An index change against the scroll direction is a reorder, not finger movement.
            indexDelta.sign != direction -> 0f
            indexDelta == 1 && previousSize > 0 ->
                (previousSize - previousOffset + offset).toFloat()
            indexDelta == -1 && itemSize > 0 ->
                (offset - previousOffset - itemSize).toFloat()
            else -> direction * threshold
        }
        if (distance.sign != direction.toFloat()) return
        if (direction.toFloat() != travel.sign) travel = 0f
        travel += distance
        if (abs(travel) >= threshold) collapsed = direction > 0
    }

    /**
     * Ignores the whole programmatic scroll that follows (the project index jump),
     * so it can only refresh the baseline.
     */
    fun ignoreJump() {
        ignoringJump = true
    }

    /** Tapping the compact bar restores it; the next downward scroll may collapse it again. */
    fun expand() {
        travel = 0f
        collapsed = false
    }

    /**
     * Clears both collapse state and the previous list's scroll baseline when switching between
     * list tabs (e.g. Chats ↔ Bots) or leaving search, so the first sample from the newly active
     * [androidx.compose.foundation.lazy.LazyListState] never compares against another list's index.
     */
    fun reset() {
        travel = 0f
        collapsed = false
        lastIndex = -1
        lastOffset = 0
        lastSize = 0
        ignoringJump = false
    }

    private companion object {
        const val TOP_SLACK_PX = 1
    }
}
