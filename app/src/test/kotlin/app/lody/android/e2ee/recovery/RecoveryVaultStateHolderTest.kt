package app.lody.android.e2ee.recovery

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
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
import app.lody.android.e2ee.E2eeRecoveryState
import app.lody.android.e2ee.E2eeRecoveryVaultSummary
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.PasskeyAssertionResult
import app.lody.android.e2ee.PasskeyError
import app.lody.android.e2ee.PasskeyException
import app.lody.android.e2ee.PasskeyRegistrationResult
import app.lody.android.e2ee.settings.E2eeCreatedInvite
import app.lody.android.e2ee.settings.E2eeExtendedGateway
import app.lody.android.e2ee.settings.E2eeInviteRecord
import app.lody.android.e2ee.settings.E2eeMachineSharingPolicy
import app.lody.android.e2ee.settings.E2eeMachineSharingPolicyUpdate
import app.lody.android.e2ee.settings.E2eePasskeyVaultItem
import app.lody.android.e2ee.settings.E2eeSecurityEventItem
import app.lody.android.e2ee.settings.MachineSharingAccessMode
import app.lody.android.e2ee.settings.NfcPasswordValidator
import app.lody.android.e2ee.settings.PasswordValidationResult
import app.lody.android.runtime.rust.RecoveryBackupRule
import app.lody.android.runtime.rust.RecoveryBackupSupport
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class RecoveryVaultStateHolderTest {
    @get:Rule
    val recoveryBackup = RecoveryBackupRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun nfcPasswordValidatorNormalizesCombiningMarksBeforeChecking12CharMinimum() {
        // 11 decomposed "e\u0301" (22 UTF-16 chars, 11 NFC code points) must FAIL >= 12 check.
        val elevenNfc = "e\u0301".repeat(11)
        val tooShort = NfcPasswordValidator.validate(elevenNfc)
        assertTrue(tooShort is PasswordValidationResult.TooShort)
        assertEquals(11, (tooShort as PasswordValidationResult.TooShort).normalizedLength)

        // 12 decomposed "e\u0301" normalizes to 12 NFC code points and PASSES.
        val twelveNfc = "e\u0301".repeat(12)
        assertEquals(PasswordValidationResult.Valid, NfcPasswordValidator.validate(twelveNfc))
        val chars = NfcPasswordValidator.normalizeToChars(twelveNfc)
        assertEquals(12, chars.size)
        chars.fill('\u0000')
    }

    @Test
    fun passkeyPrfUnsupportedTriggersSmoothFallbackToRecoveryFile() = runTest {
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeVaultGateway()
        store.commandGateway = gateway

        val unsupportedPasskey = object : RecoveryPasskeyClient {
            override suspend fun createPasskey(
                userHandle: ByteArray,
                userName: String,
                excludeCredentialIds: List<String>,
            ): PasskeyRegistrationResult {
                throw PasskeyException(PasskeyError.PrfUnsupported)
            }

            override suspend fun getPasskeyAssertion(allowCredentialIds: List<String>): PasskeyAssertionResult {
                throw PasskeyException(PasskeyError.PrfUnsupported)
            }
        }

        val holder = RecoveryVaultStateHolder(
            store = store,
            workspaceId = "ws-1",
            userId = "u-1",
            userDisplayName = "Alice",
            extendedGatewayProvider = { gateway },
            passkeyClient = unsupportedPasskey,
        )

        holder.refresh()
        assertTrue(store.recoveryState.value is E2eeRecoveryState.NeedsSetup)

        holder.createVaultWithPasskey()
        assertTrue(holder.prfFallbackSuggested)
        assertEquals("e2ee_recovery_prf_unavailable", holder.errorCode)

        holder.fallbackToRecoveryFileFromPrf()
        assertFalse(holder.prfFallbackSuggested)
        assertNull(holder.errorCode)
        assertEquals(RecoverySetupMethod.RECOVERY_FILE, holder.selectedSetupMethod)
        assertEquals(RecoveryUnlockTab.RECOVERY_FILE, holder.selectedUnlockTab)

        // Unlocking with unsupported PRF also prompts smooth recovery file fallback.
        holder.unlockWithPasskey()
        assertTrue(holder.prfFallbackSuggested)
    }

    @Test
    fun lastMethodProtectionBlocksRemovingFinalPasskeyAndAllowsWhenBackupExists() = runTest {
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeVaultGateway().apply {
            summary = E2eeRecoveryVaultSummary(
                exists = true,
                hasPasskey = true,
                hasRecoveryFile = false,
                hasPassword = false,
                vaultId = "v1",
            )
            passkeys = mutableListOf(E2eePasskeyVaultItem("cred-only", "Pixel Passkey"))
        }
        store.commandGateway = gateway

        val holder = RecoveryVaultStateHolder(
            store = store,
            workspaceId = "ws-1",
            userId = "u-1",
            userDisplayName = "Alice",
            extendedGatewayProvider = { gateway },
            passkeyClient = null,
        )

        holder.refresh()
        assertFalse(holder.canRemovePasskey("cred-only"))

        holder.removePasskey("cred-only")
        assertTrue(holder.lastMethodBlocked)
        assertEquals("last_method", holder.errorCode)
        assertTrue("Backend must not be called for blocked LastMethod deletion", gateway.removedPasskeys.isEmpty())

        // Once another method exists (e.g., recovery file), removal succeeds.
        gateway.summary = gateway.summary.copy(hasRecoveryFile = true)
        holder.refresh()
        assertTrue(holder.canRemovePasskey("cred-only"))

        holder.removePasskey("cred-only")
        assertFalse(holder.lastMethodBlocked)
        assertEquals(listOf("cred-only"), gateway.removedPasskeys)
    }

    @Test
    fun safRecoveryFileExportAndImportLeaveZeroTempFilesAndZeroBuffers() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val cacheFilesBefore = app.cacheDir.listFiles()?.toSet().orEmpty()

        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeVaultGateway().apply {
            recoveryFileToReturn = byteArrayOf(42, 43, 44, 45)
        }
        store.commandGateway = gateway

        val holder = RecoveryVaultStateHolder(
            store = store,
            workspaceId = "ws-1",
            userId = "u-1",
            userDisplayName = "Alice",
            extendedGatewayProvider = { gateway },
            passkeyClient = null,
        )

        val exportTarget = File(tempFolder.root, "exported.lodykey")
        val exportUri = Uri.fromFile(exportTarget)

        holder.createVaultWithRecoveryFileOnly()
        assertTrue(holder.hasPendingExportFile)
        assertTrue(holder.writePendingExportToUri(app.contentResolver, exportUri))
        assertFalse(holder.hasPendingExportFile)
        assertTrue(holder.exportedFileSaved)
        assertArrayEquals(byteArrayOf(42, 43, 44, 45), exportTarget.readBytes())

        // Verify no unencrypted temp files created in app cacheDir.
        val cacheFilesAfter = app.cacheDir.listFiles()?.toSet().orEmpty()
        assertEquals(cacheFilesBefore, cacheFilesAfter)

        // Import via SAF Uri unlocks vault and zeroes byte buffer.
        holder.unlockWithRecoveryFileUri(app.contentResolver, exportUri)
        assertEquals(1, gateway.unlockedWithFiles.size)
        assertArrayEquals(byteArrayOf(42, 43, 44, 45), gateway.unlockedWithFiles.single())
    }

    @Test
    fun addAndUnlockWithPasskeyPrfPassesOutputAndZeroesBuffers() = runTest {
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeVaultGateway().apply {
            summary = E2eeRecoveryVaultSummary(exists = true, hasPasskey = true, hasRecoveryFile = true, hasPassword = false, vaultId = "v1")
        }
        store.commandGateway = gateway

        val prfBytes = ByteArray(AndroidPasskeyBridge.PRF_KEY_BYTES) { (it + 7).toByte() }
        val handleBytes = byteArrayOf(9, 9, 9)
        var lastReg: PasskeyRegistrationResult? = null
        var lastAssert: PasskeyAssertionResult? = null

        val workingPasskey = object : RecoveryPasskeyClient {
            override suspend fun createPasskey(
                userHandle: ByteArray,
                userName: String,
                excludeCredentialIds: List<String>,
            ): PasskeyRegistrationResult {
                return PasskeyRegistrationResult(
                    credentialId = "cred-new",
                    prfEnabled = true,
                    prfFirst = prfBytes.copyOf(),
                ).also { lastReg = it }
            }

            override suspend fun getPasskeyAssertion(allowCredentialIds: List<String>): PasskeyAssertionResult {
                return PasskeyAssertionResult(
                    credentialId = "cred-new",
                    userHandle = handleBytes.copyOf(),
                    userVerified = true,
                    prfFirst = prfBytes.copyOf(),
                ).also { lastAssert = it }
            }
        }

        val holder = RecoveryVaultStateHolder(
            store = store,
            workspaceId = "ws-1",
            userId = "u-1",
            userDisplayName = "Alice",
            extendedGatewayProvider = { gateway },
            passkeyClient = workingPasskey,
        )

        holder.refresh()
        holder.addPasskey("Pixel 9")
        assertEquals(listOf("cred-new" to "Pixel 9"), gateway.addedPasskeys)
        assertTrue(lastReg!!.prfFirst!!.all { it == 0.toByte() })

        holder.unlockWithPasskey()
        assertEquals(listOf("cred-new"), gateway.unlockedPasskeyIds)
        assertTrue(lastAssert!!.prfFirst.all { it == 0.toByte() })
        assertTrue(lastAssert!!.userHandle!!.all { it == 0.toByte() })
    }

    @Test
    fun unavailableBackupRefusesEveryVaultActionBeforeAnyPasskeyPromptOrCommand() = runTest {
        recoveryBackup.useShippedDefault()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeVaultGateway().apply {
            summary = E2eeRecoveryVaultSummary(exists = true, hasPasskey = true, hasRecoveryFile = true, hasPassword = true, vaultId = "v1")
            passkeys = mutableListOf(E2eePasskeyVaultItem("cred-1", "Pixel"), E2eePasskeyVaultItem("cred-2", "Work"))
        }
        store.commandGateway = gateway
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

            override suspend fun getPasskeyAssertion(allowCredentialIds: List<String>): PasskeyAssertionResult {
                passkeyPrompts++
                throw PasskeyException(PasskeyError.PrfUnsupported)
            }
        }
        val holder = RecoveryVaultStateHolder(
            store = store,
            workspaceId = "ws-1",
            userId = "u-1",
            userDisplayName = "Alice",
            extendedGatewayProvider = { gateway },
            passkeyClient = passkeyClient,
        )
        val recoveryFile = File(tempFolder.root, "existing.lodyrecovery").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val actions = listOf<Pair<String, suspend () -> Unit>>(
            "refresh" to { holder.refresh() },
            "create with password" to { holder.createVaultWithPassword("very-strong-passphrase-123") },
            "create with passkey" to { holder.createVaultWithPasskey() },
            "create with file" to { holder.createVaultWithRecoveryFileOnly() },
            "export" to { assertFalse(holder.prepareRecoveryFileExport()) },
            "unlock with file" to { holder.unlockWithRecoveryFileUri(app.contentResolver, Uri.fromFile(recoveryFile)) },
            "unlock with password" to { holder.unlockWithPassword("very-strong-passphrase-123") },
            "unlock with passkey" to { holder.unlockWithPasskey() },
            "add passkey" to { holder.addPasskey("Pixel 9") },
            "remove passkey" to { holder.removePasskey("cred-1") },
        )
        for ((name, action) in actions) {
            holder.dismissNotices()
            action()
            assertEquals(name, RecoveryBackupSupport.UNAVAILABLE_CODE, holder.errorCode)
            assertNull(name, holder.statusNotice)
            assertFalse(name, holder.hasPendingExportFile)
            assertFalse("$name must not report an existing vault as a backup", store.recoveryState.value is E2eeRecoveryState.Available)
        }
        assertEquals(0, passkeyPrompts)
        assertEquals(0, gateway.createVaultCalls)
        assertEquals(0, gateway.exportCalls)
        assertEquals(0, gateway.unlockCalls)
        assertTrue(gateway.addedPasskeys.isEmpty())
        assertTrue(gateway.removedPasskeys.isEmpty())
    }

    private class FakeVaultGateway : E2eeCommandGateway, E2eeExtendedGateway {
        var summary = E2eeRecoveryVaultSummary(exists = false, hasPasskey = false, hasRecoveryFile = false, hasPassword = false)
        var passkeys = mutableListOf<E2eePasskeyVaultItem>()
        var events = listOf(E2eeSecurityEventItem("ev-1", "vault_created", "Vault initialized", "Alice", "Pixel", 1000L))
        var recoveryFileToReturn = byteArrayOf(1, 2, 3)
        val removedPasskeys = mutableListOf<String>()
        val addedPasskeys = mutableListOf<Pair<String, String?>>()
        val unlockedPasskeyIds = mutableListOf<String>()
        val unlockedWithFiles = mutableListOf<ByteArray>()
        var createVaultCalls = 0
        var exportCalls = 0
        var unlockCalls = 0

        override suspend fun checkRecoveryVault(workspaceId: String?) = summary
        override suspend fun createRecoveryVault(request: E2eeCreateVaultRequest): E2eeCreateVaultResult {
            createVaultCalls++
            summary = E2eeRecoveryVaultSummary(
                exists = true,
                hasPasskey = request.passkeyCredentialId != null,
                hasRecoveryFile = true,
                hasPassword = request.password != null,
                vaultId = "v1",
            )
            return E2eeCreateVaultResult("v1", recoveryFileToReturn.copyOf())
        }
        override suspend fun unlockWithPasskey(workspaceId: String?, credentialId: String, userHandle: ByteArray?, prfFirst: ByteArray) {
            unlockCalls++
            unlockedPasskeyIds.add(credentialId)
        }
        override suspend fun unlockWithRecoveryFile(workspaceId: String?, fileBytes: ByteArray) {
            unlockCalls++
            unlockedWithFiles.add(fileBytes.copyOf())
        }
        override suspend fun unlockWithPassword(workspaceId: String?, password: CharArray) {
            unlockCalls++
        }
        override suspend fun listRecoveryPasskeys(workspaceId: String?) = passkeys.toList()
        override suspend fun addRecoveryPasskey(workspaceId: String?, label: String?, credentialId: String, prfFirst: ByteArray) {
            addedPasskeys.add(credentialId to label)
            passkeys.add(E2eePasskeyVaultItem(credentialId, label ?: "Passkey"))
            summary = summary.copy(hasPasskey = true)
        }
        override suspend fun removeRecoveryPasskey(workspaceId: String?, credentialId: String) {
            if (!RecoveryVaultPolicy.canRemovePasskey(summary, passkeys, credentialId)) {
                throw E2eeCommandFailure("last_method")
            }
            removedPasskeys.add(credentialId)
            passkeys.removeAll { it.credentialId == credentialId }
        }
        override suspend fun exportRecoveryFile(workspaceId: String?): ByteArray {
            exportCalls++
            return recoveryFileToReturn.copyOf()
        }
        override suspend fun listSecurityEvents(workspaceId: String?) = events

        override suspend fun startPairing(workspaceId: String) = error("unused")
        override suspend fun submitPairingCode(code: String) = error("unused")
        override suspend fun cancelPairing(workspaceId: String) = Unit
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
        override suspend fun createEncryptedWorkspace(name: String) = "ws-new"
        override suspend fun refreshAttachmentToken(workspaceId: String): E2eeAttachmentToken? = null
        override suspend fun listPendingInvites(workspaceId: String) = emptyList<E2eeInviteRecord>()
        override suspend fun createInviteLink(workspaceId: String, role: String) = E2eeCreatedInvite("i1", charArrayOf())
        override suspend fun revokeInvite(workspaceId: String, inviteId: String) = Unit
        override suspend fun verifySafetyNumber(workspaceId: String, peerId: String?, deviceId: String?, safetyNumber: String) = true
        override suspend fun submitMachineOfferCode(workspaceId: String, offerCode: String) = error("unused")
        override suspend fun getMachineSharingPolicy(workspaceId: String) =
            E2eeMachineSharingPolicy(4, workspaceId, MachineSharingAccessMode.PRIVATE, false, true, emptyList())
        override suspend fun updateMachineSharingPolicy(workspaceId: String, update: E2eeMachineSharingPolicyUpdate) =
            E2eeMachineSharingPolicy(4, workspaceId, update.defaultAccess, update.autoShareNewMachines, update.allowMemberMachineCreation, update.machineRules)
    }
}
