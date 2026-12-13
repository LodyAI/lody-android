package app.lody.android.cloud

import app.lody.android.auth.Credential
import app.lody.android.chat.GitHubHttp
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MachineRequestTokensTest {
    private val scope = RuntimeScope("account", "workspace")
    private fun previewIntent(workspaceId: String = "workspace") = JSONObject()
        .put("workspaceId", workspaceId)
        .put("machineId", "machine")
        .put("sessionId", "session")

    @Test fun mintsPreviewTokenForVerifiedAccountAndWorkspace() = runBlocking {
        val token = MachineRequestTokens(GitHubHttp { _, url, _, _ ->
            assertEquals(true, url.endsWith("/api/session-preview/request-token"))
            200 to JSONObject()
                .put("requesterUserId", "account")
                .put("requestToken", "scoped-preview-token")
                .toString()
        }).mint(Credential("token"), scope, "previewToken", previewIntent())
        assertEquals("scoped-preview-token", token)
    }

    @Test fun mintsAutomationTokenForVerifiedAccountAndWorkspace() = runBlocking {
        val token = MachineRequestTokens(GitHubHttp { _, url, _, _ ->
            assertEquals(true, url.endsWith("/api/session-automation/request-token"))
            200 to JSONObject()
                .put("requesterUserId", "account")
                .put("requestToken", "scoped-automation-token")
                .toString()
        }).mint(Credential("token"), scope, "automationToken", previewIntent())
        assertEquals("scoped-automation-token", token)
    }

    @Test fun refusedPreviewTokenReturnsHttpStatus() = runBlocking {
        val status = MachineRequestTokens(GitHubHttp { _, _, _, _ ->
            403 to "Forbidden"
        }).mint(Credential("token"), scope, "previewToken", previewIntent())
        assertEquals(403, status)
    }

    @Test fun rejectsLegacyHistoryTokenAndWrongWorkspace() {
        val tokens = MachineRequestTokens(GitHubHttp { _, _, _, _ ->
            throw AssertionError("HTTP must not be called")
        })
        assertThrows(MachineRequestTokens.Failure::class.java) {
            runBlocking { tokens.mint(Credential("token"), scope, "historyToken", previewIntent()) }
        }
        assertThrows(MachineRequestTokens.Failure::class.java) {
            runBlocking { tokens.mint(Credential("token"), scope, "previewToken", previewIntent("other")) }
        }
    }
}
