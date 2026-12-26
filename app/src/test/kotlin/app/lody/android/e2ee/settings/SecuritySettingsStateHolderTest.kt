package app.lody.android.e2ee.settings

import android.app.Application
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.e2ee.E2eeApprovalState
import app.lody.android.e2ee.E2eeAttachmentToken
import app.lody.android.e2ee.E2eeCommandFailure
import app.lody.android.e2ee.E2eeCommandGateway
import app.lody.android.e2ee.E2eeCreateVaultRequest
import app.lody.android.e2ee.E2eeCreateVaultResult
import app.lody.android.e2ee.E2eeDeviceInfo
import app.lody.android.e2ee.E2eeDevicesState
import app.lody.android.e2ee.E2eeMachineOffer
import app.lody.android.e2ee.E2eeMemberSecurityInfo
import app.lody.android.e2ee.E2eeMembersSecurityState
import app.lody.android.e2ee.E2eePairingCodeResult
import app.lody.android.e2ee.E2eePairingSubmitResult
import app.lody.android.e2ee.E2eePendingInvite
import app.lody.android.e2ee.E2eePendingJoinRequest
import app.lody.android.e2ee.E2eeRecoveryVaultSummary
import app.lody.android.e2ee.E2eeRotationState
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.E2eeWorkspaceState
import app.lody.android.e2ee.E2eeWorkspaceStateKind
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
class SecuritySettingsStateHolderTest {

    @Test
    fun safetyNumber64CharFormatterAndComparatorHandleGroupsAndQrPayloads() {
        val code64 = "1234567890abcdef".repeat(4)
        val rows = SafetyNumberFormatter.formatGroupedRows(code64)
        assertEquals(4, rows.size)
        assertTrue(rows.all { it.size == 4 && it.all { g -> g.length == 4 } })

        assertEquals(SafetyNumberComparison.Empty, SafetyNumberFormatter.compare(code64, "   "))
        assertEquals(
            SafetyNumberComparison.Incomplete(8, 64),
            SafetyNumberFormatter.compare(code64, "1234 5678"),
        )
        assertTrue(SafetyNumberFormatter.compare(code64, "lody://verify?safetyNumber=$code64") is SafetyNumberComparison.Match)
        assertTrue(SafetyNumberFormatter.compare(code64, """{"safetyNumber":"${code64.uppercase()}"}""") is SafetyNumberComparison.Match)
        assertEquals(
            SafetyNumberComparison.Mismatch,
            SafetyNumberFormatter.compare(code64, "0".repeat(64)),
        )
    }

    @Test
    fun ledgerDisplaysAndCopiesOnlyDigestButFullQrMustMatchEveryField() {
        val head = "ab".repeat(32)
        val digest = "0123456789abcdef".repeat(4)
        val ledger = "lody-ledger:1:7:$head:$digest"
        val rows = SafetyNumberFormatter.formatGroupedRows(ledger)
        assertEquals(4, rows.size)
        assertTrue(rows.all { it.size == 4 && it.all { group -> group.length == 4 } })
        assertTrue(rows.flatten().joinToString("") == digest.uppercase())
        val copied = SafetyNumberFormatter.formatGroupedString(rows)
        val pasted = SafetyNumberFormatter.compare(ledger, copied) as SafetyNumberComparison.Match
        assertTrue(pasted.scannedCode == digest)
        assertFalse(pasted.toString().contains(digest))

        for (input in listOf(ledger, """{"code":"$ledger"}""", "lody://verify?code=$ledger")) {
            val match = SafetyNumberFormatter.compare(ledger, input) as SafetyNumberComparison.Match
            assertTrue(match.scannedCode == ledger)
            assertFalse(match.toString().contains(ledger))
        }
        for (input in listOf(
            ledger.replace(":7:", ":6:"),
            ledger.replace(":7:", ":8:"),
            ledger.replace(head, "cd".repeat(32)),
            ledger.replace(digest, "ff".repeat(32)),
            ledger.replace(":1:", ":2:"),
            ledger.replace(head, ""),
            ledger.filter { it.isLetterOrDigit() },
            "z".repeat(64),
        )) {
            assertEquals(SafetyNumberComparison.Mismatch, SafetyNumberFormatter.compare(ledger, input))
        }
        assertEquals(SafetyNumberComparison.Mismatch, SafetyNumberFormatter.compare(digest, ledger))
        assertTrue(SafetyNumberFormatter.formatGroupedRows(ledger.dropLast(1)).isEmpty())
    }

