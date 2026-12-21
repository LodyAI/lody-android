package app.lody.android.notifications

import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Protected assumption: a push for an encrypted workspace shows decrypted text only when the
 * installed subkey opens the frame for exactly this recipient and event; every other case
 * shows the relay's generic fallback and never plaintext. Vectors come from the public
 * e2ee-core reference implementation (formats spec §12.1).
 */
class SealedNotificationTest {
    private val vector = JSONObject(javaClass.getResource("/notification-v1-vector.json")!!.readText())
    private val genesis = vector.getString("genesis")
    private val recipient = vector.getString("recipientUserId")
    private val eventId = vector.getString("eventId")
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun case(name: String) = vector.getJSONObject("cases").getJSONObject(name)

    private class Keys(private val rows: List<Triple<String, Long, ByteArray>>) : SealedNotificationKeys {
        override fun candidates(epoch: Long) = rows.filter { it.second == epoch }.map { it.first to it.third }
        override fun put(genesisHex: String, epoch: Long, key: ByteArray) = Unit
        override fun replace(genesisHex: String, keys: Map<Long, ByteArray>) = Unit
        override fun remove(genesisHex: String) = Unit
        override fun clear() = Unit
    }

    private fun data(name: String, user: String = recipient, event: String = eventId) = mapOf(
        "recipientUserId" to user, "eventId" to event, "route" to "/lody/sessions/s1",
        "lodySealed" to Base64.getUrlEncoder().withoutPadding().encodeToString(hex(case(name).getString("frame"))),
        "fallbackTitle" to "Lody", "fallbackBody" to "New activity in an encrypted workspace",
    )
    private fun keysFor(name: String) = Keys(listOf(Triple(genesis, case(name).getLong("epoch"), hex(case(name).getString("notificationKey")))))

    @Test fun hChaCha20MatchesRfcDraftVector() {
        val key = ByteArray(32) { it.toByte() }
        val nonce = hex("000000090000004a0000000031415927")
        assertEquals("82413b4227b27bfed30e42508a877d73a0f9e4d58a74a853c12ec41326d3ecdc",
            SealedNotification.hChaCha20(key, nonce).joinToString("") { "%02x".format(it) })
    }

    @Test fun opensReferenceFramesIncludingUnicode() {
        for (name in listOf("ascii", "unicode")) {
            val shown = resolveSealedPush(data(name), recipient, keysFor(name), "Fallback body")!!
            assertTrue(name, shown.decrypted)
            val plain = JSONObject(String(hex(case(name).getString("plaintext")), Charsets.UTF_8))
            assertEquals(plain.getString("title"), shown.title)
            assertEquals(plain.getString("body"), shown.body)
        }
    }

    @Test fun fallsBackWhenKeyMissingOrWrongEventOrTampered() {
        val missing = resolveSealedPush(data("ascii"), recipient, Keys(emptyList()), "Fallback body")!!
        val replayed = resolveSealedPush(data("ascii", event = "other-event"), recipient, keysFor("ascii"), "Fallback body")!!
        val tampered = data("ascii").toMutableMap().also {
            val raw = Base64.getUrlDecoder().decode(it["lodySealed"]); raw[80] = (raw[80].toInt() xor 1).toByte()
            it["lodySealed"] = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        }
        for (shown in listOf(missing, replayed, resolveSealedPush(tampered, recipient, keysFor("ascii"), "Fallback body")!!)) {
            assertFalse(shown.decrypted)
            assertEquals("New activity in an encrypted workspace", shown.body)
        }
    }

    @Test fun neverDisplaysForAnotherAccount() {
        assertNull(resolveSealedPush(data("ascii"), "someone-else", keysFor("ascii"), "Fallback body"))
        assertNull(resolveSealedPush(data("ascii"), null, keysFor("ascii"), "Fallback body"))
    }

    @Test fun decryptedTextAlwaysCarriesGenericLockScreenVersion() {
        // No app toggle: decrypted text is always VISIBILITY_PRIVATE with the relay's generic text,
        // so Android's own lock-screen privacy setting decides whether the plaintext is shown.
        val shown = resolveSealedPush(data("ascii"), recipient, keysFor("ascii"), "Fallback body")!!
        val lock = shown.lockScreenPublicVersion()!!
        assertNotEquals(shown.body, lock.second)
        assertEquals(shown.publicTitle to shown.publicBody, lock)
        assertNull(resolveSealedPush(data("ascii"), recipient, Keys(emptyList()), "Fallback body")!!.lockScreenPublicVersion())
    }
}
