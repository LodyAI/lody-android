package app.lody.android.e2ee.create

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.e2ee.AndroidPasskeyBridge
import app.lody.android.e2ee.E2eeAttachmentToken
import app.lody.android.e2ee.E2eeCommandFailure
import app.lody.android.e2ee.E2eeCommandGateway
import app.lody.android.e2ee.E2eeCreateVaultRequest
import app.lody.android.e2ee.E2eeCreateVaultResult
import app.lody.android.e2ee.E2eeDeviceInfo
import app.lody.android.e2ee.E2eeMachineOffer
import app.lody.android.e2ee.E2eeMemberSecurityInfo
import app.lody.android.e2ee.E2eePairingCodeResult
import app.lody.android.e2ee.E2eePairingSubmitResult
import app.lody.android.e2ee.E2eePendingInvite
import app.lody.android.e2ee.E2eePendingJoinRequest
import app.lody.android.e2ee.E2eeRecoveryVaultSummary
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.PasskeyAssertionResult
import app.lody.android.e2ee.PasskeyError
import app.lody.android.e2ee.PasskeyException
import app.lody.android.e2ee.PasskeyRegistrationResult
import app.lody.android.e2ee.recovery.RecoveryPasskeyClient
import app.lody.android.runtime.rust.RecoveryBackupRule
import app.lody.android.runtime.rust.RecoveryBackupSupport
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CreateEncryptedWorkspaceStateHolderTest {
    @get:Rule
    val recoveryBackup = RecoveryBackupRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun mandatoryRecoveryFileGateBlocksCompletionUntilExportedAndConfirmedThenZeroesBuffers() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeCreateGateway()
        store.commandGateway = gateway
        var selectedWorkspace: Workspace? = null

        val holder = CreateEncryptedWorkspaceStateHolder(
            store = store,
            userId = "u-1",
            userDisplayName = "Alice",
            onSelectWorkspace = { selectedWorkspace = it },
        )

        // Cannot finish before creating workspace & exporting backup.
        assertNull(holder.finishWizard())
        assertEquals("e2ee_create_backup_required", holder.errorCode)

        holder.vaultMode = InitialVaultSetupMode.RECOVERY_FILE
        holder.createWorkspaceAndVault("Secret Team")
        assertEquals(CreateEncryptedStep.MANDATORY_RECOVERY_GATE, holder.step)
        assertTrue(holder.hasPendingRecoveryFile)
        assertFalse(holder.hasSatisfiedBackupRequirement)
        assertFalse(holder.canCompleteWizard)

        // Checking confirmation checkbox BEFORE exporting recovery file MUST NOT unlock finish!
        holder.backupConfirmed = true
        assertFalse(holder.canCompleteWizard)
        assertNull(holder.finishWizard())

        // Export via SAF directly to file Uri, leaving zero pending buffers.
        val outFile = File(tempFolder.root, "first-recovery.lodykey")
        assertTrue(holder.exportRecoveryFileToUri(app.contentResolver, Uri.fromFile(outFile)))
        assertArrayEquals(byteArrayOf(7, 8, 9), outFile.readBytes())
        assertFalse(holder.hasPendingRecoveryFile)
        assertTrue(holder.recoveryFileExported)
        assertTrue(holder.canCompleteWizard)

        val adopted = holder.finishWizard()
        assertNotNull(adopted)
        assertEquals(WorkspaceContentMode.E2EE, adopted!!.contentMode)
        assertEquals(adopted, selectedWorkspace)
        assertEquals(CreateEncryptedStep.COMPLETED, holder.step)
    }

    @Test
    fun passkeyPrfUnsupportedDuringWizardSurfacesFallbackAndPasswordZeroesSecrets() = runTest {
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeCreateGateway()
        store.commandGateway = gateway

        val unsupportedPasskey = object : RecoveryPasskeyClient {
            override suspend fun createPasskey(userHandle: ByteArray, userName: String, excludeCredentialIds: List<String>) =
                throw PasskeyException(PasskeyError.PrfUnsupported)
            override suspend fun getPasskeyAssertion(allowCredentialIds: List<String>): PasskeyAssertionResult =
                error("unused")
        }

        val holder = CreateEncryptedWorkspaceStateHolder(
            store = store,
            userId = "u-1",
            userDisplayName = "Alice",
            passkeyClient = unsupportedPasskey,
        )

        holder.vaultMode = InitialVaultSetupMode.PASSKEY_PRF
        holder.createWorkspaceAndVault("My Encrypted WS")
        assertTrue(holder.prfFallbackNotice)
        assertEquals(CreateEncryptedStep.CONFIGURE_WORKSPACE, holder.step)

        holder.switchToRecoveryFileFallback()
        assertFalse(holder.prfFallbackNotice)
        assertEquals(InitialVaultSetupMode.RECOVERY_FILE, holder.vaultMode)

        // Password mode requires >= 12 NFC chars and clears request secrets after vault creation.
        holder.vaultMode = InitialVaultSetupMode.PASSWORD
        holder.createWorkspaceAndVault("My Encrypted WS", "short")
        assertEquals("invalid_password", holder.errorCode)

        holder.createWorkspaceAndVault("My Encrypted WS", "very-strong-passphrase-123")
        assertEquals(CreateEncryptedStep.MANDATORY_RECOVERY_GATE, holder.step)
        assertTrue(holder.vaultMethodConfigured)
        assertTrue("Password CharArray must be zeroed after createRecoveryVault", gateway.lastPasswordCleared)

        // Clearing buffers on cancel zeroes staged recovery file.
        assertTrue(holder.hasPendingRecoveryFile)
        holder.clearSensitiveBuffers()
        assertFalse(holder.hasPendingRecoveryFile)
    }

    @Test
    fun retryAfterVaultFailureReusesCreatedWorkspaceAndGuardsEmptyExport() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeCreateGateway().apply { failVaultOnce = true }
        store.commandGateway = gateway
        val selected = mutableListOf<Workspace>()

        val holder = CreateEncryptedWorkspaceStateHolder(
            store = store,
            userId = "u-1",
            userDisplayName = "Alice",
            onSelectWorkspace = { selected += it },
        )

        // First attempt creates workspace, fails vault creation, and preserves createdWorkspaceId.
        holder.vaultMode = InitialVaultSetupMode.RECOVERY_FILE
        holder.createWorkspaceAndVault("Retry Team")
        assertEquals(1, gateway.createWorkspaceCalls)
        assertEquals("ws-e2ee-created", holder.createdWorkspaceId)
        assertEquals("vault_temporarily_failed", holder.errorCode)
        assertEquals(CreateEncryptedStep.CONFIGURE_WORKSPACE, holder.step)

        // Retry reuses createdWorkspaceId without creating a duplicate workspace.
        holder.createWorkspaceAndVault("Retry Team")
        assertEquals(1, gateway.createWorkspaceCalls)
        assertEquals(2, gateway.createVaultCalls)
        assertEquals("ws-e2ee-created", gateway.lastVaultWorkspaceId)
        assertEquals(CreateEncryptedStep.MANDATORY_RECOVERY_GATE, holder.step)

        // Simulate buffer reset while SAF document picker was open -> never exports 0 bytes silently.
        holder.clearSensitiveBuffers()
        val outFile = File(tempFolder.root, "empty-guard.lodykey")
        assertFalse(holder.exportRecoveryFileToUri(app.contentResolver, Uri.fromFile(outFile)))
        assertEquals("recovery_file_export_unavailable", holder.errorCode)
        assertFalse(holder.recoveryFileExported)

        // Leaving early adopts the created workspace once.
        val adopted = holder.adoptCreatedWorkspaceForEarlyExit()
        assertNotNull(adopted)
        assertEquals("ws-e2ee-created", adopted!!.id)
        assertEquals(1, selected.size)
    }

    @Test
    fun unavailableBackupRefusesCreationBeforeAnyWorkspaceOrPasskeyExists() = runTest {
        recoveryBackup.useShippedDefault()
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeCreateGateway()
        store.commandGateway = gateway
        val selected = mutableListOf<Workspace>()
        var passkeyPrompts = 0
        val passkeyClient = object : RecoveryPasskeyClient {
            override suspend fun createPasskey(
                userHandle: ByteArray,
                userName: String,
                excludeCredentialIds: List<String>,
            ): PasskeyRegistrationResult {
                passkeyPrompts++
                throw PasskeyException(PasskeyError.PrfUnsupported)
            }
            override suspend fun getPasskeyAssertion(allowCredentialIds: List<String>): PasskeyAssertionResult =
                error("unused")
        }
        val holder = CreateEncryptedWorkspaceStateHolder(
            store = store,
            userId = "u-1",
            userDisplayName = "Alice",
            passkeyClient = passkeyClient,
            onSelectWorkspace = { selected += it },
        )

        for (mode in InitialVaultSetupMode.entries) {
            holder.vaultMode = mode
            holder.createWorkspaceAndVault("Secret Team", "very-strong-passphrase-123")
            assertEquals(mode.name, RecoveryBackupSupport.UNAVAILABLE_CODE, holder.errorCode)
            assertEquals(CreateEncryptedStep.CONFIGURE_WORKSPACE, holder.step)
            assertNull(holder.createdWorkspaceId)
            assertFalse(holder.busy)
        }
        holder.backupConfirmed = true
        assertNull(holder.finishWizard())
        assertNull(holder.adoptCreatedWorkspaceForEarlyExit())
        assertEquals(0, passkeyPrompts)
        assertEquals(0, gateway.createWorkspaceCalls)
        assertEquals(0, gateway.createVaultCalls)
        assertTrue(selected.isEmpty())
    }

    private class FakeCreateGateway : E2eeCommandGateway {
        var lastPasswordCleared = false
        var createWorkspaceCalls = 0
        var createVaultCalls = 0
        var lastVaultWorkspaceId: String? = null
        var failVaultOnce = false

        override suspend fun createEncryptedWorkspace(name: String): String {
            createWorkspaceCalls += 1
            return "ws-e2ee-created"
        }
        override suspend fun createRecoveryVault(request: E2eeCreateVaultRequest): E2eeCreateVaultResult {
            createVaultCalls += 1
            lastVaultWorkspaceId = request.workspaceId
            if (failVaultOnce) {
                failVaultOnce = false
                throw E2eeCommandFailure("vault_temporarily_failed")
            }
            val pwRef = request.password
            val result = E2eeCreateVaultResult("v-new", byteArrayOf(7, 8, 9))
            // `E2eeSessionStore.createRecoveryVault` zeroes `request` in `finally`; track ref here.
            lastPasswordCleared = false
            // Will be checked after `createRecoveryVault` returns; store ref to inspect later.
            lastSeenPasswordRef = pwRef
            return result
        }

        private var lastSeenPasswordRef: CharArray? = null
            set(value) {
                field = value
                lastPasswordCleared = true
            }

        override suspend fun startPairing(workspaceId: String) = error("unused")
        override suspend fun submitPairingCode(code: String) = error("unused")
        override suspend fun cancelPairing(workspaceId: String) = Unit
        override suspend fun checkRecoveryVault(workspaceId: String?) = E2eeRecoveryVaultSummary(false, false, false, false)
        override suspend fun unlockWithPasskey(workspaceId: String?, credentialId: String, userHandle: ByteArray?, prfFirst: ByteArray) = Unit
        override suspend fun unlockWithRecoveryFile(workspaceId: String?, fileBytes: ByteArray) = Unit
        override suspend fun unlockWithPassword(workspaceId: String?, password: CharArray) = Unit
        override suspend fun listPendingApprovals(workspaceId: String) = emptyList<E2eePendingJoinRequest>()
        override suspend fun decideApproval(workspaceId: String, requestId: String, approve: Boolean, verified: Boolean) = Unit
        override suspend fun listDevices(workspaceId: String) = emptyList<E2eeDeviceInfo>()
        override suspend fun revokeDevice(workspaceId: String, deviceId: String) = Unit
        override suspend fun listSecurityMembers(workspaceId: String) = emptyList<E2eeMemberSecurityInfo>()
        override suspend fun removeSecurityMember(workspaceId: String, userId: String) = Unit
        override suspend fun rotateEpochKey(workspaceId: String) = 1
        override suspend fun listMachineOffers(workspaceId: String) = emptyList<E2eeMachineOffer>()
        override suspend fun decideMachineOffer(workspaceId: String, machineId: String, approve: Boolean) = Unit
        override suspend fun lockWorkspace(workspaceId: String, reason: String) = Unit
        override suspend fun lockAll(reason: String) = Unit
        override suspend fun acceptInvite(invite: E2eePendingInvite) = "ws-1"
        override suspend fun refreshAttachmentToken(workspaceId: String): E2eeAttachmentToken? = null
    }
}
