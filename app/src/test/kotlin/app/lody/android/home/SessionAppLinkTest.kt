package app.lody.android.home

import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionAppLinkTest {
    @Test
    fun parsesHttpsLodyConversationUrlsAndTabTargets() {
        val plain = SessionAppLinks.parse("https://lody.ai/my-team/sessions/sess_123")
        assertEquals("my-team", plain?.workspace)
        assertEquals("sess_123", plain?.sessionId)
        assertEquals("https://lody.ai/my-team/sessions/sess_123", plain?.fallbackUrl)

        val trailing = SessionAppLinks.parse("https://lody.ai/my-team/sessions/sess_123/")
        assertEquals("my-team", trailing?.workspace)
        assertEquals("sess_123", trailing?.sessionId)

        val tab = SessionAppLinks.parse("https://lody.ai/my-team/sessions/root_1?tab=session:child_2&utm_source=slack#msg")
        assertEquals("my-team", tab?.workspace)
        assertEquals("child_2", tab?.sessionId)

        val draftTab = SessionAppLinks.parse("https://lody.ai/my-team/sessions/root_1?tab=draft:abc")
        assertEquals("root_1", draftTab?.sessionId)

        val upperHost = SessionAppLinks.parse("https://LODY.AI/my-team/sessions/sess-1?pr=42")
        assertEquals("my-team", upperHost?.workspace)
        assertEquals("sess-1", upperHost?.sessionId)
    }

    @Test
    fun rejectsNonConversationAndReservedLodyUrls() {
        val rejected = listOf(
            "http://lody.ai/my-team/sessions/sess_123",
            "https://www.lody.ai/my-team/sessions/sess_123",
            "https://lody.ai:443/my-team/sessions/sess_123",
            "https://user:pass@lody.ai/my-team/sessions/sess_123",
            "https://lody.ai/",
            "https://lody.ai/docs/sessions/sess_123",
            "https://lody.ai/zh/sessions/sess_123",
            "https://lody.ai/recovery/sessions/sess_123",
            "https://lody.ai/invite/abc",
            "https://lody.ai/my-team/today",
            "https://lody.ai/my-team/sessions/",
            "https://lody.ai/sessions/sess_123",
            "https://lody.ai/my-team/sessions/sess_123/extra",
            "https://lody.ai/my-team/sessions/a%2Fb",
            "https://lody.ai/my-team/sessions/..",
        )
        for (url in rejected) {
            assertNull("Expected rejection for $url", SessionAppLinks.parse(url))
        }
        assertTrue(SessionAppLinks.isWebFallbackCandidate("https://lody.ai/docs/sessions/sess_123"))
        assertFalse(SessionAppLinks.isWebFallbackCandidate("https://evil.example/docs/sessions/sess_123"))
        assertFalse(SessionAppLinks.isWebFallbackCandidate("http://lody.ai/docs/sessions/sess_123"))
        assertFalse(SessionAppLinks.isWebFallbackCandidate("https://lody.ai:443/docs/sessions/sess_123"))
    }

    @Test
    fun parsesCanonicalAndLegacyLodySchemeSessionLinks() {
        val canonical = SessionAppLinks.parse("lody://session/s_1?workspace=ws_1")
        assertEquals("ws_1", canonical?.workspace)
        assertEquals("s_1", canonical?.sessionId)
        assertNull(canonical?.fallbackUrl)

        val canonicalTab = SessionAppLinks.parse("lody://session/s_1?workspace=ws_1&tab=s_2")
        assertEquals("ws_1", canonicalTab?.workspace)
        assertEquals("s_2", canonicalTab?.sessionId)

        val workspaceless = SessionAppLinks.parse("lody://session/s_1")
        assertNull(workspaceless?.workspace)
        assertEquals("s_1", workspaceless?.sessionId)

        val legacy = SessionAppLinks.parse("lody://team/sessions/s-1")
        assertEquals("team", legacy?.workspace)
        assertEquals("s-1", legacy?.sessionId)

        for (bad in listOf(
            "lody://session/s_1?workspace=ws_1&workspace=ws_2",
            "lody://session/s_1?workspace=ws_1&unknown=1",
            "lody://session/s_1#frag",
            "lody://session/a%20b?workspace=ws_1",
            "lody://session/",
        )) {
            assertNull("Expected rejection for $bad", SessionAppLinks.parse(bad))
        }
    }

    @Test
    fun resolverSwitchesWorkspaceBlocksE2eeAndWaitsWhileConnecting() {
        val plain = Workspace("w-plain", "Plain", null, "Team-One", WorkspaceContentMode.PLAINTEXT)
        val e2ee = Workspace("w-e2ee", "Secret", null, "Secret", WorkspaceContentMode.E2EE)
        val unknown = Workspace("w-unknown", "Pending", null, "Pending", WorkspaceContentMode.UNKNOWN)
        val link = SessionAppLinks.parse("https://lody.ai/team-one/sessions/s-1")!!

        // Waits while auth is busy
        assertEquals(
            SessionRouteDecision.Wait,
            SessionRouteResolver.resolve(
                link,
                SessionRouteResolver.Context(false, listOf(plain), null, true, false, emptySet()),
            ),
        )

        // Switches workspace on case-insensitive slug match
        assertEquals(
            SessionRouteDecision.SwitchWorkspace(plain),
            SessionRouteResolver.resolve(
                link,
                SessionRouteResolver.Context(true, listOf(plain, e2ee), "w-e2ee", false, true, emptySet()),
            ),
        )

        // Opens immediately when session is present in snapshot
        assertEquals(
            SessionRouteDecision.OpenSession("s-1"),
            SessionRouteResolver.resolve(
                link,
                SessionRouteResolver.Context(true, listOf(plain, e2ee), "w-plain", false, true, setOf("s-1")),
            ),
        )

        // Waits while catalog is still syncing
        assertEquals(
            SessionRouteDecision.Wait,
            SessionRouteResolver.resolve(
                link,
                SessionRouteResolver.Context(true, listOf(plain), "w-plain", true, false, emptySet()),
            ),
        )

        // Discards when live catalog does not contain the session
        assertEquals(
            SessionRouteDecision.Discard(SessionRouteFailure.SESSION_MISSING),
            SessionRouteResolver.resolve(
                link,
                SessionRouteResolver.Context(true, listOf(plain), "w-plain", false, true, setOf("other")),
            ),
        )

        // Rejects E2EE workspaces immediately instead of hanging
        val e2eeLink = SessionAppLinks.parse("https://lody.ai/secret/sessions/s-9")!!
        assertEquals(
            SessionRouteDecision.Discard(SessionRouteFailure.ENCRYPTED_WORKSPACE),
            SessionRouteResolver.resolve(
                e2eeLink,
                SessionRouteResolver.Context(true, listOf(plain, e2ee), "w-plain", false, true, emptySet()),
            ),
        )

        // Waits when workspace mode is still UNKNOWN on the selected workspace
        val unknownLink = SessionAppLinks.parse("https://lody.ai/pending/sessions/s-2")!!
        assertEquals(
            SessionRouteDecision.Wait,
            SessionRouteResolver.resolve(
                unknownLink,
                SessionRouteResolver.Context(true, listOf(unknown), "w-unknown", false, false, emptySet()),
            ),
        )

        // Missing workspace never falls back to current workspace
        val foreignLink = SessionAppLinks.parse("https://lody.ai/other-org/sessions/s-1")!!
        assertEquals(
            SessionRouteDecision.Discard(SessionRouteFailure.NO_WORKSPACE),
            SessionRouteResolver.resolve(
                foreignLink,
                SessionRouteResolver.Context(true, listOf(plain), "w-plain", false, true, setOf("s-1")),
            ),
        )

        // Workspace-less lody://session/<id> resolves only in the currently selected workspace
        val currentOnly = SessionAppLinks.parse("lody://session/s-1")!!
        assertEquals(
            SessionRouteDecision.OpenSession("s-1"),
            SessionRouteResolver.resolve(
                currentOnly,
                SessionRouteResolver.Context(true, listOf(plain), "w-plain", false, true, setOf("s-1")),
            ),
        )
    }
}
