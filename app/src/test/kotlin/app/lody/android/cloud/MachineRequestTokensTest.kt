package app.lody.android.cloud

import app.lody.android.auth.Credential
import app.lody.android.chat.GitHubHttp
import app.lody.android.runtime.MachineTokenOperation
import app.lody.android.runtime.MachineTokenResult
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.runBlocking
import java.util.Base64
import org.json.JSONArray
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

    @Test fun directoryAndIdentityPreserveAuthRefusalsWithoutLeakingResponses() = runBlocking {
        for (status in listOf(401, 403)) {
            val denied = MachineRequestTokens(GitHubHttp { _, _, _, _ -> status to "private response" })
            for (operation in listOf(MachineTokenOperation.RpcContext, MachineTokenOperation.RpcIdentity)) {
                assertEquals(
                    MachineTokenResult.Refused(status),
                    denied.mint(Credential("native"), scope, operation, intent()),
                )
            }
            val queryDenied = MachineRequestTokens(GitHubHttp { method, _, _, _ ->
                if (method == "GET") 200 to """{"token":"jwt"}""" else status to "private response"
            })
            assertEquals(
                MachineTokenResult.Refused(status),
                queryDenied.mint(Credential("native"), scope, MachineTokenOperation.RpcContext, intent()),
            )
        }
        val offline = MachineRequestTokens(GitHubHttp { _, _, _, _ -> 503 to "offline" })
        assertThrows(MachineRequestTokens.Failure::class.java) {
            runBlocking { offline.mint(Credential("native"), scope, MachineTokenOperation.RpcContext, intent()) }
        }
        Unit
    }

    @Test fun ordinaryReadsKeepTeammateAndNullContextRowsWithoutV3ContextAndRequireScopedIdentity() = runBlocking {
        val context = JSONObject().put("hostInstance", "a".repeat(32))
        var owner = false
        var advertised: Any? = null
        var includeContextField = false
        var subject = "account"
        val tokens = MachineRequestTokens(GitHubHttp { _, url, credential, body ->
            when {
                url.endsWith("/api/auth/convex/token") -> 200 to """{"token":"native-jwt"}"""
                url.endsWith("/api/query") -> {
                    assertEquals("native-jwt", credential)
                    assertEquals("machines:listSessionAccess", body?.getString("path"))
                    val row = JSONObject().put("machineId", "machine").put("canManage", owner)
                    if (includeContextField) row.put("codeCollabV3StreamsContext", advertised ?: JSONObject.NULL)
                    200 to JSONObject().put("status", "success").put("value", JSONArray().put(row)).toString()
                }
                else -> {
                    assertEquals(true, url.endsWith("/api/rpc/identity"))
                    val claims = """{"workspaceId":"workspace","subjectUserId":"$subject"}"""
                    val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(claims.toByteArray())
                    200 to JSONObject().put("grantToken", "rpc-identity-v1.$payload.signature")
                        .put("replyRootKey", "ephemeral").put("token", "excluded").toString()
                }
            }
        })
        suspend fun mint(operation: MachineTokenOperation) =
            (tokens.mint(Credential("native"), scope, operation, intent()) as MachineTokenResult.Token).value
        suspend fun directory() = JSONObject(mint(MachineTokenOperation.RpcContext)).getJSONArray("machines")

        // Teammate row (canManage == false) stays in directory without v3 context even if server attaches one.
        owner = false
        includeContextField = true
        advertised = context
        val teammate = directory()
        assertEquals(1, teammate.length())
        assertEquals("machine", teammate.getJSONObject(0).getString("machineId"))
        assertEquals(false, teammate.getJSONObject(0).has("context"))

        // Teammate row with JSONObject.NULL context also succeeds without context.
        advertised = JSONObject.NULL
        val teammateNull = directory()
        assertEquals(1, teammateNull.length())
        assertEquals("machine", teammateNull.getJSONObject(0).getString("machineId"))
        assertEquals(false, teammateNull.getJSONObject(0).has("context"))

        // Owner row without context field stays in directory without v3 context.
        owner = true
        includeContextField = false
        val legacy = directory().getJSONObject(0)
        assertEquals("machine", legacy.getString("machineId"))
        assertEquals(false, legacy.has("context"))

        // Owner row with explicit JSONObject.NULL context does not crash and omits context.
        includeContextField = true
        advertised = JSONObject.NULL
        val ownerNull = directory().getJSONObject(0)
        assertEquals("machine", ownerNull.getString("machineId"))
        assertEquals(false, ownerNull.has("context"))

        // Owner row with non-object context is rejected as invalid_context.
        for (invalidValue in listOf<Any>("not-an-object", 42, true, JSONArray().put("x"))) {
            advertised = invalidValue
            assertThrows(MachineRequestTokens.Failure::class.java) {
                runBlocking { directory() }
            }
        }

        // Owner row with object context preserves v3 context.
        advertised = context
        assertEquals(context.toString(), directory().getJSONObject(0).getJSONObject("context").toString())

        val identity = JSONObject(mint(MachineTokenOperation.RpcIdentity))
        assertEquals("ephemeral", identity.getString("replyRootKey"))
        assertEquals(false, identity.has("token"))
        subject = "someone-else"
        assertThrows(MachineRequestTokens.Failure::class.java) {
            runBlocking { mint(MachineTokenOperation.RpcIdentity) }
        }
        Unit
    }
}
