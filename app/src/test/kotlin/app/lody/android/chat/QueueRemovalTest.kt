package app.lody.android.chat

import androidx.compose.ui.text.input.TextFieldValue
import app.lody.android.runtime.QueuedMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueRemovalTest {
    @Test fun onlyConfirmedRemovalOrGoneCanFinishEditing() = runBlocking {
        assertTrue(confirmedQueueRemoval { "ok" })
        assertTrue(confirmedQueueRemoval { "gone" })
        assertFalse(confirmedQueueRemoval { "rejected" })
        assertFalse(confirmedQueueRemoval { "unknown" })
        assertFalse(confirmedQueueRemoval { error("transport") })
    }

    @Test(expected = CancellationException::class)
    fun leavingTheScreenPropagatesCancellation() {
        runBlocking { confirmedQueueRemoval { throw CancellationException() } }
    }

    @Test fun removingARevisionNeverHidesAConcurrentEditOrAnUpgradedRow() {
        val previous = QueuedMessage("qr1:" + "a".repeat(64), "turn", "old", "old", "old")
        val edited = previous.copy(cid = "qr1:" + "b".repeat(64), task = "edited")
        val legacy = previous.copy(cid = "old-list-item")
        for (confirmed in listOf(false, true)) {
            val rows = listOf(legacy, previous, edited)
            val removing = mapOf(previous.cid to (previous.id to confirmed))
            assertEquals(listOf(legacy, edited), rows.excludingQueueRemovals(removing))
            val removingLegacy = mapOf(legacy.cid to (legacy.id to confirmed))
            assertEquals(listOf(previous, edited), rows.excludingQueueRemovals(removingLegacy))
            assertFalse(edited.matchesQueueVersion(previous.cid, previous.id))
        }
    }

    @Test fun delayedSnapshotsKeepSurvivorOrderAndRespectOtherPendingDeletes() {
        val queue = listOf("c", "a", "d", "b").map { QueuedMessage("cid-$it", it, it, it, it) }
        val pending = mapOf("cid-b" to ("b" to false))
        val removed = pending + ("cid-a" to ("a" to true))
        assertEquals(listOf("c", "d"), queue.excludingQueueRemovals(removed).map { it.id })
        val refreshed = queue.map { it.copy(cid = "new-${it.id}") }
        assertEquals(listOf("c", "d"), refreshed.excludingQueueRemovals(removed).map { it.id })
        assertEquals(listOf("c", "a", "d"), queue.excludingQueueRemovals(pending).map { it.id })
    }

    @Test fun editDeletionRespectsReadinessSavingSteeringAndPresence() {
        val target = QueuedMessage("cid-1", "turn-1", "queued", "queued", "queued")
        val edit = QueueEditState(
            cid = target.cid,
            id = target.id,
            position = 1,
            keptAttachments = emptyList(),
            original = target,
            stashedPrompt = TextFieldValue("original draft"),
            stashedAttachments = emptyList(),
            stashedQuotes = emptyList(),
            stashedRunConfig = ComposerRunConfigStash(),
            initialModelId = null,
            initialEffort = null,
            initialModeId = null,
            initialOptionValues = emptyMap(),
            initialRoleId = null,
        )
        assertTrue(canDeleteQueueEdit(edit, listOf(target), canMutateQueue = true, queueBusy = false, sending = false, stopping = false))
        assertFalse(canDeleteQueueEdit(edit.copy(saving = true), listOf(target), canMutateQueue = true, queueBusy = false, sending = false, stopping = false))
        assertFalse(canDeleteQueueEdit(edit, listOf(target.copy(steering = true)), canMutateQueue = true, queueBusy = false, sending = false, stopping = false))
        assertFalse(canDeleteQueueEdit(edit, emptyList(), canMutateQueue = true, queueBusy = false, sending = false, stopping = false))
        assertFalse(canDeleteQueueEdit(edit, listOf(target), canMutateQueue = false, queueBusy = false, sending = false, stopping = false))
        assertFalse(canDeleteQueueEdit(edit, listOf(target), canMutateQueue = true, queueBusy = true, sending = false, stopping = false))
        assertFalse(canDeleteQueueEdit(edit, listOf(target), canMutateQueue = true, queueBusy = false, sending = true, stopping = false))
        assertFalse(canDeleteQueueEdit(edit, listOf(target), canMutateQueue = true, queueBusy = false, sending = false, stopping = true))
    }
}
