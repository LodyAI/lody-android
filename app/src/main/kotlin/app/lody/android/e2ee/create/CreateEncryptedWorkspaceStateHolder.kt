package app.lody.android.e2ee.create

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.lody.android.auth.AccountController
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.cloud.WorkspaceBilling
import app.lody.android.cloud.WorkspaceCreationAvailability
import app.lody.android.e2ee.AndroidPasskeyBridge
import app.lody.android.e2ee.E2eeCommandFailure
import app.lody.android.e2ee.E2eeCreateVaultRequest
import app.lody.android.e2ee.E2eeRecoveryState
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.PasskeyError
import app.lody.android.e2ee.PasskeyException
import app.lody.android.e2ee.recovery.RecoveryPasskeyClient
import app.lody.android.e2ee.settings.NfcPasswordValidator
import app.lody.android.e2ee.settings.PasswordValidationResult
import app.lody.android.e2ee.settings.SensitiveByteBuffer
import app.lody.android.runtime.rust.RecoveryBackupSupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

internal enum class InitialVaultSetupMode {
    RECOVERY_FILE,
    PASSKEY_PRF,
    PASSWORD,
}

internal enum class CreateEncryptedStep {
    CONFIGURE_WORKSPACE,
    MANDATORY_RECOVERY_GATE,
    COMPLETED,
}

/**
 * State coordinator for the Create Encrypted Workspace wizard:
 * 0. Refuses while [RecoveryBackupSupport] is off: the wizard never finishes without a real backup
 * 1. Enforces free workspace creation availability (if billing/account provided)
 * 2. Creates the E2EE workspace + initial Recovery Vault
 * 3. Strictly gates completion until the user exports their first recovery file via SAF
 *    (or sets a Vault unlock method) AND explicitly confirms backup
 * 4. Immediately zeroes all sensitive byte/char buffers on export, finish, cancel, or dispose
 */
