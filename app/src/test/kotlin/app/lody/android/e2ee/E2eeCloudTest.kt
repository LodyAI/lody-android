package app.lody.android.e2ee

import app.lody.android.auth.Credential
import app.lody.android.chat.GitHubHttp
import app.lody.android.cloud.ConvexCloud
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class E2eeCloudTest {
    private val credential = Credential("session-token")

    private class Recorder(val replies: ArrayDeque<Pair<Int, String>> = ArrayDeque()) : GitHubHttp {
        val urls = mutableListOf<String>()
        override suspend fun request(method: String, url: String, token: String, body: JSONObject?): Pair<Int, String> {
            urls += url
            return replies.removeFirstOrNull() ?: (500 to "{}")
        }
    }

    private fun executor(http: Recorder) = E2eeCloudExecutor(ConvexCloud(reads = http, writes = http), origin = "https://site.example")

    @Test fun onlyTheNamedFunctionsOfTheMatchingKindAreReachable() {
        assertTrue(E2eeCloud.isAllowedConvexCall("query", "e2eeWorkspaces:describe"))
        assertTrue(E2eeCloud.isAllowedConvexCall("action", "e2eeWorkspaces:create"))
        assertFalse("kind must match", E2eeCloud.isAllowedConvexCall("query", "e2eeWorkspaces:create"))
        assertFalse(E2eeCloud.isAllowedConvexCall("action", "organizations:remove"))
        assertFalse(E2eeCloud.isAllowedConvexCall("mutation", "e2eeWorkspaces:describe"))
    }

    @Test fun aRefusedPathNeverReachesTheNetwork() = runTest {
        val http = Recorder()
        val reply = executor(http).execute(credential, JSONObject("""{"transport":"convex","kind":"action","path":"billing:charge","args":{}}"""))
        assertFalse(reply.getBoolean("ok"))
        assertEquals("e2ee_path_not_allowed", reply.getString("errorCode"))
        assertEquals(403, reply.getInt("status"))
        assertTrue(http.urls.isEmpty())
    }

    @Test fun anAllowedCallReturnsTheValueAndAFailureReturnsOnlyASanitizedCode() = runTest {
        val http = Recorder(ArrayDeque(listOf(
            200 to """{"token":"jwt"}""", 200 to """{"status":"success","value":{"genesisHash":"abc"}}""",
            200 to """{"token":"jwt"}""", 200 to """{"status":"error","errorMessage":"Uncaught Error: E2EE_STALE_EPOCH at secret/path","errorData":"E2EE_STALE_EPOCH"}""",
        )))
        val call = JSONObject("""{"transport":"convex","kind":"query","path":"e2eeWorkspaces:describe","workspaceId":"w_1","args":{"workspaceId":"w_1"}}""")
        val ok = executor(http).execute(credential, call)
        assertTrue(ok.getBoolean("ok"))
        assertEquals("abc", ok.getJSONObject("value").getString("genesisHash"))
        val failed = executor(http).execute(credential, call)
        assertFalse(failed.getBoolean("ok"))
        assertEquals("e2ee_stale_epoch", failed.getString("errorCode"))
        assertFalse(failed.toString().contains("secret"))
    }

    @Test fun anUnauthorizedReplyIsReportedAsSuch() = runTest {
        val reply = executor(Recorder(ArrayDeque(listOf(401 to "{}")))).execute(credential,
            JSONObject("""{"transport":"convex","kind":"mutation","path":"e2eeMailbox:put","args":{}}"""))
        assertEquals(401, reply.getInt("status"))
        assertEquals("unauthorized", reply.getString("errorCode"))
    }

    @Test fun snapshotRequestsNameOneCheckpointObjectOnTheSiteOrigin() {
        val digest = "a".repeat(64)
        assertEquals("https://site.example/e2ee/workspaces/w_1/snapshots/$digest/manifest",
            E2eeCloud.snapshotUrl("https://site.example", "w_1", digest, "manifest", null))
        assertEquals("https://site.example/e2ee/workspaces/w_1/snapshots/$digest/chunks/3",
            E2eeCloud.snapshotUrl("https://site.example", "w_1", digest, "chunk", 3))
        assertNull(E2eeCloud.snapshotUrl("https://site.example", "w_1", digest, "manifest", 0))
        assertNull(E2eeCloud.snapshotUrl("https://site.example", "w_1", digest, "chunk", null))
        assertNull(E2eeCloud.snapshotUrl("https://site.example", "w_1", digest, "chunk", -1))
        assertNull(E2eeCloud.snapshotUrl("https://site.example", "../x", digest, "manifest", null))
        assertNull(E2eeCloud.snapshotUrl("https://site.example", "w_1", "A".repeat(64), "manifest", null))
        assertNull(E2eeCloud.snapshotUrl("http://site.example", "w_1", digest, "manifest", null))
    }
}
