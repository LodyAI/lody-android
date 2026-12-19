package app.lody.android.e2ee.machines

import androidx.core.net.toUri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.lody.android.e2ee.E2eeCommandFailure
import app.lody.android.e2ee.E2eeDeviceInfo
import app.lody.android.e2ee.E2eeDevicesState
import app.lody.android.e2ee.E2eeMachineOffer
import app.lody.android.e2ee.E2eeMachineOfferState
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.settings.E2eeExtendedGateway
import app.lody.android.e2ee.settings.E2eeMachineSharingPolicy
import app.lody.android.e2ee.settings.E2eeMachineSharingPolicyUpdate
import app.lody.android.e2ee.settings.MachineSharingAccessMode
import app.lody.android.e2ee.settings.MachineSharingRule
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** Parses raw CLI machine offer codes, QR JSON payloads, and `lody://machine-offer` links. */
internal object E2eeMachineOfferInputParser {
    fun parseCode(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{")) {
            val json = runCatching { JSONObject(trimmed) }.getOrNull()
            val candidate = json?.optString("code")?.takeIf { it.isNotBlank() }
                ?: json?.optString("offerCode")?.takeIf { it.isNotBlank() }
                ?: json?.optString("offer")?.takeIf { it.isNotBlank() }
            if (candidate != null) return candidate.trim()
        }
        if (trimmed.contains("://")) {
            val uri = runCatching { trimmed.toUri() }.getOrNull()
            val param = uri?.getQueryParameter("code")
                ?: uri?.getQueryParameter("offer")
                ?: uri?.lastPathSegment?.takeIf { it.isNotBlank() && it != "machine-offer" }
            if (!param.isNullOrBlank()) return param.trim()
        }
        return trimmed.takeIf { it.length >= 4 }
    }
}

internal enum class E2eeMachinesNotice {
    OFFER_APPROVED,
    OFFER_REJECTED,
    POLICY_SAVED,
}

/**
 * Coordinates CLI Machine Offer pairing (code/QR -> inspect fingerprint -> approve/reject),
 * paired machine inventory, and Machine Sharing v4 policy editing with dirty tracking & rollback.
 */
