package app.lody.android.cloud

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import app.lody.android.R
import app.lody.android.auth.AccountController
import app.lody.android.auth.AuthFailure
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.catalog.CatalogState
import app.lody.android.runtime.CreationAgent
import app.lody.android.runtime.CreationCapability
import app.lody.android.runtime.CreationOptions
import app.lody.android.runtime.RuntimeEvent
import app.lody.android.runtime.RuntimeOwner
import app.lody.android.runtime.RuntimeScope
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class CloudMachineShape(val wire: String) {
    M_4("m-4"),
    M_8("m-8"),
    B_16("b-16"),
    ;

    val vcpu: Int
        get() = when (this) {
            M_4 -> 4
            M_8 -> 8
            B_16 -> 16
        }

    val memoryGb: Int
        get() = when (this) {
            M_4 -> 8
            M_8 -> 16
            B_16 -> 32
        }

    companion object {
        fun parse(raw: String?): CloudMachineShape? =
            entries.firstOrNull { it.wire == raw?.trim() }
    }
}

enum class CloudMachineLifecycleState(val wire: String) {
    PROVISIONING("provisioning"),
    READY("ready"),
    UPDATING_SPEC("updating_spec"),
    ERROR("error"),
    REMOVING("removing"),
    REMOVED("removed"),
    ;

    companion object {
        fun parse(raw: String?): CloudMachineLifecycleState? =
            entries.firstOrNull { it.wire == raw?.trim() }
    }
}

enum class CloudMachinePowerState(val wire: String) {
    ASLEEP("asleep"),
    WAKING("waking"),
    AWAKE("awake"),
    STOPPING("stopping"),
    UNKNOWN("unknown"),
    ;

    companion object {
        fun parse(raw: String?): CloudMachinePowerState? = when (raw?.trim()) {
            "asleep", "sleeping" -> ASLEEP
            "waking" -> WAKING
            "awake", "running" -> AWAKE
            "stopping" -> STOPPING
            "unknown" -> UNKNOWN
            else -> null
        }
    }
}

enum class CloudMachineProvisionStage(val wire: String) {
    CREATING_VOLUME("creating_volume"),
    CREATING_MACHINE("creating_machine"),
    BOOTING_DAEMON("booting_daemon"),
    WAITING_FOR_ONLINE("waiting_for_online"),
    ;

    companion object {
        fun parse(raw: String?): CloudMachineProvisionStage? =
            entries.firstOrNull { it.wire == raw?.trim() }
    }
}

enum class CloudMachineDisplayState(val wire: String) {
    PROVISIONING("provisioning"),
    AWAKE("awake"),
    ASLEEP("asleep"),
    WAKING("waking"),
    UPDATING_SPEC("updating_spec"),
    STOPPING("stopping"),
    ERROR("error"),
    ;

    val isTransitional: Boolean
        get() = this == PROVISIONING || this == WAKING || this == UPDATING_SPEC || this == STOPPING
}

data class CloudMachineSummary(
    val id: String,
    val workspaceId: String,
    val lodyMachineId: String,
    val displayName: String,
    val shape: CloudMachineShape,
    val appliedShape: CloudMachineShape?,
    val lifecycleState: CloudMachineLifecycleState,
    val powerState: CloudMachinePowerState,
    val provisionStage: CloudMachineProvisionStage?,
    val provisionStartedAt: Double?,
    val region: String,
    val lastWokenAt: Double?,
    val lastError: String?,
    val createdAt: Double,
    val updatedAt: Double,
) {
    val isReadyLifecycle: Boolean
        get() = lifecycleState == CloudMachineLifecycleState.READY || lifecycleState == CloudMachineLifecycleState.UPDATING_SPEC

    val isReadyForNewChat: Boolean
        get() = isReadyLifecycle

    companion object {
        fun parse(json: JSONObject): CloudMachineSummary? {
            val lodyMachineId = json.nonEmptyString("lodyMachineId") ?: return null
            val workspaceId = json.nonEmptyString("workspaceId") ?: return null
            val lifecycleState = CloudMachineLifecycleState.parse(json.nonEmptyString("lifecycleState")) ?: return null
            val powerState = CloudMachinePowerState.parse(json.nonEmptyString("powerState")) ?: return null
            val shape = CloudMachineShape.parse(json.nonEmptyString("shape")) ?: return null
            val id = json.nonEmptyString("id") ?: json.nonEmptyString("_id") ?: lodyMachineId
            val displayName = json.nonEmptyString("displayName") ?: lodyMachineId
            val appliedShape = CloudMachineShape.parse(json.nonEmptyString("appliedShape"))
            val provisionStage = CloudMachineProvisionStage.parse(json.nonEmptyString("provisionStage"))
            val provisionStartedAt = json.finiteDouble("provisionStartedAt")
            val region = json.nonEmptyString("region").orEmpty()
            val lastWokenAt = json.finiteDouble("lastWokenAt")
            val lastError = json.nonEmptyString("lastError")
            val createdAt = json.finiteDouble("createdAt") ?: 0.0
            val updatedAt = json.finiteDouble("updatedAt") ?: 0.0
            return CloudMachineSummary(
                id = id,
                workspaceId = workspaceId,
                lodyMachineId = lodyMachineId,
                displayName = displayName,
                shape = shape,
                appliedShape = appliedShape,
                lifecycleState = lifecycleState,
                powerState = powerState,
                provisionStage = provisionStage,
                provisionStartedAt = provisionStartedAt,
                region = region,
                lastWokenAt = lastWokenAt,
                lastError = lastError,
                createdAt = createdAt,
                updatedAt = updatedAt,
            )
        }

        fun parseList(raw: Any?): List<CloudMachineSummary> {
            val array = raw as? JSONArray ?: return emptyList()
            val out = ArrayList<CloudMachineSummary>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                parse(obj)?.let(out::add)
            }
            return out
        }

        private fun JSONObject.nonEmptyString(key: String): String? {
            val value = opt(key)
            if (value == null || value === JSONObject.NULL) return null
            val text = (value as? String)?.trim() ?: return null
            return text.takeIf { it.isNotEmpty() }
        }

        private fun JSONObject.finiteDouble(key: String): Double? {
            val value = opt(key) as? Number ?: return null
            val num = value.toDouble()
            return num.takeIf { it.isFinite() }
        }
    }
}