    @Test
    fun securityListsShowEmptyOnlyAfterTheyActuallyLoaded() {
        val device = E2eeDeviceInfo("dev-1", "Pixel", "android", isCurrentDevice = true, isMachine = false, safetyNumber = null)
        // Default build: no runtime gateway -> unavailable, never an empty list.
        val unavailable = E2eeDevicesState.Failed("e2ee_runtime_unavailable")
        assertTrue(SecurityDataContent.isRuntimeUnavailable(unavailable, E2eeMembersSecurityState.Idle, E2eeApprovalState.Idle))
        assertEquals(SecuritySectionContent.Failed("e2ee_runtime_unavailable"), SecurityDataContent.devices(unavailable, null))
        assertFalse(SecurityDataContent.isRuntimeUnavailable(E2eeDevicesState.Failed("network"), E2eeMembersSecurityState.Idle, E2eeApprovalState.Idle))

        assertEquals(SecuritySectionContent.Loading, SecurityDataContent.devices(E2eeDevicesState.Idle, null))
        assertEquals(SecuritySectionContent.Loading, SecurityDataContent.devices(E2eeDevicesState.Loading, null))
        assertEquals(SecuritySectionContent.Failed("network"), SecurityDataContent.devices(E2eeDevicesState.Failed("network"), listOf(device)))
        assertEquals(SecuritySectionContent.Loaded(emptyList<E2eeDeviceInfo>()), SecurityDataContent.devices(E2eeDevicesState.Ready("ws-1", emptyList()), null))
        // A revoke in flight keeps the last loaded rows instead of flashing "No devices".
        assertEquals(SecuritySectionContent.Loaded(listOf(device)), SecurityDataContent.devices(E2eeDevicesState.Revoking("ws-1", "dev-1"), listOf(device)))
        assertEquals(SecuritySectionContent.Loading, SecurityDataContent.devices(E2eeDevicesState.Revoking("ws-1", "dev-1"), null))

        assertEquals(SecuritySectionContent.Failed("network"), SecurityDataContent.members(E2eeMembersSecurityState.Failed("network"), null))
        assertEquals(SecuritySectionContent.Loading, SecurityDataContent.members(E2eeMembersSecurityState.Removing("ws-1", "u"), null))

        // A failed load has no rows; a failed decision keeps the rows it was made on.
        val request = E2eePendingJoinRequest("req-1", "dev-2", "Phone", "android", "1234", null)
        assertEquals(SecuritySectionContent.Failed("network"), SecurityDataContent.approvals(E2eeApprovalState.Failed("network")))
        assertEquals(
            SecuritySectionContent.Loaded(listOf(request)),
            SecurityDataContent.approvals(E2eeApprovalState.Failed("decide_failed", requests = listOf(request))),
        )
        assertEquals(SecuritySectionContent.Loading, SecurityDataContent.approvals(E2eeApprovalState.Idle))
    }

    @Test
    fun lastPersonalDeviceRevocationEnforcesTwoStepHighRiskConfirmationAndTriggersD3Lock() = runTest {
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeSecurityGateway()
        store.commandGateway = gateway
        store.applyState(
            E2eeWorkspaceState(
                workspaceId = "ws-1",
                kind = E2eeWorkspaceStateKind.READY,
                genesisHash = "gen-1",
                epoch = 3,
                deviceId = "dev-phone",
                safetyNumber = "a".repeat(64),
            ),
        )

        val phone = E2eeDeviceInfo("dev-phone", "Pixel 9", "android", isCurrentDevice = true, isMachine = false, safetyNumber = "a".repeat(64))
        val desktop = E2eeDeviceInfo("dev-mac", "Mac Studio", "darwin", isCurrentDevice = false, isMachine = true, safetyNumber = "b".repeat(64))
        gateway.devices = mutableListOf(phone, desktop)

        val holder = SecuritySettingsStateHolder(store, "ws-1") { gateway }
        holder.refreshAll()

        // Machine revocation only needs standard single-step confirmation.
        holder.requestDeviceRevoke(desktop, gateway.devices)
        assertTrue(holder.revokeDialogState is DeviceRevokeDialogState.StandardConfirm)
        holder.dismissRevokeDialog()

        // Last active personal device (even though a machine exists!) requires 2-stage high-risk confirmation.
        assertTrue(DeviceRevocationPolicy.isLastPersonalDevice(phone, gateway.devices))
        holder.requestDeviceRevoke(phone, gateway.devices)
        assertTrue(holder.revokeDialogState is DeviceRevokeDialogState.LastPersonalFirstWarning)

        // Calling confirmDeviceRevoke() at stage 1 MUST advance to stage 2 without revoking yet!
        holder.confirmDeviceRevoke()
        assertTrue(holder.revokeDialogState is DeviceRevokeDialogState.LastPersonalHighRiskFinal)
        assertTrue("Stage 1 must NOT revoke device", gateway.revokedDevices.isEmpty())

        // Confirming stage 2 executes revocation and triggers D3=3A REVOKED state.
        holder.confirmDeviceRevoke()
        assertNull(holder.revokeDialogState)
        assertEquals(listOf("dev-phone"), gateway.revokedDevices)
        assertEquals(E2eeWorkspaceStateKind.REVOKED, store.state("ws-1")?.kind)
    }

