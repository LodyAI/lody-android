package app.lody.android.e2ee

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class E2eeCustodyTest {
    /** Same sealing contract as the Keystore sealer, with a key the JVM can hold. */
    private class TestSealer : CustodySealer {
        private val key = SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES")
        override fun seal(plain: ByteArray, binding: ByteArray): ByteArray {
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)); updateAAD(binding) }
            return iv + cipher.doFinal(plain)
        }
        override fun open(sealed: ByteArray, binding: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed.copyOfRange(0, 12))); updateAAD(binding) }
            return cipher.doFinal(sealed, 12, sealed.size - 12)
        }
        override fun destroy() = Unit
    }

    private lateinit var directory: File
    private val sealer = TestSealer()
    private fun custody() = E2eeCustody(directory, sealer)

    @Before fun setUp() { directory = java.nio.file.Files.createTempDirectory("e2ee-custody").toFile() }
    @After fun tearDown() { directory.deleteRecursively() }

    @Test fun keyEncryptionKeyIsCreatedOnceAndSurvivesRestart() {
        val first = custody().getOrCreateKek("acct")
        assertEquals(32, first.size)
        assertArrayEquals(first, custody().getOrCreateKek("acct"))
        assertFalse(first.contentEquals(custody().getOrCreateKek("other")))
    }

    @Test fun slotsAreScopedByAccountAndWorkspace() {
        val store = custody()
        store.writeSlot("acct", "ws", "identity", byteArrayOf(1, 2, 3))
        store.writeSlot("acct", null, "identity", byteArrayOf(9))
        assertArrayEquals(byteArrayOf(1, 2, 3), store.readSlot("acct", "ws", "identity"))
        assertArrayEquals(byteArrayOf(9), store.readSlot("acct", null, "identity"))
        assertNull(store.readSlot("acct", "other-ws", "identity"))
        assertNull(store.readSlot("someone-else", "ws", "identity"))
    }

    @Test fun clearingAWorkspaceKeepsTheRestAndClearingTheAccountRemovesTheKey() {
        val store = custody()
        val kek = store.getOrCreateKek("acct")
        store.writeSlot("acct", "w1", "s", byteArrayOf(1))
        store.writeSlot("acct", "w2", "s", byteArrayOf(2))
        store.clearScope("acct", "w1")
        assertNull(store.readSlot("acct", "w1", "s"))
        assertArrayEquals(byteArrayOf(2), store.readSlot("acct", "w2", "s"))
        assertArrayEquals(kek, store.getOrCreateKek("acct"))
        store.clearScope("acct", null)
        assertNull(store.readSlot("acct", "w2", "s"))
        assertFalse(kek.contentEquals(custody().getOrCreateKek("acct")))
    }

    @Test fun aSlotThatWasAlteredOrMovedIsAnErrorNeverEmpty() {
        val store = custody()
        store.writeSlot("acct", "ws", "a", byteArrayOf(1, 2, 3))
        store.writeSlot("acct", "ws", "b", byteArrayOf(4))
        val files = directory.listFiles { f -> f.name.endsWith(".sealed") }!!.sortedBy { it.name }
        files[0].copyTo(files[1], overwrite = true)
        val failure = assertThrows(E2eeCustodyException::class.java) {
            store.readSlot("acct", "ws", "a"); store.readSlot("acct", "ws", "b")
        }
        assertEquals("e2ee_custody_unreadable", failure.code)
    }

    @Test fun invalidScopesAndOversizeSlotsAreRefused() {
        val store = custody()
        for (account in listOf("", "a:b", "a/b", "a b")) {
            assertEquals("e2ee_custody_invalid_scope", assertThrows(E2eeCustodyException::class.java) { store.getOrCreateKek(account) }.code)
        }
        for (slot in listOf("", "../x", "a b", "a".repeat(129))) {
            assertEquals("e2ee_custody_invalid_scope", assertThrows(E2eeCustodyException::class.java) { store.readSlot("acct", null, slot) }.code)
        }
        assertEquals("e2ee_custody_too_large", assertThrows(E2eeCustodyException::class.java) {
            store.writeSlot("acct", null, "big", ByteArray(E2eeCustody.MAX_SLOT_BYTES + 1))
        }.code)
        store.writeSlot("acct", null, "max", ByteArray(E2eeCustody.MAX_SLOT_BYTES))
    }
}
