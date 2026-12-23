package app.lody.android.e2ee.recovery

import android.app.Activity
import android.content.ContentResolver
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.lody.android.e2ee.AndroidPasskeyBridge
import app.lody.android.e2ee.E2eeCommandFailure
import app.lody.android.e2ee.E2eeCreateVaultRequest
import app.lody.android.e2ee.E2eeRecoveryState
import app.lody.android.e2ee.E2eeRecoveryVaultSummary
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.PasskeyAssertionResult
import app.lody.android.e2ee.PasskeyError
import app.lody.android.e2ee.PasskeyException
import app.lody.android.e2ee.PasskeyRegistrationResult
import app.lody.android.e2ee.settings.E2eeExtendedGateway
import app.lody.android.e2ee.settings.E2eePasskeyVaultItem
import app.lody.android.e2ee.settings.E2eeSecurityEventItem
import app.lody.android.e2ee.settings.NfcPasswordValidator
import app.lody.android.e2ee.settings.SensitiveByteBuffer
import app.lody.android.runtime.rust.RecoveryBackupSupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

internal enum class RecoverySetupMethod {
    PASSKEY_PRF,
    PASSWORD,
    RECOVERY_FILE,
}

internal enum class RecoveryUnlockTab {
    PASSKEY_PRF,
    PASSWORD,
    RECOVERY_FILE,
}

/** Passkey ceremony port backed by [AndroidPasskeyBridge] in production and fakes in tests. */
internal interface RecoveryPasskeyClient {
    suspend fun createPasskey(
        userHandle: ByteArray,
        userName: String,
        excludeCredentialIds: List<String>,
    ): PasskeyRegistrationResult

    suspend fun getPasskeyAssertion(
        allowCredentialIds: List<String>,
    ): PasskeyAssertionResult
}

internal class AndroidRecoveryPasskeyClient(
    private val bridge: AndroidPasskeyBridge,
    private val activityProvider: () -> Activity?,
) : RecoveryPasskeyClient {
    override suspend fun createPasskey(
        userHandle: ByteArray,
        userName: String,
        excludeCredentialIds: List<String>,
    ): PasskeyRegistrationResult {
        val activity = activityProvider() ?: throw PasskeyException(PasskeyError.NoForegroundActivity)
        return bridge.createCredential(
            activity = activity,
            userHandle = userHandle,
            userName = userName,
            excludeCredentialIds = excludeCredentialIds,
        )
    }

    override suspend fun getPasskeyAssertion(allowCredentialIds: List<String>): PasskeyAssertionResult {
        val activity = activityProvider() ?: throw PasskeyException(PasskeyError.NoForegroundActivity)
        return bridge.getAssertion(
            activity = activity,
            allowCredentialIds = allowCredentialIds,
        )
    }
}

/** Pure policy checks for Recovery Vault unlock methods and `LastMethod` protection. */
internal object RecoveryVaultPolicy {
    fun totalUnlockMethodCount(
        summary: E2eeRecoveryVaultSummary?,
        passkeys: List<E2eePasskeyVaultItem>,
    ): Int {
        if (summary == null || !summary.exists) return 0
        val passkeyCount = if (passkeys.isNotEmpty()) {
            passkeys.size
        } else if (summary.hasPasskey) {
            1
        } else {
            0
        }
        val passwordCount = if (summary.hasPassword) 1 else 0
        val recoveryFileCount = if (summary.hasRecoveryFile) 1 else 0
        return passkeyCount + passwordCount + recoveryFileCount
    }

    fun canRemovePasskey(
        summary: E2eeRecoveryVaultSummary?,
        passkeys: List<E2eePasskeyVaultItem>,
        credentialId: String,
    ): Boolean {
        if (passkeys.none { it.credentialId == credentialId }) return false
        return totalUnlockMethodCount(summary, passkeys) > 1
    }
}

