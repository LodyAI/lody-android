package app.lody.android.e2ee

import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.e2ee.settings.E2eeCreatedInvite
import app.lody.android.e2ee.settings.E2eeExtendedGateway
import app.lody.android.e2ee.settings.E2eeLedgerHistorySnapshot
import app.lody.android.e2ee.settings.E2eeInviteRecord
import app.lody.android.e2ee.settings.E2eeMachineSharingPolicy
import app.lody.android.e2ee.settings.E2eeMachineSharingPolicyUpdate
import app.lody.android.e2ee.settings.E2eePasskeyVaultItem
import app.lody.android.e2ee.settings.E2eeSecurityEventItem
import app.lody.android.runtime.rust.RecoveryBackupSupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/**
 * Eight canonical E2EE workspace states shared across Rust runtime, `E2eeSessionStore`,
 * and `T15-PR2` / `T15-PR3` E2EE UI surfaces.
 */
enum class E2eeWorkspaceStateKind(val wire: String) {
    READY("ready"),
    LOCKED("locked"),
    AWAITING_APPROVAL("awaiting_approval"),
    AWAITING_KEYS("awaiting_keys"),
    REVOKED("revoked"),
    UPGRADE_REQUIRED("upgrade_required"),
    ERROR("error"),
    PLAINTEXT("plaintext"),
    ;

    val isReady: Boolean get() = this == READY
    val allowsContent: Boolean get() = this == PLAINTEXT || this == READY

    companion object {
        fun fromWire(raw: String): E2eeWorkspaceStateKind = when (raw.trim().lowercase()) {
            "ready", "unlocked" -> READY
            "locked", "uninitialized" -> LOCKED
            "awaiting_approval", "pending_approval", "pairing" -> AWAITING_APPROVAL
            "awaiting_keys", "sealing_held" -> AWAITING_KEYS
            "revoked", "pending_wipe" -> REVOKED
            "upgrade_required", "upgrade_blocked" -> UPGRADE_REQUIRED
            "plaintext" -> PLAINTEXT
            else -> ERROR
        }
    }
}

/** Per-workspace E2EE runtime state projected from Rust/native E2EE state transitions. */
data class E2eeWorkspaceState(
    val workspaceId: String,
    val kind: E2eeWorkspaceStateKind,
    val genesisHash: String? = null,
    val epoch: Int? = null,
    val deviceId: String? = null,
    val safetyNumber: String? = null,
    val reason: String? = null,
    val requiresRecovery: Boolean = false,
    val lookupId: String? = null,
    val requestId: String? = null,
    val requiredAtMs: Long? = null,
    val sealingHeld: Boolean = false,
    val pendingWipe: Boolean = false,
) {
    val isReady: Boolean get() = kind.isReady
}

/**
 * In-memory pending invite payload from `#s=` deep links; never persisted to disk, redacted in logs.
 * [memberOffer] is web's `#e2ee=` member offer; [webUrl] the HTTPS link to hand off to the browser.
 */
data class E2eePendingInvite(
    val workspaceId: String?,
    val inviteId: String,
    val offerJson: String?,
    val secret: String?,
    val memberOffer: String? = null,
    val webUrl: String? = null,
) {
    /** Web member offers need a member-join submit path the locked SDK lacks: finish them on web. */
    val requiresWebJoin: Boolean get() = memberOffer != null

    override fun toString(): String =
        "E2eePendingInvite(workspaceId=$workspaceId, inviteId=$inviteId, hasOffer=${offerJson != null}, hasMemberOffer=${memberOffer != null}, hasWebUrl=${webUrl != null}, hasSecret=${secret != null})"
}

/** In-memory pending pairing code from `lody://pair/...`; never persisted to disk, redacted in logs. */
data class E2eePendingPairing(
    val code: String,
) {
    override fun toString(): String = "E2eePendingPairing(code=<redacted>)"
}

data class E2eeAttachmentToken(
    val token: String,
    val expiresAtMs: Long,
) {
    override fun toString(): String = "E2eeAttachmentToken(token=<redacted>, expiresAtMs=$expiresAtMs)"
}

// --- Command & UI State Contracts for T15-PR2 / T15-PR3 ---

sealed interface E2eePairingState {
    data object Idle : E2eePairingState
    data object CreatingCode : E2eePairingState
    data class ShowingCode(val code: String, val lookupId: String?, val expiresAtMs: Long?) : E2eePairingState
    data object Scanning : E2eePairingState
    data object Submitting : E2eePairingState
    data class AwaitingApproval(val workspaceId: String?, val requestId: String?, val safetyNumber: String?) : E2eePairingState
    data class Completed(val workspaceId: String) : E2eePairingState
    data class Failed(val code: String, val message: String? = null) : E2eePairingState
}

data class E2eeRecoveryVaultSummary(
    val exists: Boolean,
    val hasPasskey: Boolean,
    val hasRecoveryFile: Boolean,
    val hasPassword: Boolean,
    val vaultId: String? = null,
)

