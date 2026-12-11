package app.lody.android.e2ee

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.RemoteException
import android.os.UserManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.security.keystore.UserNotAuthenticatedException
import android.util.AtomicFile
import app.lody.android.BackendEnvironment
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.MessageDigest
import java.security.ProviderException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/** Non-destructive status returned by [AndroidKeystoreKekCustody.status] and [AndroidKeystoreKekCustody.ensureKek]. */
sealed interface CustodyStatus {
    data class Available(
        val installationId: String,
        val strongBoxBacked: Boolean,
    ) : CustodyStatus

    data object Missing : CustodyStatus
    data object LockedBeforeFirstUnlock : CustodyStatus
    data object InstallationMismatch : CustodyStatus
    data class KeyMissing(val installationId: String) : CustodyStatus
    data object PermanentlyInvalidated : CustodyStatus
    data class TransientFailure(val code: String) : CustodyStatus
}

/** Classified non-destructive failure thrown by [AndroidKeystoreKekCustody] operations. */
sealed class CustodyError(val code: String, val retryable: Boolean) {
    data object LockedBeforeFirstUnlock : CustodyError("e2ee_custody_locked_before_first_unlock", retryable = true)
    data object InstallationMismatch : CustodyError("e2ee_custody_installation_mismatch", retryable = false)
    data object KeyMissing : CustodyError("e2ee_custody_key_missing", retryable = false)
    data object NotInitialized : CustodyError("e2ee_custody_not_initialized", retryable = false)
    data object PermanentlyInvalidated : CustodyError("e2ee_custody_permanently_invalidated", retryable = false)
    data object AuthenticationFailed : CustodyError("e2ee_custody_authentication_failed", retryable = false)
    data object InvalidBlob : CustodyError("e2ee_custody_invalid_blob", retryable = false)
    data object InvalidScope : CustodyError("e2ee_custody_invalid_scope", retryable = false)
    data object PayloadTooLarge : CustodyError("e2ee_custody_payload_too_large", retryable = false)
    data class TransientFailure(val detail: String) : CustodyError("e2ee_custody_transient:$detail", retryable = true)
}

class CustodyException(
    val error: CustodyError,
    cause: Throwable? = null,
) : Exception(error.code, cause)

/**
 * Device-bound AES-256-GCM Keystore KEK custody for E2EE workspaces.
 *
 * Security invariants:
 * - Zero KEK export: key material never leaves AndroidKeyStore.
 * - Non-destructive error handling: transient IPC/screen-lock errors, `KeyPermanentlyInvalidatedException`,
 *   `AEADBadTagException`, and `InstallationMismatch` NEVER delete the Keystore alias or CE files.
 * - Checks `UserManager.isUserUnlocked()` before every Keystore/CE operation.
 * - Never sets `setUnlockedDeviceRequired(true)` or per-use biometric requirements.
 * - Prefers StrongBox on API 28+ when `FEATURE_STRONGBOX_KEYSTORE` is present, falling back to TEE
 *   on `StrongBoxUnavailableException`, followed by readback and a wrap/unwrap self-check probe.
 * - `deleteKek(accountId, namespace, keyId)` deletes ONLY the scoped Keystore entry for
 *   `(env, accountId, namespace, keyId)`, never touching the account-level installation marker or
 *   legacy alias. Account-wide reset uses [deleteAccountCustody] (never called on logout).
 */
