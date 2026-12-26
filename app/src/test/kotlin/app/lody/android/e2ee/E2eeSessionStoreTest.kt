package app.lody.android.e2ee

import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.runtime.rust.RecoveryBackupRule
import app.lody.android.runtime.rust.RecoveryBackupSupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class E2eeSessionStoreTest {
    @get:Rule
    val recoveryBackup = RecoveryBackupRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun allEightWorkspaceStateKindsMapAndEnforceContentAndPinInvariants() {
        val pinFile = File(tempFolder.root, "pins.json")
        val pins = WorkspaceModePins(pinFile)
        val store = E2eeSessionStore(pins)

        val expectedWirePairs = listOf(
            "ready" to E2eeWorkspaceStateKind.READY,
            "unlocked" to E2eeWorkspaceStateKind.READY,
            "locked" to E2eeWorkspaceStateKind.LOCKED,
            "awaiting_approval" to E2eeWorkspaceStateKind.AWAITING_APPROVAL,
            "awaiting_keys" to E2eeWorkspaceStateKind.AWAITING_KEYS,
            "revoked" to E2eeWorkspaceStateKind.REVOKED,
            "upgrade_required" to E2eeWorkspaceStateKind.UPGRADE_REQUIRED,
            "error" to E2eeWorkspaceStateKind.ERROR,
            "plaintext" to E2eeWorkspaceStateKind.PLAINTEXT,
        )
        for ((wire, kind) in expectedWirePairs) {
            assertEquals(kind, E2eeWorkspaceStateKind.fromWire(wire))
        }
        assertEquals(8, E2eeWorkspaceStateKind.entries.size)

        // Plaintext allows content without E2eeSessionStore ready state.
        assertTrue(store.allowsWorkspaceContent("ws-plain", WorkspaceContentMode.PLAINTEXT))
        assertFalse(store.allowsWorkspaceContent("ws-unknown", WorkspaceContentMode.UNKNOWN))
        assertFalse(store.allowsWorkspaceContent("ws-e2ee", WorkspaceContentMode.E2EE))

        // Applying LOCKED pins E2EE and disallows content.
        store.applyState(E2eeWorkspaceState("ws-e2ee", E2eeWorkspaceStateKind.LOCKED, genesisHash = "g1"))
        assertEquals(WorkspaceContentMode.E2EE, pins.mode("ws-e2ee"))
        assertFalse(store.isReady("ws-e2ee"))
        assertFalse(store.allowsWorkspaceContent("ws-e2ee", WorkspaceContentMode.E2EE))

        // Applying READY unlocks content; attachment tokens work only while READY.
        store.requestUnlock("ws-e2ee")
        assertEquals("ws-e2ee", store.pendingUnlockWorkspaceId.value)
        store.applyState(E2eeWorkspaceState("ws-e2ee", E2eeWorkspaceStateKind.READY, genesisHash = "g1", epoch = 3, deviceId = "dev-1"))
        assertTrue(store.isReady("ws-e2ee"))
        assertNull(store.pendingUnlockWorkspaceId.value)
        assertTrue(store.allowsWorkspaceContent("ws-e2ee", WorkspaceContentMode.E2EE))
        assertEquals(setOf("ws-e2ee"), store.readyWorkspaceIds())

        store.applyState(E2eeWorkspaceState("ws-e2ee", E2eeWorkspaceStateKind.AWAITING_KEYS, genesisHash = "g1"))
        assertFalse(store.isReady("ws-e2ee"))
    }

    @Test
    fun attachmentExpiryAndForcedRefreshStayWithTheCurrentGateway() = runTest {
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeGateway()
        store.commandGateway = gateway
        store.applyState(E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.READY, genesisHash = "g"))
        var current = "tok-1"
        gateway.attachmentGrant = { force -> if (force) "renewed" else current }
        assertEquals("tok-1", store.resolveAttachmentToken("ws-1"))
        current = "tok-2" // SDK expired the first grant.
        assertEquals("tok-2", store.resolveAttachmentToken("ws-1"))
        assertEquals("renewed", store.resolveAttachmentToken("ws-1", forceRefresh = true))

        gateway.attachmentGrant = { throw CancellationException() }
        assertTrue(runCatching { store.resolveAttachmentToken("ws-1") }.exceptionOrNull() is CancellationException)
        gateway.attachmentGrant = {
            store.commandGateway = FakeGateway()
            "previous-account"
        }
        assertNull(store.resolveAttachmentToken("ws-1"))
        store.commandGateway = gateway
        gateway.attachmentGrant = {
            store.applyState(E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.LOCKED))
            "stale"
        }
        assertNull(store.resolveAttachmentToken("ws-1"))
        gateway.attachmentGrant = { throw AssertionError("Locked workspace requested a token") }
        assertNull(store.resolveAttachmentToken("ws-1", forceRefresh = true))
    }

    @Test
    fun operationsDriveStateFlowsAndTriggerD3HardLockOnSelfRevokeOrLockAll() = runTest {
        val pinFile = File(tempFolder.root, "pins-ops.json")
        val pins = WorkspaceModePins(pinFile)
        val store = E2eeSessionStore(pins)
        val gateway = FakeGateway()
        store.commandGateway = gateway
        val hardLocks = mutableListOf<Pair<String?, String>>()
        store.onHardLockRequested = { ws, reason -> hardLocks.add(ws to reason) }

        store.applyState(E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.READY, genesisHash = "gen1", deviceId = "dev-self"))

        // Pairing
        store.startPairing("ws-1")
        assertTrue(store.pairingState.value is E2eePairingState.ShowingCode)
        store.submitPairingCode("123456")
        assertTrue(store.pairingState.value is E2eePairingState.AwaitingApproval)

        // Recovery
        store.checkRecoveryVault("ws-1")
        assertTrue(store.recoveryState.value is E2eeRecoveryState.Available)
        val secretBytes = byteArrayOf(9, 8, 7)
        store.unlockWithRecoveryFile("ws-1", secretBytes)
        assertEquals(E2eeRecoveryState.Completed, store.recoveryState.value)
        assertTrue(secretBytes.all { it == 0.toByte() })

        // Approvals
        store.refreshPendingApprovals("ws-1")
        assertTrue(store.approvalState.value is E2eeApprovalState.Ready)
        store.decideApproval("ws-1", "req-1", approve = true, verified = true)
        assertEquals(listOf("req-1" to true), gateway.decidedApprovals)

        // Key rotation
        store.rotateKeys("ws-1")
        assertEquals(E2eeRotationState.Completed("ws-1", 4), store.rotationState.value)

        // Machine offers
        store.refreshMachineOffers("ws-1")
        assertTrue(store.machineOfferState.value is E2eeMachineOfferState.Ready)
        store.decideMachineOffer("ws-1", "m-1", approve = true)
        assertEquals(listOf("m-1" to true), gateway.decidedMachines)

        // Revoking current device triggers D3=3A lock + REVOKED state.
        store.revokeDevice("ws-1", "dev-self", isCurrentDevice = true)
        assertEquals(E2eeWorkspaceStateKind.REVOKED, store.state("ws-1")?.kind)
        assertTrue(hardLocks.any { it.first == "ws-1" && it.second == "device_revoked" })
        // WorkspaceModePins NEVER loses E2EE pin on lock!
        assertEquals(WorkspaceContentMode.E2EE, WorkspaceModePins(pinFile).mode("ws-1"))

        // Removing self member triggers D3=3A lock.
        store.applyState(E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.READY, genesisHash = "gen1"))
        store.removeMember("ws-1", "u-self", isCurrentUser = true)
        assertEquals(E2eeWorkspaceStateKind.REVOKED, store.state("ws-1")?.kind)

        // lockAll preserves E2EE pins while locking all active encrypted workspaces.
        store.applyState(E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.READY, genesisHash = "gen1"))
        store.lockAll("logout")
        assertEquals(E2eeWorkspaceStateKind.LOCKED, store.state("ws-1")?.kind)
        assertTrue(hardLocks.any { it.first == null && it.second == "logout" })
        assertEquals(WorkspaceContentMode.E2EE, WorkspaceModePins(pinFile).mode("ws-1"))
    }

    @Test
    fun pendingDeepLinkPayloadsRedactSecretsInToString() {
        val invite = E2eePendingInvite("ws-1", "inv-1", "{\"cipher\":1}", "super-secret-key")
        assertFalse(invite.toString().contains("super-secret-key"))
        val pairing = E2eePendingPairing("pairing-secret-code")
        assertFalse(pairing.toString().contains("pairing-secret-code"))
        assertNotNull(invite.secret)
    }

    @Test
    fun unavailableRecoveryBackupNeverReportsAVaultOrAnUnlockAndClearsSecrets() = runTest {
        recoveryBackup.useShippedDefault()
        val store = E2eeSessionStore(WorkspaceModePins())
        store.commandGateway = FakeGateway()
        val refused = E2eeRecoveryState.Failed(RecoveryBackupSupport.UNAVAILABLE_CODE)

        store.checkRecoveryVault("ws-1")
        assertEquals(refused, store.recoveryState.value)

        val password = "secret".toCharArray()
        store.createRecoveryVault(E2eeCreateVaultRequest("ws-1", password = password))
        assertEquals(refused, store.recoveryState.value)
        assertTrue(password.all { it == '\u0000' })

        val unlockPassword = "secret".toCharArray()
        store.unlockWithPassword("ws-1", unlockPassword)
        assertEquals(refused, store.recoveryState.value)
        assertTrue(unlockPassword.all { it == '\u0000' })

        val file = byteArrayOf(9, 8, 7)
        store.unlockWithRecoveryFile("ws-1", file)
        assertEquals(refused, store.recoveryState.value)
        assertTrue(file.all { it == 0.toByte() })

        val prf = byteArrayOf(1, 2, 3)
        store.unlockWithPasskey("ws-1", "cred-1", userHandle = null, prfFirst = prf)
        assertEquals(refused, store.recoveryState.value)
        assertTrue(prf.all { it == 0.toByte() })
    }

    internal class FakeGateway : E2eeCommandGateway {
        var attachmentGrant: (Boolean) -> String? = { null }
        val decidedApprovals = mutableListOf<Pair<String, Boolean>>()
        val decidedMachines = mutableListOf<Pair<String, Boolean>>()

        override suspend fun startPairing(workspaceId: String) =
            E2eePairingCodeResult("CODE-123", "lookup-1", 999_999L)
        override suspend fun submitPairingCode(code: String) =
            E2eePairingSubmitResult("ws-1", "req-9", "12345 67890", completed = false)
        override suspend fun cancelPairing(workspaceId: String) = Unit
        override suspend fun checkRecoveryVault(workspaceId: String?) =
            E2eeRecoveryVaultSummary(exists = true, hasPasskey = true, hasRecoveryFile = true, hasPassword = false, vaultId = "v1")
        override suspend fun unlockWithPasskey(workspaceId: String?, credentialId: String, userHandle: ByteArray?, prfFirst: ByteArray) = Unit
        override suspend fun unlockWithRecoveryFile(workspaceId: String?, fileBytes: ByteArray) = Unit
        override suspend fun unlockWithPassword(workspaceId: String?, password: CharArray) = Unit
        override suspend fun createRecoveryVault(request: E2eeCreateVaultRequest) =
            E2eeCreateVaultResult("v1", byteArrayOf(1, 2, 3))
        override suspend fun listPendingApprovals(workspaceId: String) =
            listOf(E2eePendingJoinRequest("req-1", "d2", "Phone", "ios", "11111", 10L))
        override suspend fun decideApproval(workspaceId: String, requestId: String, approve: Boolean, verified: Boolean) {
            decidedApprovals.add(requestId to approve)
        }
        override suspend fun listDevices(workspaceId: String) =
            listOf(E2eeDeviceInfo("dev-self", "Pixel", "android", true, false, "11111"))
        override suspend fun revokeDevice(workspaceId: String, deviceId: String) = Unit
        override suspend fun listSecurityMembers(workspaceId: String) =
            listOf(E2eeMemberSecurityInfo("u-self", "Me", "owner", 1, true, isCurrentUser = true))
        override suspend fun removeSecurityMember(workspaceId: String, userId: String) = Unit
        override suspend fun rotateEpochKey(workspaceId: String) = 4
        override suspend fun listMachineOffers(workspaceId: String) =
            listOf(E2eeMachineOffer("m-1", "Mac Studio", "pending", "fp-1"))
        override suspend fun decideMachineOffer(workspaceId: String, machineId: String, approve: Boolean) {
            decidedMachines.add(machineId to approve)
        }
        override suspend fun lockWorkspace(workspaceId: String, reason: String) = Unit
        override suspend fun lockAll(reason: String) = Unit
        override suspend fun acceptInvite(invite: E2eePendingInvite) = invite.workspaceId ?: "ws-1"
        override suspend fun createEncryptedWorkspace(name: String) = "ws-new"
        override suspend fun refreshAttachmentToken(workspaceId: String, forceRefresh: Boolean) = attachmentGrant(forceRefresh)
    }
}
