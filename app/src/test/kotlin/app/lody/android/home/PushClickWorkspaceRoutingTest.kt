package app.lody.android.home

import app.lody.android.home.PushClickWorkspaceRouting.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PushClickWorkspaceRoutingTest {
    @Test
    fun selectsTargetOnceThenWaitsUntilTheSwitchLands() {
        val first = PushClickWorkspaceRouting.step("ws-locked", "ws-a", null)
        assertEquals(Action.SELECT_TARGET, first.action)
        // Snapshot updates for ws-a before the switch lands must not re-select or abandon.
        val waiting = PushClickWorkspaceRouting.step("ws-locked", "ws-a", first.progress)
        assertEquals(Action.WAIT, waiting.action)
        val arrived = PushClickWorkspaceRouting.step("ws-locked", "ws-locked", waiting.progress)
        assertEquals(Action.PROCEED, arrived.action)
        // Still on the target (e.g. waiting for the encrypted workspace to unlock): keep the click.
        assertEquals(Action.PROCEED, PushClickWorkspaceRouting.step("ws-locked", "ws-locked", arrived.progress).action)
    }

    @Test
    fun userSwitchingAwayFromLockedTargetAbandonsTheClickInsteadOfReselecting() {
        val select = PushClickWorkspaceRouting.step("ws-locked", "ws-a", null)
        val arrived = PushClickWorkspaceRouting.step("ws-locked", "ws-locked", select.progress)
        val switched = PushClickWorkspaceRouting.step("ws-locked", "ws-b", arrived.progress)
        assertEquals(Action.ABANDON, switched.action)
        assertNull(switched.progress)
        // Switching back to the original workspace is also a manual switch, not a re-select.
        assertEquals(Action.ABANDON, PushClickWorkspaceRouting.step("ws-locked", "ws-a", arrived.progress).action)
    }

    @Test
    fun userSwitchingElsewhereBeforeArrivalAbandonsTheClick() {
        val select = PushClickWorkspaceRouting.step("ws-locked", "ws-a", null)
        assertEquals(Action.ABANDON, PushClickWorkspaceRouting.step("ws-locked", "ws-b", select.progress).action)
    }

    @Test
    fun clickReceivedBeforeAnyWorkspaceLoadedSelectsTargetAgain() {
        val select = PushClickWorkspaceRouting.step("ws-locked", null, null)
        assertEquals(Action.SELECT_TARGET, select.action)
        val restored = PushClickWorkspaceRouting.step("ws-locked", "ws-default", select.progress)
        assertEquals(Action.SELECT_TARGET, restored.action)
        assertEquals(Action.WAIT, PushClickWorkspaceRouting.step("ws-locked", "ws-default", restored.progress).action)
    }
}
