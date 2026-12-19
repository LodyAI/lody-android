package app.lody.android.e2ee.pairing

import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.e2ee.E2eeCommandFailure
import app.lody.android.e2ee.E2eePendingJoinRequest
import app.lody.android.e2ee.E2eePairingState
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.gate.E2eeRedaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Selectable encrypted workspace target during Approver pairing verification.
 */
data class E2eeApprovalWorkspaceCandidate(
    val workspaceId: String,
    val workspaceName: String,
    val pendingRequest: E2eePendingJoinRequest? = null,
    val fallbackRequestId: String? = null,
    val safetyNumber: String? = null,
    val selected: Boolean = false,
) {
    val effectiveRequestId: String?
        get() = pendingRequest?.requestId ?: fallbackRequestId

    override fun toString(): String =
        "E2eeApprovalWorkspaceCandidate(workspaceId=$workspaceId, hasRequest=${effectiveRequestId != null}, selected=$selected)"
}

sealed interface E2eeApproverStep {
    data class Input(val prefilledFromDeepLink: Boolean = false) : E2eeApproverStep
    data object SubmittingCode : E2eeApproverStep
    data class Review(
        val candidates: List<E2eeApprovalWorkspaceCandidate>,
        val safetyNumber: String?,
        val safetyNumberVerified: Boolean = false,
        val submitting: Boolean = false,
    ) : E2eeApproverStep {
        val canVerifySafetyNumber: Boolean
            get() {
                val selectedCandidates = candidates.filter { it.selected }
                return !submitting &&
                    !safetyNumber.isNullOrBlank() &&
                    selectedCandidates.isNotEmpty() &&
                    selectedCandidates.all {
                        !it.effectiveRequestId.isNullOrBlank() && !it.safetyNumber.isNullOrBlank()
                    }
            }

        val canApprove: Boolean
            get() = safetyNumberVerified && canVerifySafetyNumber

        val canReject: Boolean
            get() = !submitting &&
                candidates.any { it.selected && !it.effectiveRequestId.isNullOrBlank() }

        override fun toString(): String =
            "Review(candidates=${candidates.size}, hasSafetyNumber=${safetyNumber != null}, verified=$safetyNumberVerified, submitting=$submitting)"
    }

    data class Completed(
        val workspaceIds: List<String>,
        val rejected: Boolean,
    ) : E2eeApproverStep

    data class Failed(
        val code: String,
        val sanitizedMessage: String? = null,
    ) : E2eeApproverStep {
        override fun toString(): String = "Failed(code=$code)"
    }
}

/**
 * Pure coroutine/state-machine controller for the Approver pairing workflow:
 * 1. Accepts 28-char Crockford code from CameraX QR scan, `lody://pair/...`, or manual input.
 * 2. Submits code via [E2eeSessionStore.submitPairingCode].
 * 3. Fetches pending approvals across candidate E2EE workspaces for multi-workspace checkbox selection.
 * 4. Requires explicit safety-number confirmation before approving (`verified = true`).
 */
