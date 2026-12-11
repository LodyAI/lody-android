package app.lody.android.e2ee

import app.lody.android.auth.Credential
import app.lody.android.cloud.ConvexCloud
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

class E2eeHostTest {
    private lateinit var directory: File
    private val scope = RuntimeScope("acct", "ws")
    private val identity = object : CustodySealer {
        override fun seal(plain: ByteArray, binding: ByteArray) = plain
        override fun open(sealed: ByteArray, binding: ByteArray) = sealed
        override fun destroy() = Unit
    }

    @Before fun setUp() { directory = java.nio.file.Files.createTempDirectory("e2ee-host").toFile() }
    @After fun tearDown() { directory.deleteRecursively() }

    private fun host(verified: MutableList<RuntimeScope> = mutableListOf()) = AndroidE2eeHost(
        E2eeCustody(directory, identity), E2eeCloudExecutor(ConvexCloud(), origin = "https://site.example"),
    ) { scope, block -> verified += scope; block(Credential("t")) }

    @Test fun aRuntimeCannotTouchAnotherAccountsKeys() = runTest {
        val reply = host().call(scope, "e2eeCustody", JSONObject("""{"operation":"getOrCreateKek","accountId":"someone-else"}"""))
        assertFalse(reply.getBoolean("ok"))
        assertFalse(reply.has("keyBase64"))
    }

    @Test fun slotsRoundTripAsBase64AndAnAbsentSlotIsOkWithoutData() = runTest {
        val host = host()
        val data = java.util.Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3))
        host.call(scope, "e2eeCustody", JSONObject("""{"operation":"writeSlot","accountId":"acct","workspaceId":"ws","slot":"s","dataBase64":"$data"}"""))
        val read = host.call(scope, "e2eeCustody", JSONObject("""{"operation":"readSlot","accountId":"acct","workspaceId":"ws","slot":"s"}"""))
        assertEquals(data, read.getString("dataBase64"))
        val missing = host.call(scope, "e2eeCustody", JSONObject("""{"operation":"readSlot","accountId":"acct","workspaceId":"ws","slot":"none"}"""))
        assertTrue(missing.getBoolean("ok"))
        assertFalse(missing.has("dataBase64"))
    }

    @Test fun passkeysReportUnavailableUntilTheyAreSupportedAndNothingElseIsAnswered() = runTest {
        val host = host()
        val available = host.call(scope, "e2eePasskey", JSONObject("""{"operation":"available"}"""))
        assertTrue(available.getBoolean("ok"))
        assertFalse(available.getBoolean("available"))
        assertFalse(host.call(scope, "e2eePasskey", JSONObject("""{"operation":"register"}""")).getBoolean("ok"))
        assertThrows(E2eeCustodyException::class.java) { kotlinx.coroutines.runBlocking { host.call(scope, "repoStorage", JSONObject()) } }
    }

    @Test fun cloudCallsRunOnlyForTheVerifiedScope() = runTest {
        val verified = mutableListOf<RuntimeScope>()
        host(verified).call(scope, "e2eeCloud", JSONObject("""{"transport":"convex","kind":"action","path":"nope:nope","args":{}}"""))
        assertEquals(listOf(scope), verified)
    }

    @Test fun replyPartsNeverSplitACharacter() {
        val text = "a".repeat(5) + "😀".repeat(10)
        val parts = E2eeReplyParts.split(text, 6)
        assertEquals(text, parts.joinToString(""))
        assertTrue(parts.all { part -> part.isEmpty() || !Character.isHighSurrogate(part.last()) })
        assertTrue(parts.all { it.length <= 6 })
        assertEquals(listOf("short"), E2eeReplyParts.split("short"))
    }
}
