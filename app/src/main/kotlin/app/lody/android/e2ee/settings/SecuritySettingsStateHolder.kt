package app.lody.android.e2ee.settings

import androidx.core.net.toUri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.lody.android.e2ee.E2eeApprovalDecisionResult
import app.lody.android.e2ee.E2eeCommandFailure
import app.lody.android.e2ee.E2eeDeviceInfo
import app.lody.android.e2ee.E2eeMemberSecurityInfo
import app.lody.android.e2ee.E2eePendingJoinRequest
import app.lody.android.e2ee.E2eeRotationState
import app.lody.android.e2ee.E2eeSessionStore
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal sealed interface SafetyNumberComparison {
    data object Empty : SafetyNumberComparison
    data class Incomplete(val enteredLength: Int, val expectedLength: Int) : SafetyNumberComparison
    class Match(val scannedCode: String) : SafetyNumberComparison
    data object Mismatch : SafetyNumberComparison
}

internal object SafetyNumberFormatter {
    private const val DIGEST_LENGTH = 64
    private val ledger = Regex("lody-ledger:1:([0-9]+):([0-9a-f]{64}):([0-9a-f]{64})")

    // Only the state digest is displayed. A scanned ledger also commits to a version and head.
    private class Code(val digest: String, val version: ULong? = null, val head: String? = null)

    private fun parse(raw: String): Code? {
        val text = raw.trim().lowercase()
        ledger.matchEntire(text)?.let {
            val (version, head, digest) = it.destructured
            return Code(digest, version.toULongOrNull() ?: return null, head)
        }
        val hex = text.filterNot { it.isWhitespace() || it == '-' }
        if (hex.length > DIGEST_LENGTH || hex.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
        return Code(hex)
    }

    private fun digest(raw: String?): String? =
        raw?.let(::parse)?.digest?.takeIf { it.length == DIGEST_LENGTH }

    fun group(code: String): List<List<String>> = code.uppercase().chunked(4).chunked(4)

    fun formatGroupedRows(raw: String?): List<List<String>> = group(digest(raw).orEmpty())

    fun formatGroupedString(rows: List<List<String>>): String =
        rows.joinToString("\n") { row -> row.joinToString("  ") }

    fun compare(localSafetyNumber: String?, peerInput: String): SafetyNumberComparison {
        val input = peerInput.trim()
        if (input.isEmpty()) return SafetyNumberComparison.Empty
        val local = localSafetyNumber?.let(::parse) ?: return SafetyNumberComparison.Mismatch
        if (local.digest.length != DIGEST_LENGTH) return SafetyNumberComparison.Mismatch
        val scanned = extractFromQrOrUri(input)?.trim() ?: input
        val peer = parse(scanned) ?: return SafetyNumberComparison.Mismatch
        if (peer.digest.length < DIGEST_LENGTH) {
            return SafetyNumberComparison.Incomplete(peer.digest.length, DIGEST_LENGTH)
        }
        if (peer.digest != local.digest) return SafetyNumberComparison.Mismatch
        if (peer.version == null) return SafetyNumberComparison.Match(peer.digest)
        if (peer.version != local.version || peer.head != local.head) return SafetyNumberComparison.Mismatch
        return SafetyNumberComparison.Match(scanned)
    }

    private fun extractFromQrOrUri(raw: String): String? {
        if (raw.startsWith("{")) {
            val json = runCatching { JSONObject(raw) }.getOrNull()
            val candidate = json?.optString("safetyNumber")?.takeIf { it.isNotBlank() }
                ?: json?.optString("code")?.takeIf { it.isNotBlank() }
            if (candidate != null) return candidate
        }
        if (raw.contains("://")) {
            val uri = runCatching { raw.toUri() }.getOrNull()
            val param = uri?.getQueryParameter("safetyNumber")
                ?: uri?.getQueryParameter("code")
                ?: uri?.fragment?.takeIf { it.isNotBlank() }
            if (!param.isNullOrBlank()) return param
        }
        return null
    }
}

/**
 * Enforces high-risk two-step confirmation before revoking the last active personal device.
 */
internal object DeviceRevocationPolicy {
    fun activePersonalDevices(devices: List<E2eeDeviceInfo>): List<E2eeDeviceInfo> =
        devices.filter { !it.revoked && !it.isMachine }

    fun isLastPersonalDevice(target: E2eeDeviceInfo, devices: List<E2eeDeviceInfo>): Boolean {
        if (target.isMachine || target.revoked) return false
        val activePersonal = activePersonalDevices(devices)
        return activePersonal.size <= 1 && activePersonal.any { it.deviceId == target.deviceId }
    }
}

internal sealed interface DeviceRevokeDialogState {
    val device: E2eeDeviceInfo

