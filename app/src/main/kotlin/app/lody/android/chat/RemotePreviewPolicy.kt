package app.lody.android.chat

import app.lody.android.runtime.DevicePlatform

internal enum class RemotePreviewTarget { BROWSER, IOS_SIMULATOR, ANDROID_EMULATOR }

internal sealed interface RemotePreviewDecision {
    data object OpenBrowser : RemotePreviewDecision
    data object BrowserEmpty : RemotePreviewDecision
    data class OpenDevice(val platform: DevicePlatform) : RemotePreviewDecision
    data object RequiresMacOS : RemotePreviewDecision
    data class UpgradeRequired(val target: RemotePreviewTarget) : RemotePreviewDecision
    data object OwnerOnly : RemotePreviewDecision
    data object MachineOffline : RemotePreviewDecision
}

/** Pure eligibility and routing rules for the conversation More menu's Remote preview submenu. */
internal object RemotePreviewPolicy {
    fun isIosSimulatorDimmed(machineSimulator: String?) = machineSimulator == null
    fun isBrowserServerStoppedError(errorCode: String?) = errorCode == "port_not_listening" || errorCode == "local_server_unreachable"
    fun appendDraftPrompt(existing: String, addition: String) =
        addition.trim().takeIf { it.isNotEmpty() }?.let { if (existing.isBlank()) it else "${existing.trimEnd()}\n\n$it" } ?: existing

    fun evaluate(
        target: RemotePreviewTarget,
        sessionUserId: String?,
        currentUserId: String?,
        machineSimulator: String?,
        machineEmulator: Boolean,
        machineCapabilities: Map<String, Int>,
        machineOnline: Boolean?,
        hasBrowserCandidate: Boolean,
        hasCachedBrowser: Boolean,
        iosRunning: Boolean,
        androidRunning: Boolean,
    ): RemotePreviewDecision = when {
        target == RemotePreviewTarget.IOS_SIMULATOR && isIosSimulatorDimmed(machineSimulator) -> RemotePreviewDecision.RequiresMacOS
        !sessionUserId.isNullOrEmpty() && !currentUserId.isNullOrEmpty() && sessionUserId != currentUserId -> RemotePreviewDecision.OwnerOnly
        target == RemotePreviewTarget.BROWSER -> when {
            !hasBrowserCandidate && machineCapabilities.isNotEmpty() && (machineCapabilities["previewControl"] ?: 0) < 1 -> RemotePreviewDecision.UpgradeRequired(target)
            !hasBrowserCandidate -> RemotePreviewDecision.BrowserEmpty
            !hasCachedBrowser && machineOnline == false -> RemotePreviewDecision.MachineOffline
            else -> RemotePreviewDecision.OpenBrowser
        }
        target == RemotePreviewTarget.IOS_SIMULATOR -> evaluateDevice(DevicePlatform.IOS, target, machineSimulator == "upgrade-required", machineOnline, iosRunning)
        else -> evaluateDevice(DevicePlatform.ANDROID, target, !machineEmulator, machineOnline, androidRunning)
    }

    private fun evaluateDevice(platform: DevicePlatform, target: RemotePreviewTarget, upgrade: Boolean, online: Boolean?, running: Boolean) = when {
        upgrade -> RemotePreviewDecision.UpgradeRequired(target)
        online == false && !running -> RemotePreviewDecision.MachineOffline
        else -> RemotePreviewDecision.OpenDevice(platform)
    }
}