    @Test
    fun failedApprovalDecisionNeverShowsSuccessAndKeepsRequestForRetry() = runTest {
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeSecurityGateway()
        store.commandGateway = gateway
        val holder = SecuritySettingsStateHolder(store, "ws-1") { gateway }
        store.refreshPendingApprovals("ws-1")
        val pending = (store.approvalState.value as E2eeApprovalState.Ready).requests.single()

        for (approve in listOf(true, false)) {
            gateway.approvalFailure = E2eeCommandFailure("e2ee_pairing_preview_unavailable")
            holder.dismissNotice()
            holder.decideApproval(pending, approve = approve, verified = true)
            assertNull("A failed decision must not report success", holder.statusNotice)
            assertEquals("e2ee_pairing_preview_unavailable", holder.errorCode)
            val failed = store.approvalState.value as E2eeApprovalState.Failed
            assertEquals("The request stays listed so the user can retry", listOf(pending), failed.requests)
            assertFalse(holder.actionBusy)
        }

        // Retry succeeds: only now is the rejection reported.
        gateway.approvalFailure = null
        holder.decideApproval(pending, approve = false, verified = false)
        assertEquals(SecuritySettingsNotice.APPROVAL_REJECTED, holder.statusNotice)
        assertNull(holder.errorCode)
        assertEquals(listOf(Triple(pending.requestId, false, false)), gateway.decidedApprovals)
    }

    @Test
    fun inviteLinksRedactSecretsAndClearMemoryOnCopyAndApprovalsAndRotationWork() = runTest {
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeSecurityGateway()
        store.commandGateway = gateway
        val localSafety = "1234567890abcdef".repeat(4)
        store.applyState(
            E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.READY, genesisHash = "g1", epoch = 2, deviceId = "d1", safetyNumber = localSafety),
        )

        val holder = SecuritySettingsStateHolder(store, "ws-1") { gateway }
        holder.refreshAll()

        // Invite creation redacts #s= secret in toString() and clears CharArray on copy.
        holder.createInviteLink("member")
        val created = holder.createdInvite
        assertNotNull(created)
        assertFalse(created.toString().contains("secret-token"))
        var copiedText: String? = null
        holder.copyAndClearInviteLink { copiedText = it }
        assertEquals("https://lody.ai/invite/inv-2#s=secret-token", copiedText)
        assertTrue(created!!.isCleared)
        assertNull(holder.createdInvite)

        // Revoke invite.
        holder.revokeInvite("inv-1")
        assertEquals(listOf("inv-1"), gateway.revokedInvites)

        // Explicit approval & rejection.
        val pending = (store.approvalState.value as E2eeApprovalState.Ready).requests.first()
        holder.decideApproval(pending, approve = true, verified = true)
        assertEquals(listOf(Triple(pending.requestId, true, true)), gateway.decidedApprovals)

        // Safety number verification.
        holder.markSafetyNumberVerified(localSafety)
        assertTrue(holder.safetyNumberVerified)

        // Manual epoch rotation.
        holder.rotateEpochKeys()
        assertEquals(E2eeRotationState.Completed("ws-1", 3), store.rotationState.value)

