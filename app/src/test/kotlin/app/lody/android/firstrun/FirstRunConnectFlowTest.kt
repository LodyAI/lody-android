package app.lody.android.firstrun

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstRunConnectFlowTest {
    private val later = mutableSetOf<String>()
    private val flow = FirstRunConnectFlow(later::contains) { later += it }
    private val empty = FirstRunCatalog("user/a", synced = true, hasMachines = false, hasChats = false, onlineMachineId = null)
    private val online = empty.copy(hasMachines = true, onlineMachineId = "mac")

    @Test fun onlyASyncedEmptyWorkspaceOpensThePage() {
        flow.update(empty.copy(synced = false), uncovered = true)
        assertFalse(flow.pageOpen)
        flow.update(empty.copy(hasChats = true), uncovered = true)
        assertFalse(flow.pageOpen)
        flow.update(empty.copy(key = null), uncovered = true)
        assertFalse(flow.pageOpen)
        flow.update(empty, uncovered = false)
        assertFalse(flow.pageOpen)
        flow.update(empty, uncovered = true)
        assertTrue(flow.pageOpen)
    }

    @Test fun aComputerThatConnectsUnderAnotherPageWaitsForIt() {
        flow.update(empty, uncovered = true)
        assertNull(flow.update(online, uncovered = false))
        assertTrue(flow.pageOpen)
        assertEquals("mac", flow.connectedMachineId)
        flow.update(online, uncovered = true)
        flow.finish()
        assertFalse(flow.pageOpen)
        assertNull("New Session already follows, so nothing is announced", flow.update(online, uncovered = false))
    }

    @Test fun aRegisteredComputerThatIsOfflineKeepsThePageWaiting() {
        flow.update(empty, uncovered = true)
        flow.update(empty.copy(hasMachines = true), uncovered = true)
        assertTrue(flow.pageOpen)
        assertNull(flow.connectedMachineId)
    }

    @Test fun aReportedComputerStillHandsOverAfterGoingOffline() {
        val offline = online.copy(onlineMachineId = null)
        flow.update(empty, uncovered = true)
        flow.update(online, uncovered = false)
        flow.update(offline, uncovered = true)
        assertNull("Nobody saw it connect under the other page", flow.connectedMachineId)
        flow.update(online, uncovered = true)
        flow.update(offline, uncovered = true)
        assertEquals("mac", flow.connectedMachineId)
        flow.update(empty, uncovered = true)
        assertNull("Removed from the workspace", flow.connectedMachineId)
    }

    @Test fun aConversationStartedAboveThePageClosesItWithoutAHandover() {
        flow.update(empty, uncovered = true)
        flow.update(online, uncovered = false)
        assertNull(flow.update(online.copy(hasChats = true), uncovered = false))
        assertFalse(flow.pageOpen)
        assertNull(flow.update(online.copy(hasChats = true), uncovered = true))
        assertFalse(flow.pageOpen)
    }

    @Test fun afterLaterTheGuideReopensThePageAndTheComputerIsOnlyAnnounced() {
        flow.update(empty, uncovered = true)
        flow.later()
        flow.update(empty, uncovered = true)
        assertFalse(flow.pageOpen)
        assertTrue(flow.showsGuide)
        flow.open()
        assertTrue(flow.pageOpen)
        flow.later()
        assertEquals("mac", flow.update(online, uncovered = true))
        assertNull(flow.update(online, uncovered = true))
        assertFalse(flow.showsGuide)
    }

    @Test fun laterBelongsToOneAccountAndWorkspace() {
        flow.update(empty, uncovered = true)
        flow.later()
        flow.update(empty.copy(key = "user/b"), uncovered = true)
        assertTrue(flow.pageOpen)
        flow.update(empty, uncovered = true)
        assertFalse(flow.pageOpen)
        assertTrue(flow.showsGuide)
    }
}