internal class CreateEncryptedWorkspaceStateHolder(
    private val store: E2eeSessionStore,
    private val userId: String,
    private val userDisplayName: String,
    private val passkeyClient: RecoveryPasskeyClient? = null,
    private val accountController: AccountController? = null,
    private val workspaceBilling: WorkspaceBilling? = null,
    private val onSelectWorkspace: ((Workspace) -> Unit)? = null,
) {
    var step by mutableStateOf(CreateEncryptedStep.CONFIGURE_WORKSPACE)
        private set
    var vaultMode by mutableStateOf(InitialVaultSetupMode.RECOVERY_FILE)
    var availability by mutableStateOf<WorkspaceCreationAvailability?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var errorCode by mutableStateOf<String?>(null)
        private set
    var prfFallbackNotice by mutableStateOf(false)
        private set

    var createdWorkspaceId by mutableStateOf<String?>(null)
        private set
    var createdWorkspaceName by mutableStateOf("")
        private set
    var vaultMethodConfigured by mutableStateOf(false)
        private set
    var recoveryFileExported by mutableStateOf(false)
        private set
    var backupConfirmed by mutableStateOf(false)

    private var stagedRecoveryFile: SensitiveByteBuffer? = null
    private var adoptedWorkspace: Workspace? = null
    var hasPendingRecoveryFile by mutableStateOf(false)
        private set

    val hasSatisfiedBackupRequirement: Boolean
        get() = createdWorkspaceId != null && (recoveryFileExported || vaultMethodConfigured)

    val canCompleteWizard: Boolean
        get() = step == CreateEncryptedStep.MANDATORY_RECOVERY_GATE &&
            hasSatisfiedBackupRequirement &&
            backupConfirmed &&
            !busy

    suspend fun loadAvailability() {
        val account = accountController ?: return
        val billing = workspaceBilling ?: return
        availability = runCatching {
            account.withVerifiedIdentity(userId) { credential ->
                billing.creationAvailability(credential)
            }
        }.getOrNull()
    }

    fun switchToRecoveryFileFallback() {
        prfFallbackNotice = false
        errorCode = null
        vaultMode = InitialVaultSetupMode.RECOVERY_FILE
    }

    suspend fun createWorkspaceAndVault(
        workspaceName: String,
        rawPassword: String = "",
    ) {
        if (!RecoveryBackupSupport.isAvailable) {
            errorCode = RecoveryBackupSupport.UNAVAILABLE_CODE
            return
        }
        val trimmedName = workspaceName.trim()
        if (trimmedName.isEmpty()) {
            errorCode = "workspace_name_required"
            return
        }
        val gateway = store.commandGateway
        if (gateway == null) {
            errorCode = "e2ee_runtime_unavailable"
            return
        }
        if (vaultMode == InitialVaultSetupMode.PASSWORD) {
            if (NfcPasswordValidator.validate(rawPassword) !is PasswordValidationResult.Valid) {
                errorCode = "invalid_password"
                return
            }
        }

        busy = true
        errorCode = null
        prfFallbackNotice = false

        var passwordChars: CharArray? = null
        var passkeyCredId: String? = null
        var passkeyPrf: ByteArray? = null

        try {
            when (vaultMode) {
                InitialVaultSetupMode.PASSWORD -> {
                    passwordChars = NfcPasswordValidator.normalizeToChars(rawPassword)
                }
                InitialVaultSetupMode.PASSKEY_PRF -> {
                    val client = passkeyClient ?: throw PasskeyException(PasskeyError.PrfUnsupported)
                    val handle = userId.ifBlank { "lody-user" }.toByteArray(Charsets.UTF_8)
                    val reg = try {
                        client.createPasskey(
                            userHandle = handle,
                            userName = userDisplayName.ifBlank { "Lody recovery vault" },
                            excludeCredentialIds = emptyList(),
                        )
                    } finally {
                        handle.fill(0)
                    }
                    reg.use { r ->
                        val prf = r.prfFirst?.copyOf()
                        if (!r.prfEnabled || prf == null || prf.size != AndroidPasskeyBridge.PRF_KEY_BYTES) {
                            prf?.fill(0)
                            throw PasskeyException(PasskeyError.PrfUnsupported)
                        }
                        passkeyCredId = r.credentialId
                        passkeyPrf = prf
                    }
                }
                InitialVaultSetupMode.RECOVERY_FILE -> Unit
            }

            val targetWorkspaceId = createdWorkspaceId?.takeIf { it.isNotBlank() } ?: run {
                val newWorkspaceId = gateway.createEncryptedWorkspace(trimmedName)
                if (newWorkspaceId.isBlank()) {
                    errorCode = "create_workspace_failed"
                    return
                }
                // Persist the newly created workspace ID immediately so retrying a failed vault setup
                // re-runs vault creation for this workspace instead of creating a duplicate orphan.
                createdWorkspaceId = newWorkspaceId
                createdWorkspaceName = trimmedName
                newWorkspaceId
            }

            val vaultReq = E2eeCreateVaultRequest(
                workspaceId = targetWorkspaceId,
                password = passwordChars,
                passkeyCredentialId = passkeyCredId,
                passkeyPrfOutput = passkeyPrf,
            )
            store.createRecoveryVault(vaultReq)
            when (val recState = store.recoveryState.value) {
                is E2eeRecoveryState.Created -> {
                    val fileBytes = recState.result.recoveryFileBytes
                    if (vaultMode == InitialVaultSetupMode.RECOVERY_FILE && fileBytes.isEmpty()) {
                        errorCode = "recovery_file_export_failed"
                        return
                    }
                    stageRecoveryFile(fileBytes)
                    fileBytes.fill(0)
                    vaultMethodConfigured = (vaultMode != InitialVaultSetupMode.RECOVERY_FILE)
                    recoveryFileExported = false
                    backupConfirmed = false
                    step = CreateEncryptedStep.MANDATORY_RECOVERY_GATE
                }
                is E2eeRecoveryState.Failed -> {
                    errorCode = recState.code
                }
                else -> Unit
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ex: PasskeyException) {
            if (ex.error == PasskeyError.PrfUnsupported || ex.error == PasskeyError.Unsupported) {
                prfFallbackNotice = true
            }
            errorCode = ex.error.code
        } catch (ex: E2eeCommandFailure) {
            errorCode = ex.code
        } catch (_: Throwable) {
            errorCode = "create_workspace_failed"
        } finally {
            passwordChars?.fill('\u0000')
            passkeyPrf?.fill(0)
            busy = false
        }
    }

    /**
     * Writes the initial recovery file directly to the SAF [uri] (no unencrypted temp file)
     * and immediately zeroes the staged buffer. Guards against 0-byte writes if the buffer
     * was reset while the document picker was open by removing the empty SAF document.
     */
    suspend fun exportRecoveryFileToUri(contentResolver: ContentResolver, uri: Uri): Boolean {
        val staged = stagedRecoveryFile
        if (staged == null) {
            deleteEmptySafDocument(contentResolver, uri)
            errorCode = "recovery_file_export_unavailable"
            return false
        }
        val bytes = staged.copyBytes()
        if (bytes.isEmpty()) {
            deleteEmptySafDocument(contentResolver, uri)
            errorCode = "recovery_file_export_unavailable"
            return false
        }
        return try {
            withContext(Dispatchers.IO) {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                } ?: throw IOException("saf_output_unavailable")
            }
            clearStagedRecoveryFile()
            recoveryFileExported = true
            errorCode = null
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            deleteEmptySafDocument(contentResolver, uri)
            errorCode = "recovery_file_export_failed"
            false
        } finally {
            bytes.fill(0)
        }
    }

    /**
     * Adopts the already-created workspace when the user explicitly confirms leaving
     * the mandatory recovery gate early, so the created workspace is never orphaned.
     */
    suspend fun adoptCreatedWorkspaceForEarlyExit(): Workspace? {
        val wsId = createdWorkspaceId ?: return null
        busy = true
        return try {
            val adopted = adoptIfNeeded(wsId, createdWorkspaceName)
            clearSensitiveBuffers()
            adopted
        } finally {
            clearSensitiveBuffers()
            busy = false
        }
    }

    /**
     * Completes the wizard ONLY when the mandatory backup gate is satisfied.
     * Adopts/selects the newly created encrypted workspace and clears all sensitive buffers.
     */
    suspend fun finishWizard(): Workspace? {
        if (!canCompleteWizard) {
            errorCode = "e2ee_create_backup_required"
            return null
        }
        val wsId = createdWorkspaceId ?: return null
        busy = true
        try {
            val adopted = adoptIfNeeded(wsId, createdWorkspaceName)
            clearSensitiveBuffers()
            step = CreateEncryptedStep.COMPLETED
            return adopted
        } finally {
            clearSensitiveBuffers()
            busy = false
        }
    }

    private suspend fun adoptIfNeeded(wsId: String, wsName: String): Workspace {
        adoptedWorkspace?.let { existing ->
            if (existing.id == wsId) return existing
        }
        val baseWorkspace = Workspace(
            id = wsId,
            name = wsName,
            slug = wsId,
            contentMode = WorkspaceContentMode.E2EE,
        )
        val adopted = accountController?.adoptCreatedWorkspace(userId, baseWorkspace) ?: baseWorkspace
        adoptedWorkspace = adopted
        onSelectWorkspace?.invoke(adopted)
        return adopted
    }

    private fun deleteEmptySafDocument(contentResolver: ContentResolver, uri: Uri) {
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
            runCatching { DocumentsContract.deleteDocument(contentResolver, uri) }
        }
    }

    fun clearSensitiveBuffers() {
        clearStagedRecoveryFile()
    }

    private fun stageRecoveryFile(bytes: ByteArray) {
        clearStagedRecoveryFile()
        if (bytes.isNotEmpty()) {
            stagedRecoveryFile = SensitiveByteBuffer(bytes)
            hasPendingRecoveryFile = true
        }
    }

    private fun clearStagedRecoveryFile() {
        stagedRecoveryFile?.close()
        stagedRecoveryFile = null
        hasPendingRecoveryFile = false
    }
}