/**
 * Coordinates Recovery Vault setup, unlock, SAF recovery file export/import (no temporary files),
 * NFC >= 12-char password validation, Passkey PRF ceremonies with fallback, passkey CRUD with
 * `LastMethod` protection, and security audit log loading. Refuses every action while
 * [RecoveryBackupSupport] is off.
 */
internal class RecoveryVaultStateHolder(
    private val store: E2eeSessionStore,
    private val workspaceId: String?,
    private val userId: String,
    private val userDisplayName: String,
    private val extendedGatewayProvider: () -> E2eeExtendedGateway?,
    private val passkeyClient: RecoveryPasskeyClient?,
) {
    var passkeys by mutableStateOf<List<E2eePasskeyVaultItem>>(emptyList())
        private set
    var securityEvents by mutableStateOf<List<E2eeSecurityEventItem>>(emptyList())
        private set
    var loadingDetails by mutableStateOf(false)
        private set
    var actionBusy by mutableStateOf(false)
        private set
    var prfFallbackSuggested by mutableStateOf(false)
        private set
    var lastMethodBlocked by mutableStateOf(false)
        private set
    var errorCode by mutableStateOf<String?>(null)
        private set
    var statusNotice by mutableStateOf<RecoveryNotice?>(null)
        private set
    var selectedSetupMethod by mutableStateOf(RecoverySetupMethod.PASSKEY_PRF)
    var selectedUnlockTab by mutableStateOf(RecoveryUnlockTab.PASSKEY_PRF)

    private var pendingExportBuffer: SensitiveByteBuffer? = null
    var hasPendingExportFile by mutableStateOf(false)
        private set
    var exportedFileSaved by mutableStateOf(false)
        private set

    enum class RecoveryNotice {
        VAULT_CREATED,
        VAULT_UNLOCKED,
        RECOVERY_FILE_EXPORTED,
        PASSKEY_ADDED,
        PASSKEY_REMOVED,
    }

    val recoveryState get() = store.recoveryState

    suspend fun refresh() {
        if (refuseWhileUnavailable()) return
        errorCode = null
        lastMethodBlocked = false
        store.checkRecoveryVault(workspaceId)
        refreshDetails()
    }

    suspend fun refreshDetails() {
        val ext = extendedGatewayProvider() ?: return
        loadingDetails = true
        try {
            passkeys = runCatching { ext.listRecoveryPasskeys(workspaceId) }.getOrDefault(emptyList())
            securityEvents = runCatching { ext.listSecurityEvents(workspaceId) }.getOrDefault(emptyList())
        } finally {
            loadingDetails = false
        }
    }

    fun dismissNotices() {
        errorCode = null
        lastMethodBlocked = false
        statusNotice = null
    }

    fun fallbackToRecoveryFileFromPrf() {
        prfFallbackSuggested = false
        errorCode = null
        selectedSetupMethod = RecoverySetupMethod.RECOVERY_FILE
        selectedUnlockTab = RecoveryUnlockTab.RECOVERY_FILE
    }

    suspend fun createVaultWithPassword(rawPassword: String) {
        if (refuseWhileUnavailable()) return
        val validation = NfcPasswordValidator.validate(rawPassword)
        if (validation !is app.lody.android.e2ee.settings.PasswordValidationResult.Valid) {
            errorCode = "invalid_password"
            return
        }
        val chars = NfcPasswordValidator.normalizeToChars(rawPassword)
        val request = E2eeCreateVaultRequest(
            workspaceId = workspaceId,
            password = chars,
        )
        runCreateVault(request)
    }

    suspend fun createVaultWithPasskey(label: String? = null) {
        if (refuseWhileUnavailable()) return
        val client = passkeyClient
        if (client == null) {
            prfFallbackSuggested = true
            errorCode = PasskeyError.PrfUnsupported.code
            return
        }
        actionBusy = true
        errorCode = null
        prfFallbackSuggested = false
        try {
            val handleBytes = userId.ifBlank { "lody-user" }.toByteArray(Charsets.UTF_8)
            val userName = userDisplayName.ifBlank { "Lody Recovery Vault" }
            val result = try {
                client.createPasskey(
                    userHandle = handleBytes,
                    userName = userName,
                    excludeCredentialIds = passkeys.map { it.credentialId },
                )
            } finally {
                handleBytes.fill(0)
            }
            val request = result.use { reg ->
                val prfCopy = reg.prfFirst?.copyOf()
                if (!reg.prfEnabled || prfCopy == null || prfCopy.size != AndroidPasskeyBridge.PRF_KEY_BYTES) {
                    prfCopy?.fill(0)
                    throw PasskeyException(PasskeyError.PrfUnsupported)
                }
                E2eeCreateVaultRequest(
                    workspaceId = workspaceId,
                    passkeyCredentialId = reg.credentialId,
                    passkeyPrfOutput = prfCopy,
                )
            }
            runCreateVault(request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ex: PasskeyException) {
            handlePasskeyError(ex)
        } catch (ex: E2eeCommandFailure) {
            errorCode = ex.code
        } catch (_: Throwable) {
            errorCode = "e2ee_command_failed"
        } finally {
            actionBusy = false
        }
    }

    suspend fun createVaultWithRecoveryFileOnly() {
        if (refuseWhileUnavailable()) return
        runCreateVault(E2eeCreateVaultRequest(workspaceId = workspaceId))
    }

    private suspend fun runCreateVault(request: E2eeCreateVaultRequest) {
        actionBusy = true
        errorCode = null
        try {
            store.createRecoveryVault(request)
            when (val next = store.recoveryState.value) {
                is E2eeRecoveryState.Created -> {
                    stagePendingExportBytes(next.result.recoveryFileBytes)
                    next.result.recoveryFileBytes.fill(0)
                    exportedFileSaved = false
                    statusNotice = RecoveryNotice.VAULT_CREATED
                    store.checkRecoveryVault(workspaceId)
                    refreshDetails()
                }
                is E2eeRecoveryState.Failed -> {
                    errorCode = next.code
                }
                else -> Unit
            }
        } finally {
            request.clearSecrets()
            actionBusy = false
        }
    }

    suspend fun prepareRecoveryFileExport(): Boolean {
        if (refuseWhileUnavailable()) return false
        val ext = extendedGatewayProvider()
        if (ext == null) {
            errorCode = "e2ee_runtime_unavailable"
            return false
        }
        actionBusy = true
        errorCode = null
        return try {
            val bytes = ext.exportRecoveryFile(workspaceId)
            try {
                stagePendingExportBytes(bytes)
                exportedFileSaved = false
                true
            } finally {
                bytes.fill(0)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ex: E2eeCommandFailure) {
            errorCode = ex.code
            false
        } catch (_: Throwable) {
            errorCode = "e2ee_command_failed"
            false
        } finally {
            actionBusy = false
        }
    }

    /**
     * Streams staged recovery file directly to the SAF document URI with zero temporary files,
     * then immediately zeroes the in-memory byte buffer.
     */
    suspend fun writePendingExportToUri(contentResolver: ContentResolver, uri: Uri): Boolean {
        val staged = pendingExportBuffer ?: return false
        val bytes = staged.copyBytes()
        if (bytes.isEmpty()) return false
        return try {
            withContext(Dispatchers.IO) {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                } ?: throw IOException("saf_output_unavailable")
            }
            clearPendingExportBuffer()
            exportedFileSaved = true
            statusNotice = RecoveryNotice.RECOVERY_FILE_EXPORTED
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            errorCode = "recovery_file_export_failed"
            false
        } finally {
            bytes.fill(0)
        }
    }

    suspend fun unlockWithRecoveryFileUri(contentResolver: ContentResolver, uri: Uri) {
        if (refuseWhileUnavailable()) return
        actionBusy = true
        errorCode = null
        var fileBytes: ByteArray? = null
        try {
            fileBytes = withContext(Dispatchers.IO) {
                contentResolver.openInputStream(uri)?.use { input ->
                    input.readBytes()
                } ?: throw IOException("saf_input_unavailable")
            }
            if (fileBytes.isEmpty()) {
                errorCode = "invalid_recovery_file"
                return
            }
            store.unlockWithRecoveryFile(workspaceId, fileBytes)
            when (val next = store.recoveryState.value) {
                is E2eeRecoveryState.Completed -> {
                    statusNotice = RecoveryNotice.VAULT_UNLOCKED
                    store.checkRecoveryVault(workspaceId)
                    refreshDetails()
                }
                is E2eeRecoveryState.Failed -> errorCode = next.code
                else -> Unit
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            errorCode = "invalid_recovery_file"
        } finally {
            fileBytes?.fill(0)
            actionBusy = false
        }
    }

    suspend fun unlockWithPassword(rawPassword: String) {
        if (refuseWhileUnavailable()) return
        if (rawPassword.isEmpty()) {
            errorCode = "invalid_password"
            return
        }
        val chars = NfcPasswordValidator.normalizeToChars(rawPassword)
        actionBusy = true
        errorCode = null
        try {
            store.unlockWithPassword(workspaceId, chars)
            when (val next = store.recoveryState.value) {
                is E2eeRecoveryState.Completed -> {
                    statusNotice = RecoveryNotice.VAULT_UNLOCKED
                    store.checkRecoveryVault(workspaceId)
                    refreshDetails()
                }
                is E2eeRecoveryState.Failed -> errorCode = next.code
                else -> Unit
            }
        } finally {
            chars.fill('\u0000')
            actionBusy = false
        }
    }

    suspend fun unlockWithPasskey() {
        if (refuseWhileUnavailable()) return
        val client = passkeyClient
        if (client == null) {
            prfFallbackSuggested = true
            errorCode = PasskeyError.PrfUnsupported.code
            return
        }
        actionBusy = true
        errorCode = null
        prfFallbackSuggested = false
        try {
            val assertion = client.getPasskeyAssertion(passkeys.map { it.credentialId })
            assertion.use { res ->
                val prfCopy = res.prfFirst.copyOf()
                val handleCopy = res.userHandle?.copyOf()
                try {
                    store.unlockWithPasskey(
                        workspaceId = workspaceId,
                        credentialId = res.credentialId,
                        userHandle = handleCopy,
                        prfFirst = prfCopy,
                    )
                } finally {
                    prfCopy.fill(0)
                    handleCopy?.fill(0)
                }
            }
            when (val next = store.recoveryState.value) {
                is E2eeRecoveryState.Completed -> {
                    statusNotice = RecoveryNotice.VAULT_UNLOCKED
                    store.checkRecoveryVault(workspaceId)
                    refreshDetails()
                }
                is E2eeRecoveryState.Failed -> {
                    if (next.code == PasskeyError.PrfUnsupported.code) {
                        prfFallbackSuggested = true
                    }
                    errorCode = next.code
                }
                else -> Unit
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ex: PasskeyException) {
            handlePasskeyError(ex)
        } catch (_: Throwable) {
            errorCode = "e2ee_command_failed"
        } finally {
            actionBusy = false
        }
    }

    suspend fun addPasskey(label: String) {
        if (refuseWhileUnavailable()) return
        val ext = extendedGatewayProvider()
        if (ext == null) {
            errorCode = "e2ee_runtime_unavailable"
            return
        }
        val client = passkeyClient
        if (client == null) {
            prfFallbackSuggested = true
            errorCode = PasskeyError.PrfUnsupported.code
            return
        }
        actionBusy = true
        errorCode = null
        prfFallbackSuggested = false
        try {
            val handleBytes = userId.ifBlank { "lody-user" }.toByteArray(Charsets.UTF_8)
            val result = try {
                client.createPasskey(
                    userHandle = handleBytes,
                    userName = userDisplayName.ifBlank { "Lody recovery vault" },
                    excludeCredentialIds = passkeys.map { it.credentialId },
                )
            } finally {
                handleBytes.fill(0)
            }
            result.use { reg ->
                val prfCopy = reg.prfFirst?.copyOf()
                if (!reg.prfEnabled || prfCopy == null || prfCopy.size != AndroidPasskeyBridge.PRF_KEY_BYTES) {
                    prfCopy?.fill(0)
                    throw PasskeyException(PasskeyError.PrfUnsupported)
                }
                try {
                    ext.addRecoveryPasskey(
                        workspaceId = workspaceId,
                        label = label.trim().ifEmpty { null },
                        credentialId = reg.credentialId,
                        prfFirst = prfCopy,
                    )
                } finally {
                    prfCopy.fill(0)
                }
            }
            statusNotice = RecoveryNotice.PASSKEY_ADDED
            store.checkRecoveryVault(workspaceId)
            refreshDetails()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ex: PasskeyException) {
            handlePasskeyError(ex)
        } catch (ex: E2eeCommandFailure) {
            errorCode = ex.code
        } catch (_: Throwable) {
            errorCode = "e2ee_command_failed"
        } finally {
            actionBusy = false
        }
    }

    fun canRemovePasskey(credentialId: String): Boolean {
        val summary = (store.recoveryState.value as? E2eeRecoveryState.Available)?.summary
        return RecoveryVaultPolicy.canRemovePasskey(summary, passkeys, credentialId)
    }

    suspend fun removePasskey(credentialId: String) {
        if (refuseWhileUnavailable()) return
        if (!canRemovePasskey(credentialId)) {
            lastMethodBlocked = true
            errorCode = "last_method"
            return
        }
        val ext = extendedGatewayProvider()
        if (ext == null) {
            errorCode = "e2ee_runtime_unavailable"
            return
        }
        actionBusy = true
        errorCode = null
        lastMethodBlocked = false
        try {
            ext.removeRecoveryPasskey(workspaceId, credentialId)
            statusNotice = RecoveryNotice.PASSKEY_REMOVED
            store.checkRecoveryVault(workspaceId)
            refreshDetails()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ex: E2eeCommandFailure) {
            if (ex.code.lowercase() in setOf("last_method", "e2ee_recovery_last_method")) {
                lastMethodBlocked = true
            }
            errorCode = ex.code
        } catch (_: Throwable) {
            errorCode = "e2ee_command_failed"
        } finally {
            actionBusy = false
        }
    }

    /** Runs before any passkey prompt or file read, so nothing is created that cannot restore keys. */
    private fun refuseWhileUnavailable(): Boolean {
        if (RecoveryBackupSupport.isAvailable) return false
        errorCode = RecoveryBackupSupport.UNAVAILABLE_CODE
        return true
    }

    fun clearSensitiveBuffers() {
        clearPendingExportBuffer()
    }

    private fun stagePendingExportBytes(bytes: ByteArray) {
        clearPendingExportBuffer()
        if (bytes.isNotEmpty()) {
            pendingExportBuffer = SensitiveByteBuffer(bytes)
            hasPendingExportFile = true
        }
    }

    private fun clearPendingExportBuffer() {
        pendingExportBuffer?.close()
        pendingExportBuffer = null
        hasPendingExportFile = false
    }

    private fun handlePasskeyError(ex: PasskeyException) {
        when (ex.error) {
            PasskeyError.PrfUnsupported, PasskeyError.Unsupported -> {
                prfFallbackSuggested = true
                errorCode = PasskeyError.PrfUnsupported.code
            }
            else -> errorCode = ex.error.code
        }
    }
}
