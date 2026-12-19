package app.lody.android.e2ee.machines

import android.app.Application
import app.lody.android.auth.WorkspaceModePins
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
import app.lody.android.e2ee.settings.E2eeCreatedInvite
import app.lody.android.e2ee.settings.E2eeExtendedGateway
import app.lody.android.e2ee.settings.E2eeInviteRecord
import app.lody.android.e2ee.settings.E2eeMachineSharingPolicy
import app.lody.android.e2ee.settings.E2eeMachineSharingPolicyUpdate
import app.lody.android.e2ee.settings.E2eePasskeyVaultItem
import app.lody.android.e2ee.settings.E2eeSecurityEventItem
import app.lody.android.e2ee.settings.MachineSharingAccessMode
import app.lody.android.e2ee.settings.MachineSharingRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class E2eeMachinesStateHolderTest {

    @Test
    fun offerInputParserExtractsRawCodeJsonAndDeepLink() {
        assertNull(E2eeMachineOfferInputParser.parseCode("  "))
        assertNull(E2eeMachineOfferInputParser.parseCode("ab"))
        assertEquals("OFFER-1234", E2eeMachineOfferInputParser.parseCode("  OFFER-1234 "))
        assertEquals("OFFER-QR", E2eeMachineOfferInputParser.parseCode("""{"offerCode":"OFFER-QR"}"""))
        assertEquals("OFFER-URI", E2eeMachineOfferInputParser.parseCode("lody://machine-offer?code=OFFER-URI"))
    }

    @Test
    fun machineOfferAuthorizationAndSharingV4PolicyRoundTripWithRollback() = runTest {
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeMachinesGateway()
        store.commandGateway = gateway

        val holder = E2eeMachinesStateHolder(store, "ws-1") { gateway }
        holder.refreshAll()

        assertEquals(1, holder.pairedMachines.size)
        assertEquals(MachineSharingAccessMode.PRIVATE, holder.draftDefaultAccess)
        assertFalse(holder.hasUnsavedPolicyChanges)

        // Submit CLI offer code -> opens pendingAuthorizeOffer -> authorize.
        holder.submitOfferCode("lody://machine-offer?code=CLI-9988")
        assertNotNull(holder.pendingAuthorizeOffer)
        assertEquals("CLI-9988", gateway.submittedOfferCodes.single())

        holder.decideOffer(holder.pendingAuthorizeOffer!!, approve = true)
        assertNull(holder.pendingAuthorizeOffer)
        assertEquals(listOf("m-cli" to true), gateway.decidedOffers)
        assertEquals(E2eeMachinesNotice.OFFER_APPROVED, holder.statusNotice)

        // Edit Machine Sharing v4 policy -> dirty state -> save.
        holder.updateDefaultAccess(MachineSharingAccessMode.SELECTED_MACHINES)
        holder.updateAutoShareNewMachines(true)
        holder.updateAllowMemberCreation(false)
        holder.updateMachineRule("m-1", sharedWithWorkspace = true, allowAgentExecution = true)
        assertTrue(holder.hasUnsavedPolicyChanges)

        holder.saveSharingPolicy()
        assertFalse(holder.hasUnsavedPolicyChanges)
        assertEquals(4, gateway.lastPolicyUpdate?.version)
        assertEquals(MachineSharingAccessMode.SELECTED_MACHINES, gateway.policy.defaultAccess)
        assertTrue(gateway.policy.autoShareNewMachines)
        assertFalse(gateway.policy.allowMemberMachineCreation)
        assertTrue(gateway.policy.machineRules.first { it.machineId == "m-1" }.sharedWithWorkspace)

        // Failed policy save rolls back drafts cleanly.
        gateway.failPolicySave = true
        holder.updateDefaultAccess(MachineSharingAccessMode.WORKSPACE_MEMBERS)
        assertTrue(holder.hasUnsavedPolicyChanges)
        holder.saveSharingPolicy()
        assertEquals("policy_conflict", holder.errorCode)
        assertEquals(MachineSharingAccessMode.SELECTED_MACHINES, holder.draftDefaultAccess)
        assertFalse(holder.hasUnsavedPolicyChanges)
    }

    @Test
    fun failedMachineAuthorizationKeepsSheetOpenAndDoesNotReportSuccess() = runTest {
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeMachinesGateway()
        store.commandGateway = gateway

        val holder = E2eeMachinesStateHolder(store, "ws-1") { gateway }
        holder.refreshAll()

        // Missing fingerprint must block approval without invoking gateway.
        val noFingerprintOffer = E2eeMachineOffer("m-nofp", "No FP Box", "pending", fingerprint = null)
        holder.requestAuthorizeOffer(noFingerprintOffer)
        holder.decideOffer(noFingerprintOffer, approve = true)
        assertEquals("e2ee_machine_fingerprint_missing", holder.errorCode)
        assertEquals(noFingerprintOffer, holder.pendingAuthorizeOffer)
        assertNull(holder.statusNotice)
        assertTrue(gateway.decidedOffers.isEmpty())

        // Gateway failure must keep authorize sheet open, record error, and never emit OFFER_APPROVED.
        val offer = E2eeMachineOffer("m-fail", "Fail Box", "pending", fingerprint = "AB12-CD34")
        gateway.failDecideOnce = true
        holder.requestAuthorizeOffer(offer)
        holder.decideOffer(offer, approve = true)
        assertEquals("offer_approve_rejected", holder.errorCode)
        assertEquals(offer, holder.pendingAuthorizeOffer)
        assertNull(holder.statusNotice)

        // Retrying succeeds, closes sheet, and emits OFFER_APPROVED.
        holder.decideOffer(offer, approve = true)
        assertNull(holder.errorCode)
        assertNull(holder.pendingAuthorizeOffer)
        assertEquals(E2eeMachinesNotice.OFFER_APPROVED, holder.statusNotice)
    }

    private class FakeMachinesGateway : E2eeCommandGateway, E2eeExtendedGateway {
        val offers = mutableListOf<E2eeMachineOffer>()
        val devices = mutableListOf(
            E2eeDeviceInfo("m-1", "Mac Studio", "darwin", isCurrentDevice = false, isMachine = true, safetyNumber = "fp-1"),
            E2eeDeviceInfo("p-1", "Pixel", "android", isCurrentDevice = true, isMachine = false, safetyNumber = "fp-p"),
        )
        var policy = E2eeMachineSharingPolicy(
            version = 4,
            workspaceId = "ws-1",
            defaultAccess = MachineSharingAccessMode.PRIVATE,
            autoShareNewMachines = false,
            allowMemberMachineCreation = true,
            machineRules = listOf(MachineSharingRule("m-1", "Mac Studio", sharedWithWorkspace = false)),
        )
        var failPolicySave = false
        var failDecideOnce = false
        val submittedOfferCodes = mutableListOf<String>()
        val decidedOffers = mutableListOf<Pair<String, Boolean>>()
        var lastPolicyUpdate: E2eeMachineSharingPolicyUpdate? = null

        override suspend fun listMachineOffers(workspaceId: String) = offers.toList()
        override suspend fun submitMachineOfferCode(workspaceId: String, offerCode: String): E2eeMachineOffer {
            submittedOfferCodes.add(offerCode)
            val offer = E2eeMachineOffer("m-cli", "Linux Workstation", "pending", "AB12-CD34")
            offers.add(offer)
            return offer
        }
        override suspend fun decideMachineOffer(workspaceId: String, machineId: String, approve: Boolean) {
            if (failDecideOnce) {
                failDecideOnce = false
                throw E2eeCommandFailure("offer_approve_rejected")
            }
            decidedOffers.add(machineId to approve)
            offers.removeAll { it.machineId == machineId }
            if (approve) {
                devices.add(E2eeDeviceInfo(machineId, "Linux Workstation", "linux", isCurrentDevice = false, isMachine = true, safetyNumber = "AB12-CD34"))
            }
        }
        override suspend fun listDevices(workspaceId: String) = devices.toList()
        override suspend fun getMachineSharingPolicy(workspaceId: String) = policy
        override suspend fun updateMachineSharingPolicy(
            workspaceId: String,
            update: E2eeMachineSharingPolicyUpdate,
        ): E2eeMachineSharingPolicy {
            if (failPolicySave) throw E2eeCommandFailure("policy_conflict")
            lastPolicyUpdate = update
            policy = E2eeMachineSharingPolicy(
                version = update.version,
                workspaceId = workspaceId,
                defaultAccess = update.defaultAccess,
                autoShareNewMachines = update.autoShareNewMachines,
                allowMemberMachineCreation = update.allowMemberMachineCreation,
                machineRules = update.machineRules,
            )
            return policy
        }

        override suspend fun startPairing(workspaceId: String) = error("unused")
        override suspend fun submitPairingCode(code: String) = error("unused")
        override suspend fun cancelPairing(workspaceId: String) = Unit
        override suspend fun checkRecoveryVault(workspaceId: String?) = E2eeRecoveryVaultSummary(true, false, true, false)
        override suspend fun unlockWithPasskey(workspaceId: String?, credentialId: String, userHandle: ByteArray?, prfFirst: ByteArray) = Unit
        override suspend fun unlockWithRecoveryFile(workspaceId: String?, fileBytes: ByteArray) = Unit
        override suspend fun unlockWithPassword(workspaceId: String?, password: CharArray) = Unit
        override suspend fun createRecoveryVault(request: E2eeCreateVaultRequest) = E2eeCreateVaultResult("v1", byteArrayOf(1))
        override suspend fun listPendingApprovals(workspaceId: String) = emptyList<E2eePendingJoinRequest>()
        override suspend fun decideApproval(workspaceId: String, requestId: String, approve: Boolean, verified: Boolean) = Unit
        override suspend fun revokeDevice(workspaceId: String, deviceId: String) = Unit
        override suspend fun listSecurityMembers(workspaceId: String) = emptyList<E2eeMemberSecurityInfo>()
        override suspend fun removeSecurityMember(workspaceId: String, userId: String) = Unit
        override suspend fun rotateEpochKey(workspaceId: String) = 1
        override suspend fun lockWorkspace(workspaceId: String, reason: String) = Unit
        override suspend fun lockAll(reason: String) = Unit
        override suspend fun acceptInvite(invite: E2eePendingInvite) = "ws-1"
        override suspend fun createEncryptedWorkspace(name: String) = "ws-new"
        override suspend fun refreshAttachmentToken(workspaceId: String): E2eeAttachmentToken? = null
        override suspend fun listRecoveryPasskeys(workspaceId: String?) = emptyList<E2eePasskeyVaultItem>()
        override suspend fun addRecoveryPasskey(workspaceId: String?, label: String?, credentialId: String, prfFirst: ByteArray) = Unit
        override suspend fun removeRecoveryPasskey(workspaceId: String?, credentialId: String) = Unit
        override suspend fun exportRecoveryFile(workspaceId: String?) = byteArrayOf(1)
        override suspend fun listSecurityEvents(workspaceId: String?) = emptyList<E2eeSecurityEventItem>()
        override suspend fun listPendingInvites(workspaceId: String) = emptyList<E2eeInviteRecord>()
        override suspend fun createInviteLink(workspaceId: String, role: String) = E2eeCreatedInvite("i1", charArrayOf())
        override suspend fun revokeInvite(workspaceId: String, inviteId: String) = Unit
        override suspend fun verifySafetyNumber(workspaceId: String, peerId: String?, deviceId: String?, safetyNumber: String) = true
    }
}