    data class StandardConfirm(override val device: E2eeDeviceInfo) : DeviceRevokeDialogState
    data class LastPersonalFirstWarning(override val device: E2eeDeviceInfo) : DeviceRevokeDialogState
    data class LastPersonalHighRiskFinal(override val device: E2eeDeviceInfo) : DeviceRevokeDialogState
}

internal enum class SecuritySettingsNotice {
    SAFETY_VERIFIED,
    DEVICE_REVOKED,
    APPROVAL_APPROVED,
    APPROVAL_REJECTED,
    INVITE_CREATED,
    INVITE_COPIED,
    INVITE_REVOKED,
    MEMBER_REMOVED,
    EPOCH_ROTATED,
}

/**
 * State coordinator for Security Overview, 64-digit safety number compare/verify,
 * device revocation (with mandatory double-confirmation for last personal device),
 * `#s=` invite links, pending join approvals, member removal, and manual epoch rotation.
 */
internal class SecuritySettingsStateHolder(
    private val store: E2eeSessionStore,
    private val workspaceId: String,
    private val extendedGatewayProvider: () -> E2eeExtendedGateway?,
) {
    var pendingInvites by mutableStateOf<List<E2eeInviteRecord>>(emptyList())
        private set
    var createdInvite by mutableStateOf<E2eeCreatedInvite?>(null)
        private set
    private var verifiedSafetyNumber by mutableStateOf<String?>(null)
    val safetyNumberVerified: Boolean
        get() = verifiedSafetyNumber != null && verifiedSafetyNumber == store.state(workspaceId)?.safetyNumber
    var actionBusy by mutableStateOf(false)
        private set
    var errorCode by mutableStateOf<String?>(null)
        private set
    var statusNotice by mutableStateOf<SecuritySettingsNotice?>(null)
        private set
    var revokeDialogState by mutableStateOf<DeviceRevokeDialogState?>(null)
        private set
    var ledgerHistory by mutableStateOf<E2eeLedgerHistorySnapshot?>(null)
        private set
    var fullHistoryLoading by mutableStateOf(false)
        private set
    var fullHistoryError by mutableStateOf<String?>(null)
        private set
    var ledgerAuditState by mutableStateOf<E2eeLedgerAuditState>(E2eeLedgerAuditState.Idle)
        private set

    val workspaceStates get() = store.states
    val devicesState get() = store.devicesState
    val membersState get() = store.membersState
    val approvalState get() = store.approvalState
    val rotationState get() = store.rotationState

    suspend fun refreshAll() {
        errorCode = null
        store.refreshDevices(workspaceId)
        store.refreshMembers(workspaceId)
        store.refreshPendingApprovals(workspaceId)
        refreshInvites()
        refreshLedgerHistory()
    }

    suspend fun refreshLedgerHistory() {
        val ext = extendedGatewayProvider() ?: return
        val fetched = runCatching { ext.getLedgerHistory(workspaceId) }.getOrNull() ?: return
        val previous = ledgerHistory
        val headChanged = previous != null && (
            previous.totalLength != fetched.totalLength ||
                !previous.headHash.equals(fetched.headHash, ignoreCase = true)
            )
        if (headChanged) {
            ledgerAuditState = E2eeLedgerAuditState.Idle
            fullHistoryError = null
        }
        ledgerHistory = if (previous != null && previous.auditedFullHistory) {
            when (val res = E2eeLedgerHistory.mergeAudited(fetched, previous)) {
                is E2eeLedgerHistoryMergeResult.Merged -> res.snapshot
                is E2eeLedgerHistoryMergeResult.Advanced -> res.snapshot
                E2eeLedgerHistoryMergeResult.Conflict -> fetched
            }
        } else {
            fetched
        }
    }

    suspend fun loadFullLedgerHistory() {
        if (fullHistoryLoading || ledgerAuditState is E2eeLedgerAuditState.Running) return
        val ext = extendedGatewayProvider()
        if (ext == null) {
            fullHistoryError = "e2ee_runtime_unavailable"
            return
        }
        fullHistoryLoading = true
        fullHistoryError = null
        try {
            val audited = ext.auditLedgerHistory(workspaceId)
            val current = ledgerHistory
            if (current != null) {
                when (val res = E2eeLedgerHistory.mergeAudited(current, audited)) {
                    is E2eeLedgerHistoryMergeResult.Merged -> {
                        ledgerHistory = res.snapshot
                        ledgerAuditState = if (audited.totalLength == res.snapshot.totalLength) {
                            E2eeLedgerAuditState.Verified(res.snapshot.totalLength)
                        } else {
                            E2eeLedgerAuditState.Idle
                        }
                    }
                    is E2eeLedgerHistoryMergeResult.Advanced -> {
                        ledgerHistory = res.snapshot
                        ledgerAuditState = E2eeLedgerAuditState.Verified(res.snapshot.totalLength)
                    }
                    E2eeLedgerHistoryMergeResult.Conflict -> {
                        fullHistoryError = "e2ee_audit_state_conflict"
                        ledgerAuditState = E2eeLedgerAuditState.Mismatch("e2ee_audit_state_conflict")
                    }
                }
            } else {
                ledgerHistory = audited
                ledgerAuditState = E2eeLedgerAuditState.Verified(audited.totalLength)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ex: E2eeCommandFailure) {
            fullHistoryError = ex.code
        } catch (_: Throwable) {
            fullHistoryError = "e2ee_ledger_audit_failed"
        } finally {
            fullHistoryLoading = false
        }
    }

    suspend fun verifyEveryLedgerRecord() {
        if (fullHistoryLoading || ledgerAuditState is E2eeLedgerAuditState.Running) return
        val ext = extendedGatewayProvider()
        if (ext == null) {
            ledgerAuditState = E2eeLedgerAuditState.Failed("e2ee_runtime_unavailable")
            return
        }
        ledgerAuditState = E2eeLedgerAuditState.Running
        fullHistoryError = null
        try {
            val audited = ext.auditLedgerHistory(workspaceId)
            val current = ledgerHistory
            if (current != null) {
                when (val res = E2eeLedgerHistory.mergeAudited(current, audited)) {
                    is E2eeLedgerHistoryMergeResult.Merged -> {
                        ledgerHistory = res.snapshot
                        ledgerAuditState = if (audited.totalLength == res.snapshot.totalLength) {
                            E2eeLedgerAuditState.Verified(res.snapshot.totalLength)
                        } else {
                            E2eeLedgerAuditState.Idle
                        }
                    }
                    is E2eeLedgerHistoryMergeResult.Advanced -> {
                        ledgerHistory = res.snapshot
                        ledgerAuditState = E2eeLedgerAuditState.Verified(res.snapshot.totalLength)
                    }
                    E2eeLedgerHistoryMergeResult.Conflict -> {
                        ledgerAuditState = E2eeLedgerAuditState.Mismatch("e2ee_audit_state_conflict")
                    }
                }
            } else {
                ledgerHistory = audited
                ledgerAuditState = E2eeLedgerAuditState.Verified(audited.totalLength)
            }
        } catch (cancelled: CancellationException) {
            ledgerAuditState = E2eeLedgerAuditState.Idle
            throw cancelled
        } catch (ex: E2eeCommandFailure) {
            ledgerAuditState = E2eeLedgerHistory.classifyAuditFailure(ex.code)
        } catch (_: Throwable) {
            ledgerAuditState = E2eeLedgerAuditState.Failed("e2ee_ledger_audit_failed")
        }
    }

    suspend fun refreshInvites() {
        val ext = extendedGatewayProvider() ?: return
        pendingInvites = runCatching { ext.listPendingInvites(workspaceId) }.getOrDefault(emptyList())
    }

    fun dismissNotice() {
        statusNotice = null
    }

    fun clearError() {
        errorCode = null
    }

    fun requestDeviceRevoke(device: E2eeDeviceInfo, allDevices: List<E2eeDeviceInfo>) {
        revokeDialogState = if (DeviceRevocationPolicy.isLastPersonalDevice(device, allDevices)) {
            DeviceRevokeDialogState.LastPersonalFirstWarning(device)
        } else {
            DeviceRevokeDialogState.StandardConfirm(device)
        }
    }

    fun advanceLastDeviceConfirmation() {
        val current = revokeDialogState as? DeviceRevokeDialogState.LastPersonalFirstWarning ?: return
        revokeDialogState = DeviceRevokeDialogState.LastPersonalHighRiskFinal(current.device)
    }

    fun dismissRevokeDialog() {
        revokeDialogState = null
    }

    suspend fun confirmDeviceRevoke() {
        val current = revokeDialogState ?: return
        // Last personal device CANNOT be revoked directly from step 1 without advancing to high-risk step 2.
        if (current is DeviceRevokeDialogState.LastPersonalFirstWarning) {
            advanceLastDeviceConfirmation()
            return
        }
        val target = current.device
        revokeDialogState = null
        actionBusy = true
        errorCode = null
        try {
            store.revokeDevice(workspaceId, target.deviceId, isCurrentDevice = target.isCurrentDevice)
            statusNotice = SecuritySettingsNotice.DEVICE_REVOKED
            refreshLedgerHistory()
        } finally {
            actionBusy = false
        }
    }

    suspend fun decideApproval(request: E2eePendingJoinRequest, approve: Boolean, verified: Boolean) {
        actionBusy = true
        errorCode = null
        try {
            when (val result = store.decideApproval(workspaceId, request.requestId, approve = approve, verified = verified)) {
                E2eeApprovalDecisionResult.Succeeded -> {
                    statusNotice = if (approve) {
                        refreshLedgerHistory()
                        SecuritySettingsNotice.APPROVAL_APPROVED
                    } else {
                        SecuritySettingsNotice.APPROVAL_REJECTED
                    }
                }
                // Never show a success notice for a failed decision; the request stays listed for retry.
                is E2eeApprovalDecisionResult.Failed -> errorCode = result.code
            }
        } finally {
            actionBusy = false
        }
    }

    suspend fun createInviteLink(role: String) {
        val ext = extendedGatewayProvider()
        if (ext == null) {
            errorCode = "e2ee_runtime_unavailable"
            return
        }
        actionBusy = true
        errorCode = null
        try {
            clearCreatedInvite()
            createdInvite = ext.createInviteLink(workspaceId, role)
            statusNotice = SecuritySettingsNotice.INVITE_CREATED
            refreshInvites()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ex: E2eeCommandFailure) {
            errorCode = ex.code
        } catch (_: Throwable) {
            errorCode = "e2ee_command_failed"
        } finally {
            actionBusy = false
        }
    }

    fun copyAndClearInviteLink(copyFn: (String) -> Unit) {
        val invite = createdInvite ?: return
        val link = invite.copyUrlString()
        if (link.isNotEmpty()) {
            copyFn(link)
            statusNotice = SecuritySettingsNotice.INVITE_COPIED
        }
        clearCreatedInvite()
    }

    fun clearCreatedInvite() {
        createdInvite?.close()
        createdInvite = null
    }

    suspend fun revokeInvite(inviteId: String) {
        val ext = extendedGatewayProvider()
        if (ext == null) {
            errorCode = "e2ee_runtime_unavailable"
            return
        }
        actionBusy = true
        errorCode = null
        try {
            ext.revokeInvite(workspaceId, inviteId)
            statusNotice = SecuritySettingsNotice.INVITE_REVOKED
            refreshInvites()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ex: E2eeCommandFailure) {
            errorCode = ex.code
        } catch (_: Throwable) {
            errorCode = "e2ee_command_failed"
        } finally {
            actionBusy = false
        }
    }

    suspend fun removeMember(member: E2eeMemberSecurityInfo) {
        actionBusy = true
        errorCode = null
        try {
            store.removeMember(workspaceId, member.userId, isCurrentUser = member.isCurrentUser)
            statusNotice = SecuritySettingsNotice.MEMBER_REMOVED
            refreshLedgerHistory()
        } finally {
            actionBusy = false
        }
    }

    suspend fun rotateEpochKeys() {
        actionBusy = true
        errorCode = null
        try {
            store.rotateKeys(workspaceId)
            if (store.rotationState.value is E2eeRotationState.Completed) {
                statusNotice = SecuritySettingsNotice.EPOCH_ROTATED
                refreshLedgerHistory()
            }
        } finally {
            actionBusy = false
        }
    }

    suspend fun markSafetyNumberVerified(peerInput: String) {
        verifiedSafetyNumber = null
        val state = store.state(workspaceId)
        val comparison = SafetyNumberFormatter.compare(state?.safetyNumber, peerInput)
        if (comparison !is SafetyNumberComparison.Match) {
            errorCode = "safety_number_mismatch"
            return
        }
        val ext = extendedGatewayProvider()
        if (ext == null) {
            errorCode = "e2ee_runtime_unavailable"
            return
        }
        actionBusy = true
        errorCode = null
        try {
            val verified = ext.verifySafetyNumber(
                workspaceId = workspaceId,
                peerId = null,
                deviceId = state?.deviceId,
                safetyNumber = comparison.scannedCode,
            )
            if (verified && state?.safetyNumber == store.state(workspaceId)?.safetyNumber) {
                verifiedSafetyNumber = state?.safetyNumber
                statusNotice = SecuritySettingsNotice.SAFETY_VERIFIED
            } else {
                errorCode = "safety_number_mismatch"
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ex: E2eeCommandFailure) {
            errorCode = ex.code
        } catch (_: Throwable) {
            errorCode = "e2ee_command_failed"
        } finally {
            actionBusy = false
        }
    }
}