        // Member removal.
        val teammate = gateway.members.first { !it.isCurrentUser }
        holder.removeMember(teammate)
        assertEquals(listOf(teammate.userId), gateway.removedMembers)
    }

    private class FakeSecurityGateway : E2eeCommandGateway, E2eeExtendedGateway {
        var devices = mutableListOf<E2eeDeviceInfo>()
        var members = mutableListOf(
            E2eeMemberSecurityInfo("u-self", "Alice", "owner", 1, true, isCurrentUser = true),
            E2eeMemberSecurityInfo("u-bob", "Bob", "member", 1, false, isCurrentUser = false),
        )
        var approvals = mutableListOf(
            E2eePendingJoinRequest("req-1", "dev-bob", "Bob iPhone", "ios", "11112222", 100L),
        )
        var invites = mutableListOf(E2eeInviteRecord("inv-1", "member", "Alice", 50L, 9999L))
        var epoch = 2
        val revokedDevices = mutableListOf<String>()
        val revokedInvites = mutableListOf<String>()
        val removedMembers = mutableListOf<String>()
        val decidedApprovals = mutableListOf<Triple<String, Boolean, Boolean>>()
        var approvalFailure: Throwable? = null

        override suspend fun listDevices(workspaceId: String) = devices.toList()
        override suspend fun revokeDevice(workspaceId: String, deviceId: String) {
            revokedDevices.add(deviceId)
        }
        override suspend fun listPendingApprovals(workspaceId: String) = approvals.toList()
        override suspend fun decideApproval(workspaceId: String, requestId: String, approve: Boolean, verified: Boolean) {
            approvalFailure?.let { throw it }
            decidedApprovals.add(Triple(requestId, approve, verified))
            approvals.removeAll { it.requestId == requestId }
        }
        override suspend fun listSecurityMembers(workspaceId: String) = members.toList()
        override suspend fun removeSecurityMember(workspaceId: String, userId: String) {
            removedMembers.add(userId)
            members.removeAll { it.userId == userId }
        }
        override suspend fun rotateEpochKey(workspaceId: String): Int = ++epoch
        override suspend fun listPendingInvites(workspaceId: String) = invites.toList()
        override suspend fun createInviteLink(workspaceId: String, role: String): E2eeCreatedInvite {
            invites.add(E2eeInviteRecord("inv-2", role, "Alice", 100L, 9999L))
            return E2eeCreatedInvite("inv-2", "https://lody.ai/invite/inv-2#s=secret-token".toCharArray())
        }
        override suspend fun revokeInvite(workspaceId: String, inviteId: String) {
            revokedInvites.add(inviteId)
            invites.removeAll { it.inviteId == inviteId }
        }
        override suspend fun verifySafetyNumber(workspaceId: String, peerId: String?, deviceId: String?, safetyNumber: String) = true

        override suspend fun startPairing(workspaceId: String) = error("unused")
        override suspend fun submitPairingCode(code: String) = error("unused")
        override suspend fun cancelPairing(workspaceId: String) = Unit
        override suspend fun checkRecoveryVault(workspaceId: String?) = E2eeRecoveryVaultSummary(true, false, true, false)
        override suspend fun unlockWithPasskey(workspaceId: String?, credentialId: String, userHandle: ByteArray?, prfFirst: ByteArray) = Unit
        override suspend fun unlockWithRecoveryFile(workspaceId: String?, fileBytes: ByteArray) = Unit
        override suspend fun unlockWithPassword(workspaceId: String?, password: CharArray) = Unit
        override suspend fun createRecoveryVault(request: E2eeCreateVaultRequest) = E2eeCreateVaultResult("v1", byteArrayOf(1))
        override suspend fun listMachineOffers(workspaceId: String) = emptyList<E2eeMachineOffer>()
        override suspend fun decideMachineOffer(workspaceId: String, machineId: String, approve: Boolean) = Unit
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
        override suspend fun submitMachineOfferCode(workspaceId: String, offerCode: String) = error("unused")
        override suspend fun getMachineSharingPolicy(workspaceId: String) =
            E2eeMachineSharingPolicy(4, workspaceId, MachineSharingAccessMode.PRIVATE, false, true, emptyList())
        override suspend fun updateMachineSharingPolicy(workspaceId: String, update: E2eeMachineSharingPolicyUpdate) =
            E2eeMachineSharingPolicy(4, workspaceId, update.defaultAccess, update.autoShareNewMachines, update.allowMemberMachineCreation, update.machineRules)
    }
}