internal class E2eeMachinesStateHolder(
    private val store: E2eeSessionStore,
    private val workspaceId: String,
    private val extendedGatewayProvider: () -> E2eeExtendedGateway?,
) {
    var policy by mutableStateOf<E2eeMachineSharingPolicy?>(null)
        private set
    var draftDefaultAccess by mutableStateOf(MachineSharingAccessMode.PRIVATE)
        private set
    var draftAutoShareNewMachines by mutableStateOf(false)
        private set
    var draftAllowMemberCreation by mutableStateOf(true)
        private set
    var draftMachineRules by mutableStateOf<List<MachineSharingRule>>(emptyList())
        private set

    var pendingAuthorizeOffer by mutableStateOf<E2eeMachineOffer?>(null)
        private set
    var loadingPolicy by mutableStateOf(false)
        private set
    var actionBusy by mutableStateOf(false)
        private set
    var errorCode by mutableStateOf<String?>(null)
        private set
    var statusNotice by mutableStateOf<E2eeMachinesNotice?>(null)
        private set

    val machineOfferState get() = store.machineOfferState
    val devicesState get() = store.devicesState

    val pairedMachines: List<E2eeDeviceInfo>
        get() = (store.devicesState.value as? E2eeDevicesState.Ready)
            ?.devices
            ?.filter { it.isMachine }
            .orEmpty()

    val hasUnsavedPolicyChanges: Boolean
        get() {
            val current = policy ?: return false
            return current.defaultAccess != draftDefaultAccess ||
                current.autoShareNewMachines != draftAutoShareNewMachines ||
                current.allowMemberMachineCreation != draftAllowMemberCreation ||
                current.machineRules != draftMachineRules
        }

    suspend fun refreshAll() {
        errorCode = null
        store.refreshMachineOffers(workspaceId)
        store.refreshDevices(workspaceId)
        refreshPolicy()
    }

    suspend fun refreshPolicy() {
        val ext = extendedGatewayProvider() ?: return
        loadingPolicy = true
        try {
            val loaded = ext.getMachineSharingPolicy(workspaceId)
            applyLoadedPolicy(loaded)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ex: E2eeCommandFailure) {
            errorCode = ex.code
        } catch (_: Throwable) {
            errorCode = "e2ee_command_failed"
        } finally {
            loadingPolicy = false
        }
    }

    fun dismissNotice() {
        statusNotice = null
    }

    fun requestAuthorizeOffer(offer: E2eeMachineOffer) {
        pendingAuthorizeOffer = offer
    }

    fun dismissAuthorizeSheet() {
        pendingAuthorizeOffer = null
    }

    suspend fun submitOfferCode(rawInput: String) {
        val parsed = E2eeMachineOfferInputParser.parseCode(rawInput)
        if (parsed == null) {
            errorCode = "invalid_offer_code"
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
            val offer = ext.submitMachineOfferCode(workspaceId, parsed)
            pendingAuthorizeOffer = offer
            store.refreshMachineOffers(workspaceId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ex: E2eeCommandFailure) {
            errorCode = ex.code
        } catch (_: Throwable) {
            errorCode = "invalid_offer_code"
        } finally {
            actionBusy = false
        }
    }

    suspend fun decideOffer(offer: E2eeMachineOffer, approve: Boolean) {
        if (approve && offer.fingerprint.isNullOrBlank()) {
            errorCode = "e2ee_machine_fingerprint_missing"
            return
        }
        actionBusy = true
        errorCode = null
        try {
            store.decideMachineOffer(workspaceId, offer.machineId, approve)
            when (val resultState = store.machineOfferState.value) {
                is E2eeMachineOfferState.Failed -> {
                    // Keep the authorize sheet open so the user sees the error and can retry.
                    errorCode = resultState.code
                }
                is E2eeMachineOfferState.Ready -> {
                    if (pendingAuthorizeOffer?.machineId == offer.machineId) {
                        pendingAuthorizeOffer = null
                    }
                    statusNotice = if (approve) E2eeMachinesNotice.OFFER_APPROVED else E2eeMachinesNotice.OFFER_REJECTED
                    store.refreshDevices(workspaceId)
                    refreshPolicy()
                }
                else -> {
                    errorCode = "e2ee_command_failed"
                }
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

    fun updateDefaultAccess(mode: MachineSharingAccessMode) {
        draftDefaultAccess = mode
    }

    fun updateAutoShareNewMachines(enabled: Boolean) {
        draftAutoShareNewMachines = enabled
    }

    fun updateAllowMemberCreation(enabled: Boolean) {
        draftAllowMemberCreation = enabled
    }

    fun updateMachineRule(machineId: String, sharedWithWorkspace: Boolean, allowAgentExecution: Boolean) {
        val existing = draftMachineRules.firstOrNull { it.machineId == machineId }
        draftMachineRules = if (existing != null) {
            draftMachineRules.map { rule ->
                if (rule.machineId == machineId) {
                    rule.copy(sharedWithWorkspace = sharedWithWorkspace, allowAgentExecution = allowAgentExecution)
                } else {
                    rule
                }
            }
        } else {
            val name = pairedMachines.firstOrNull { it.deviceId == machineId }?.name ?: machineId
            draftMachineRules + MachineSharingRule(
                machineId = machineId,
                machineName = name,
                sharedWithWorkspace = sharedWithWorkspace,
                allowAgentExecution = allowAgentExecution,
            )
        }
    }

    suspend fun saveSharingPolicy() {
        val ext = extendedGatewayProvider()
        if (ext == null) {
            errorCode = "e2ee_runtime_unavailable"
            return
        }
        actionBusy = true
        errorCode = null
        val previous = policy
        try {
            val update = E2eeMachineSharingPolicyUpdate(
                version = E2eeMachineSharingPolicy.POLICY_VERSION_V4,
                defaultAccess = draftDefaultAccess,
                autoShareNewMachines = draftAutoShareNewMachines,
                allowMemberMachineCreation = draftAllowMemberCreation,
                machineRules = draftMachineRules,
            )
            val saved = ext.updateMachineSharingPolicy(workspaceId, update)
            applyLoadedPolicy(saved)
            statusNotice = E2eeMachinesNotice.POLICY_SAVED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ex: E2eeCommandFailure) {
            previous?.let(::applyLoadedPolicy)
            errorCode = ex.code
        } catch (_: Throwable) {
            previous?.let(::applyLoadedPolicy)
            errorCode = "e2ee_command_failed"
        } finally {
            actionBusy = false
        }
    }

    private fun applyLoadedPolicy(loaded: E2eeMachineSharingPolicy) {
        val mergedRules = mergeMachineRules(loaded.machineRules, pairedMachines)
        val normalized = loaded.copy(
            version = E2eeMachineSharingPolicy.POLICY_VERSION_V4,
            machineRules = mergedRules,
        )
        policy = normalized
        draftDefaultAccess = normalized.defaultAccess
        draftAutoShareNewMachines = normalized.autoShareNewMachines
        draftAllowMemberCreation = normalized.allowMemberMachineCreation
        draftMachineRules = normalized.machineRules
    }

    private fun mergeMachineRules(
        existingRules: List<MachineSharingRule>,
        machines: List<E2eeDeviceInfo>,
    ): List<MachineSharingRule> {
        val byId = existingRules.associateBy { it.machineId }.toMutableMap()
        for (m in machines) {
            if (!m.revoked && m.deviceId !in byId) {
                byId[m.deviceId] = MachineSharingRule(
                    machineId = m.deviceId,
                    machineName = m.name,
                    sharedWithWorkspace = false,
                    allowAgentExecution = true,
                )
            }
        }
        return byId.values.toList()
    }
}