internal class E2eePairingApproverController(
    private val store: E2eeSessionStore,
) {
    private val mutableStep = MutableStateFlow<E2eeApproverStep>(E2eeApproverStep.Input())
    val step: StateFlow<E2eeApproverStep> = mutableStep.asStateFlow()

    private val mutableCodeInput = MutableStateFlow("")
    val codeInput: StateFlow<String> = mutableCodeInput.asStateFlow()

    fun updateCodeInput(raw: String) {
        mutableCodeInput.value = raw
    }

    fun applyDeepLinkCode(code: String) {
        mutableCodeInput.value = CrockfordBase32.formatGrouped(code)
        mutableStep.value = E2eeApproverStep.Input(prefilledFromDeepLink = true)
    }

    fun resetToInput() {
        mutableStep.value = E2eeApproverStep.Input()
    }

    fun clearSensitiveState() {
        mutableCodeInput.value = ""
        mutableStep.value = E2eeApproverStep.Input()
    }

    suspend fun submitPairingCode(
        rawInput: String,
        workspaces: List<Workspace>,
        activeWorkspaceId: String?,
    ) {
        val parsed = E2eePairingLinks.parseQrOrManualInput(rawInput)
        if (parsed == null) {
            mutableStep.value = E2eeApproverStep.Failed(
                code = "invalid_pairing_code",
                sanitizedMessage = null,
            )
            return
        }
        mutableStep.value = E2eeApproverStep.SubmittingCode
        store.submitPairingCode(parsed.code)
        when (val pairingState = store.pairingState.value) {
            is E2eePairingState.AwaitingApproval -> {
                val formattedSafety = E2eeRedaction.formatSafetyNumber(pairingState.safetyNumber)
                val candidates = loadWorkspaceCandidates(
                    workspaces = workspaces,
                    primaryWorkspaceId = pairingState.workspaceId ?: activeWorkspaceId,
                    fallbackRequestId = pairingState.requestId,
                    fallbackSafety = formattedSafety,
                )
                mutableStep.value = E2eeApproverStep.Review(
                    candidates = candidates,
                    safetyNumber = formattedSafety ?: candidates.firstOrNull { it.selected }?.safetyNumber,
                    safetyNumberVerified = false,
                    submitting = false,
                )
            }

            is E2eePairingState.Failed -> {
                mutableStep.value = E2eeApproverStep.Failed(
                    code = pairingState.code,
                    sanitizedMessage = E2eeRedaction.sanitize(pairingState.message),
                )
            }

            // Never auto-complete or bypass safety-number review on the approver device.
            is E2eePairingState.Completed -> {
                mutableStep.value = E2eeApproverStep.Failed(code = "pairing_unexpected_state")
            }

            else -> {
                mutableStep.value = E2eeApproverStep.Failed(code = "pairing_unexpected_state")
            }
        }
    }

    fun toggleWorkspaceSelection(workspaceId: String) {
        mutableStep.update { current ->
            if (current !is E2eeApproverStep.Review || current.submitting) return@update current
            val nextCandidates = current.candidates.map { candidate ->
                if (candidate.workspaceId == workspaceId) {
                    candidate.copy(selected = !candidate.selected)
                } else {
                    candidate
                }
            }
            if (nextCandidates == current.candidates) return@update current
            // Any change to the selected workspace set invalidates prior safety-number confirmation.
            current.copy(
                candidates = nextCandidates,
                safetyNumberVerified = false,
            )
        }
    }

    fun setSafetyNumberVerified(verified: Boolean) {
        mutableStep.update { current ->
            if (current !is E2eeApproverStep.Review || current.submitting) return@update current
            if (verified && !current.canVerifySafetyNumber) return@update current
            current.copy(safetyNumberVerified = verified)
        }
    }

    suspend fun decideSelected(approve: Boolean) {
        val review = mutableStep.value as? E2eeApproverStep.Review ?: return
        if (approve && !review.canApprove) return
        if (!approve && !review.canReject) return

        val selected = review.candidates.filter { it.selected }
        if (selected.isEmpty()) return
        if (approve && selected.any { it.effectiveRequestId.isNullOrBlank() || it.safetyNumber.isNullOrBlank() }) {
            return
        }
        val targets = selected.filter { !it.effectiveRequestId.isNullOrBlank() }
        if (targets.isEmpty()) return

        mutableStep.value = review.copy(submitting = true)
        val gateway = store.commandGateway
        if (gateway == null) {
            mutableStep.value = E2eeApproverStep.Failed("e2ee_runtime_unavailable")
            return
        }

        val decidedWorkspaceIds = mutableListOf<String>()
        try {
            for (target in targets) {
                val requestId = target.effectiveRequestId ?: continue
                gateway.decideApproval(
                    workspaceId = target.workspaceId,
                    requestId = requestId,
                    approve = approve,
                    verified = approve && review.safetyNumberVerified,
                )
                decidedWorkspaceIds += target.workspaceId
            }
            mutableCodeInput.value = ""
            mutableStep.value = E2eeApproverStep.Completed(
                workspaceIds = decidedWorkspaceIds,
                rejected = !approve,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            val code = if (error is E2eeCommandFailure) error.code else "approval_decision_failed"
            mutableStep.value = E2eeApproverStep.Failed(
                code = code,
                sanitizedMessage = E2eeRedaction.sanitize(error.message),
            )
        }
    }

    private suspend fun loadWorkspaceCandidates(
        workspaces: List<Workspace>,
        primaryWorkspaceId: String?,
        fallbackRequestId: String?,
        fallbackSafety: String?,
    ): List<E2eeApprovalWorkspaceCandidate> {
        val e2eeWorkspaces = workspaces.filter { it.contentMode == WorkspaceContentMode.E2EE }
        val ordered = buildList {
            if (!primaryWorkspaceId.isNullOrBlank()) {
                val known = e2eeWorkspaces.firstOrNull { it.id == primaryWorkspaceId }
                add(primaryWorkspaceId to (known?.name ?: primaryWorkspaceId))
            }
            for (ws in e2eeWorkspaces) {
                if (ws.id != primaryWorkspaceId) {
                    add(ws.id to ws.name)
                }
            }
        }

        val gateway = store.commandGateway
        val candidates = mutableListOf<E2eeApprovalWorkspaceCandidate>()
        var primaryDeviceId: String? = null
        val loadedRequests = ordered.map { (wsId, wsName) ->
            val requests = if (gateway != null) {
                try {
                    gateway.listPendingApprovals(wsId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
            } else {
                emptyList()
            }
            if (wsId == primaryWorkspaceId) {
                val primaryMatch = requests.firstOrNull {
                    !fallbackRequestId.isNullOrBlank() && it.requestId == fallbackRequestId
                }
                primaryDeviceId = primaryMatch?.deviceId
            }
            Triple(wsId, wsName, requests)
        }

        for ((wsId, wsName, requests) in loadedRequests) {
            val isPrimary = wsId == primaryWorkspaceId
            val matching = if (isPrimary) {
                // Never fall back to an arbitrary unrelated pending request on mismatch.
                requests.firstOrNull { !fallbackRequestId.isNullOrBlank() && it.requestId == fallbackRequestId }
            } else {
                requests.firstOrNull {
                    (!fallbackRequestId.isNullOrBlank() && it.requestId == fallbackRequestId) ||
                        (!primaryDeviceId.isNullOrBlank() && it.deviceId == primaryDeviceId)
                }
            }
            val reqSafety = E2eeRedaction.formatSafetyNumber(matching?.safetyNumber)
                ?: if (isPrimary && !fallbackRequestId.isNullOrBlank()) fallbackSafety else null
            val hasEffectiveRequest = matching != null || (isPrimary && !fallbackRequestId.isNullOrBlank())
            val shouldInclude = matching != null || isPrimary || ordered.size > 1
            if (shouldInclude) {
                // Only pre-select the primary workspace when it has a matched request and safety number;
                // never pre-select additional unreviewed workspaces.
                candidates += E2eeApprovalWorkspaceCandidate(
                    workspaceId = wsId,
                    workspaceName = wsName,
                    pendingRequest = matching,
                    fallbackRequestId = if (isPrimary) fallbackRequestId else null,
                    safetyNumber = reqSafety,
                    selected = isPrimary && hasEffectiveRequest && !reqSafety.isNullOrBlank(),
                )
            }
        }
        return candidates
    }
}
