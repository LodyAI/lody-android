package app.lody.android.cloud

import app.lody.android.auth.Credential
import app.lody.android.chat.GitHubHttp
import app.lody.android.runtime.MachineTokenOperation
import app.lody.android.runtime.MachineTokenResult
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class MachineRequestTokensTest {
    private val scope = RuntimeScope("account", "workspace")
    private fun intent(workspaceId: String = "workspace") = JSONObject()
        .put("workspaceId", workspaceId)
        .put("machineId", "machine")
        .put("sessionId", "session")

    @Test fun mintsPreviewAndAutomationTokensForVerifiedAccountAndWorkspace() = runBlocking {
        val preview = MachineRequestTokens(GitHubHttp { _, url, _, _ ->
            assertEquals(true, url.endsWith("/api/session-preview/request-token"))
            200 to JSONObject()
                .put("requesterUserId", "account")
                .put("requestToken", "scoped-preview-token")
                .toString()
        }).mint(Credential("token"), scope, MachineTokenOperation.PreviewToken, intent())
        assertEquals(MachineTokenResult.Token("scoped-preview-token"), preview)

        val automation = MachineRequestTokens(GitHubHttp { _, url, _, _ ->
            assertEquals(true, url.endsWith("/api/session-automation/request-token"))
            200 to JSONObject()
                .put("requesterUserId", "account")
                .put("requestToken", "scoped-automation-token")
                .toString()
        }).mint(Credential("token"), scope, MachineTokenOperation.AutomationToken, intent())
        assertEquals(MachineTokenResult.Token("scoped-automation-token"), automation)
    }

    @Test fun refusedTokenReturnsHttpStatus() = runBlocking {
        val result = MachineRequestTokens(GitHubHttp { _, _, _, _ ->
            403 to "Forbidden"
        }).mint(Credential("token"), scope, MachineTokenOperation.AutomationToken, intent())
        assertEquals(MachineTokenResult.Refused(403), result)
    }

    @Test fun rejectsUnsupportedWireOperationsWrongWorkspaceMismatchAndMalformedTokens() {
        assertNull(MachineTokenOperation.fromWire("historyToken"))

        val noHttp = MachineRequestTokens(GitHubHttp { _, _, _, _ ->
            throw AssertionError("HTTP must not be called")
        })
        assertThrows(MachineRequestTokens.Failure::class.java) {
            runBlocking { noHttp.mint(Credential("token"), scope, MachineTokenOperation.PreviewToken, intent("other")) }
        }

        val mismatch = MachineRequestTokens(GitHubHttp { _, _, _, _ ->
            200 to JSONObject().put("requesterUserId", "someone-else").put("requestToken", "tok").toString()
        })
        assertThrows(MachineRequestTokens.Failure::class.java) {
            runBlocking { mismatch.mint(Credential("token"), scope, MachineTokenOperation.AutomationToken, intent()) }
        }

        val emptyToken = MachineRequestTokens(GitHubHttp { _, _, _, _ ->
            200 to JSONObject().put("requesterUserId", "account").put("requestToken", "").toString()
        })
        assertThrows(MachineRequestTokens.Failure::class.java) {
            runBlocking { emptyToken.mint(Credential("token"), scope, MachineTokenOperation.AutomationToken, intent()) }
        }

        val oversizedToken = MachineRequestTokens(GitHubHttp { _, _, _, _ ->
            200 to JSONObject().put("requesterUserId", "account").put("requestToken", "x".repeat(8193)).toString()
        })
        assertThrows(MachineRequestTokens.Failure::class.java) {
            runBlocking { oversizedToken.mint(Credential("token"), scope, MachineTokenOperation.AutomationToken, intent()) }
        }
    }
}
