package app.lody.android.home

import androidx.compose.runtime.MonotonicFrameClock
import app.lody.android.runtime.StatusTier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TreeFoldStateTest {

    private fun TestScope.newAnimatedScope(): CoroutineScope {
        var nowNanos = 0L
        val clock = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
                delay(16L)
                nowNanos += 16_000_000L
                return onFrame(nowNanos)
            }
        }
        return CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler) + clock)
    }

    @Test
    fun toggleUpdatesFoldedSetPersistsAndReturnsFoldedFlagWithoutAnimations() = runTest {
        val saved = mutableListOf<Set<String>>()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            val state = TreeFoldState(
                initialFolded = setOf("p1"),
                saveFolded = { saved.add(it) },
                scope = scope,
                animationsEnabled = false,
            )

            assertEquals(setOf("p1"), state.folded)
            assertFalse(state.hasActiveAnimations)
            assertFalse(state.disableItemAnimations)

            // Expand p1
            assertFalse(state.toggle("p1"))
            assertEquals(emptySet<String>(), state.folded)

            // Fold p2
            assertTrue(state.toggle("p2"))
            assertEquals(setOf("p2"), state.folded)

            assertEquals(listOf(emptySet(), setOf("p2")), saved)
            assertFalse(state.hasActiveAnimations)
            assertFalse(state.disableItemAnimations)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun prepareDragFiltersFoldedChildrenAndReturnsOriginalWhenNoneFolded() = runTest {
        val section = HomeSection(
            id = "focus",
            header = HomeSection.Header.Tier(StatusTier.Focus),
            chats = emptyList(),
        )
        val headerSlot = ListSlot.Header(section)
        val p1 = ListSlot.Row("focus", ChatItem("p1", "p1", null, treeParent = true))
        val c1 = ListSlot.Row("focus", ChatItem("c1", "c1", null, nestedUnder = "p1", firstChild = true, lastChild = true))
        val p2 = ListSlot.Row("focus", ChatItem("p2", "p2", null, treeParent = true))
        val c2 = ListSlot.Row("focus", ChatItem("c2", "c2", null, nestedUnder = "p2", firstChild = true, lastChild = true))
        val slots = listOf(headerSlot, p1, c1, p2, c2)

        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            val unfoldedState = TreeFoldState(
                initialFolded = emptySet(),
                saveFolded = {},
                scope = scope,
                animationsEnabled = false,
            )
            assertSame(slots, unfoldedState.prepareDrag(slots))

            val foldedState = TreeFoldState(
                initialFolded = setOf("p1"),
                saveFolded = {},
                scope = scope,
                animationsEnabled = false,
            )
            assertEquals(listOf(headerSlot, p1, p2, c2), foldedState.prepareDrag(slots))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun toggleWithAnimationsTracksActiveFoldAndKeepsSuspendUntilResume() = runTest {
        val scope = newAnimatedScope()
        try {
            val state = TreeFoldState(
                initialFolded = emptySet(),
                saveFolded = {},
                scope = scope,
                animationsEnabled = true,
            )

            assertTrue(state.toggle("p1"))
            runCurrent()

            assertTrue(state.hasActiveAnimations)
            assertEquals(setOf("p1"), state.keepingChildren)
            assertTrue(state.disableItemAnimations)
            assertTrue(state.suspendItemAnimations)

            // resumeItemAnimations() is a no-op while an animation is still running.
            state.resumeItemAnimations()
            assertTrue(state.suspendItemAnimations)
            assertTrue(state.disableItemAnimations)

            // After the spring settles, activeFolds clears but suspendItemAnimations stays true until resumed.
            advanceUntilIdle()
            assertFalse(state.hasActiveAnimations)
            assertEquals(emptySet<String>(), state.keepingChildren)
            assertTrue(state.suspendItemAnimations)
            assertTrue(state.disableItemAnimations)

            state.resumeItemAnimations()
            assertFalse(state.suspendItemAnimations)
            assertFalse(state.disableItemAnimations)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun reversingToggleMidAnimationPreservesNewAnimationAndConverges() = runTest {
        val scope = newAnimatedScope()
        try {
            val state = TreeFoldState(
                initialFolded = emptySet(),
                saveFolded = {},
                scope = scope,
                animationsEnabled = true,
            )

            // Start collapsing p1, advance a couple frames, then reverse to expanding p1.
            assertTrue(state.toggle("p1"))
            advanceTimeBy(32)
            runCurrent()
            assertTrue(state.hasActiveAnimations)

            assertFalse(state.toggle("p1"))
            runCurrent()
            // Old coroutine cancellation must not clear the newly registered animation.
            assertTrue(state.hasActiveAnimations)
            assertEquals(setOf("p1"), state.keepingChildren)

            advanceUntilIdle()
            assertFalse(state.hasActiveAnimations)
            assertEquals(emptySet<String>(), state.folded)

            state.resumeItemAnimations()
            assertFalse(state.disableItemAnimations)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun prepareDragDuringActiveAnimationFiltersFoldedChildrenAndCancelsAnimations() = runTest {
        val section = HomeSection(
            id = "focus",
            header = HomeSection.Header.Tier(StatusTier.Focus),
            chats = emptyList(),
        )
        val headerSlot = ListSlot.Header(section)
        val p1 = ListSlot.Row("focus", ChatItem("p1", "p1", null, treeParent = true))
        val c1 = ListSlot.Row("focus", ChatItem("c1", "c1", null, nestedUnder = "p1", firstChild = true, lastChild = true))
        val slots = listOf(headerSlot, p1, c1)

        val scope = newAnimatedScope()
        try {
            val state = TreeFoldState(
                initialFolded = emptySet(),
                saveFolded = {},
                scope = scope,
                animationsEnabled = true,
            )

            assertTrue(state.toggle("p1"))
            advanceTimeBy(16)
            runCurrent()
            assertTrue(state.hasActiveAnimations)

            val dragSlots = state.prepareDrag(slots)
            assertEquals(listOf(headerSlot, p1), dragSlots)
            assertFalse(state.hasActiveAnimations)
            assertEquals(emptySet<String>(), state.keepingChildren)
        } finally {
            scope.cancel()
        }
    }
}
