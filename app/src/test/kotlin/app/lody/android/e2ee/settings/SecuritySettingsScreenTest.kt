package app.lody.android.e2ee.settings

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.designsystem.LodyTheme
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
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A tall screen keeps every LazyColumn section composed, so absence checks are meaningful. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w411dp-h3000dp")
class SecuritySettingsScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val emptyCopy = listOf(
        "No devices found.",
        "No workspace members loaded.",
        "No pending join or device requests.",
    )

    private fun render(store: E2eeSessionStore, encrypted: Boolean = true) {
        composeRule.setContent {
            LodyTheme {
                SecuritySettingsScreen(
                    e2eeStore = store,
                    workspaceId = "ws-1",
                    workspaceName = "Acme",
                    isEncryptedWorkspace = encrypted,
                    onOpenRecoveryVault = {},
                    onOpenMachineOffers = {},
                    onOpenCreateEncrypted = {},
                    onBack = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun defaultBuildWithoutRuntimeShowsUnavailableCardNotEmptyLists() {
        // Default Android build: the Rust runtime is off, so the store has no command gateway.
        render(E2eeSessionStore(WorkspaceModePins()))

        composeRule.onNodeWithTag("security-unavailable").assertIsDisplayed()
        composeRule.onNodeWithText("Not available on Android yet").assertIsDisplayed()
        for (text in emptyCopy) composeRule.onNodeWithText(text).assertDoesNotExist()
        composeRule.onNodeWithTag("security-rotate-epoch").assertDoesNotExist()
    }

    @Test
    fun failedLoadsShowRetryableErrorsNotEmptyLists() {
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FailingGateway()
        store.commandGateway = gateway
        render(store)

        for (tag in listOf("security-approvals-failed", "security-devices-failed", "security-members-failed")) {
            composeRule.onNodeWithTag(tag).assertIsDisplayed()
        }
        for (text in emptyCopy) composeRule.onNodeWithText(text).assertDoesNotExist()
        composeRule.onNodeWithTag("security-unavailable").assertDoesNotExist()

        // Retry reloads; once the data really loads (and is empty) the empty copy may appear.
        gateway.fail = false
        val before = gateway.loads
        composeRule.onAllNodesWithTag("security-section-retry")[0].performClick()
        composeRule.waitUntil(3_000L) { gateway.loads >= before + 3 }
        composeRule.waitForIdle()
        for (text in emptyCopy) composeRule.onNodeWithText(text).assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("security-section-retry").fetchSemanticsNodes().size)
    }

    @Test
    fun unavailableRecoveryBackupHidesVaultAndCreationRowsAndSaysThereIsNoBackup() {
        val store = E2eeSessionStore(WorkspaceModePins())
        store.commandGateway = FailingGateway().apply { fail = false }
        render(store)

        composeRule.onNodeWithText("Recovery Vault").assertDoesNotExist()
        composeRule.onNodeWithText("Recovery backup isn’t available on Android yet.", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Machine Offers", substring = true).assertIsDisplayed()
    }

    @Test
    fun unavailableRecoveryBackupHidesEntriesForStandardWorkspace() {
        render(E2eeSessionStore(WorkspaceModePins()), encrypted = false)

        composeRule.onNodeWithText("Recovery Vault", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("New Encrypted Workspace").assertDoesNotExist()
        composeRule.onNodeWithText("This workspace is not end-to-end encrypted.").assertIsDisplayed()
    }

    private class FailingGateway : E2eeCommandGateway {
        var fail = true
        var loads = 0
        private fun <T> load(value: T): T {
            loads++
            if (fail) throw E2eeCommandFailure("network_unavailable")
            return value
        }
        override suspend fun listPendingApprovals(workspaceId: String) = load(emptyList<E2eePendingJoinRequest>())
        override suspend fun listDevices(workspaceId: String) = load(emptyList<E2eeDeviceInfo>())
        override suspend fun listSecurityMembers(workspaceId: String) = load(emptyList<E2eeMemberSecurityInfo>())
        override suspend fun startPairing(workspaceId: String) = E2eePairingCodeResult("0123456789ABCDEFGHJKMNPQRSTV", null, null)
        override suspend fun submitPairingCode(code: String) = E2eePairingSubmitResult("ws-1", "req-1", null)
        override suspend fun cancelPairing(workspaceId: String) = Unit
        override suspend fun checkRecoveryVault(workspaceId: String?) = E2eeRecoveryVaultSummary(false, false, false, false)
        override suspend fun unlockWithPasskey(workspaceId: String?, credentialId: String, userHandle: ByteArray?, prfFirst: ByteArray) = Unit
        override suspend fun unlockWithRecoveryFile(workspaceId: String?, fileBytes: ByteArray) = Unit
        override suspend fun unlockWithPassword(workspaceId: String?, password: CharArray) = Unit
        override suspend fun createRecoveryVault(request: E2eeCreateVaultRequest) = E2eeCreateVaultResult("v", byteArrayOf())
        override suspend fun decideApproval(workspaceId: String, requestId: String, approve: Boolean, verified: Boolean) = Unit
        override suspend fun revokeDevice(workspaceId: String, deviceId: String) = Unit
        override suspend fun removeSecurityMember(workspaceId: String, userId: String) = Unit
        override suspend fun rotateEpochKey(workspaceId: String) = 1
        override suspend fun listMachineOffers(workspaceId: String) = emptyList<E2eeMachineOffer>()
        override suspend fun decideMachineOffer(workspaceId: String, machineId: String, approve: Boolean) = Unit
        override suspend fun lockWorkspace(workspaceId: String, reason: String) = Unit
        override suspend fun lockAll(reason: String) = Unit
        override suspend fun acceptInvite(invite: E2eePendingInvite) = "ws-1"
        override suspend fun createEncryptedWorkspace(name: String) = "ws-new"
        override suspend fun refreshAttachmentToken(workspaceId: String): E2eeAttachmentToken? = null
    }
}