data class CloudMachineDisplayInfo(
    val machineId: String,
    val displayName: String,
    val shape: CloudMachineShape,
    val region: String,
    val lifecycleState: CloudMachineLifecycleState,
    val powerState: CloudMachinePowerState,
    val displayState: CloudMachineDisplayState,
    val provisionStage: CloudMachineProvisionStage?,
    val lastError: String?,
) {
    val isReadyLifecycle: Boolean
        get() = lifecycleState == CloudMachineLifecycleState.READY || lifecycleState == CloudMachineLifecycleState.UPDATING_SPEC

    val isReadyForNewChat: Boolean
        get() = isReadyLifecycle

    val isWakeable: Boolean
        get() = isReadyLifecycle && (displayState == CloudMachineDisplayState.ASLEEP || displayState == CloudMachineDisplayState.STOPPING)

    val isTransitional: Boolean
        get() = displayState.isTransitional

    fun sanitizedLastError(fallback: String): String? =
        CloudMachineFormatting.lastError(lastError, fallback)
}

object CloudMachineFormatting {
    private const val MAX_SAFE_LAST_ERROR_LENGTH = 240
    private val UNSAFE_ERROR_PATTERNS = listOf(
        Regex("""^\s*\{.*"[^"]+"\s*:"""),
        Regex("""\n\s+at\s+"""),
        Regex("""\b(?:Uncaught Error:|Server Error\b|Request ID:)"""),
        Regex("""\b(?:internal provider|tonbo|sandbox[^\n]*\b5\d\d|http\s+5\d\d|status\s+5\d\d|econnrefused|etimedout)\b""", RegexOption.IGNORE_CASE),
    )

    fun resolveDisplayState(
        lifecycleState: CloudMachineLifecycleState,
        powerState: CloudMachinePowerState,
        isRealOnline: Boolean,
        isLocallyWaking: Boolean,
    ): CloudMachineDisplayState = when {
        lifecycleState == CloudMachineLifecycleState.ERROR -> CloudMachineDisplayState.ERROR
        lifecycleState == CloudMachineLifecycleState.PROVISIONING -> CloudMachineDisplayState.PROVISIONING
        lifecycleState == CloudMachineLifecycleState.UPDATING_SPEC -> CloudMachineDisplayState.UPDATING_SPEC
        isLocallyWaking || powerState == CloudMachinePowerState.WAKING -> CloudMachineDisplayState.WAKING
        powerState == CloudMachinePowerState.STOPPING -> CloudMachineDisplayState.STOPPING
        powerState == CloudMachinePowerState.ASLEEP -> CloudMachineDisplayState.ASLEEP
        isRealOnline -> CloudMachineDisplayState.AWAKE
        else -> CloudMachineDisplayState.ASLEEP
    }

    fun buildDisplayInfo(
        machines: List<CloudMachineSummary>,
        realOnlineMachineIds: Set<String>,
        locallyWakingMachineIds: Set<String>,
    ): Map<String, CloudMachineDisplayInfo> = buildMap {
        for (machine in machines) {
            val state = resolveDisplayState(
                lifecycleState = machine.lifecycleState,
                powerState = machine.powerState,
                isRealOnline = machine.lodyMachineId in realOnlineMachineIds,
                isLocallyWaking = machine.lodyMachineId in locallyWakingMachineIds,
            )
            put(
                machine.lodyMachineId,
                CloudMachineDisplayInfo(
                    machineId = machine.lodyMachineId,
                    displayName = machine.displayName,
                    shape = machine.shape,
                    region = machine.region,
                    lifecycleState = machine.lifecycleState,
                    powerState = machine.powerState,
                    displayState = state,
                    provisionStage = machine.provisionStage,
                    lastError = machine.lastError,
                ),
            )
        }
    }

    @StringRes
    fun shapeLabelRes(shape: CloudMachineShape): Int = when (shape) {
        CloudMachineShape.M_4 -> R.string.cloud_machines_shapes_m4
        CloudMachineShape.M_8 -> R.string.cloud_machines_shapes_m8
        CloudMachineShape.B_16 -> R.string.cloud_machines_shapes_b16
    }

    @StringRes
    fun shapeCompactLabelRes(shape: CloudMachineShape): Int = when (shape) {
        CloudMachineShape.M_4 -> R.string.cloud_machines_shapes_compact_m4
        CloudMachineShape.M_8 -> R.string.cloud_machines_shapes_compact_m8
        CloudMachineShape.B_16 -> R.string.cloud_machines_shapes_compact_b16
    }

    @StringRes
    fun provisionStageLabelRes(stage: CloudMachineProvisionStage?): Int = when (stage) {
        CloudMachineProvisionStage.CREATING_VOLUME -> R.string.cloud_machines_provision_stage_creating_volume
        CloudMachineProvisionStage.CREATING_MACHINE -> R.string.cloud_machines_provision_stage_creating_machine
        CloudMachineProvisionStage.BOOTING_DAEMON -> R.string.cloud_machines_provision_stage_booting_daemon
        CloudMachineProvisionStage.WAITING_FOR_ONLINE -> R.string.cloud_machines_provision_stage_waiting_for_online
        null -> R.string.cloud_machines_provision_stage_preparing
    }

    @StringRes
    fun displayStateLabelRes(state: CloudMachineDisplayState): Int = when (state) {
        CloudMachineDisplayState.PROVISIONING -> R.string.cloud_machines_power_state_provisioning
        CloudMachineDisplayState.AWAKE -> R.string.cloud_machines_power_state_awake
        CloudMachineDisplayState.WAKING -> R.string.cloud_machines_power_state_waking
        CloudMachineDisplayState.UPDATING_SPEC -> R.string.cloud_machines_power_state_updating_spec
        CloudMachineDisplayState.STOPPING -> R.string.cloud_machines_power_state_stopping
        CloudMachineDisplayState.ASLEEP -> R.string.cloud_machines_power_state_asleep
        CloudMachineDisplayState.ERROR -> R.string.cloud_machines_power_state_error
    }

    @StringRes
    fun displayStateShortLabelRes(state: CloudMachineDisplayState): Int = when (state) {
        CloudMachineDisplayState.PROVISIONING -> R.string.cloud_machines_power_state_provisioning
        CloudMachineDisplayState.AWAKE -> R.string.cloud_machines_power_state_short_awake
        CloudMachineDisplayState.ASLEEP -> R.string.cloud_machines_power_state_short_asleep
        CloudMachineDisplayState.WAKING -> R.string.cloud_machines_power_state_waking
        CloudMachineDisplayState.UPDATING_SPEC -> R.string.cloud_machines_power_state_short_updating_spec
        CloudMachineDisplayState.STOPPING -> R.string.cloud_machines_power_state_stopping
        CloudMachineDisplayState.ERROR -> R.string.cloud_machines_power_state_error
    }

    fun regionDisplayLabel(region: String): String? =
        region.trim().takeIf { it.isNotEmpty() }?.uppercase()

