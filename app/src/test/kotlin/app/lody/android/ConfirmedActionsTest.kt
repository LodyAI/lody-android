package app.lody.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConfirmedActionsTest {
    @Test fun aFailureOnTheOpenPageRollsBackAndOffersItsAction() = runTest {
        val events = mutableListOf<String>()
        val reply = CompletableDeferred<Unit>()
        val actions = ConfirmedActions(this, { message, action -> events += "offer $message/$action"; true }, { events += "notify $it" })

        actions.run({ "failed" }, action = "Edit", onAction = { events += "edit" }, onFailure = { events += "rollback" }) { reply.await() }
        advanceUntilIdle()
        assertEquals(emptyList<String>(), events)

        reply.completeExceptionally(IllegalStateException())
        advanceUntilIdle()
        assertEquals(listOf("rollback", "offer failed/Edit", "edit"), events)
    }

    @Test fun leavingThePageKeepsTheWriteAndOnlyReportsItsFailure() = runTest {
        val events = mutableListOf<String>()
        val replies = List(2) { CompletableDeferred<Unit>() }
        val actions = ConfirmedActions(this, { message, _ -> events += "offer $message"; true }, { events += "notify $it" })

        replies.forEachIndexed { index, reply ->
            actions.run({ "failed $index" }, onFailure = { events += "rollback" }, onSuccess = { events += "navigate" }) {
                reply.await()
                events += "written $index"
            }
        }
        advanceUntilIdle()
        actions.leave()
        replies[0].complete(Unit)
        replies[1].completeExceptionally(IllegalStateException())
        advanceUntilIdle()
        assertEquals(listOf("written 0", "notify failed 1"), events)
    }
}
