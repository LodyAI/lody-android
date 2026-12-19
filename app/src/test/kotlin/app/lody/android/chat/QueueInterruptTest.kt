package app.lody.android.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueInterruptTest {
    @Test fun onlyTheHeadOrExplicitlyPausedDraftCanInterrupt() {
        val row = ChatQueueRowItem("cid", "next", "test", "test")
        assertTrue(row.canInterrupt("next"))
        assertFalse(row.canInterrupt("other"))
        assertTrue(row.copy(paused = true).canInterrupt("other"))
        assertFalse(row.copy(isEditing = true).canInterrupt("next"))
        assertFalse(row.copy(steering = true).canInterrupt("next"))
        assertFalse(row.copy(isPendingLocal = true).canInterrupt("next"))
        assertFalse(row.copy(canSteer = false).canInterrupt("next"))
    }
}