    fun isUnsafeRawError(value: String): Boolean {
        if (value.length > MAX_SAFE_LAST_ERROR_LENGTH) return true
        if (value.startsWith("[CONVEX ")) return true
        if ((value.startsWith("{") && value.endsWith("}")) || (value.startsWith("[") && value.endsWith("]"))) {
            return true
        }
        return UNSAFE_ERROR_PATTERNS.any { it.containsMatchIn(value) }
    }

    fun lastError(raw: String?, fallback: String): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (isUnsafeRawError(trimmed)) fallback else trimmed
    }

    @StringRes
    fun mappedErrorRes(code: String?): Int? = when (code?.trim()) {
        "unauthenticated", "unauthorized" -> R.string.cloud_machines_errors_session_refreshing
        "quota_exceeded" -> R.string.cloud_machines_errors_quota_exceeded
        "machine_busy" -> R.string.cloud_machines_errors_machine_busy
        "tonbo_machine_cleanup_pending" -> R.string.cloud_machines_errors_cleanup_pending
        "shape_not_allowed" -> R.string.cloud_machines_errors_shape_not_allowed
        "grant_not_active" -> R.string.cloud_machines_errors_grant_not_active
        "not_authorized", "forbidden" -> R.string.cloud_machines_errors_not_authorized
        "tonbo_not_configured" -> R.string.cloud_machines_errors_service_unavailable
        "daemon_boot_failed" -> R.string.cloud_machines_errors_daemon_boot_failed
        "e2ee_workspace_unsupported", "workspace_e2ee_unsupported", "workspace_mode_unconfirmed" ->
            R.string.cloud_machines_errors_e2ee_workspace_unsupported
        else -> null
    }

    fun mapOperationError(error: Throwable, resources: Resources, fallback: String): String {
        val code = when (error) {
            is ConvexFailure -> error.code
            is AuthFailure -> error.code
            is app.lody.android.runtime.RuntimeException -> error.fault.code
            else -> error.message?.trim()
        }
        mappedErrorRes(code)?.let { return resources.getString(it) }
        if (error is ConvexFailure || error is AuthFailure) {
            return fallback
        }
        val msg = error.message?.trim().orEmpty()
        if (msg.isEmpty() || isUnsafeRawError(msg)) return fallback
        return msg
    }
}

private fun CreationAgent.dedupeKey(): String = "$machineId|$id"

private fun CreationCapability.dedupeKey(): String =
    "$machineId|${agentConfigId.orEmpty()}|$cliType|$agentType"

/**
 * Merges ready cloud machine agents and capabilities from an `includeOffline = true` query into
 * the live [base] options without falsifying [CreationOptions.onlineMachineIds] (which strictly
 * holds real online machines).
 */
fun mergeReadyCloudCreationOptions(
    base: CreationOptions,
    offline: CreationOptions,
    readyCloudMachineIds: Set<String>,
    realOnlineMachineIds: Set<String>? = null,
): CreationOptions {
    val realOnline: Set<String>? = when {
        realOnlineMachineIds != null -> realOnlineMachineIds
        base.onlineMachineIds != null -> base.onlineMachineIds
        base.availability == "unknown" -> null
        else -> base.agents.mapTo(linkedSetOf()) { it.machineId }
    }

    if (readyCloudMachineIds.isEmpty()) {
        return if (base.onlineMachineIds != null || base.availability == "unknown") base else base.copy(onlineMachineIds = realOnline)
    }

    val agents = ArrayList<CreationAgent>(base.agents.size + offline.agents.size)
    val seenAgentKeys = HashSet<String>(base.agents.size + offline.agents.size)
    for (agent in base.agents) {
        if (seenAgentKeys.add(agent.dedupeKey())) {
            agents.add(agent)
        }
    }
    var addedCloudAgent = false
    for (agent in offline.agents) {
        if (agent.machineId in readyCloudMachineIds && seenAgentKeys.add(agent.dedupeKey())) {
            agents.add(agent)
            addedCloudAgent = true
        }
    }

    val capabilities = ArrayList<CreationCapability>(base.capabilities.size + offline.capabilities.size)
    val seenCapKeys = HashSet<String>(base.capabilities.size + offline.capabilities.size)
    for (cap in base.capabilities) {
        if (seenCapKeys.add(cap.dedupeKey())) {
            capabilities.add(cap)
        }
    }
    for (cap in offline.capabilities) {
        if (cap.machineId in readyCloudMachineIds && seenCapKeys.add(cap.dedupeKey())) {
            capabilities.add(cap)
        }
    }

    val nextAvailability = if (addedCloudAgent && base.availability == "offline") "online" else base.availability

    return CreationOptions(
        agents = agents,
        capabilities = capabilities,
        availability = nextAvailability,
        onlineMachineIds = realOnline,
    )
}

enum class CloudMachineWakeReason {
    SEND,
    MANUAL,
}

enum class CloudMachineWakeStatus(val wire: String) {
    SKIPPED("skipped"),
    AWAKE("awake"),
    WAKING("waking"),
    DEFERRED_SEND("deferred_send"),
    FAILED("failed"),
}

data class CloudMachineWakeOutcome(
    val status: CloudMachineWakeStatus,
    val error: Throwable? = null,
) {
    companion object {
        val Skipped = CloudMachineWakeOutcome(CloudMachineWakeStatus.SKIPPED)
        val Awake = CloudMachineWakeOutcome(CloudMachineWakeStatus.AWAKE)
        val Waking = CloudMachineWakeOutcome(CloudMachineWakeStatus.WAKING)
        val DeferredSend = CloudMachineWakeOutcome(CloudMachineWakeStatus.DEFERRED_SEND)
    }
}

/**
 * Deterministic coordinator for waking ready cloud machines with single-flight dedupe,
 * a 5s send cooldown (bypassed by manual wakes and reset on sleep/failure), a 90s local
 * timeout, and deferred-send queueing while `updating_spec`.
 */
