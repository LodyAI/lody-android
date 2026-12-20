package app.lody.android.e2ee.settings

import app.lody.android.e2ee.E2eeApprovalState
import app.lody.android.e2ee.E2eeDeviceInfo
import app.lody.android.e2ee.E2eeDevicesState
import app.lody.android.e2ee.E2eeMemberSecurityInfo
import app.lody.android.e2ee.E2eeMembersSecurityState
import app.lody.android.e2ee.E2eePendingJoinRequest
import app.lody.android.runtime.rust.UniFfiMobileClientFactory

/**
 * What one Security list may show. Only [Loaded] may render rows or the "No devices / members /
 * approvals" copy: an empty list is a security claim (no lost device, no stranger), so a list
 * that never loaded must say it is loading or failed, never that it is empty.
 */
internal sealed interface SecuritySectionContent<out T> {
    data object Loading : SecuritySectionContent<Nothing>
    data class Loaded<T>(val rows: List<T>) : SecuritySectionContent<T>
    data class Failed(val code: String) : SecuritySectionContent<Nothing>
}

internal object SecurityDataContent {
    private const val RUNTIME_UNAVAILABLE = "e2ee_runtime_unavailable"

    fun isRuntimeUnavailable(code: String?): Boolean =
        code == RUNTIME_UNAVAILABLE || code == UniFfiMobileClientFactory.RUST_NATIVE_UNAVAILABLE_CODE

    /** The E2EE runtime is absent (default Android build): no list can load at all. */
    fun isRuntimeUnavailable(
        devices: E2eeDevicesState,
        members: E2eeMembersSecurityState,
        approvals: E2eeApprovalState,
    ): Boolean = listOf(
        (devices as? E2eeDevicesState.Failed)?.code,
        (members as? E2eeMembersSecurityState.Failed)?.code,
        (approvals as? E2eeApprovalState.Failed)?.code,
    ).any(::isRuntimeUnavailable)

    /** [lastLoaded] keeps rows visible while a revoke is in flight. */
    fun devices(state: E2eeDevicesState, lastLoaded: List<E2eeDeviceInfo>?): SecuritySectionContent<E2eeDeviceInfo> = when (state) {
        is E2eeDevicesState.Ready -> SecuritySectionContent.Loaded(state.devices)
        is E2eeDevicesState.Failed -> SecuritySectionContent.Failed(state.code)
        is E2eeDevicesState.Revoking -> lastLoaded?.let { SecuritySectionContent.Loaded(it) } ?: SecuritySectionContent.Loading
        E2eeDevicesState.Idle, E2eeDevicesState.Loading -> SecuritySectionContent.Loading
    }

    /** [lastLoaded] keeps rows visible while a removal is in flight. */
    fun members(state: E2eeMembersSecurityState, lastLoaded: List<E2eeMemberSecurityInfo>?): SecuritySectionContent<E2eeMemberSecurityInfo> = when (state) {
        is E2eeMembersSecurityState.Ready -> SecuritySectionContent.Loaded(state.members)
        is E2eeMembersSecurityState.Failed -> SecuritySectionContent.Failed(state.code)
        is E2eeMembersSecurityState.Removing -> lastLoaded?.let { SecuritySectionContent.Loaded(it) } ?: SecuritySectionContent.Loading
        E2eeMembersSecurityState.Idle, E2eeMembersSecurityState.Loading -> SecuritySectionContent.Loading
    }

    /**
     * A failed decision keeps the rows it was made on (so it can be retried); a failed load has
     * none and stays an error.
     */
    fun approvals(state: E2eeApprovalState): SecuritySectionContent<E2eePendingJoinRequest> = when (state) {
        is E2eeApprovalState.Ready -> SecuritySectionContent.Loaded(state.requests)
        is E2eeApprovalState.Submitting -> SecuritySectionContent.Loaded(state.requests)
        is E2eeApprovalState.Failed ->
            if (state.requests.isNotEmpty()) SecuritySectionContent.Loaded(state.requests) else SecuritySectionContent.Failed(state.code)
        E2eeApprovalState.Idle, E2eeApprovalState.Loading -> SecuritySectionContent.Loading
    }
}
