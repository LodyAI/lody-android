package app.lody.android.e2ee

import android.app.Application
import android.os.Build
import android.os.DeadObjectException
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.security.keystore.UserNotAuthenticatedException
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.KeyStoreException
import java.security.ProviderException
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.AEADBadTagException
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class AndroidKeystoreKekCustodyTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun goldenVectorsMatchClientCustodyVectorJsonByteForByte() {
        val stream = javaClass.classLoader!!.getResourceAsStream("e2ee/client-custody-vector.json")
            ?: error("Missing test resource e2ee/client-custody-vector.json")
        val json = JSONObject(stream.bufferedReader().use { it.readText() })
        assertEquals(1, json.getInt("version"))

        val kekBytes = hexDecode(json.getString("kekHex"))
        val kek: SecretKey = SecretKeySpec(kekBytes, "AES")
        val binding = json.getJSONObject("binding")
        val accountId = binding.getString("accountId")
        val workspaceId = binding.getString("workspaceId")
        val genesis = hexDecode(binding.getString("genesisHex"))
        val device = hexDecode(binding.getString("deviceHex"))
        val installationId = binding.getString("installationId")

        val vectors = json.getJSONArray("vectors")
        assertEquals(6, vectors.length())

        for (i in 0 until vectors.length()) {
            val v = vectors.getJSONObject(i)
            val purpose = v.getString("purpose")
            val nonce = hexDecode(v.getString("nonceHex"))
            val plaintext = hexDecode(v.getString("plaintextHex"))
            val expectedAad = hexDecode(v.getString("aadHex"))
            val expectedCiphertext = hexDecode(v.getString("ciphertextHex"))
            val expectedTag = hexDecode(v.getString("tagHex"))
            val expectedBlob = hexDecode(v.getString("blobHex"))

            val actualAad = ClientCustodyAad.encode(
                accountId = accountId,
                workspaceId = workspaceId,
                genesis = genesis,
                device = device,
                installationId = installationId,
                purpose = purpose,
            )
            assertArrayEquals("AAD mismatch for $purpose", expectedAad, actualAad)

            val actualBlob = LocalCustodyWrapV1.wrap(
                key = kek,
                aad = actualAad,
                plaintext = plaintext,
                explicitNonce = nonce,
            )
            assertArrayEquals("Blob mismatch for $purpose", expectedBlob, actualBlob)
            assertEquals(0x01.toByte(), actualBlob[0])
            assertArrayEquals(nonce, actualBlob.copyOfRange(1, 13))
            assertArrayEquals(expectedCiphertext, actualBlob.copyOfRange(13, actualBlob.size - 16))
            assertArrayEquals(expectedTag, actualBlob.copyOfRange(actualBlob.size - 16, actualBlob.size))

            val unwrapped = LocalCustodyWrapV1.unwrap(kek, actualAad, actualBlob)
            assertArrayEquals("Unwrap mismatch for $purpose", plaintext, unwrapped)

            // Cross-purpose / wrong AAD must fail AEAD authentication.
            val wrongAad = actualAad.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 0xFF).toByte() }
            try {
                LocalCustodyWrapV1.unwrap(kek, wrongAad, actualBlob)
                fail("Expected AEADBadTagException for wrong AAD ($purpose)")
            } catch (_: AEADBadTagException) {
                // Expected
            }
        }
    }

    @Test
    fun keyGenSpecPolicyNeverSetsUnlockedDeviceRequiredOrBiometrics() {
        val spec = AndroidKeystoreKekCustody.buildKeyGenSpec(
            alias = "test-alias",
            strongBoxBacked = true,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
        )
        assertEquals("test-alias", spec.keystoreAlias)
        assertEquals(256, spec.keySize)
        assertTrue(spec.blockModes.contains(KeyProperties.BLOCK_MODE_GCM))
        assertTrue(spec.encryptionPaddings.contains(KeyProperties.ENCRYPTION_PADDING_NONE))
        assertTrue(spec.isRandomizedEncryptionRequired)
        assertFalse(spec.isUserAuthenticationRequired)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            assertFalse(spec.isUnlockedDeviceRequired)
            assertTrue(spec.isStrongBoxBacked)
        }
    }

    @Test
    fun strongBoxUnavailableFallsBackToTeeAndPassesReadbackProbe() {
        val dir = tempFolder.newFolder("custody-sb")
        val backend = FakeCustodyKeyBackend(
            throwStrongBoxUnavailable = true,
        )
        val custody = AndroidKeystoreKekCustody(
            storageDir = dir,
            storageSuffix = "",
            isUserUnlocked = { true },
            keyBackend = backend,
        )

        val status = custody.ensureKek("acct-1")
        assertTrue("Expected Available, got $status", status is CustodyStatus.Available)
        val available = status as CustodyStatus.Available
        assertFalse(available.strongBoxBacked)
        assertTrue(available.installationId.matches(Regex("[0-9a-f]{64}")))
        assertEquals(1, backend.strongBoxAttempts)
        assertEquals(1, backend.teeAttempts)
        assertTrue(backend.getKeyCalls >= 1)

        val aad = "test-aad".toByteArray()
        val secret = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val wrapped = custody.wrap("acct-1", aad, secret)
        assertEquals(0x01.toByte(), wrapped[0])
        assertArrayEquals(secret, custody.unwrap("acct-1", aad, wrapped))
    }

    @Test
    fun lockedBeforeFirstUnlockFailsNonDestructivelyWithoutTouchingKeystore() {
        val dir = tempFolder.newFolder("custody-bfu")
        val unlocked = AtomicBoolean(true)
        val backend = FakeCustodyKeyBackend()
        val custody = AndroidKeystoreKekCustody(
            storageDir = dir,
            storageSuffix = "",
            isUserUnlocked = { unlocked.get() },
            keyBackend = backend,
        )

        val ready = custody.ensureKek("acct-bfu") as CustodyStatus.Available
        val wrapped = custody.wrap("acct-bfu", "aad".toByteArray(), "secret".toByteArray())
        val callsBeforeLock = backend.totalCalls

        unlocked.set(false)
        assertEquals(CustodyStatus.LockedBeforeFirstUnlock, custody.status("acct-bfu"))
        assertEquals(CustodyStatus.LockedBeforeFirstUnlock, custody.ensureKek("acct-bfu"))
        assertNull(custody.installationId("acct-bfu"))
        assertCustodyError(CustodyError.LockedBeforeFirstUnlock) {
            custody.wrap("acct-bfu", "aad".toByteArray(), "new".toByteArray())
        }
        assertCustodyError(CustodyError.LockedBeforeFirstUnlock) {
            custody.unwrap("acct-bfu", "aad".toByteArray(), wrapped)
        }
        assertCustodyError(CustodyError.LockedBeforeFirstUnlock) {
            custody.deleteAccountCustody("acct-bfu")
        }
        // Keystore was never touched while locked, and key/installation remain intact after unlock.
        assertEquals(callsBeforeLock, backend.totalCalls)
        assertTrue(backend.containsAlias(custody.keyAlias("acct-bfu")))

        unlocked.set(true)
        assertEquals(ready.installationId, (custody.status("acct-bfu") as CustodyStatus.Available).installationId)
        assertArrayEquals("secret".toByteArray(), custody.unwrap("acct-bfu", "aad".toByteArray(), wrapped))
    }

    @Test
    fun residualKeyWithoutMatchingInstallationIdReturnsInstallationMismatchWithoutDeletion() {
        val dir = tempFolder.newFolder("custody-mismatch")
        val backend = FakeCustodyKeyBackend()
        val custody = AndroidKeystoreKekCustody(
            storageDir = dir,
            storageSuffix = "",
            isUserUnlocked = { true },
            keyBackend = backend,
        )
        val alias = custody.keyAlias("acct-reinstall")
        backend.seedOrphanKey(alias)

        assertEquals(CustodyStatus.InstallationMismatch, custody.status("acct-reinstall"))
        assertEquals(CustodyStatus.InstallationMismatch, custody.ensureKek("acct-reinstall"))
        assertCustodyError(CustodyError.InstallationMismatch) {
            custody.wrap("acct-reinstall", "aad".toByteArray(), "secret".toByteArray())
        }
        // Orphaned key must NOT be auto-deleted on mismatch.
        assertTrue(backend.containsAlias(alias))
        assertEquals(0, backend.deleteCalls)
    }

    @Test
    fun transientAndPermanentCryptoErrorsNeverDeleteKeyOrInstallationRecord() {
        val dir = tempFolder.newFolder("custody-nondestructive")
        val backend = FakeCustodyKeyBackend()
        val custody = AndroidKeystoreKekCustody(
            storageDir = dir,
            storageSuffix = "",
            isUserUnlocked = { true },
            keyBackend = backend,
        )
        val ready = custody.ensureKek("acct-nd") as CustodyStatus.Available
        val alias = custody.keyAlias("acct-nd")
        val aad = "aad-1".toByteArray()
        val wrapped = custody.wrap("acct-nd", aad, "payload-bytes".toByteArray())

        // 1. Wrong AAD (AEADBadTagException) -> AuthenticationFailed, key & files intact.
        assertCustodyError(CustodyError.AuthenticationFailed) {
            custody.unwrap("acct-nd", "wrong-aad".toByteArray(), wrapped)
        }
        assertTrue(backend.containsAlias(alias))
        assertNotNull(custody.installationId("acct-nd"))

        // 2. Truncated or wrong-version blob -> InvalidBlob, key & files intact.
        assertCustodyError(CustodyError.InvalidBlob) {
            custody.unwrap("acct-nd", aad, byteArrayOf(0x02) + wrapped.copyOfRange(1, wrapped.size))
        }
        assertCustodyError(CustodyError.InvalidBlob) {
            custody.unwrap("acct-nd", aad, byteArrayOf(0x01, 0x02, 0x03))
        }
        assertTrue(backend.containsAlias(alias))
        assertEquals(0, backend.deleteCalls)

        // 3. Transient Keystore IPC / Provider / KeyStore / UserNotAuthenticated exceptions -> TransientFailure, nothing deleted.
        for (err in listOf(
            ProviderException("keystore daemon busy"),
            KeyStoreException("transient keystore ipc"),
            DeadObjectException(),
            UserNotAuthenticatedException(),
        )) {
            backend.getKeyFailure = err
            assertTrue(custody.status("acct-nd") is CustodyStatus.TransientFailure)
            try {
                custody.unwrap("acct-nd", aad, wrapped)
                fail("Expected CustodyException")
            } catch (ex: CustodyException) {
                assertTrue("Expected TransientFailure for $err, got ${ex.error}", ex.error is CustodyError.TransientFailure)
            }
            assertTrue(backend.containsAlias(alias))
            assertEquals(0, backend.deleteCalls)
            assertTrue(dir.listFiles()?.isNotEmpty() == true)
        }

        // 4. KeyPermanentlyInvalidatedException -> PermanentlyInvalidated, still non-destructive!
        backend.getKeyFailure = KeyPermanentlyInvalidatedException("biometric/lockscreen reset")
        assertEquals(CustodyStatus.PermanentlyInvalidated, custody.status("acct-nd"))
        assertCustodyError(CustodyError.PermanentlyInvalidated) {
            custody.unwrap("acct-nd", aad, wrapped)
        }
        assertTrue(backend.containsAlias(alias))
        assertEquals(0, backend.deleteCalls)

        // Recovery after transient issue clears: original key & wrapped blob still unwrap.
        backend.getKeyFailure = null
        assertEquals(ready.installationId, (custody.status("acct-nd") as CustodyStatus.Available).installationId)
        assertArrayEquals("payload-bytes".toByteArray(), custody.unwrap("acct-nd", aad, wrapped))

        // Explicit deleteAccountCustody removes both account Keystore alias and CE file.
        custody.deleteAccountCustody("acct-nd")
        assertFalse(backend.containsAlias(alias))
        assertNull(custody.installationId("acct-nd"))
        assertEquals(CustodyStatus.Missing, custody.status("acct-nd"))
    }

    @Test
    fun storageSuffixIsolatesCustodyDirectoriesAndAliases() {
        val prodDir = tempFolder.newFolder("custody-prod")
        val devDir = tempFolder.newFolder("custody-dev")
        val backend = FakeCustodyKeyBackend()
        val prod = AndroidKeystoreKekCustody(prodDir, "", { true }, backend)
        val dev = AndroidKeystoreKekCustody(devDir, "-dev", { true }, backend)

        val prodStatus = prod.ensureKek("acct-1") as CustodyStatus.Available
        val devStatus = dev.ensureKek("acct-1") as CustodyStatus.Available
        assertFalse(prod.keyAlias("acct-1") == dev.keyAlias("acct-1"))
        assertFalse(prod.keyAlias("acct-1", "ns", "k1") == dev.keyAlias("acct-1", "ns", "k1"))
        assertFalse(prodStatus.installationId == devStatus.installationId)
    }

    @Test
    fun scopedKeyRotationAndDeletionAcrossTwoWorkspacesKeepsOtherWorkspaceAndInstallationIntact() {
        val dir = tempFolder.newFolder("custody-multi-ws")
        val backend = FakeCustodyKeyBackend()
        val custody = AndroidKeystoreKekCustody(
            storageDir = dir,
            storageSuffix = "",
            isUserUnlocked = { true },
            keyBackend = backend,
        )

        // Length-prefixed SHA-256 alias prevents boundary collisions and stays fixed-length.
        assertFalse(
            custody.keyAlias("acct-1", "ab", "c") == custody.keyAlias("acct-1", "a", "bc"),
        )
        assertFalse(
            custody.keyAlias("acct-1", "ws-A", "k1") == custody.keyAlias("acct-1"),
        )

        val aadA1 = "aad-wsA-old".toByteArray()
        val aadA2 = "aad-wsA-new".toByteArray()
        val aadB = "aad-wsB".toByteArray()
        val secretA1 = "secret-wsA-old".toByteArray()
        val secretA2 = "secret-wsA-new".toByteArray()
        val secretB = "secret-wsB".toByteArray()

        val wrappedA1 = custody.wrap("acct-multi", "ws-A", "oldKeyId", aadA1, secretA1)
        val wrappedB = custody.wrap("acct-multi", "ws-B", "keyB", aadB, secretB)
        val initialInstallationId = custody.installationId("acct-multi")
        assertNotNull(initialInstallationId)

        // Rotate workspace A to newKeyId, then delete oldKeyId.
        val wrappedA2 = custody.wrap("acct-multi", "ws-A", "newKeyId", aadA2, secretA2)
        custody.deleteKek("acct-multi", "ws-A", "oldKeyId")

        // A's newKeyId and B's keyB both still unwrap; account installation marker is intact.
        assertArrayEquals(secretA2, custody.unwrap("acct-multi", "ws-A", "newKeyId", aadA2, wrappedA2))
        assertArrayEquals(secretB, custody.unwrap("acct-multi", "ws-B", "keyB", aadB, wrappedB))
        assertEquals(initialInstallationId, custody.installationId("acct-multi"))
        assertTrue(custody.status("acct-multi") is CustodyStatus.Available)
        assertFalse(backend.containsAlias(custody.keyAlias("acct-multi", "ws-A", "oldKeyId")))
        assertTrue(backend.containsAlias(custody.keyAlias("acct-multi")))

        // Deleting oldKeyId makes old scoped blob unrecoverable without harming anything else.
        try {
            custody.unwrap("acct-multi", "ws-A", "oldKeyId", aadA1, wrappedA1)
            fail("Expected unwrap of deleted oldKeyId to fail")
        } catch (ex: CustodyException) {
            assertTrue(
                ex.error == CustodyError.AuthenticationFailed || ex.error == CustodyError.KeyMissing,
            )
        }

        // Delete ALL scoped aliases of workspace A; workspace B and account installation remain intact!
        custody.deleteKek("acct-multi", "ws-A", "newKeyId")
        assertFalse(backend.containsAlias(custody.keyAlias("acct-multi", "ws-A", "newKeyId")))
        assertArrayEquals(secretB, custody.unwrap("acct-multi", "ws-B", "keyB", aadB, wrappedB))
        assertEquals(initialInstallationId, custody.installationId("acct-multi"))
        assertTrue(custody.status("acct-multi") is CustodyStatus.Available)
        assertTrue(dir.listFiles()?.any { it.name.endsWith(".installation.json") } == true)
    }

    @Test
    fun unwrapFallsBackReadOnlyToLegacyAccountAliasAndScopedDeleteNeverDeletesLegacyAlias() {
        val dir = tempFolder.newFolder("custody-legacy-fallback")
        val backend = FakeCustodyKeyBackend()
        val custody = AndroidKeystoreKekCustody(
            storageDir = dir,
            storageSuffix = "",
            isUserUnlocked = { true },
            keyBackend = backend,
        )

        // Legacy wrap under account-level alias only.
        val ready = custody.ensureKek("acct-leg") as CustodyStatus.Available
        val legacyAad = "legacy-aad".toByteArray()
        val legacySecret = "legacy-kek-bytes".toByteArray()
        val legacyWrapped = custody.wrap("acct-leg", legacyAad, legacySecret)

        // Scoped unwrap without scoped alias falls back read-only to legacy account alias.
        assertArrayEquals(
            legacySecret,
            custody.unwrap("acct-leg", "ws-B", "legacy-key", legacyAad, legacyWrapped),
        )

        // Scoped delete of missing scoped alias does NOT delete legacy alias or installation marker.
        custody.deleteKek("acct-leg", "ws-A", "legacy-key")
        assertTrue(backend.containsAlias(custody.keyAlias("acct-leg")))
        assertEquals(ready.installationId, custody.installationId("acct-leg"))
        assertArrayEquals(
            legacySecret,
            custody.unwrap("acct-leg", "ws-B", "legacy-key", legacyAad, legacyWrapped),
        )
    }

    @Test
    fun scopedDeleteWhenLockedBeforeFirstUnlockFailsNonDestructively() {
        val dir = tempFolder.newFolder("custody-scoped-bfu")
        val unlocked = AtomicBoolean(true)
        val backend = FakeCustodyKeyBackend()
        val custody = AndroidKeystoreKekCustody(
            storageDir = dir,
            storageSuffix = "",
            isUserUnlocked = { unlocked.get() },
            keyBackend = backend,
        )
        val aad = "aad-s".toByteArray()
        val wrapped = custody.wrap("acct-1", "ws-A", "k1", aad, "secret".toByteArray())
        val callsBeforeLock = backend.totalCalls

        unlocked.set(false)
        assertCustodyError(CustodyError.LockedBeforeFirstUnlock) {
            custody.deleteKek("acct-1", "ws-A", "k1")
        }
        assertEquals(callsBeforeLock, backend.totalCalls)
        assertTrue(backend.containsAlias(custody.keyAlias("acct-1", "ws-A", "k1")))

        unlocked.set(true)
        assertArrayEquals("secret".toByteArray(), custody.unwrap("acct-1", "ws-A", "k1", aad, wrapped))
    }

    private fun assertCustodyError(expected: CustodyError, block: () -> Unit) {
        try {
            block()
            fail("Expected CustodyException($expected)")
        } catch (ex: CustodyException) {
            assertEquals(expected, ex.error)
        }
    }

    private fun hexDecode(hex: String): ByteArray {
        require(hex.length % 2 == 0)
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private class FakeCustodyKeyBackend(
        private val throwStrongBoxUnavailable: Boolean = false,
    ) : AndroidKeystoreKekCustody.CustodyKeyBackend {
        private val keys = linkedMapOf<String, Pair<SecretKey, Boolean>>()
        var strongBoxAttempts = 0
        var teeAttempts = 0
        var getKeyCalls = 0
        var deleteCalls = 0
        var totalCalls = 0
        var getKeyFailure: Throwable? = null

        fun seedOrphanKey(alias: String) {
            keys[alias] = SecretKeySpec(ByteArray(32) { 0x42 }, "AES") to false
        }

        override fun containsAlias(alias: String): Boolean {
            totalCalls++
            return alias in keys
        }

        override fun getKey(alias: String): SecretKey? {
            totalCalls++
            getKeyCalls++
            getKeyFailure?.let { throw it }
            return keys[alias]?.first
        }

        private var keySeq = 0

        override fun generateAes256GcmKey(alias: String): AndroidKeystoreKekCustody.GeneratedKey {
            totalCalls++
            val seq = ++keySeq
            if (throwStrongBoxUnavailable) {
                strongBoxAttempts++
                // Simulate StrongBoxUnavailableException caught & falling back to TEE.
                try {
                    throw StrongBoxUnavailableException("simulated no strongbox")
                } catch (_: StrongBoxUnavailableException) {
                    teeAttempts++
                }
                val key = SecretKeySpec(ByteArray(32) { (it + seq).toByte() }, "AES")
                keys[alias] = key to false
                return AndroidKeystoreKekCustody.GeneratedKey(key, strongBoxBacked = false)
            }
            strongBoxAttempts++
            val key = SecretKeySpec(ByteArray(32) { (it + 7 + seq * 13).toByte() }, "AES")
            keys[alias] = key to true
            return AndroidKeystoreKekCustody.GeneratedKey(key, strongBoxBacked = true)
        }

        override fun isInsideStrongBox(key: SecretKey): Boolean? {
            totalCalls++
            return keys.values.firstOrNull { it.first === key }?.second
        }

        override fun deleteEntry(alias: String) {
            totalCalls++
            deleteCalls++
            keys.remove(alias)
        }
    }
}