data class E2eeCreateVaultRequest(
    val workspaceId: String?,
    val password: CharArray? = null,
    val passkeyCredentialId: String? = null,
    val passkeyPrfOutput: ByteArray? = null,
) {
    fun clearSecrets() {
        password?.fill('\u0000')
        passkeyPrfOutput?.fill(0)
    }
}

data class E2eeCreateVaultResult(
    val vaultId: String,
    val recoveryFileBytes: ByteArray,
)

sealed interface E2eeRecoveryState {
    data object Idle : E2eeRecoveryState
    data object CheckingVault : E2eeRecoveryState
    data object NeedsSetup : E2eeRecoveryState
    data class Available(val summary: E2eeRecoveryVaultSummary) : E2eeRecoveryState
    data object Unlocking : E2eeRecoveryState
    data object CreatingVault : E2eeRecoveryState
    data class Created(val result: E2eeCreateVaultResult) : E2eeRecoveryState
    data object Completed : E2eeRecoveryState
    data class Failed(val code: String, val message: String? = null) : E2eeRecoveryState
}

data class E2eePendingJoinRequest(
    val requestId: String,
    val deviceId: String,
    val deviceName: String,
    val platform: String?,
    val safetyNumber: String?,
    val createdAtMs: Long?,
    val machineStatus: String? = null,
)

sealed interface E2eeApprovalState {
    data object Idle : E2eeApprovalState
    data object Loading : E2eeApprovalState
    data class Ready(val workspaceId: String, val requests: List<E2eePendingJoinRequest>) : E2eeApprovalState
    data class Submitting(
        val workspaceId: String,
        val requestId: String,
        val requests: List<E2eePendingJoinRequest> = emptyList(),
    ) : E2eeApprovalState

    /** [requests] keeps the last known rows so a failed decision can be retried. */
    data class Failed(
        val code: String,
        val message: String? = null,
        val requests: List<E2eePendingJoinRequest> = emptyList(),
        val workspaceId: String? = null,
    ) : E2eeApprovalState
}

/** Outcome of [E2eeSessionStore.decideApproval]; only [Succeeded] may be reported as approved or rejected. */
sealed interface E2eeApprovalDecisionResult {
    data object Succeeded : E2eeApprovalDecisionResult
    data class Failed(val code: String, val message: String? = null) : E2eeApprovalDecisionResult
}

data class E2eeDeviceInfo(
    val deviceId: String,
    val name: String,
    val platform: String?,
    val isCurrentDevice: Boolean,
    val isMachine: Boolean,
    val safetyNumber: String?,
    val lastSeenAtMs: Long? = null,
    val revoked: Boolean = false,
)

sealed interface E2eeDevicesState {
    data object Idle : E2eeDevicesState
    data object Loading : E2eeDevicesState
    data class Ready(val workspaceId: String, val devices: List<E2eeDeviceInfo>) : E2eeDevicesState
    data class Revoking(val workspaceId: String, val deviceId: String) : E2eeDevicesState
    data class Failed(val code: String, val message: String? = null) : E2eeDevicesState
}

data class E2eeMemberSecurityInfo(
    val userId: String,
    val displayName: String,
    val role: String?,
    val deviceCount: Int,
    val verified: Boolean,
    val isCurrentUser: Boolean = false,
)

sealed interface E2eeMembersSecurityState {
    data object Idle : E2eeMembersSecurityState
    data object Loading : E2eeMembersSecurityState
    data class Ready(val workspaceId: String, val members: List<E2eeMemberSecurityInfo>) : E2eeMembersSecurityState
    data class Removing(val workspaceId: String, val userId: String) : E2eeMembersSecurityState
    data class Failed(val code: String, val message: String? = null) : E2eeMembersSecurityState
}

sealed interface E2eeRotationState {
    data object Idle : E2eeRotationState
    data class Rotating(val workspaceId: String) : E2eeRotationState
    data class Completed(val workspaceId: String, val newEpoch: Int) : E2eeRotationState
    data class Failed(val code: String, val message: String? = null) : E2eeRotationState
}

/**
 * A machine waiting for authorization. Only pending offers belong here; machines already in the
 * ledger are devices. [requestId] (pairing request), [machineId] (Lody machine) and [deviceId]
 * (32-byte ledger device id, hex) are distinct identifiers and are never substituted for each other.
 */
data class E2eeMachineOffer(
    val machineId: String,
    val name: String,
    val status: String,
    val fingerprint: String?,
    val createdAtMs: Long? = null,
    val requestId: String? = null,
    val deviceId: String? = null,
)

sealed interface E2eeMachineOfferState {
    data object Idle : E2eeMachineOfferState
    data object Loading : E2eeMachineOfferState
    data class Ready(val workspaceId: String, val offers: List<E2eeMachineOffer>) : E2eeMachineOfferState
    data class Submitting(val workspaceId: String, val machineId: String) : E2eeMachineOfferState
    data class Failed(val code: String, val message: String? = null) : E2eeMachineOfferState
}

