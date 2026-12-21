package app.lody.android.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactSessionRouteTest {
    @Test
    fun e2eeFlowOutranksAnOpenChatAndClosesBackToIt() {
        // A chat is open when an invite link arrives: the invite screen must show, not the chat.
        val route = CompactSessionRoute.route(selectedId = "session-1", e2eeFlowOpen = true, creatingSession = false, creatingWorkspace = false)
        assertEquals(CompactSessionRoute.E2EE_FLOW, route)
        assertEquals("session-1", CompactSessionRoute.backTarget(route, "session-1"))
        assertTrue(CompactSessionRoute.isPop(CompactSessionRoute.E2EE_FLOW, "session-1"))
        // Once the flow closes, the same chat is shown again.
        assertEquals("session-1", CompactSessionRoute.route("session-1", e2eeFlowOpen = false, creatingSession = false, creatingWorkspace = false))
        assertFalse(CompactSessionRoute.isPop("session-1", CompactSessionRoute.E2EE_FLOW))
    }

    @Test
    fun otherRoutesKeepTheirOrder() {
        assertEquals(CompactSessionRoute.E2EE_FLOW, CompactSessionRoute.route(null, true, creatingSession = true, creatingWorkspace = false))
        assertEquals("s", CompactSessionRoute.route("s", false, creatingSession = true, creatingWorkspace = false))
        assertEquals(CompactSessionRoute.CREATE, CompactSessionRoute.route(null, false, creatingSession = true, creatingWorkspace = false))
        assertEquals(CompactSessionRoute.CREATE_WORKSPACE, CompactSessionRoute.route(null, false, creatingSession = false, creatingWorkspace = true))
        assertEquals(CompactSessionRoute.HOME, CompactSessionRoute.route(null, false, creatingSession = false, creatingWorkspace = false))
        assertNull(CompactSessionRoute.backTarget(CompactSessionRoute.HOME, null))
        assertEquals(CompactSessionRoute.HOME, CompactSessionRoute.backTarget(CompactSessionRoute.E2EE_FLOW, null))
        assertEquals(CompactSessionRoute.HOME, CompactSessionRoute.backTarget("s", "s"))
    }
}