internal class AndroidKeystoreKekCustody internal constructor(
    private val storageDir: File,
    private val storageSuffix: String,
    private val isUserUnlocked: () -> Boolean,
    private val keyBackend: CustodyKeyBackend,
    private val cipherEngine: CustodyCipherEngine = DefaultCustodyCipherEngine,
    private val random: SecureRandom = SecureRandom(),
) {
    constructor(context: Context) : this(
        storageDir = File(context.noBackupFilesDir, "e2ee-custody${BackendEnvironment.storageSuffix}"),
        storageSuffix = BackendEnvironment.storageSuffix,
        isUserUnlocked = {
            val manager = context.getSystemService(UserManager::class.java)
            manager?.isUserUnlocked ?: true
        },
        keyBackend = AndroidKeystoreBackend(
            hasStrongBox = {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
            },
        ),
    )

    private data class InstallationRecord(
        val accountId: String,
        val alias: String,
        val installationId: String,
        val strongBoxBacked: Boolean,
    )

    private val accountLocks = ConcurrentHashMap<String, Any>()

    private fun lockFor(accountId: String): Any =
        accountLocks.computeIfAbsent(accountId) { Any() }

    /**
     * Observes KEK & installation custody status without creating, repairing, or deleting keys.
     */
    fun status(accountId: String): CustodyStatus {
        validateAccountId(accountId)
        if (!isUserUnlocked()) return CustodyStatus.LockedBeforeFirstUnlock

        return synchronized(lockFor(accountId)) {
            if (!isUserUnlocked()) return@synchronized CustodyStatus.LockedBeforeFirstUnlock
            val alias = keyAlias(accountId)
            val recordResult = readInstallationRecord(accountId, alias)
            val hasKey = try {
                keyBackend.containsAlias(alias)
            } catch (error: Throwable) {
                return@synchronized classifyStatusFailure(error)
            }

            when {
                recordResult is RecordRead.Corrupt -> CustodyStatus.InstallationMismatch
                recordResult is RecordRead.Missing && !hasKey -> CustodyStatus.Missing
                recordResult is RecordRead.Missing && hasKey -> CustodyStatus.InstallationMismatch
                recordResult is RecordRead.Valid && !hasKey -> CustodyStatus.KeyMissing(recordResult.record.installationId)
                recordResult is RecordRead.Valid && hasKey -> {
                    val key = try {
                        keyBackend.getKey(alias)
                    } catch (error: Throwable) {
                        return@synchronized classifyStatusFailure(error)
                    } ?: return@synchronized CustodyStatus.KeyMissing(recordResult.record.installationId)

                    try {
                        runSelfCheckProbe(key)
                        val strongBox = keyBackend.isInsideStrongBox(key) ?: recordResult.record.strongBoxBacked
                        CustodyStatus.Available(recordResult.record.installationId, strongBox)
                    } catch (error: Throwable) {
                        classifyStatusFailure(error)
                    }
                }
                else -> CustodyStatus.Missing
            }
        }
    }

    /**
     * Ensures a device-bound AES-256-GCM KEK and matching CE `installation_id` exist for [accountId].
     * Reconciles an existing valid installation by readback + self-check probe. Never deletes or
     * overwrites residual mismatched keys (`InstallationMismatch`) or orphaned records (`KeyMissing`).
     */
    fun ensureKek(accountId: String): CustodyStatus {
        validateAccountId(accountId)
        if (!isUserUnlocked()) return CustodyStatus.LockedBeforeFirstUnlock

        return synchronized(lockFor(accountId)) {
            ensureKekLocked(accountId)
        }
    }

    private fun ensureKekLocked(accountId: String): CustodyStatus {
        if (!isUserUnlocked()) return CustodyStatus.LockedBeforeFirstUnlock
        val alias = keyAlias(accountId)
        val existingRecord = readInstallationRecord(accountId, alias)
        val hasKey = try {
            keyBackend.containsAlias(alias)
        } catch (error: Throwable) {
            return classifyStatusFailure(error)
        }

        when {
            existingRecord is RecordRead.Corrupt -> return CustodyStatus.InstallationMismatch
            existingRecord is RecordRead.Missing && hasKey -> return CustodyStatus.InstallationMismatch
            existingRecord is RecordRead.Valid && !hasKey -> {
                return CustodyStatus.KeyMissing(existingRecord.record.installationId)
            }
            existingRecord is RecordRead.Valid && hasKey -> {
                val key = try {
                    keyBackend.getKey(alias)
                } catch (error: Throwable) {
                    return classifyStatusFailure(error)
                } ?: return CustodyStatus.KeyMissing(existingRecord.record.installationId)
                return try {
                    runSelfCheckProbe(key)
                    val strongBox = keyBackend.isInsideStrongBox(key) ?: existingRecord.record.strongBoxBacked
                    CustodyStatus.Available(existingRecord.record.installationId, strongBox)
                } catch (error: Throwable) {
                    classifyStatusFailure(error)
                }
            }
        }

        // Fresh installation: persist installation_id before creating Keystore material so
        // interrupted generation never creates an untraceable key without an installation record.
        val installationId = generateInstallationIdHex()
        val placeholderRecord = InstallationRecord(
            accountId = accountId,
            alias = alias,
            installationId = installationId,
            strongBoxBacked = false,
        )
        try {
            writeInstallationRecord(accountId, placeholderRecord)
        } catch (error: Throwable) {
            return CustodyStatus.TransientFailure(error.javaClass.simpleName)
        }

        val generated = try {
            keyBackend.generateAes256GcmKey(alias)
        } catch (error: Throwable) {
            // Only roll back the newly written installation marker if Keystore confirms no key exists.
            val existsAfterFailure = runCatching { keyBackend.containsAlias(alias) }.getOrDefault(true)
            if (!existsAfterFailure) {
                runCatching { installationFile(accountId).delete() }
            }
            return classifyStatusFailure(error)
        }

        val readBackKey = try {
            keyBackend.getKey(alias)
        } catch (error: Throwable) {
            return classifyStatusFailure(error)
        } ?: return CustodyStatus.KeyMissing(installationId)

        return try {
            runSelfCheckProbe(readBackKey)
            val actualStrongBox = keyBackend.isInsideStrongBox(readBackKey) ?: generated.strongBoxBacked
            if (actualStrongBox != placeholderRecord.strongBoxBacked) {
                runCatching {
                    writeInstallationRecord(
                        accountId,
                        placeholderRecord.copy(strongBoxBacked = actualStrongBox),
                    )
                }
            }
            CustodyStatus.Available(installationId, actualStrongBox)
        } catch (error: Throwable) {
            classifyStatusFailure(error)
        }
    }

    /**
     * Reads the persisted 64-char lowercase hex `installation_id` for [accountId], or null when absent/locked.
     */
    fun installationId(accountId: String): String? {
        validateAccountId(accountId)
        if (!isUserUnlocked()) return null
        return synchronized(lockFor(accountId)) {
            if (!isUserUnlocked()) return@synchronized null
            (readInstallationRecord(accountId, keyAlias(accountId)) as? RecordRead.Valid)?.record?.installationId
        }
    }

    /**
     * Wraps [plaintext] under [accountId]'s Keystore KEK and [aad] in local v1 format
     * `0x01 || nonce[12] || ciphertext || tag[16]`. Never deletes key or files on failure.
     */
    @Throws(CustodyException::class)
    fun wrap(accountId: String, aad: ByteArray, plaintext: ByteArray): ByteArray {
        validateAccountId(accountId)
        if (plaintext.size > LocalCustodyWrapV1.MAX_PLAINTEXT_BYTES) {
            throw CustodyException(CustodyError.PayloadTooLarge)
        }
        if (!isUserUnlocked()) {
            throw CustodyException(CustodyError.LockedBeforeFirstUnlock)
        }
        return synchronized(lockFor(accountId)) {
            val key = resolveVerifiedKey(accountId)
            try {
                cipherEngine.wrap(key, aad, plaintext)
            } catch (error: Throwable) {
                throw CustodyException(classifyCryptoFailure(error), error)
            }
        }
    }

    /**
     * Unwraps [wrapped] (`0x01 || nonce[12] || ciphertext || tag[16]`) under [accountId]'s Keystore KEK
     * and [aad]. Non-destructive: NEVER deletes key or local files on AEAD or IPC errors.
     */
    @Throws(CustodyException::class)
    fun unwrap(accountId: String, aad: ByteArray, wrapped: ByteArray): ByteArray {
        validateAccountId(accountId)
        if (!isUserUnlocked()) {
            throw CustodyException(CustodyError.LockedBeforeFirstUnlock)
        }
        if (wrapped.size < LocalCustodyWrapV1.MIN_BLOB_BYTES || wrapped[0] != LocalCustodyWrapV1.VERSION) {
            throw CustodyException(CustodyError.InvalidBlob)
        }
        return synchronized(lockFor(accountId)) {
            val key = resolveVerifiedKey(accountId)
            try {
                cipherEngine.unwrap(key, aad, wrapped)
            } catch (error: Throwable) {
                throw CustodyException(classifyCryptoFailure(error), error)
            }
        }
    }

    /**
     * Wraps [plaintext] under the scoped Keystore KEK `(env, accountId, namespace, keyId)` and [aad]
     * in local v1 format `0x01 || nonce[12] || ciphertext || tag[16]`. Never deletes keys or files on failure.
     */
    @Throws(CustodyException::class)
    fun wrap(
        accountId: String,
        namespace: String,
        keyId: String,
        aad: ByteArray,
        plaintext: ByteArray,
    ): ByteArray {
        validateAccountId(accountId)
        validateScopePart(namespace)
        validateScopePart(keyId)
        if (plaintext.size > LocalCustodyWrapV1.MAX_PLAINTEXT_BYTES) {
            throw CustodyException(CustodyError.PayloadTooLarge)
        }
        if (!isUserUnlocked()) {
            throw CustodyException(CustodyError.LockedBeforeFirstUnlock)
        }
        return synchronized(lockFor(accountId)) {
            requireAvailableInstallationLocked(accountId)
            val key = resolveOrCreateScopedKeyLocked(accountId, namespace, keyId)
            try {
                cipherEngine.wrap(key, aad, plaintext)
            } catch (error: Throwable) {
                throw CustodyException(classifyCryptoFailure(error), error)
            }
        }
    }

    /**
     * Unwraps [wrapped] (`0x01 || nonce[12] || ciphertext || tag[16]`) under the scoped Keystore KEK
     * `(env, accountId, namespace, keyId)` and [aad], falling back read-only to the legacy account-level
     * alias when no scoped entry exists. Non-destructive: NEVER deletes key or local files on AEAD or IPC errors.
     */
    @Throws(CustodyException::class)
    fun unwrap(
        accountId: String,
        namespace: String,
        keyId: String,
        aad: ByteArray,
        wrapped: ByteArray,
    ): ByteArray {
        validateAccountId(accountId)
        validateScopePart(namespace)
        validateScopePart(keyId)
        if (!isUserUnlocked()) {
            throw CustodyException(CustodyError.LockedBeforeFirstUnlock)
        }
        if (wrapped.size < LocalCustodyWrapV1.MIN_BLOB_BYTES || wrapped[0] != LocalCustodyWrapV1.VERSION) {
            throw CustodyException(CustodyError.InvalidBlob)
        }
        return synchronized(lockFor(accountId)) {
            val key = resolveScopedOrLegacyKeyForUnwrapLocked(accountId, namespace, keyId)
            try {
                cipherEngine.unwrap(key, aad, wrapped)
            } catch (error: Throwable) {
                throw CustodyException(classifyCryptoFailure(error), error)
            }
        }
    }

    /**
     * Explicitly deletes ONLY the scoped Keystore entry `(env, accountId, namespace, keyId)`.
     * Never deletes the legacy account-level Keystore entry or account installation marker.
     */
    @Throws(CustodyException::class)
    fun deleteKek(accountId: String, namespace: String, keyId: String) {
        validateAccountId(accountId)
        validateScopePart(namespace)
        validateScopePart(keyId)
        if (!isUserUnlocked()) {
            throw CustodyException(CustodyError.LockedBeforeFirstUnlock)
        }
        synchronized(lockFor(accountId)) {
            if (!isUserUnlocked()) {
                throw CustodyException(CustodyError.LockedBeforeFirstUnlock)
            }
            val alias = keyAlias(accountId, namespace, keyId)
            try {
                keyBackend.deleteEntry(alias)
            } catch (error: Throwable) {
                throw CustodyException(classifyCryptoFailure(error), error)
            }
        }
    }

    /**
     * Explicitly deletes the account-level Keystore KEK and CE installation marker for [accountId].
     * Must ONLY be called on explicit account-wide hard reset / confirmed device revocation — NEVER on logout
     * or single-workspace key rotation.
     */
    @Throws(CustodyException::class)
    fun deleteAccountCustody(accountId: String) {
        validateAccountId(accountId)
        if (!isUserUnlocked()) {
            throw CustodyException(CustodyError.LockedBeforeFirstUnlock)
        }
        synchronized(lockFor(accountId)) {
            if (!isUserUnlocked()) {
                throw CustodyException(CustodyError.LockedBeforeFirstUnlock)
            }
            val alias = keyAlias(accountId)
            try {
                keyBackend.deleteEntry(alias)
            } catch (error: Throwable) {
                throw CustodyException(classifyCryptoFailure(error), error)
            }
            val file = installationFile(accountId)
            if (file.exists() && !file.delete()) {
                throw CustodyException(CustodyError.TransientFailure("installation_delete_failed"))
            }
            AtomicFile(file).delete()
        }
    }

    private fun requireAvailableInstallationLocked(accountId: String) {
        when (val status = ensureKekLocked(accountId)) {
            is CustodyStatus.Available -> Unit
            CustodyStatus.LockedBeforeFirstUnlock -> throw CustodyException(CustodyError.LockedBeforeFirstUnlock)
            CustodyStatus.InstallationMismatch -> throw CustodyException(CustodyError.InstallationMismatch)
            is CustodyStatus.KeyMissing -> throw CustodyException(CustodyError.KeyMissing)
            CustodyStatus.PermanentlyInvalidated -> throw CustodyException(CustodyError.PermanentlyInvalidated)
            is CustodyStatus.TransientFailure -> throw CustodyException(CustodyError.TransientFailure(status.code))
            CustodyStatus.Missing -> throw CustodyException(CustodyError.NotInitialized)
        }
    }

    private fun resolveOrCreateScopedKeyLocked(
        accountId: String,
        namespace: String,
        keyId: String,
    ): SecretKey {
        if (!isUserUnlocked()) {
            throw CustodyException(CustodyError.LockedBeforeFirstUnlock)
        }
        val scopedAlias = keyAlias(accountId, namespace, keyId)
        val hasScopedKey = try {
            keyBackend.containsAlias(scopedAlias)
        } catch (error: Throwable) {
            throw CustodyException(classifyCryptoFailure(error), error)
        }
        if (hasScopedKey) {
            return try {
                keyBackend.getKey(scopedAlias) ?: throw CustodyException(CustodyError.KeyMissing)
            } catch (custody: CustodyException) {
                throw custody
            } catch (error: Throwable) {
                throw CustodyException(classifyCryptoFailure(error), error)
            }
        }
        try {
            keyBackend.generateAes256GcmKey(scopedAlias)
        } catch (error: Throwable) {
            throw CustodyException(classifyCryptoFailure(error), error)
        }
        val readBackKey = try {
            keyBackend.getKey(scopedAlias) ?: throw CustodyException(CustodyError.KeyMissing)
        } catch (custody: CustodyException) {
            throw custody
        } catch (error: Throwable) {
            throw CustodyException(classifyCryptoFailure(error), error)
        }
        try {
            runSelfCheckProbe(readBackKey)
        } catch (error: Throwable) {
            throw CustodyException(classifyCryptoFailure(error), error)
        }
        return readBackKey
    }

    private fun resolveScopedOrLegacyKeyForUnwrapLocked(
        accountId: String,
        namespace: String,
        keyId: String,
    ): SecretKey {
        if (!isUserUnlocked()) {
            throw CustodyException(CustodyError.LockedBeforeFirstUnlock)
        }
        val scopedAlias = keyAlias(accountId, namespace, keyId)
        val hasScopedKey = try {
            keyBackend.containsAlias(scopedAlias)
        } catch (error: Throwable) {
            throw CustodyException(classifyCryptoFailure(error), error)
        }
        if (hasScopedKey) {
            return try {
                keyBackend.getKey(scopedAlias) ?: throw CustodyException(CustodyError.KeyMissing)
            } catch (custody: CustodyException) {
                throw custody
            } catch (error: Throwable) {
                throw CustodyException(classifyCryptoFailure(error), error)
            }
        }
        // Backward-compatible read-only fallback to the legacy account-level alias.
        return resolveVerifiedKey(accountId)
    }

    private fun resolveVerifiedKey(accountId: String): SecretKey {
        if (!isUserUnlocked()) {
            throw CustodyException(CustodyError.LockedBeforeFirstUnlock)
        }
        val alias = keyAlias(accountId)
        val record = readInstallationRecord(accountId, alias)
        val hasKey = try {
            keyBackend.containsAlias(alias)
        } catch (error: Throwable) {
            throw CustodyException(classifyCryptoFailure(error), error)
        }

        return when (record) {
            is RecordRead.Corrupt -> throw CustodyException(CustodyError.InstallationMismatch)
            is RecordRead.Missing -> {
                if (hasKey) throw CustodyException(CustodyError.InstallationMismatch)
                else throw CustodyException(CustodyError.NotInitialized)
            }
            is RecordRead.Valid -> {
                if (!hasKey) throw CustodyException(CustodyError.KeyMissing)
                try {
                    keyBackend.getKey(alias) ?: throw CustodyException(CustodyError.KeyMissing)
                } catch (custody: CustodyException) {
                    throw custody
                } catch (error: Throwable) {
                    throw CustodyException(classifyCryptoFailure(error), error)
                }
            }
        }
    }

    private fun runSelfCheckProbe(key: SecretKey) {
        val probePlaintext = ByteArray(32)
        random.nextBytes(probePlaintext)
        var unwrapped: ByteArray? = null
        try {
            val wrapped = cipherEngine.wrap(key, SELF_CHECK_PROBE_AAD, probePlaintext)
            unwrapped = cipherEngine.unwrap(key, SELF_CHECK_PROBE_AAD, wrapped)
            check(unwrapped.contentEquals(probePlaintext)) { "custody_probe_mismatch" }
        } finally {
            probePlaintext.fill(0)
            unwrapped?.fill(0)
        }
    }

    private fun validateAccountId(accountId: String) {
        if (accountId.isBlank() || accountId.length > 256) {
            throw CustodyException(CustodyError.InvalidScope)
        }
    }

    private fun validateScopePart(part: String) {
        if (part.isBlank() || part.length > 512) {
            throw CustodyException(CustodyError.InvalidScope)
        }
    }

    internal fun keyAlias(accountId: String): String =
        "ai.lody.android.e2ee.kek$storageSuffix.${sha256Hex(accountId.toByteArray(Charsets.UTF_8))}"

    internal fun keyAlias(accountId: String, namespace: String, keyId: String): String {
        val out = ByteArrayOutputStream()
        fun writeLenPrefixed(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            out.write((bytes.size ushr 24) and 0xFF)
            out.write((bytes.size ushr 16) and 0xFF)
            out.write((bytes.size ushr 8) and 0xFF)
            out.write(bytes.size and 0xFF)
            out.write(bytes)
        }
        writeLenPrefixed(storageSuffix)
        writeLenPrefixed(accountId)
        writeLenPrefixed(namespace)
        writeLenPrefixed(keyId)
        return "ai.lody.android.e2ee.kek$storageSuffix.s.${sha256Hex(out.toByteArray())}"
    }

    private fun installationFile(accountId: String): File {
        val hash = sha256Hex(accountId.toByteArray(Charsets.UTF_8))
        return File(storageDir, "$hash.installation.json")
    }

    private sealed interface RecordRead {
        data object Missing : RecordRead
        data object Corrupt : RecordRead
        data class Valid(val record: InstallationRecord) : RecordRead
    }

    private fun readInstallationRecord(accountId: String, expectedAlias: String): RecordRead {
        val atomic = AtomicFile(installationFile(accountId))
        if (!atomic.baseFile.exists()) {
            return RecordRead.Missing
        }
        return try {
            val text = atomic.readFully().toString(Charsets.UTF_8)
            val json = JSONObject(text)
            if (json.optInt("v", -1) != 1) return RecordRead.Corrupt
            val storedAccount = json.optString("accountId")
            val storedAlias = json.optString("alias")
            val installationId = json.optString("installationId")
            if (storedAccount != accountId ||
                storedAlias != expectedAlias ||
                !INSTALLATION_ID_REGEX.matches(installationId)
            ) {
                return RecordRead.Corrupt
            }
            RecordRead.Valid(
                InstallationRecord(
                    accountId = storedAccount,
                    alias = storedAlias,
                    installationId = installationId,
                    strongBoxBacked = json.optBoolean("strongBoxBacked", false),
                ),
            )
        } catch (_: Exception) {
            RecordRead.Corrupt
        }
    }

    private fun writeInstallationRecord(accountId: String, record: InstallationRecord) {
        if (!storageDir.isDirectory && !storageDir.mkdirs()) {
            throw IOException("cannot_create_custody_dir")
        }
        val payload = JSONObject()
            .put("v", 1)
            .put("accountId", record.accountId)
            .put("alias", record.alias)
            .put("installationId", record.installationId)
            .put("strongBoxBacked", record.strongBoxBacked)
            .toString()
            .toByteArray(Charsets.UTF_8)
        val atomic = AtomicFile(installationFile(accountId))
        val out = atomic.startWrite()
        try {
            out.write(payload)
            out.flush()
            atomic.finishWrite(out)
        } catch (error: Throwable) {
            atomic.failWrite(out)
            throw error
        }
    }

    private fun generateInstallationIdHex(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun classifyStatusFailure(error: Throwable): CustodyStatus = when (val classified = classifyCryptoFailure(error)) {
        CustodyError.LockedBeforeFirstUnlock -> CustodyStatus.LockedBeforeFirstUnlock
        CustodyError.InstallationMismatch -> CustodyStatus.InstallationMismatch
        CustodyError.KeyMissing -> CustodyStatus.TransientFailure(classified.code)
        CustodyError.PermanentlyInvalidated -> CustodyStatus.PermanentlyInvalidated
        else -> CustodyStatus.TransientFailure(classified.code)
    }

    private fun classifyCryptoFailure(error: Throwable): CustodyError {
        if (!isUserUnlocked()) return CustodyError.LockedBeforeFirstUnlock
        var current: Throwable? = error
        while (current != null) {
            when (current) {
                is CustodyException -> return current.error
                is KeyPermanentlyInvalidatedException -> return CustodyError.PermanentlyInvalidated
                is AEADBadTagException -> return CustodyError.AuthenticationFailed
                is InvalidCustodyBlobException -> return CustodyError.InvalidBlob
                is UserNotAuthenticatedException -> return CustodyError.TransientFailure("user_not_authenticated")
                is RemoteException -> return CustodyError.TransientFailure("keystore_ipc")
                is ProviderException -> return CustodyError.TransientFailure("keystore_provider")
                is KeyStoreException -> return CustodyError.TransientFailure("keystore_unavailable")
                is GeneralSecurityException -> {
                    val name = current.javaClass.simpleName
                    if (name == "KeyPermanentlyInvalidatedException") return CustodyError.PermanentlyInvalidated
                    if (name == "AEADBadTagException") return CustodyError.AuthenticationFailed
                    return CustodyError.TransientFailure(name)
                }
            }
            current = current.cause
        }
        return CustodyError.TransientFailure(error.javaClass.simpleName)
    }

    internal interface CustodyCipherEngine {
        fun wrap(key: SecretKey, aad: ByteArray, plaintext: ByteArray): ByteArray
        fun unwrap(key: SecretKey, aad: ByteArray, blob: ByteArray): ByteArray
    }

    internal object DefaultCustodyCipherEngine : CustodyCipherEngine {
        override fun wrap(key: SecretKey, aad: ByteArray, plaintext: ByteArray): ByteArray =
            LocalCustodyWrapV1.wrap(key, aad, plaintext, explicitNonce = null)

        override fun unwrap(key: SecretKey, aad: ByteArray, blob: ByteArray): ByteArray =
            LocalCustodyWrapV1.unwrap(key, aad, blob)
    }

    internal data class GeneratedKey(
        val key: SecretKey,
        val strongBoxBacked: Boolean,
    )

    internal interface CustodyKeyBackend {
        fun containsAlias(alias: String): Boolean
        fun getKey(alias: String): SecretKey?
        fun generateAes256GcmKey(alias: String): GeneratedKey
        fun isInsideStrongBox(key: SecretKey): Boolean?
        fun deleteEntry(alias: String)
    }

    private class AndroidKeystoreBackend(
        private val hasStrongBox: () -> Boolean,
    ) : CustodyKeyBackend {
        private fun openKeyStore(): KeyStore =
            KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }

        override fun containsAlias(alias: String): Boolean = openKeyStore().containsAlias(alias)

        override fun getKey(alias: String): SecretKey? =
            openKeyStore().getKey(alias, null) as? SecretKey

        override fun generateAes256GcmKey(alias: String): GeneratedKey {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && hasStrongBox()) {
                try {
                    val key = generateWithSpec(buildKeyGenSpec(alias, strongBoxBacked = true))
                    return GeneratedKey(key, strongBoxBacked = true)
                } catch (_: StrongBoxUnavailableException) {
                    // Fall back to TEE when StrongBox hardware is absent or transiently unavailable.
                } catch (provider: ProviderException) {
                    if (!isStrongBoxUnavailable(provider)) throw provider
                }
            }
            val teeKey = generateWithSpec(buildKeyGenSpec(alias, strongBoxBacked = false))
            return GeneratedKey(teeKey, strongBoxBacked = false)
        }

        override fun isInsideStrongBox(key: SecretKey): Boolean? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
            return try {
                val factory = SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEY_STORE)
                val info = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
                info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
            } catch (_: Exception) {
                null
            }
        }

        override fun deleteEntry(alias: String) {
            val store = openKeyStore()
            if (store.containsAlias(alias)) {
                store.deleteEntry(alias)
            }
        }

        private fun generateWithSpec(spec: KeyGenParameterSpec): SecretKey =
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE).run {
                init(spec)
                generateKey()
            }

        private fun isStrongBoxUnavailable(error: Throwable): Boolean {
            var cur: Throwable? = error
            while (cur != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && cur is StrongBoxUnavailableException) {
                    return true
                }
                cur = cur.cause
            }
            return false
        }
    }

    companion object {
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private val INSTALLATION_ID_REGEX = Regex("[0-9a-f]{64}")
        private val SELF_CHECK_PROBE_AAD = "lody-e2ee/keystore-probe/v1\u0000".toByteArray(Charsets.UTF_8)

        /**
         * Builds the non-exportable AES-256-GCM [KeyGenParameterSpec] satisfying:
         * - `BLOCK_MODE_GCM` + `ENCRYPTION_PADDING_NONE`
         * - `setRandomizedEncryptionRequired(true)`
         * - No per-use biometric requirement
         * - NEVER sets `setUnlockedDeviceRequired(true)` (screen relock must not block use)
         */
        internal fun buildKeyGenSpec(
            alias: String,
            strongBoxBacked: Boolean,
            sdkInt: Int = Build.VERSION.SDK_INT,
        ): KeyGenParameterSpec {
            val builder = KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
            if (strongBoxBacked && sdkInt >= Build.VERSION_CODES.P && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                builder.setIsStrongBoxBacked(true)
            }
            return builder.build()
        }

        internal fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }
    }
}