data class E2eePairingCodeResult(
    val code: String,
    val lookupId: String?,
    val expiresAtMs: Long?,
)

data class E2eePairingSubmitResult(
    val workspaceId: String?,
    val requestId: String?,
    val safetyNumber: String?,
    val completed: Boolean = false,
)

class E2eeCommandFailure(val code: String, message: String? = code, cause: Throwable? = null) :
    Exception(message ?: code, cause)

/**
 * Port executed against the active E2EE runtime (e.g. `RustCloudRuntime`) for all E2EE workflows.
 */
interface E2eeCommandGateway {
    suspend fun startPairing(workspaceId: String): E2eePairingCodeResult
    suspend fun submitPairingCode(code: String): E2eePairingSubmitResult
    suspend fun cancelPairing(workspaceId: String)
    suspend fun checkRecoveryVault(workspaceId: String?): E2eeRecoveryVaultSummary
    suspend fun unlockWithPasskey(
        workspaceId: String?,
        credentialId: String,
        userHandle: ByteArray?,
        prfFirst: ByteArray,
    )
    suspend fun unlockWithRecoveryFile(workspaceId: String?, fileBytes: ByteArray)
    suspend fun unlockWithPassword(workspaceId: String?, password: CharArray)
    suspend fun createRecoveryVault(request: E2eeCreateVaultRequest): E2eeCreateVaultResult
    suspend fun listPendingApprovals(workspaceId: String): List<E2eePendingJoinRequest>
    suspend fun decideApproval(workspaceId: String, requestId: String, approve: Boolean, verified: Boolean)
    suspend fun listDevices(workspaceId: String): List<E2eeDeviceInfo>
    suspend fun revokeDevice(workspaceId: String, deviceId: String)
    suspend fun listSecurityMembers(workspaceId: String): List<E2eeMemberSecurityInfo>
    suspend fun removeSecurityMember(workspaceId: String, userId: String)
    suspend fun rotateEpochKey(workspaceId: String): Int
    suspend fun listMachineOffers(workspaceId: String): List<E2eeMachineOffer>
    suspend fun decideMachineOffer(workspaceId: String, machineId: String, approve: Boolean)
    suspend fun lockWorkspace(workspaceId: String, reason: String)
    suspend fun lockAll(reason: String)
    suspend fun acceptInvite(invite: E2eePendingInvite): String
    suspend fun createEncryptedWorkspace(name: String): String
    suspend fun refreshAttachmentToken(workspaceId: String): E2eeAttachmentToken?

    suspend fun pollPairing(workspaceId: String, sessionId: String): Boolean = false
    suspend fun completePairing(workspaceId: String): E2eeWorkspaceState? = null
    suspend fun syncWorkspaceState(workspaceId: String): E2eeWorkspaceState? = null
    suspend fun unlockWorkspace(workspaceId: String): E2eeWorkspaceState? = null
    suspend fun completePendingWipe(workspaceId: String) {}
    suspend fun rewrapKek(workspaceId: String, newKeyId: String, providerId: String? = null) {}
    suspend fun resumePendingRotations(workspaceId: String): List<Int> = emptyList()
}

/**
 * Observable store for per-workspace E2EE runtime states, ephemeral attachment tokens,
 * pending deep links, and typed UI operations consumed by `T15-PR2` / `T15-PR3`.
 */