class CloudMachineWakeCoordinator(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val scheduleTimeout: (Long, () -> Unit) -> (() -> Unit) = { delayMs, action ->
        val job = scope.launch {
            delay(delayMs.coerceAtLeast(0L))
            action()
        }
        val cancel: () -> Unit = { job.cancel() }
        cancel
    },
    private val triggerWake: suspend (workspaceId: String, machineId: String) -> String?,
) {
    data class ScopeKey(val workspaceId: String, val machineId: String)

    var onChange: (() -> Unit)? = null

    private val lock = Any()
    private val wakingDeadlines = HashMap<ScopeKey, Long>()
    private val timeoutCancels = HashMap<ScopeKey, () -> Unit>()
    private val cooldownUntil = HashMap<ScopeKey, Long>()
    private val inFlight = HashMap<ScopeKey, Deferred<CloudMachineWakeOutcome>>()
    private val deferredSendKeys = HashSet<ScopeKey>()
    private val lastPowerStates = HashMap<ScopeKey, CloudMachinePowerState>()
    private val lastLifecycleStates = HashMap<ScopeKey, CloudMachineLifecycleState>()
    private val wakeBaselines = HashMap<ScopeKey, Double>()

    fun wakingMachineIds(workspaceId: String): Set<String> {
        val expiredChanged = purgeExpiredTimeouts(notify = false)
        val ids = synchronized(lock) {
            wakingDeadlines.keys.filter { it.workspaceId == workspaceId }.mapTo(linkedSetOf()) { it.machineId }
        }
        if (expiredChanged) onChange?.invoke()
        return ids
    }

    fun isWaking(workspaceId: String, machineId: String): Boolean {
        val expiredChanged = purgeExpiredTimeouts(notify = false)
        val present = synchronized(lock) {
            ScopeKey(workspaceId, machineId) in wakingDeadlines
        }
        if (expiredChanged) onChange?.invoke()
        return present
    }

    fun clearWorkspace(workspaceId: String) {
        val cancels = mutableListOf<() -> Unit>()
        val jobs = mutableListOf<Deferred<CloudMachineWakeOutcome>>()
        var changed = false
        synchronized(lock) {
            val wakeKeys = wakingDeadlines.keys.filter { it.workspaceId == workspaceId }
            for (key in wakeKeys) {
                wakingDeadlines.remove(key)
                timeoutCancels.remove(key)?.let(cancels::add)
                changed = true
            }
            cooldownUntil.keys.removeAll { it.workspaceId == workspaceId }
            val inFlightKeys = inFlight.keys.filter { it.workspaceId == workspaceId }
            for (key in inFlightKeys) {
                inFlight.remove(key)?.let(jobs::add)
            }
            deferredSendKeys.removeAll { it.workspaceId == workspaceId }
            lastPowerStates.keys.removeAll { it.workspaceId == workspaceId }
            lastLifecycleStates.keys.removeAll { it.workspaceId == workspaceId }
            wakeBaselines.keys.removeAll { it.workspaceId == workspaceId }
        }
        cancels.forEach { it() }
        jobs.forEach { it.cancel() }
        if (changed) onChange?.invoke()
    }

    fun resetAll() {
        val cancels: List<() -> Unit>
        val jobs: List<Deferred<CloudMachineWakeOutcome>>
        val hadWaking: Boolean
        synchronized(lock) {
            hadWaking = wakingDeadlines.isNotEmpty()
            cancels = timeoutCancels.values.toList()
            jobs = inFlight.values.toList()
            wakingDeadlines.clear()
            timeoutCancels.clear()
            cooldownUntil.clear()
            inFlight.clear()
            deferredSendKeys.clear()
            lastPowerStates.clear()
            lastLifecycleStates.clear()
            wakeBaselines.clear()
        }
        cancels.forEach { it() }
        jobs.forEach { it.cancel() }
        if (hadWaking) onChange?.invoke()
    }

    fun reconcile(
        workspaceId: String,
        machines: List<CloudMachineSummary>,
        realOnlineMachineIds: Set<String>,
    ): List<String> {
        var changed = purgeExpiredTimeouts(notify = false)
        val cancels = mutableListOf<() -> Unit>()
        val deferredToFlush = mutableListOf<String>()
        synchronized(lock) {
            val presentIds = machines.mapTo(hashSetOf()) { it.lodyMachineId }
            val staleKeys = wakingDeadlines.keys.filter { it.workspaceId == workspaceId && it.machineId !in presentIds }
            for (key in staleKeys) {
                wakingDeadlines.remove(key)
                timeoutCancels.remove(key)?.let(cancels::add)
                wakeBaselines.remove(key)
                deferredSendKeys.remove(key)
                changed = true
            }

            for (machine in machines) {
                val key = ScopeKey(workspaceId, machine.lodyMachineId)
                val prevPower = lastPowerStates[key]
                val prevLifecycle = lastLifecycleStates[key]
                lastPowerStates[key] = machine.powerState
                lastLifecycleStates[key] = machine.lifecycleState

                val isRealOnline = machine.lodyMachineId in realOnlineMachineIds
                if (isRealOnline &&
                    machine.powerState != CloudMachinePowerState.ASLEEP &&
                    machine.powerState != CloudMachinePowerState.STOPPING
                ) {
                    if (clearWakingLocked(key, cancels)) {
                        changed = true
                    }
                }

                if (!machine.isReadyLifecycle) {
                    if (clearWakingLocked(key, cancels)) {
                        changed = true
                    }
                    deferredSendKeys.remove(key)
                    continue
                }

                if (machine.powerState == CloudMachinePowerState.ASLEEP ||
                    machine.powerState == CloudMachinePowerState.STOPPING ||
                    machine.powerState == CloudMachinePowerState.UNKNOWN
                ) {
                    val transitionedDown = prevPower != null &&
                        prevPower != CloudMachinePowerState.ASLEEP &&
                        prevPower != CloudMachinePowerState.STOPPING
                    val baseline = wakeBaselines[key]
                    val updatedAfterWake = baseline != null && machine.updatedAt > baseline
                    val wakingToDown = prevPower == CloudMachinePowerState.WAKING &&
                        (machine.powerState == CloudMachinePowerState.ASLEEP || machine.powerState == CloudMachinePowerState.UNKNOWN)
                    if (transitionedDown || updatedAfterWake || wakingToDown) {
                        cooldownUntil.remove(key)
                        if (clearWakingLocked(key, cancels)) {
                            changed = true
                        }
                    }
                }

                if (machine.lifecycleState == CloudMachineLifecycleState.READY && deferredSendKeys.remove(key)) {
                    val stillNeedsWake = !isRealOnline ||
                        machine.powerState == CloudMachinePowerState.ASLEEP ||
                        machine.powerState == CloudMachinePowerState.STOPPING
                    if (stillNeedsWake || prevLifecycle == CloudMachineLifecycleState.UPDATING_SPEC) {
                        deferredToFlush.add(machine.lodyMachineId)
                    }
                }
            }
        }
        cancels.forEach { it() }
        if (changed) onChange?.invoke()
        return deferredToFlush
    }

    suspend fun ensureAwake(
        workspaceId: String,
        machine: CloudMachineSummary?,
        isRealOnline: Boolean,
        reason: CloudMachineWakeReason,
        force: Boolean = false,
    ): CloudMachineWakeOutcome {
        if (machine == null || workspaceId.isEmpty()) {
            return CloudMachineWakeOutcome.Skipped
        }
        val key = ScopeKey(workspaceId, machine.lodyMachineId)

        if (!machine.isReadyLifecycle) {
            val cancels = mutableListOf<() -> Unit>()
            val changed = synchronized(lock) {
                deferredSendKeys.remove(key)
                clearWakingLocked(key, cancels)
            }
            cancels.forEach { it() }
            if (changed) onChange?.invoke()
            return CloudMachineWakeOutcome.Skipped
        }

        if (machine.lifecycleState == CloudMachineLifecycleState.UPDATING_SPEC) {
            if (reason == CloudMachineWakeReason.SEND) {
                synchronized(lock) { deferredSendKeys.add(key) }
                return CloudMachineWakeOutcome.DeferredSend
            }
            return CloudMachineWakeOutcome.Skipped
        }

        if (isRealOnline &&
            machine.powerState != CloudMachinePowerState.ASLEEP &&
            machine.powerState != CloudMachinePowerState.STOPPING
        ) {
            val cancels = mutableListOf<() -> Unit>()
            val changed = synchronized(lock) {
                deferredSendKeys.remove(key)
                clearWakingLocked(key, cancels)
            }
            cancels.forEach { it() }
            if (changed) onChange?.invoke()
            return CloudMachineWakeOutcome.Awake
        }

        val existing = synchronized(lock) { inFlight[key] }
        if (existing != null) {
            val outcome = existing.await()
            if (outcome.error != null && (reason == CloudMachineWakeReason.MANUAL || force)) {
                throw outcome.error
            }
            return outcome.copy(error = if (reason == CloudMachineWakeReason.MANUAL || force) outcome.error else null)
        }

        val created: Deferred<CloudMachineWakeOutcome>?
        val oldCancelToDrop = mutableListOf<() -> Unit>()
        var notifyStart = false
        var quickOutcome: CloudMachineWakeOutcome? = null

        synchronized(lock) {
            val stillRunning = inFlight[key]
            if (stillRunning != null) {
                created = stillRunning
                return@synchronized
            }
            val now = nowMs()
            val until = cooldownUntil[key]
            if (!force && reason == CloudMachineWakeReason.SEND && until != null && now < until) {
                val wakingNow = key in wakingDeadlines
                created = null
                quickOutcome = if (wakingNow) CloudMachineWakeOutcome.Waking else CloudMachineWakeOutcome.Skipped
                return@synchronized
            }

            val deadline = now + timeoutMs
            timeoutCancels.remove(key)?.let(oldCancelToDrop::add)
            wakingDeadlines[key] = deadline
            wakeBaselines[key] = machine.updatedAt
            cooldownUntil[key] = now + cooldownMs
            timeoutCancels[key] = scheduleTimeout(timeoutMs) {
                val cancelList = mutableListOf<() -> Unit>()
                val cleared = synchronized(lock) {
                    if (wakingDeadlines[key] == deadline) {
                        clearWakingLocked(key, cancelList)
                    } else {
                        false
                    }
                }
                cancelList.forEach { it() }
                if (cleared) onChange?.invoke()
            }
            notifyStart = true

            lateinit var launched: Deferred<CloudMachineWakeOutcome>
            launched = scope.async(start = CoroutineStart.LAZY) {
                try {
                    val status = triggerWake(workspaceId, machine.lodyMachineId)
                    if (status == "awake" && isRealOnline) {
                        val cancels = mutableListOf<() -> Unit>()
                        val cleared = synchronized(lock) { clearWakingLocked(key, cancels) }
                        cancels.forEach { it() }
                        if (cleared) onChange?.invoke()
                        CloudMachineWakeOutcome.Awake
                    } else {
                        CloudMachineWakeOutcome.Waking
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (err: Throwable) {
                    val cancels = mutableListOf<() -> Unit>()
                    val cleared = synchronized(lock) {
                        cooldownUntil.remove(key)
                        clearWakingLocked(key, cancels)
                    }
                    cancels.forEach { it() }
                    if (cleared) onChange?.invoke()
                    CloudMachineWakeOutcome(CloudMachineWakeStatus.FAILED, err)
                } finally {
                    synchronized(lock) {
                        if (inFlight[key] === launched) {
                            inFlight.remove(key)
                        }
                    }
                }
            }
            inFlight[key] = launched
            created = launched
        }

        oldCancelToDrop.forEach { it() }
        if (notifyStart) onChange?.invoke()
        quickOutcome?.let { return it }

        val target = created!!
        target.start()
        val outcome = target.await()
        if (outcome.error != null && (reason == CloudMachineWakeReason.MANUAL || force)) {
            throw outcome.error
        }
        return if (reason == CloudMachineWakeReason.MANUAL || force) outcome else outcome.copy(error = null)
    }

    private fun clearWakingLocked(key: ScopeKey, cancels: MutableList<() -> Unit>): Boolean {
        val had = wakingDeadlines.remove(key) != null
        timeoutCancels.remove(key)?.let(cancels::add)
        wakeBaselines.remove(key)
        return had
    }

    private fun purgeExpiredTimeouts(notify: Boolean = true): Boolean {
        val now = nowMs()
        val cancels = mutableListOf<() -> Unit>()
        var removed = false
        synchronized(lock) {
            val expiredKeys = wakingDeadlines.entries.filter { now >= it.value }.map { it.key }
            for (key in expiredKeys) {
                wakingDeadlines.remove(key)
                timeoutCancels.remove(key)?.let(cancels::add)
                wakeBaselines.remove(key)
                removed = true
            }
        }
        cancels.forEach { it() }
        if (removed && notify) onChange?.invoke()
        return removed
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS: Long = 5_000L
        const val DEFAULT_TIMEOUT_MS: Long = 90_000L
    }
}

/**
 * Live workspace-scoped repository for Cloud Machines state, real online machine tracking,
 * explicit-action non-blocking auto-wake, manual wake, admin sleep-now, and foreground
 * transitional polling. Strictly plaintext-only and fail-closed for E2EE/UNKNOWN workspaces.
 */
class CloudMachinesRepository internal constructor(
    private val account: AccountController,
    private val convex: ConvexCloud,
    private val workspaceModePins: WorkspaceModePins,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val machinesByWorkspace = ConcurrentHashMap<String, List<CloudMachineSummary>>()
    private val realOnlineByWorkspace = ConcurrentHashMap<String, Set<String>>()
    private val loadedWorkspaces = Collections.synchronizedSet(mutableSetOf<String>())
    private val refreshLock = Any()
    private val refreshGenerations = HashMap<String, Long>()
    private val inFlightRefreshes = HashMap<String, Deferred<List<CloudMachineSummary>>>()
    private val pollingLock = Any()
    private val pollingJobs = ConcurrentHashMap<String, Job>()
    private val pollingStartedMs = ConcurrentHashMap<String, Long>()

    private val stateVersion = MutableStateFlow(0L)

    @Volatile
    private var activeWorkspaceId: String? = null

    @Volatile
    private var isForeground: Boolean = true

    private var started = false

    private val coordinator = CloudMachineWakeCoordinator(
        scope = scope,
        nowMs = nowMs,
        triggerWake = { workspaceId, machineId ->
            val currentScope = verifiedPlaintextScope(workspaceId)
                ?: throw AuthFailure("unauthenticated")
            val result = account.withVerifiedWorkspace(currentScope, requirePlaintext = true) { credential ->
                convex.action(
                    credential,
                    "cloudMachines:ensureAwake",
                    JSONObject()
                        .put("workspaceId", workspaceId)
                        .put("lodyMachineId", machineId),
                )
            }
            result.optJSONObject("machine")?.let(CloudMachineSummary::parse)?.let(::upsertMachine)
            result.opt("status") as? String
        },
    ).apply {
        onChange = { bumpStateAndPoll() }
    }

    fun start(
        runtimeOwner: RuntimeOwner,
        catalogState: StateFlow<CatalogState>,
        processLifecycle: LifecycleOwner,
    ) {
        if (started) return
        started = true

        scope.launch {
            runtimeOwner.events.collect { emission ->
                val event = emission.event
                if (event is RuntimeEvent.CreationChanged && event.key.trimStart().startsWith("{")) {
                    parsePresenceUpdate(event.key)?.let { ids ->
                        updateRealOnlineMachineIds(emission.scope.workspaceId, ids)
                    }
                }
            }
        }

        scope.launch {
            catalogState
                .map { it.workspace?.id }
                .distinctUntilChanged()
                .collect { wsId ->
                    setActiveWorkspace(wsId)
                    if (!wsId.isNullOrEmpty() && !isWorkspaceAllowed(wsId)) {
                        clearWorkspace(wsId)
                    }
                }
        }

        scope.launch {
            account.state
                .map { auth ->
                    auth.verified to auth.account?.workspaces?.associate { it.id to it.contentMode }.orEmpty()
                }
                .distinctUntilChanged()
                .collect {
                    handleWorkspaceModeChanged()
                }
        }

        scope.launch {
            processLifecycle.lifecycle.currentStateFlow
                .map { it.isAtLeast(Lifecycle.State.STARTED) }
                .distinctUntilChanged()
                .collect { foreground ->
                    setForeground(foreground)
                }
        }
    }

    fun isWorkspaceAllowed(workspaceId: String): Boolean {
        if (workspaceId.isEmpty()) return false
        if (!workspaceModePins.allowsPlaintextOnlyFeature(workspaceId)) return false
        val auth = account.state.value
        if (!auth.verified) return false
        val ws = auth.account?.workspaces?.firstOrNull { it.id == workspaceId } ?: return false
        return ws.contentMode == WorkspaceContentMode.PLAINTEXT
    }

    private fun verifiedPlaintextScope(workspaceId: String): RuntimeScope? {
        if (!isWorkspaceAllowed(workspaceId)) return null
        val userId = account.state.value.account?.id?.takeIf { it.isNotEmpty() } ?: return null
        return RuntimeScope(userId, workspaceId)
    }

    fun machines(workspaceId: String): List<CloudMachineSummary> {
        if (!isWorkspaceAllowed(workspaceId)) return emptyList()
        return machinesByWorkspace[workspaceId].orEmpty()
    }

    fun readyCloudMachineIds(workspaceId: String): Set<String> =
        machines(workspaceId).filter { it.isReadyLifecycle }.mapTo(linkedSetOf()) { it.lodyMachineId }

    fun displayInfoMap(
        workspaceId: String,
        realOnlineOverride: Set<String>? = null,
    ): Map<String, CloudMachineDisplayInfo> {
        if (!isWorkspaceAllowed(workspaceId)) return emptyMap()
        val realOnline = realOnlineOverride ?: realOnlineByWorkspace[workspaceId].orEmpty()
        return CloudMachineFormatting.buildDisplayInfo(
            machines = machines(workspaceId),
            realOnlineMachineIds = realOnline,
            locallyWakingMachineIds = coordinator.wakingMachineIds(workspaceId),
        )
    }

    fun displayInfo(
        workspaceId: String,
        machineId: String?,
        realOnlineOverride: Set<String>? = null,
    ): CloudMachineDisplayInfo? {
        if (machineId.isNullOrEmpty()) return null
        return displayInfoMap(workspaceId, realOnlineOverride)[machineId]
    }

    fun isNonAwakeCloudMachine(
        workspaceId: String,
        machineId: String?,
        realOnlineOverride: Set<String>? = null,
    ): Boolean {
        val info = displayInfo(workspaceId, machineId, realOnlineOverride) ?: return false
        return info.displayState != CloudMachineDisplayState.AWAKE
    }

    fun observeDisplayInfo(workspaceId: String): Flow<Map<String, CloudMachineDisplayInfo>> =
        stateVersion.map { displayInfoMap(workspaceId) }.distinctUntilChanged()

    fun observeMachineInfo(workspaceId: String, machineId: String?): Flow<CloudMachineDisplayInfo?> =
        stateVersion.map { displayInfo(workspaceId, machineId) }.distinctUntilChanged()

    fun setActiveWorkspace(workspaceId: String?) {
        val normalized = workspaceId?.takeIf { it.isNotEmpty() }
        val changed = activeWorkspaceId != normalized
        activeWorkspaceId = normalized
        for (id in pollingJobs.keys.toList()) {
            if (id != normalized) stopPolling(id)
        }
        if (normalized == null) return
        if (!isWorkspaceAllowed(normalized)) {
            clearWorkspace(normalized)
            return
        }
        if (changed || normalized !in loadedWorkspaces) {
            scope.launch { refresh(normalized) }
        } else {
            syncTransitionalPolling(normalized)
        }
    }

    fun updateRealOnlineMachineIds(workspaceId: String, ids: Set<String>?) {
        if (workspaceId.isEmpty() || ids == null) return
        val previous = realOnlineByWorkspace[workspaceId]
        val prevDisplay = displayInfoMap(workspaceId, previous ?: emptySet())
        realOnlineByWorkspace[workspaceId] = ids
        reconcileAndFlushDeferred(workspaceId)
        syncTransitionalPolling(workspaceId)
        val nextDisplay = displayInfoMap(workspaceId, ids)
        if (previous != ids || prevDisplay != nextDisplay) {
            stateVersion.update { it + 1 }
        }
    }

    fun handleWorkspaceModeChanged() {
        var cleared = false
        for (wsId in machinesByWorkspace.keys.toList()) {
            if (!isWorkspaceAllowed(wsId)) {
                clearWorkspace(wsId, notify = false)
                cleared = true
            }
        }
        val active = activeWorkspaceId
        if (active != null) {
            if (!isWorkspaceAllowed(active)) {
                clearWorkspace(active, notify = false)
                cleared = true
            } else if (active !in loadedWorkspaces) {
                scope.launch { refresh(active) }
            }
        }
        if (cleared) stateVersion.update { it + 1 }
    }

    fun setForeground(foreground: Boolean) {
        if (isForeground == foreground) return
        isForeground = foreground
        if (!foreground) {
            for (id in pollingJobs.keys.toList()) stopPolling(id)
            return
        }
        val active = activeWorkspaceId
        if (active != null && isWorkspaceAllowed(active)) {
            scope.launch { refresh(active) }
        }
    }

    fun clearWorkspace(workspaceId: String, notify: Boolean = true) {
        synchronized(refreshLock) {
            refreshGenerations[workspaceId] = (refreshGenerations[workspaceId] ?: 0L) + 1L
            inFlightRefreshes.remove(workspaceId)?.cancel()
        }
        stopPolling(workspaceId)
        val had = machinesByWorkspace.remove(workspaceId) != null
        loadedWorkspaces.remove(workspaceId)
        coordinator.clearWorkspace(workspaceId)
        if (had && notify) stateVersion.update { it + 1 }
    }

    fun reset() {
        val toCancel: List<Deferred<List<CloudMachineSummary>>>
        synchronized(refreshLock) {
            for (key in refreshGenerations.keys.toList()) {
                refreshGenerations[key] = (refreshGenerations[key] ?: 0L) + 1L
            }
            toCancel = inFlightRefreshes.values.toList()
            inFlightRefreshes.clear()
        }
        toCancel.forEach { it.cancel() }
        synchronized(pollingLock) {
            pollingJobs.values.toList().forEach { it.cancel() }
            pollingJobs.clear()
            pollingStartedMs.clear()
        }
        machinesByWorkspace.clear()
        loadedWorkspaces.clear()
        realOnlineByWorkspace.clear()
        activeWorkspaceId = null
        coordinator.resetAll()
        stateVersion.update { it + 1 }
    }

    suspend fun refresh(scope: RuntimeScope, force: Boolean = false): List<CloudMachineSummary> =
        refresh(scope.workspaceId, force)

    suspend fun refresh(workspaceId: String, force: Boolean = false): List<CloudMachineSummary> {
        val currentScope = verifiedPlaintextScope(workspaceId) ?: run {
            clearWorkspace(workspaceId)
            return emptyList()
        }
        val task: Deferred<List<CloudMachineSummary>>
        var startedNew = false
        synchronized(refreshLock) {
            val existing = inFlightRefreshes[workspaceId]
            if (!force && existing != null && !existing.isCompleted) {
                task = existing
            } else {
                val gen = (refreshGenerations[workspaceId] ?: 0L) + 1L
                refreshGenerations[workspaceId] = gen
                startedNew = true
                lateinit var created: Deferred<List<CloudMachineSummary>>
                created = scope.async(start = CoroutineStart.LAZY) {
                    try {
                        val raw = account.withVerifiedWorkspace(currentScope, requirePlaintext = true) { credential ->
                            convex.queryValue(
                                credential,
                                "cloudMachines:listReadyForWorkspace",
                                JSONObject().put("workspaceId", workspaceId),
                            )
                        }
                        if (!isWorkspaceAllowed(workspaceId)) return@async emptyList()
                        val array = raw as? JSONArray ?: return@async machinesByWorkspace[workspaceId].orEmpty()
                        synchronized(refreshLock) {
                            if (refreshGenerations[workspaceId] != gen) {
                                return@async machinesByWorkspace[workspaceId].orEmpty()
                            }
                        }
                        val parsed = CloudMachineSummary.parseList(array)
                        val prev = machinesByWorkspace[workspaceId]
                        val prevDisplay = displayInfoMap(workspaceId)
                        machinesByWorkspace[workspaceId] = parsed
                        loadedWorkspaces.add(workspaceId)
                        reconcileAndFlushDeferred(workspaceId)
                        syncTransitionalPolling(workspaceId)
                        val nextDisplay = displayInfoMap(workspaceId)
                        if (prev != parsed || prevDisplay != nextDisplay) {
                            stateVersion.update { it + 1 }
                        }
                        parsed
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        machinesByWorkspace[workspaceId].orEmpty()
                    } finally {
                        synchronized(refreshLock) {
                            if (inFlightRefreshes[workspaceId] === created) {
                                inFlightRefreshes.remove(workspaceId)
                            }
                        }
                    }
                }
                inFlightRefreshes[workspaceId] = created
                task = created
            }
        }
        if (startedNew) {
            task.start()
        }
        return task.await()
    }

    /** Non-blocking wake trigger for explicit user actions (`SEND` reason). Swallows errors. */
    fun ensureAwakeForExplicitAction(runtimeScope: RuntimeScope, machineId: String?) {
        if (machineId.isNullOrEmpty() || runtimeScope.workspaceId.isEmpty()) return
        scope.launch {
            try {
                if (verifiedPlaintextScope(runtimeScope.workspaceId) != runtimeScope) return@launch
                ensureAwake(
                    workspaceId = runtimeScope.workspaceId,
                    machineId = machineId,
                    reason = CloudMachineWakeReason.SEND,
                    force = false,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Non-blocking send path; runtime/outbox tracks delivery independently.
            }
        }
    }

    /** Manual Wake initiated by any workspace member; bypasses cooldown and throws mapped errors. */
    suspend fun wakeManually(runtimeScope: RuntimeScope, machineId: String): CloudMachineWakeOutcome =
        ensureAwake(
            workspaceId = runtimeScope.workspaceId,
            machineId = machineId,
            reason = CloudMachineWakeReason.MANUAL,
            force = true,
        )

    suspend fun ensureAwake(
        workspaceId: String,
        machineId: String,
        reason: CloudMachineWakeReason,
        force: Boolean = false,
    ): CloudMachineWakeOutcome {
        if (workspaceId.isEmpty() || machineId.isEmpty()) return CloudMachineWakeOutcome.Skipped
        if (!isWorkspaceAllowed(workspaceId)) {
            if (reason == CloudMachineWakeReason.MANUAL || force) {
                val mode = account.state.value.account?.workspaces?.firstOrNull { it.id == workspaceId }?.contentMode
                if (mode == WorkspaceContentMode.E2EE || workspaceModePins.mode(workspaceId) == WorkspaceContentMode.E2EE) {
                    throw AuthFailure("e2ee_workspace_unsupported")
                }
                throw AuthFailure("unauthenticated")
            }
            return CloudMachineWakeOutcome.Skipped
        }
        if (workspaceId !in loadedWorkspaces) {
            refresh(workspaceId)
        }
        val target = machines(workspaceId).firstOrNull { it.lodyMachineId == machineId }
            ?: return CloudMachineWakeOutcome.Skipped
        val isRealOnline = machineId in realOnlineByWorkspace[workspaceId].orEmpty()
        val outcome = coordinator.ensureAwake(
            workspaceId = workspaceId,
            machine = target,
            isRealOnline = isRealOnline,
            reason = reason,
            force = force,
        )
        if (!isWorkspaceAllowed(workspaceId)) return CloudMachineWakeOutcome.Skipped
        if (outcome.status == CloudMachineWakeStatus.WAKING || outcome.status == CloudMachineWakeStatus.DEFERRED_SEND) {
            pollingStartedMs[workspaceId] = nowMs()
            syncTransitionalPolling(workspaceId)
        }
        return outcome
    }

    /** Workspace-admin manual Sleep action. Throws [ConvexFailure] / [AuthFailure] on error. */
    suspend fun sleepNow(runtimeScope: RuntimeScope, machineId: String) {
        val workspaceId = runtimeScope.workspaceId
        if (workspaceId.isEmpty() || machineId.isEmpty()) return
        val currentScope = verifiedPlaintextScope(workspaceId) ?: run {
            val accountMode = account.state.value.account?.workspaces?.firstOrNull { it.id == workspaceId }?.contentMode
            val pinMode = workspaceModePins.mode(workspaceId)
            if (accountMode == WorkspaceContentMode.E2EE || pinMode == WorkspaceContentMode.E2EE) {
                throw AuthFailure("e2ee_workspace_unsupported")
            }
            throw AuthFailure("unauthenticated")
        }
        val result = account.withVerifiedWorkspace(currentScope, requirePlaintext = true) { credential ->
            convex.action(
                credential,
                "cloudMachines:sleep",
                JSONObject()
                    .put("workspaceId", workspaceId)
                    .put("lodyMachineId", machineId),
            )
        }
        if (!isWorkspaceAllowed(workspaceId)) return
        result.optJSONObject("machine")?.let(CloudMachineSummary::parse)?.let(::upsertMachine)
        pollingStartedMs[workspaceId] = nowMs()
        syncTransitionalPolling(workspaceId)
        stateVersion.update { it + 1 }
    }

    private fun upsertMachine(machine: CloudMachineSummary) {
        val wsId = machine.workspaceId
        if (!isWorkspaceAllowed(wsId)) return
        val current = machinesByWorkspace[wsId].orEmpty().toMutableList()
        val index = current.indexOfFirst { it.lodyMachineId == machine.lodyMachineId || it.id == machine.id }
        if (index >= 0) current[index] = machine else current.add(machine)
        machinesByWorkspace[wsId] = current
        loadedWorkspaces.add(wsId)
        reconcileAndFlushDeferred(wsId)
        syncTransitionalPolling(wsId)
        stateVersion.update { it + 1 }
    }

    private fun reconcileAndFlushDeferred(workspaceId: String) {
        val realOnline = realOnlineByWorkspace[workspaceId].orEmpty()
        val toFlush = coordinator.reconcile(
            workspaceId = workspaceId,
            machines = machines(workspaceId),
            realOnlineMachineIds = realOnline,
        )
        for (machineId in toFlush) {
            scope.launch {
                try {
                    ensureAwake(
                        workspaceId = workspaceId,
                        machineId = machineId,
                        reason = CloudMachineWakeReason.SEND,
                        force = true,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun bumpStateAndPoll() {
        activeWorkspaceId?.let(::syncTransitionalPolling)
        stateVersion.update { it + 1 }
    }

    private fun syncTransitionalPolling(workspaceId: String) {
        if (!isForeground || activeWorkspaceId != workspaceId || !isWorkspaceAllowed(workspaceId)) {
            stopPolling(workspaceId)
            return
        }
        val hasTransitional = displayInfoMap(workspaceId).values.any { it.isTransitional }
        if (!hasTransitional) {
            stopPolling(workspaceId)
            return
        }
        val launched: Job?
        synchronized(pollingLock) {
            if (pollingJobs[workspaceId]?.isActive == true) return
            pollingStartedMs.putIfAbsent(workspaceId, nowMs())
            lateinit var job: Job
            job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    while (true) {
                        val startedAt = pollingStartedMs[workspaceId] ?: nowMs()
                        if (nowMs() - startedAt >= TRANSITIONAL_POLL_CAP_MS) break
                        delay(TRANSITIONAL_POLL_INTERVAL_MS)
                        if (!isForeground || activeWorkspaceId != workspaceId || !isWorkspaceAllowed(workspaceId)) break
                        refresh(workspaceId, force = true)
                        if (displayInfoMap(workspaceId).values.none { it.isTransitional }) break
                    }
                } finally {
                    synchronized(pollingLock) {
                        if (pollingJobs[workspaceId] === job) {
                            pollingJobs.remove(workspaceId)
                            pollingStartedMs.remove(workspaceId)
                        }
                    }
                }
            }
            pollingJobs[workspaceId] = job
            launched = job
        }
        launched?.start()
    }

    private fun stopPolling(workspaceId: String) {
        val jobToCancel: Job?
        synchronized(pollingLock) {
            jobToCancel = pollingJobs.remove(workspaceId)
            pollingStartedMs.remove(workspaceId)
        }
        jobToCancel?.cancel()
    }

    companion object {
        private const val TRANSITIONAL_POLL_INTERVAL_MS: Long = 3_000L
        private const val TRANSITIONAL_POLL_CAP_MS: Long = 90_000L

        internal fun parsePresenceUpdate(jsonText: String): Set<String>? {
            val obj = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
            if (obj.optString("state") != "live") return emptySet()
            val arr = obj.optJSONArray("onlineMachineIds") ?: return emptySet()
            return buildSet(arr.length()) {
                for (i in 0 until arr.length()) {
                    (arr.opt(i) as? String)?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
                }
            }
        }
    }
}
