package app.lody.android.cloud

import app.lody.android.R
import app.lody.android.runtime.CreationAgent
import app.lody.android.runtime.CreationCapability
import app.lody.android.runtime.CreationChoice
import app.lody.android.runtime.CreationOptions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudMachinesTest {
    private fun summary(
        id: String = "cm-1",
        workspaceId: String = "ws-1",
        machineId: String = "m-cloud-1",
        lifecycleState: CloudMachineLifecycleState = CloudMachineLifecycleState.READY,
        powerState: CloudMachinePowerState = CloudMachinePowerState.ASLEEP,
        updatedAt: Double = 100.0,
    ): CloudMachineSummary = CloudMachineSummary(
        id = id,
        workspaceId = workspaceId,
        lodyMachineId = machineId,
        displayName = "Cloud Runner",
        shape = CloudMachineShape.M_4,
        appliedShape = CloudMachineShape.M_4,
        lifecycleState = lifecycleState,
        powerState = powerState,
        provisionStage = null,
        provisionStartedAt = null,
        region = "iad",
        lastWokenAt = null,
        lastError = null,
        createdAt = 50.0,
        updatedAt = updatedAt,
    )

    @Test
    fun parseListHandlesAliasesShapesPowerAliasesAndNullRegion() {
        val raw = JSONArray()
            .put(
                JSONObject()
                    .put("_id", "doc-1")
                    .put("workspaceId", "ws-1")
                    .put("lodyMachineId", "m-1")
                    .put("displayName", "Small Runner")
                    .put("shape", "m-4")
                    .put("lifecycleState", "ready")
                    .put("powerState", "sleeping")
                    .put("region", JSONObject.NULL)
                    .put("createdAt", 10.0)
                    .put("updatedAt", 20.0),
            )
            .put(
                JSONObject()
                    .put("id", "doc-2")
                    .put("workspaceId", "ws-1")
                    .put("lodyMachineId", "m-2")
                    .put("displayName", "Medium Runner")
                    .put("shape", "m-8")
                    .put("appliedShape", "m-4")
                    .put("lifecycleState", "updating_spec")
                    .put("powerState", "running")
                    .put("updatedAt", 30.0),
            )
            .put(
                JSONObject()
                    .put("id", "doc-3")
                    .put("workspaceId", "ws-1")
                    .put("lodyMachineId", "m-3")
                    .put("displayName", "Big Runner")
                    .put("shape", "b-16")
                    .put("lifecycleState", "provisioning")
                    .put("powerState", "unknown")
                    .put("provisionStage", "booting_daemon")
                    .put("region", "sjc"),
            )
            .put(
                JSONObject()
                    .put("id", "bad-missing-machine")
                    .put("workspaceId", "ws-1"),
            )

        val parsed = CloudMachineSummary.parseList(raw)
        assertEquals(3, parsed.size)

        assertEquals("doc-1", parsed[0].id)
        assertEquals("", parsed[0].region)
        assertEquals(CloudMachineShape.M_4, parsed[0].shape)
        assertEquals(CloudMachinePowerState.ASLEEP, parsed[0].powerState)

        assertEquals(CloudMachineShape.M_8, parsed[1].shape)
        assertEquals(CloudMachineShape.M_4, parsed[1].appliedShape)
        assertEquals(CloudMachineLifecycleState.UPDATING_SPEC, parsed[1].lifecycleState)
        assertEquals(CloudMachinePowerState.AWAKE, parsed[1].powerState)

        assertEquals(CloudMachineShape.B_16, parsed[2].shape)
        assertEquals(CloudMachineProvisionStage.BOOTING_DAEMON, parsed[2].provisionStage)
        assertEquals("sjc", parsed[2].region)
    }

    @Test
    fun resolveDisplayStateFollowsExactPrecedence() {
        assertEquals(
            CloudMachineDisplayState.ERROR,
            CloudMachineFormatting.resolveDisplayState(
                lifecycleState = CloudMachineLifecycleState.ERROR,
                powerState = CloudMachinePowerState.WAKING,
                isRealOnline = true,
                isLocallyWaking = true,
            ),
        )
        assertEquals(
            CloudMachineDisplayState.PROVISIONING,
            CloudMachineFormatting.resolveDisplayState(
                lifecycleState = CloudMachineLifecycleState.PROVISIONING,
                powerState = CloudMachinePowerState.AWAKE,
                isRealOnline = true,
                isLocallyWaking = true,
            ),
        )
        assertEquals(
            CloudMachineDisplayState.UPDATING_SPEC,
            CloudMachineFormatting.resolveDisplayState(
                lifecycleState = CloudMachineLifecycleState.UPDATING_SPEC,
                powerState = CloudMachinePowerState.ASLEEP,
                isRealOnline = false,
                isLocallyWaking = true,
            ),
        )
        assertEquals(
            CloudMachineDisplayState.WAKING,
            CloudMachineFormatting.resolveDisplayState(
                lifecycleState = CloudMachineLifecycleState.READY,
                powerState = CloudMachinePowerState.ASLEEP,
                isRealOnline = false,
                isLocallyWaking = true,
            ),
        )
        assertEquals(
            CloudMachineDisplayState.STOPPING,
            CloudMachineFormatting.resolveDisplayState(
                lifecycleState = CloudMachineLifecycleState.READY,
                powerState = CloudMachinePowerState.STOPPING,
                isRealOnline = true,
                isLocallyWaking = false,
            ),
        )
        assertEquals(
            CloudMachineDisplayState.ASLEEP,
            CloudMachineFormatting.resolveDisplayState(
                lifecycleState = CloudMachineLifecycleState.READY,
                powerState = CloudMachinePowerState.ASLEEP,
                isRealOnline = true,
                isLocallyWaking = false,
            ),
        )
        assertEquals(
            CloudMachineDisplayState.AWAKE,
            CloudMachineFormatting.resolveDisplayState(
                lifecycleState = CloudMachineLifecycleState.READY,
                powerState = CloudMachinePowerState.UNKNOWN,
                isRealOnline = true,
                isLocallyWaking = false,
            ),
        )
        assertEquals(
            CloudMachineDisplayState.ASLEEP,
            CloudMachineFormatting.resolveDisplayState(
                lifecycleState = CloudMachineLifecycleState.READY,
                powerState = CloudMachinePowerState.AWAKE,
                isRealOnline = false,
                isLocallyWaking = false,
            ),
        )
    }

    @Test
    fun mergeReadyCloudCreationOptionsPreservesRealOnlineAndUpgradesOfflineAvailability() {
        val base = CreationOptions(
            agents = listOf(CreationAgent("a-local", "Claude Local", "m-local", "claude", "claude")),
            capabilities = listOf(
                CreationCapability(
                    machineId = "m-local",
                    cliType = "claude",
                    agentType = "claude",
                    models = listOf(CreationChoice("sonnet", "Sonnet")),
                    modes = emptyList(),
                    efforts = emptyMap(),
                ),
            ),
            availability = "offline",
            onlineMachineIds = emptySet(),
        )
        val offline = CreationOptions(
            agents = listOf(
                CreationAgent("a-local", "Claude Local", "m-local", "claude", "claude"),
                CreationAgent("a-cloud", "Codex Cloud", "m-cloud", "codex", "codex"),
                CreationAgent("a-offline-personal", "Offline Personal", "m-personal-offline", "claude", "claude"),
            ),
            capabilities = listOf(
                CreationCapability(
                    machineId = "m-cloud",
                    cliType = "codex",
                    agentType = "codex",
                    models = listOf(CreationChoice("gpt-5", "GPT-5")),
                    modes = emptyList(),
                    efforts = emptyMap(),
                ),
                CreationCapability(
                    machineId = "m-personal-offline",
                    cliType = "claude",
                    agentType = "claude",
                    models = emptyList(),
                    modes = emptyList(),
                    efforts = emptyMap(),
                ),
            ),
            availability = "online",
            onlineMachineIds = emptySet(),
        )

        val merged = mergeReadyCloudCreationOptions(
            base = base,
            offline = offline,
            readyCloudMachineIds = setOf("m-cloud"),
            realOnlineMachineIds = setOf("m-real"),
        )

        assertEquals(listOf("m-local", "m-cloud"), merged.agents.map { it.machineId })
        assertEquals(listOf("m-local", "m-cloud"), merged.capabilities.map { it.machineId })
        assertEquals("online", merged.availability)
        assertEquals(setOf("m-real"), merged.onlineMachineIds)
    }

    @Test
    fun wakeCoordinatorCoalescesEnforcesCooldownBypassesOnManualAndResetsOnSleep() = runTest {
        var clock = 1_000L
        var wakeCalls = 0
        val pendingWake = CompletableDeferred<String?>()
        var timeoutAction: (() -> Unit)? = null

        val coordinator = CloudMachineWakeCoordinator(
            scope = this,
            nowMs = { clock },
            cooldownMs = 5_000L,
            timeoutMs = 90_000L,
            scheduleTimeout = { _, action ->
                timeoutAction = action
                { timeoutAction = null }
            },
            triggerWake = { _, _ ->
                wakeCalls += 1
                if (wakeCalls == 1) pendingWake.await() else "waking"
            },
        )

        val asleep = summary(powerState = CloudMachinePowerState.ASLEEP, updatedAt = 100.0)

        val first = async {
            coordinator.ensureAwake("ws-1", asleep, isRealOnline = false, reason = CloudMachineWakeReason.SEND)
        }
        val second = async {
            coordinator.ensureAwake("ws-1", asleep, isRealOnline = false, reason = CloudMachineWakeReason.SEND)
        }
        testScheduler.advanceUntilIdle()
        assertTrue(coordinator.isWaking("ws-1", "m-cloud-1"))

        pendingWake.complete("waking")
        assertEquals(CloudMachineWakeStatus.WAKING, first.await().status)
        assertEquals(CloudMachineWakeStatus.WAKING, second.await().status)
        assertEquals(1, wakeCalls)

        // Cooldown prevents duplicate SEND wakes within 5s while keeping WAKING status.
        clock += 2_000L
        val cooledDown = coordinator.ensureAwake("ws-1", asleep, isRealOnline = false, reason = CloudMachineWakeReason.SEND)
        assertEquals(CloudMachineWakeStatus.WAKING, cooledDown.status)
        assertEquals(1, wakeCalls)

        // MANUAL wake bypasses cooldown.
        val manual = coordinator.ensureAwake("ws-1", asleep, isRealOnline = false, reason = CloudMachineWakeReason.MANUAL)
        assertEquals(CloudMachineWakeStatus.WAKING, manual.status)
        assertEquals(2, wakeCalls)

        // Local 90s timeout clears waking indicator.
        clock += 90_000L
        timeoutAction?.invoke()
        assertFalse(coordinator.isWaking("ws-1", "m-cloud-1"))

        // Reconcile transition from waking -> asleep clears cooldown so next SEND wakes immediately.
        clock += 1_000L
        coordinator.reconcile(
            workspaceId = "ws-1",
            machines = listOf(summary(powerState = CloudMachinePowerState.WAKING, updatedAt = 100.0)),
            realOnlineMachineIds = emptySet(),
        )
        coordinator.reconcile(
            workspaceId = "ws-1",
            machines = listOf(summary(powerState = CloudMachinePowerState.ASLEEP, updatedAt = 105.0)),
            realOnlineMachineIds = emptySet(),
        )
        val afterSleep = coordinator.ensureAwake("ws-1", asleep.copy(updatedAt = 105.0), isRealOnline = false, reason = CloudMachineWakeReason.SEND)
        assertEquals(CloudMachineWakeStatus.WAKING, afterSleep.status)
        assertEquals(3, wakeCalls)
    }

    @Test
    fun wakeCoordinatorDefersDuringUpdatingSpecAndHandlesErrorsByReason() = runTest {
        var shouldFail = true
        val coordinator = CloudMachineWakeCoordinator(
            scope = this,
            scheduleTimeout = { _, _ -> {} },
            triggerWake = { _, _ ->
                if (shouldFail) throw IllegalStateException("wake failed") else "waking"
            },
        )

        val updating = summary(lifecycleState = CloudMachineLifecycleState.UPDATING_SPEC)
        val deferred = coordinator.ensureAwake("ws-1", updating, isRealOnline = false, reason = CloudMachineWakeReason.SEND)
        assertEquals(CloudMachineWakeStatus.DEFERRED_SEND, deferred.status)

        val flushIds = coordinator.reconcile(
            workspaceId = "ws-1",
            machines = listOf(summary(lifecycleState = CloudMachineLifecycleState.READY, powerState = CloudMachinePowerState.ASLEEP)),
            realOnlineMachineIds = emptySet(),
        )
        assertEquals(listOf("m-cloud-1"), flushIds)

        // SEND is non-blocking on failure and clears waking + cooldown.
        val ready = summary(lifecycleState = CloudMachineLifecycleState.READY, powerState = CloudMachinePowerState.ASLEEP)
        val sendFailure = coordinator.ensureAwake("ws-1", ready, isRealOnline = false, reason = CloudMachineWakeReason.SEND)
        assertEquals(CloudMachineWakeStatus.FAILED, sendFailure.status)
        assertNull(sendFailure.error)
        assertFalse(coordinator.isWaking("ws-1", "m-cloud-1"))

        // MANUAL propagates failures.
        var threw = false
        try {
            coordinator.ensureAwake("ws-1", ready, isRealOnline = false, reason = CloudMachineWakeReason.MANUAL)
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)

        // Subsequent SEND recovers once trigger succeeds (failure reset cooldown).
        shouldFail = false
        val recovered = coordinator.ensureAwake("ws-1", ready, isRealOnline = false, reason = CloudMachineWakeReason.SEND)
        assertEquals(CloudMachineWakeStatus.WAKING, recovered.status)
    }

    @Test
    fun formattingSanitizesUnsafeErrorsMapsCodesAndParsesPresence() {
        val fallback = "Something went wrong"
        assertNull(CloudMachineFormatting.lastError("   ", fallback))
        assertEquals("Disk full", CloudMachineFormatting.lastError("Disk full", fallback))
        assertEquals(fallback, CloudMachineFormatting.lastError("{\"error\":\"secret\"}", fallback))
        assertEquals(fallback, CloudMachineFormatting.lastError("Error\n    at foo.ts:10", fallback))
        assertEquals(fallback, CloudMachineFormatting.lastError("Uncaught Error: boom", fallback))
        assertEquals(fallback, CloudMachineFormatting.lastError("internal provider failed", fallback))
        assertEquals(fallback, CloudMachineFormatting.lastError("tonbo timeout", fallback))
        assertEquals(fallback, CloudMachineFormatting.lastError("HTTP 502 Bad Gateway", fallback))
        assertEquals(fallback, CloudMachineFormatting.lastError("x".repeat(241), fallback))

        assertEquals(R.string.cloud_machines_errors_session_refreshing, CloudMachineFormatting.mappedErrorRes("unauthenticated"))
        assertEquals(R.string.cloud_machines_errors_quota_exceeded, CloudMachineFormatting.mappedErrorRes("quota_exceeded"))
        assertEquals(R.string.cloud_machines_errors_machine_busy, CloudMachineFormatting.mappedErrorRes("machine_busy"))
        assertEquals(R.string.cloud_machines_errors_cleanup_pending, CloudMachineFormatting.mappedErrorRes("tonbo_machine_cleanup_pending"))
        assertEquals(R.string.cloud_machines_errors_shape_not_allowed, CloudMachineFormatting.mappedErrorRes("shape_not_allowed"))
        assertEquals(R.string.cloud_machines_errors_grant_not_active, CloudMachineFormatting.mappedErrorRes("grant_not_active"))
        assertEquals(R.string.cloud_machines_errors_not_authorized, CloudMachineFormatting.mappedErrorRes("forbidden"))
        assertEquals(R.string.cloud_machines_errors_service_unavailable, CloudMachineFormatting.mappedErrorRes("tonbo_not_configured"))
        assertEquals(R.string.cloud_machines_errors_daemon_boot_failed, CloudMachineFormatting.mappedErrorRes("daemon_boot_failed"))
        assertEquals(
            R.string.cloud_machines_errors_e2ee_workspace_unsupported,
            CloudMachineFormatting.mappedErrorRes("workspace_mode_unconfirmed"),
        )
        assertNull(CloudMachineFormatting.mappedErrorRes("unknown_code"))

        assertEquals(
            setOf("m-1", "m-2"),
            CloudMachinesRepository.parsePresenceUpdate("""{"state":"live","onlineMachineIds":["m-1",null,"m-2",""]}"""),
        )
        assertEquals(
            emptySet<String>(),
            CloudMachinesRepository.parsePresenceUpdate("""{"state":"degraded","onlineMachineIds":["m-1"]}"""),
        )
        assertNull(CloudMachinesRepository.parsePresenceUpdate("not-json"))
    }

    @Test
    fun mergePreservesNullOnlineMachineIdsWhenAvailabilityUnknownAndParseListRejectsNull() {
        val unknownBase = CreationOptions(
            agents = emptyList(),
            capabilities = emptyList(),
            availability = "unknown",
            onlineMachineIds = null,
        )
        val offline = CreationOptions(
            agents = listOf(CreationAgent("a-cloud", "Codex Cloud", "m-cloud", "codex", "codex")),
            capabilities = emptyList(),
            availability = "online",
            onlineMachineIds = setOf("m-other"),
        )
        val mergedUnknown = mergeReadyCloudCreationOptions(
            base = unknownBase,
            offline = offline,
            readyCloudMachineIds = setOf("m-cloud"),
            realOnlineMachineIds = null,
        )
        assertNull(mergedUnknown.onlineMachineIds)
        assertEquals(emptyList<CloudMachineSummary>(), CloudMachineSummary.parseList(null))
    }
}