internal class E2eeSessionStore(
    private val pins: WorkspaceModePins,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutableStates = MutableStateFlow<Map<String, E2eeWorkspaceState>>(emptyMap())
    val states: StateFlow<Map<String, E2eeWorkspaceState>> = mutableStates.asStateFlow()

    private val mutablePendingInvite = MutableStateFlow<E2eePendingInvite?>(null)
    val pendingInvite: StateFlow<E2eePendingInvite?> = mutablePendingInvite.asStateFlow()

    private val mutablePendingPairing = MutableStateFlow<E2eePendingPairing?>(null)
    val pendingPairing: StateFlow<E2eePendingPairing?> = mutablePendingPairing.asStateFlow()

    private val mutablePendingUnlockWorkspaceId = MutableStateFlow<String?>(null)
    val pendingUnlockWorkspaceId: StateFlow<String?> = mutablePendingUnlockWorkspaceId.asStateFlow()

    private val mutablePairingState = MutableStateFlow<E2eePairingState>(E2eePairingState.Idle)
    val pairingState: StateFlow<E2eePairingState> = mutablePairingState.asStateFlow()

    private val mutableRecoveryState = MutableStateFlow<E2eeRecoveryState>(E2eeRecoveryState.Idle)
    val recoveryState: StateFlow<E2eeRecoveryState> = mutableRecoveryState.asStateFlow()

    private val mutableApprovalState = MutableStateFlow<E2eeApprovalState>(E2eeApprovalState.Idle)
    val approvalState: StateFlow<E2eeApprovalState> = mutableApprovalState.asStateFlow()

    private val mutableDevicesState = MutableStateFlow<E2eeDevicesState>(E2eeDevicesState.Idle)
    val devicesState: StateFlow<E2eeDevicesState> = mutableDevicesState.asStateFlow()

    private val mutableMembersState = MutableStateFlow<E2eeMembersSecurityState>(E2eeMembersSecurityState.Idle)
    val membersState: StateFlow<E2eeMembersSecurityState> = mutableMembersState.asStateFlow()

    private val mutableRotationState = MutableStateFlow<E2eeRotationState>(E2eeRotationState.Idle)
    val rotationState: StateFlow<E2eeRotationState> = mutableRotationState.asStateFlow()

    private val mutableMachineOfferState = MutableStateFlow<E2eeMachineOfferState>(E2eeMachineOfferState.Idle)
    val machineOfferState: StateFlow<E2eeMachineOfferState> = mutableMachineOfferState.asStateFlow()

    private val attachmentTokens = ConcurrentHashMap<String, E2eeAttachmentToken>()

    @Volatile
    var commandGateway: E2eeCommandGateway? = null

    /** Dynamic delegating [E2eeExtendedGateway] resolving the active runtime gateway on demand. */
    val extendedGateway: E2eeExtendedGateway = object : E2eeExtendedGateway {
        private fun requireExtended(): E2eeExtendedGateway =
            (commandGateway as? E2eeExtendedGateway)
                ?: throw E2eeCommandFailure("e2ee_extended_gateway_unavailable")

        override suspend fun listRecoveryPasskeys(workspaceId: String?): List<E2eePasskeyVaultItem> =
            requireExtended().listRecoveryPasskeys(workspaceId)

        override suspend fun addRecoveryPasskey(
            workspaceId: String?,
            label: String?,
            credentialId: String,
            prfFirst: ByteArray,
        ) = requireExtended().addRecoveryPasskey(workspaceId, label, credentialId, prfFirst)

        override suspend fun removeRecoveryPasskey(workspaceId: String?, credentialId: String) =
            requireExtended().removeRecoveryPasskey(workspaceId, credentialId)

        override suspend fun exportRecoveryFile(workspaceId: String?): ByteArray =
            requireExtended().exportRecoveryFile(workspaceId)

        override suspend fun listSecurityEvents(workspaceId: String?): List<E2eeSecurityEventItem> =
            requireExtended().listSecurityEvents(workspaceId)

        override suspend fun listPendingInvites(workspaceId: String): List<E2eeInviteRecord> =
            requireExtended().listPendingInvites(workspaceId)

        override suspend fun createInviteLink(workspaceId: String, role: String): E2eeCreatedInvite =
            requireExtended().createInviteLink(workspaceId, role)

        override suspend fun revokeInvite(workspaceId: String, inviteId: String) =
            requireExtended().revokeInvite(workspaceId, inviteId)

        override suspend fun verifySafetyNumber(
            workspaceId: String,
            peerId: String?,
            deviceId: String?,
            safetyNumber: String,
        ): Boolean = requireExtended().verifySafetyNumber(workspaceId, peerId, deviceId, safetyNumber)

        override suspend fun submitMachineOfferCode(workspaceId: String, offerCode: String): E2eeMachineOffer =
            requireExtended().submitMachineOfferCode(workspaceId, offerCode)

        override suspend fun getMachineSharingPolicy(workspaceId: String): E2eeMachineSharingPolicy =
            requireExtended().getMachineSharingPolicy(workspaceId)

        override suspend fun updateMachineSharingPolicy(
            workspaceId: String,
            update: E2eeMachineSharingPolicyUpdate,
        ): E2eeMachineSharingPolicy = requireExtended().updateMachineSharingPolicy(workspaceId, update)

        override suspend fun getLedgerHistory(workspaceId: String): E2eeLedgerHistorySnapshot? =
            requireExtended().getLedgerHistory(workspaceId)

        override suspend fun auditLedgerHistory(workspaceId: String): E2eeLedgerHistorySnapshot =
            requireExtended().auditLedgerHistory(workspaceId)
    }

    @Volatile
    var onHardLockRequested: (suspend (workspaceId: String?, reason: String) -> Unit)? = null

    fun state(workspaceId: String): E2eeWorkspaceState? = mutableStates.value[workspaceId]

    fun isReady(workspaceId: String): Boolean = state(workspaceId)?.isReady == true

    fun readyWorkspaceIds(): Set<String> =
        mutableStates.value.values.filter { it.isReady }.mapTo(LinkedHashSet()) { it.workspaceId }

    /**
     * True when workspace content operations are permitted:
     * - `PLAINTEXT` -> true
     * - `E2EE` -> true only while [isReady]
     * - `UNKNOWN` -> false (fail-closed)
     */
    fun allowsWorkspaceContent(workspaceId: String, mode: WorkspaceContentMode): Boolean = when (mode) {
        WorkspaceContentMode.PLAINTEXT -> true
        WorkspaceContentMode.E2EE -> isReady(workspaceId)
        WorkspaceContentMode.UNKNOWN -> false
    }

    fun applyState(next: E2eeWorkspaceState) {
        if (next.kind != E2eeWorkspaceStateKind.PLAINTEXT) {
            runCatching { pins.observe(next.workspaceId, WorkspaceContentMode.E2EE, next.genesisHash) }
        }
        mutableStates.update { current -> current + (next.workspaceId to next) }
        if (next.isReady && mutablePendingUnlockWorkspaceId.value == next.workspaceId) {
            mutablePendingUnlockWorkspaceId.value = null
        }
        if (!next.isReady) {
            attachmentTokens.remove(next.workspaceId)
        }
    }

    fun receivePendingInvite(workspaceId: String?, inviteId: String, offerJson: String?, secret: String?) {
        receivePendingInvite(E2eePendingInvite(workspaceId, inviteId, offerJson, secret))
    }

    fun receivePendingInvite(invite: E2eePendingInvite) {
        mutablePendingInvite.value = invite
    }

    fun consumePendingInvite(): E2eePendingInvite? {
        val current = mutablePendingInvite.value
        mutablePendingInvite.value = null
        return current
    }

    fun receivePendingPairing(code: String) {
        mutablePendingPairing.value = E2eePendingPairing(code)
    }

    fun consumePendingPairing(): E2eePendingPairing? {
        val current = mutablePendingPairing.value
        mutablePendingPairing.value = null
        return current
    }

    fun requestUnlock(workspaceId: String) {
        if (workspaceId.isBlank()) return
        mutablePendingUnlockWorkspaceId.value = workspaceId
    }

    fun consumeUnlockRequest(): String? {
        val current = mutablePendingUnlockWorkspaceId.value
        mutablePendingUnlockWorkspaceId.value = null
        return current
    }

    fun setAttachmentToken(workspaceId: String, token: String, expiresAtMs: Long) {
        if (workspaceId.isBlank() || token.isBlank()) return
        if (!isReady(workspaceId)) return
        attachmentTokens[workspaceId] = E2eeAttachmentToken(token, expiresAtMs)
    }

    fun invalidateAttachmentToken(workspaceId: String) {
        attachmentTokens.remove(workspaceId)
    }

    fun attachmentToken(workspaceId: String): String? {
        if (!isReady(workspaceId)) return null
        val entry = attachmentTokens[workspaceId] ?: return null
        if (entry.token.isBlank() || entry.expiresAtMs <= clock()) {
            attachmentTokens.remove(workspaceId, entry)
            return null
        }
        return entry.token
    }

    suspend fun resolveAttachmentToken(workspaceId: String, forceRefresh: Boolean = false): String? {
        if (forceRefresh) {
            attachmentTokens.remove(workspaceId)
        } else {
            attachmentToken(workspaceId)?.let { return it }
        }
        if (!isReady(workspaceId)) return null
        val gateway = commandGateway ?: return null
        val refreshed = try {
            gateway.refreshAttachmentToken(workspaceId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return null
        if (isReady(workspaceId) && refreshed.token.isNotBlank() && refreshed.expiresAtMs > clock()) {
            attachmentTokens[workspaceId] = refreshed
            return refreshed.token
        }
        return null
    }

    // --- Pairing commands ---

    suspend fun startPairing(workspaceId: String) {
        val gateway = requireGateway<E2eePairingState> { mutablePairingState.value = it } ?: return
        mutablePairingState.value = E2eePairingState.CreatingCode
        try {
            val result = gateway.startPairing(workspaceId)
            mutablePairingState.value = E2eePairingState.ShowingCode(result.code, result.lookupId, result.expiresAtMs)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            mutablePairingState.value = E2eePairingState.Failed(errorCode(error), error.message)
        }
    }

    suspend fun pollPairing(workspaceId: String, request: E2eePairingState.ShowingCode): Boolean {
        val gateway = commandGateway ?: return false
        val id = request.lookupId ?: return false
        if (mutablePairingState.value !== request) return false
        val next = try {
            if (gateway.pollPairing(workspaceId, id)) E2eePairingState.Completed(workspaceId) else request
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            E2eePairingState.Failed(errorCode(error), null)
        }
        if (gateway !== commandGateway || mutablePairingState.value !== request) return false
        mutablePairingState.value = next
        return next === request
    }

    suspend fun submitPairingCode(code: String) {
        val gateway = requireGateway<E2eePairingState> { mutablePairingState.value = it } ?: return
        mutablePairingState.value = E2eePairingState.Submitting
        try {
            val result = gateway.submitPairingCode(code)
            mutablePairingState.value = if (result.completed && result.workspaceId != null) {
                E2eePairingState.Completed(result.workspaceId)
            } else {
                E2eePairingState.AwaitingApproval(result.workspaceId, result.requestId, result.safetyNumber)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            mutablePairingState.value = E2eePairingState.Failed(errorCode(error), error.message)
        }
    }

    suspend fun cancelPairing(workspaceId: String) {
        val gateway = commandGateway
        mutablePairingState.value = E2eePairingState.Idle
        if (gateway != null) {
            runCatching { gateway.cancelPairing(workspaceId) }
        }
    }

    // --- Recovery commands ---

    suspend fun checkRecoveryVault(workspaceId: String?) {
        val gateway = requireRecoveryGateway() ?: return
        mutableRecoveryState.value = E2eeRecoveryState.CheckingVault
        try {
            val summary = gateway.checkRecoveryVault(workspaceId)
            mutableRecoveryState.value = if (summary.exists) {
                E2eeRecoveryState.Available(summary)
            } else {
                E2eeRecoveryState.NeedsSetup
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            mutableRecoveryState.value = E2eeRecoveryState.Failed(errorCode(error), error.message)
        }
    }

    suspend fun unlockWithRecoveryFile(workspaceId: String?, fileBytes: ByteArray) {
        val gateway = requireRecoveryGateway() ?: run {
            fileBytes.fill(0)
            return
        }
        mutableRecoveryState.value = E2eeRecoveryState.Unlocking
        try {
            gateway.unlockWithRecoveryFile(workspaceId, fileBytes)
            mutableRecoveryState.value = E2eeRecoveryState.Completed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            mutableRecoveryState.value = E2eeRecoveryState.Failed(errorCode(error), error.message)
        } finally {
            fileBytes.fill(0)
        }
    }

    suspend fun unlockWithPassword(workspaceId: String?, password: CharArray) {
        val gateway = requireRecoveryGateway() ?: run {
            password.fill('\u0000')
            return
        }
        mutableRecoveryState.value = E2eeRecoveryState.Unlocking
        try {
            gateway.unlockWithPassword(workspaceId, password)
            mutableRecoveryState.value = E2eeRecoveryState.Completed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            mutableRecoveryState.value = E2eeRecoveryState.Failed(errorCode(error), error.message)
        } finally {
            password.fill('\u0000')
        }
    }

    suspend fun unlockWithPasskey(
        workspaceId: String?,
        credentialId: String,
        userHandle: ByteArray?,
        prfFirst: ByteArray,
    ) {
        val gateway = requireRecoveryGateway() ?: run {
            prfFirst.fill(0)
            userHandle?.fill(0)
            return
        }
        mutableRecoveryState.value = E2eeRecoveryState.Unlocking
        try {
            gateway.unlockWithPasskey(workspaceId, credentialId, userHandle, prfFirst)
            mutableRecoveryState.value = E2eeRecoveryState.Completed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            mutableRecoveryState.value = E2eeRecoveryState.Failed(errorCode(error), error.message)
        } finally {
            prfFirst.fill(0)
            userHandle?.fill(0)
        }
    }

    suspend fun createRecoveryVault(request: E2eeCreateVaultRequest) {
        val gateway = requireRecoveryGateway() ?: run {
            request.clearSecrets()
            return
        }
        mutableRecoveryState.value = E2eeRecoveryState.CreatingVault
        try {
            val result = gateway.createRecoveryVault(request)
            mutableRecoveryState.value = E2eeRecoveryState.Created(result)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            mutableRecoveryState.value = E2eeRecoveryState.Failed(errorCode(error), error.message)
        } finally {
            request.clearSecrets()
        }
    }

    // --- Approval commands ---

    suspend fun refreshPendingApprovals(workspaceId: String) {
        val gateway = requireGateway<E2eeApprovalState> { mutableApprovalState.value = it } ?: return
        mutableApprovalState.value = E2eeApprovalState.Loading
        try {
            val rows = gateway.listPendingApprovals(workspaceId)
            mutableApprovalState.value = E2eeApprovalState.Ready(workspaceId, rows)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            mutableApprovalState.value = E2eeApprovalState.Failed(errorCode(error), error.message)
        }
    }

    suspend fun decideApproval(
        workspaceId: String,
        requestId: String,
        approve: Boolean,
        verified: Boolean,
    ): E2eeApprovalDecisionResult {
        val knownRows = when (val current = mutableApprovalState.value) {
            is E2eeApprovalState.Ready -> current.requests.takeIf { current.workspaceId == workspaceId }
            is E2eeApprovalState.Submitting -> current.requests.takeIf { current.workspaceId == workspaceId }
            is E2eeApprovalState.Failed -> current.requests.takeIf { current.workspaceId == workspaceId }
            else -> null
        }.orEmpty()
        fun fail(code: String, message: String? = null): E2eeApprovalDecisionResult {
            mutableApprovalState.value = E2eeApprovalState.Failed(code, message, knownRows, workspaceId)
            return E2eeApprovalDecisionResult.Failed(code, message)
        }
        val gateway = commandGateway ?: return fail("e2ee_runtime_unavailable")
        if (approve && !verified) return fail("safety_number_not_verified")
        mutableApprovalState.value = E2eeApprovalState.Submitting(workspaceId, requestId, knownRows)
        try {
            gateway.decideApproval(workspaceId, requestId, approve, verified)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return fail(errorCode(error), error.message)
        }
        // The decision itself succeeded; a failed refresh must not turn it into a reported failure.
        try {
            val rows = gateway.listPendingApprovals(workspaceId)
            mutableApprovalState.value = E2eeApprovalState.Ready(workspaceId, rows)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            mutableApprovalState.value = E2eeApprovalState.Ready(
                workspaceId,
                knownRows.filterNot { it.requestId == requestId },
            )
        }
        return E2eeApprovalDecisionResult.Succeeded
    }

    // --- Device management & revocation (D3=3A triggers lock when current device revoked) ---

    suspend fun refreshDevices(workspaceId: String) {
        val gateway = requireGateway<E2eeDevicesState> { mutableDevicesState.value = it } ?: return
        mutableDevicesState.value = E2eeDevicesState.Loading
        try {
            val rows = gateway.listDevices(workspaceId)
            mutableDevicesState.value = E2eeDevicesState.Ready(workspaceId, rows)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            mutableDevicesState.value = E2eeDevicesState.Failed(errorCode(error), error.message)
        }
    }

    suspend fun revokeDevice(workspaceId: String, deviceId: String, isCurrentDevice: Boolean = false) {
        val gateway = requireGateway<E2eeDevicesState> { mutableDevicesState.value = it } ?: return
        mutableDevicesState.value = E2eeDevicesState.Revoking(workspaceId, deviceId)
        try {
            gateway.revokeDevice(workspaceId, deviceId)
            if (isCurrentDevice || state(workspaceId)?.deviceId == deviceId) {
                lockWorkspace(workspaceId, reason = "device_revoked")
            } else {
                val rows = gateway.listDevices(workspaceId)
                mutableDevicesState.value = E2eeDevicesState.Ready(workspaceId, rows)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            mutableDevicesState.value = E2eeDevicesState.Failed(errorCode(error), error.message)
        }
    }

    // --- Members & member removal (D3=3A triggers lock when self removed) ---

    suspend fun refreshMembers(workspaceId: String) {
        val gateway = requireGateway<E2eeMembersSecurityState> { mutableMembersState.value = it } ?: return
        mutableMembersState.value = E2eeMembersSecurityState.Loading
        try {
            val rows = gateway.listSecurityMembers(workspaceId)
            mutableMembersState.value = E2eeMembersSecurityState.Ready(workspaceId, rows)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            mutableMembersState.value = E2eeMembersSecurityState.Failed(errorCode(error), error.message)
        }
    }

    suspend fun removeMember(workspaceId: String, userId: String, isCurrentUser: Boolean = false) {
        val gateway = requireGateway<E2eeMembersSecurityState> { mutableMembersState.value = it } ?: return
        mutableMembersState.value = E2eeMembersSecurityState.Removing(workspaceId, userId)
        try {
            gateway.removeSecurityMember(workspaceId, userId)
            if (isCurrentUser) {
                lockWorkspace(workspaceId, reason = "member_removed")
            } else {
                val rows = gateway.listSecurityMembers(workspaceId)
                mutableMembersState.value = E2eeMembersSecurityState.Ready(workspaceId, rows)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            mutableMembersState.value = E2eeMembersSecurityState.Failed(errorCode(error), error.message)
        }
    }

    // --- Key rotation ---

    suspend fun rotateKeys(workspaceId: String) {
        val gateway = requireGateway<E2eeRotationState> { mutableRotationState.value = it } ?: return
        mutableRotationState.value = E2eeRotationState.Rotating(workspaceId)
        try {
            val newEpoch = gateway.rotateEpochKey(workspaceId)
            mutableRotationState.value = E2eeRotationState.Completed(workspaceId, newEpoch)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            mutableRotationState.value = E2eeRotationState.Failed(errorCode(error), error.message)
        }
    }

    // --- Machine offers ---

    suspend fun refreshMachineOffers(workspaceId: String) {
        val gateway = requireGateway<E2eeMachineOfferState> { mutableMachineOfferState.value = it } ?: return
        mutableMachineOfferState.value = E2eeMachineOfferState.Loading
        try {
            val rows = gateway.listMachineOffers(workspaceId)
            mutableMachineOfferState.value = E2eeMachineOfferState.Ready(workspaceId, rows)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            mutableMachineOfferState.value = E2eeMachineOfferState.Failed(errorCode(error), error.message)
        }
    }

    suspend fun decideMachineOffer(workspaceId: String, machineId: String, approve: Boolean) {
        val gateway = requireGateway<E2eeMachineOfferState> { mutableMachineOfferState.value = it } ?: return
        mutableMachineOfferState.value = E2eeMachineOfferState.Submitting(workspaceId, machineId)
        try {
            gateway.decideMachineOffer(workspaceId, machineId, approve)
            val rows = gateway.listMachineOffers(workspaceId)
            mutableMachineOfferState.value = E2eeMachineOfferState.Ready(workspaceId, rows)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            mutableMachineOfferState.value = E2eeMachineOfferState.Failed(errorCode(error), error.message)
        }
    }

    // --- Explicit lock & D3=3A teardown ---

    /**
     * Locks one encrypted workspace (`D3 = 3A`: device revocation, member removal, or explicit user lock).
     * Never call on ordinary backgrounding / screen lock (`suspend()` is used there).
     */
    suspend fun lockWorkspace(workspaceId: String, reason: String = "user_locked") {
        attachmentTokens.remove(workspaceId)
        val prev = state(workspaceId)
        val nextKind = if (reason == "device_revoked" || reason == "member_removed") {
            E2eeWorkspaceStateKind.REVOKED
        } else {
            E2eeWorkspaceStateKind.LOCKED
        }
        applyState(
            E2eeWorkspaceState(
                workspaceId = workspaceId,
                kind = nextKind,
                genesisHash = prev?.genesisHash ?: pins.genesisHash(workspaceId),
                epoch = prev?.epoch,
                deviceId = prev?.deviceId,
                safetyNumber = prev?.safetyNumber,
                reason = reason,
            ),
        )
        runCatching { commandGateway?.lockWorkspace(workspaceId, reason) }
        runCatching { onHardLockRequested?.invoke(workspaceId, reason) }
    }

    /**
     * Locks all encrypted workspaces (`D3 = 3A`: logout or account switch).
     * Preserves `WorkspaceModePins` so `.e2ee` workspaces cannot downgrade across sessions.
     */
    suspend fun lockAll(reason: String = "account_changed") {
        attachmentTokens.clear()
        val currentIds = mutableStates.value.keys.toList()
        for (wsId in currentIds) {
            val prev = mutableStates.value[wsId]
            if (prev != null && prev.kind != E2eeWorkspaceStateKind.PLAINTEXT) {
                applyState(
                    prev.copy(
                        kind = E2eeWorkspaceStateKind.LOCKED,
                        reason = reason,
                    ),
                )
            }
        }
        runCatching { commandGateway?.lockAll(reason) }
        runCatching { onHardLockRequested?.invoke(null, reason) }
    }

    fun clearWorkspace(workspaceId: String) {
        attachmentTokens.remove(workspaceId)
        mutableStates.update { it - workspaceId }
        if (mutablePendingUnlockWorkspaceId.value == workspaceId) {
            mutablePendingUnlockWorkspaceId.value = null
        }
    }

    /**
     * Account teardown. [preservePendingInvite] keeps an invite opened while signed out across the
     * signed-out -> signed-in transition; leaving a signed-in account always drops it.
     */
    fun clearAll(preservePendingInvite: Boolean = false) {
        attachmentTokens.clear()
        mutableStates.value = emptyMap()
        if (!preservePendingInvite) mutablePendingInvite.value = null
        mutablePendingPairing.value = null
        mutablePendingUnlockWorkspaceId.value = null
        mutablePairingState.value = E2eePairingState.Idle
        mutableRecoveryState.value = E2eeRecoveryState.Idle
        mutableApprovalState.value = E2eeApprovalState.Idle
        mutableDevicesState.value = E2eeDevicesState.Idle
        mutableMembersState.value = E2eeMembersSecurityState.Idle
        mutableRotationState.value = E2eeRotationState.Idle
        mutableMachineOfferState.value = E2eeMachineOfferState.Idle
    }

    /** Refuses every Recovery Vault command, including the status check, while backup is unavailable. */
    private fun requireRecoveryGateway(): E2eeCommandGateway? {
        if (!RecoveryBackupSupport.isAvailable) {
            mutableRecoveryState.value = E2eeRecoveryState.Failed(RecoveryBackupSupport.UNAVAILABLE_CODE)
            return null
        }
        return requireGateway<E2eeRecoveryState> { mutableRecoveryState.value = it }
    }

    private inline fun <reified T> requireGateway(onMissing: (T) -> Unit): E2eeCommandGateway? {
        val gateway = commandGateway
        if (gateway == null) {
            val failed = when (T::class) {
                E2eePairingState::class -> E2eePairingState.Failed("e2ee_runtime_unavailable") as T
                E2eeRecoveryState::class -> E2eeRecoveryState.Failed("e2ee_runtime_unavailable") as T
                E2eeApprovalState::class -> E2eeApprovalState.Failed("e2ee_runtime_unavailable") as T
                E2eeDevicesState::class -> E2eeDevicesState.Failed("e2ee_runtime_unavailable") as T
                E2eeMembersSecurityState::class -> E2eeMembersSecurityState.Failed("e2ee_runtime_unavailable") as T
                E2eeRotationState::class -> E2eeRotationState.Failed("e2ee_runtime_unavailable") as T
                E2eeMachineOfferState::class -> E2eeMachineOfferState.Failed("e2ee_runtime_unavailable") as T
                else -> error("Unsupported state type ${T::class}")
            }
            onMissing(failed)
            return null
        }
        return gateway
    }

    private fun errorCode(error: Throwable): String = when (error) {
        is E2eeCommandFailure -> error.code
        is CustodyException -> error.error.code
        is PasskeyException -> error.error.code
        else -> error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
    }
}
