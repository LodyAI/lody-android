package app.lody.android.create

import app.lody.android.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CreationRefreshTest {
    @Test fun presenceEventRecoversUnknownOptionsWithoutTimerAndDoesNotEraseCache() = runTest {
        val scope = RuntimeScope("account", "workspace")
        val events = MutableSharedFlow<RuntimeEmission>()
        var options = CreationOptions(emptyList(), emptyList(), "unknown")
        var calls = 0
        val runtime = object : CloudRuntime {
            override val scope = scope
            override val state = MutableStateFlow(RuntimeStatus(phase = RuntimePhase.READY, generation = 1))
            override val events = events
            override suspend fun start() {}
            override suspend fun stop() {}
            override suspend fun setActive(active: Boolean) {}
            override suspend fun execute(command: RuntimeCommand): RuntimeResult { calls++; return RuntimeResult.Options(options) }
        }
        var saved: CreationOptions? = null
        val store = object : CreationOptionsStore {
            override suspend fun readOptions(scope: RuntimeScope, projectId: String?) = saved
            override suspend fun writeOptions(scope: RuntimeScope, projectId: String?, options: CreationOptions) { saved = options }
        }
        val owner = RuntimeOwner({ runtime }, StandardTestDispatcher(testScheduler))
        owner.activate(scope); runCurrent()
        val received = mutableListOf<CreationOptions?>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            CreateSessionRepository(owner, store).observeOptions(scope).toList(received)
        }
        advanceTimeBy(200); runCurrent()
        assertNull(saved); assertNull(received.last())
        options = CreationOptions(listOf(CreationAgent("g", "Grok", "mac", "builtin", "grok")), emptyList())
        events.emit(RuntimeEmission(1, RuntimeEvent.CreationChanged("online")))
        advanceTimeBy(200); runCurrent()
        assertEquals(options, received.last()); assertEquals(options, saved)
        val before = calls
        advanceTimeBy(10_000); runCurrent(); assertEquals(before, calls)
        job.cancelAndJoin(); owner.clear()
    }

    @Test fun observeRolesRecoversFromStartingRuntimeUpdatesOnRoleEventsAndKeepsCacheOnFailure() = runTest {
        val scope = RuntimeScope("account", "workspace")
        val state = MutableStateFlow(RuntimeStatus(phase = RuntimePhase.STARTING, generation = 1))
        val events = MutableSharedFlow<RuntimeEmission>()
        var failRoles = false
        var roles = listOf(AgentRole("r1", "Reviewer", "🧪", 1, listOf(AgentRoleTarget("mac", "c1", "configured"))))
        var calls = 0
        val runtime = object : CloudRuntime {
            override val scope = scope
            override val state = state
            override val events = events
            override suspend fun start() {}
            override suspend fun stop() {}
            override suspend fun setActive(active: Boolean) {}
            override suspend fun execute(command: RuntimeCommand): RuntimeResult {
                assertEquals(RuntimeCommand.ListAgentRoles, command)
                calls++
                if (failRoles) throw IllegalStateException("metadata_not_ready")
                return RuntimeResult.Roles(roles)
            }
        }
        var cachedRoles: List<AgentRole>? = null
        val store = object : CreationOptionsStore {
            override suspend fun readOptions(scope: RuntimeScope, projectId: String?): CreationOptions? = null
            override suspend fun writeOptions(scope: RuntimeScope, projectId: String?, options: CreationOptions) {}
            override suspend fun readRoles(scope: RuntimeScope) = cachedRoles
            override suspend fun writeRoles(scope: RuntimeScope, roles: List<AgentRole>) { cachedRoles = roles }
        }
        val owner = RuntimeOwner({ runtime }, StandardTestDispatcher(testScheduler))
        owner.activate(scope); runCurrent()
        val repository = CreateSessionRepository(owner, store)
        val received = mutableListOf<List<AgentRole>?>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.observeRoles(scope).toList(received)
        }
        // STARTING runtime emits null without calling ListAgentRoles before READY.
        advanceTimeBy(200); runCurrent()
        assertEquals(0, calls)
        assertNull(cachedRoles)
        assertEquals(listOf<List<AgentRole>?>(null), received)

        // Runtime reaches READY: Roles load automatically and populate the cache.
        state.value = RuntimeStatus(phase = RuntimePhase.READY, generation = 1)
        advanceTimeBy(200); runCurrent()
        assertEquals(1, calls)
        assertEquals(roles, received.last())
        assertEquals(roles, repository.cachedRoles(scope))

        // A transient failure on Synced emits null without overwriting the cached Role list.
        failRoles = true
        events.emit(RuntimeEmission(1, RuntimeEvent.Synced(1L, 1)))
        advanceTimeBy(200); runCurrent()
        assertEquals(2, calls)
        assertNull(received.last())
        assertEquals(roles, repository.cachedRoles(scope))

        // `agentRolesChanged` refreshes the Role list once healthy again, with no background polling.
        failRoles = false
        roles = listOf(AgentRole("r2", "Architect", "🏛️", 2, listOf(AgentRoleTarget("mac", "c1", "configured"))))
        events.emit(RuntimeEmission(1, RuntimeEvent.RolesChanged))
        advanceTimeBy(200); runCurrent()
        assertEquals(3, calls)
        assertEquals(roles, received.last())
        assertEquals(roles, repository.cachedRoles(scope))
        advanceTimeBy(10_000); runCurrent()
        assertEquals(3, calls)
        job.cancelAndJoin(); owner.clear()
    }

    @Test fun observeOptionsAutoRetriesTransientFailureAndStopsOnceLive() = runTest {
        val scope = RuntimeScope("account", "workspace")
        val events = MutableSharedFlow<RuntimeEmission>()
        val ready = CreationOptions(listOf(CreationAgent("g", "Grok", "mac", "builtin", "grok")), emptyList(), "online")
        var calls = 0
        val runtime = object : CloudRuntime {
            override val scope = scope
            override val state = MutableStateFlow(RuntimeStatus(phase = RuntimePhase.READY, generation = 1))
            override val events = events
            override suspend fun start() {}
            override suspend fun stop() {}
            override suspend fun setActive(active: Boolean) {}
            override suspend fun execute(command: RuntimeCommand): RuntimeResult {
                calls++
                return when (calls) {
                    1 -> throw IllegalStateException("metadata_not_ready")
                    2 -> RuntimeResult.Options(CreationOptions(emptyList(), emptyList(), "unknown"))
                    else -> RuntimeResult.Options(ready)
                }
            }
        }
        var saved: CreationOptions? = null
        val store = object : CreationOptionsStore {
            override suspend fun readOptions(scope: RuntimeScope, projectId: String?) = saved
            override suspend fun writeOptions(scope: RuntimeScope, projectId: String?, options: CreationOptions) { saved = options }
        }
        val owner = RuntimeOwner({ runtime }, StandardTestDispatcher(testScheduler))
        owner.activate(scope); runCurrent()
        val received = mutableListOf<CreationOptions?>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            CreateSessionRepository(owner, store).observeOptions(scope).toList(received)
        }
        // First read fails transiently; emits null and schedules 1 s backoff.
        advanceTimeBy(200); runCurrent()
        assertEquals(1, calls)
        assertNull(received.last())
        assertNull(saved)
        // Second read at +1 s returns unknown presence; schedules 2 s backoff.
        advanceTimeBy(1_000); runCurrent()
        assertEquals(2, calls)
        assertNull(received.last())
        assertNull(saved)
        // Third read at +2 s succeeds and persists; no further retries run afterward.
        advanceTimeBy(2_000); runCurrent()
        assertEquals(3, calls)
        assertEquals(ready, received.last())
        assertEquals(ready, saved)
        advanceTimeBy(20_000); runCurrent()
        assertEquals(3, calls)
        job.cancelAndJoin(); owner.clear()
    }

    @Test fun agentRefreshReadsEveryModelOnceThenShowsTheNewChoices() = runTest {
        val scope = RuntimeScope("account", "workspace")
        val agent = CreationAgent("codex", "Codex", "mac", "builtin", "codex")
        val stale = CreationOptions(listOf(agent), listOf(CreationCapability("mac", "builtin", "codex", listOf(CreationChoice("old", "Old")), emptyList(), emptyMap(), agentConfigId = "codex")))
        val fresh = stale.copy(capabilities = listOf(stale.capabilities.single().copy(models = listOf(CreationChoice("old", "Old"), CreationChoice("new", "New")))))
        val events = MutableSharedFlow<RuntimeEmission>()
        val reading = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<ProviderProbe>()
        val probes = mutableListOf<RuntimeCommand.ProviderProbe>()
        var current = stale
        val runtime = object : CloudRuntime {
            override val scope = scope
            override val state = MutableStateFlow(RuntimeStatus(phase = RuntimePhase.READY, generation = 1))
            override val events = events
            override suspend fun start() {}
            override suspend fun stop() {}
            override suspend fun setActive(active: Boolean) {}
            override suspend fun execute(command: RuntimeCommand): RuntimeResult = when (command) {
                is RuntimeCommand.ProviderProbe -> { probes += command; reading.complete(Unit); RuntimeResult.ProviderProbe(finish.await()) }
                is RuntimeCommand.GetCreationOptions -> RuntimeResult.Options(current)
                is RuntimeCommand.AgentProviders -> RuntimeResult.AgentProviders(AgentProviders(
                    listOf(ProviderMachine("mac", "Mac", "darwin", readOnly = false, online = true, supportsSetup = true)),
                    listOf(
                        AgentProvider("codex", "mac", "Codex", "", "builtin", "codex", "", emptyList(), false),
                        AgentProvider("legacy", "mac", "Legacy", "", "builtin", "codex", "", emptyList(), false, needsReview = true),
                        AgentProvider("shared", "mac", "Shared", "", "builtin", "codex", "", emptyList(), true),
                        AgentProvider("elsewhere", "pc", "Elsewhere", "", "builtin", "codex", "", emptyList(), false),
                    ),
                    emptyList(), emptyList(),
                ))
                else -> error("unexpected $command")
            }
        }
        val store = object : CreationOptionsStore {
            override suspend fun readOptions(scope: RuntimeScope, projectId: String?) = null
            override suspend fun writeOptions(scope: RuntimeScope, projectId: String?, options: CreationOptions) {}
        }
        val owner = RuntimeOwner({ runtime }, StandardTestDispatcher(testScheduler))
        owner.activate(scope); runCurrent()
        val repository = CreateSessionRepository(owner, store)
        // Only the owner's reviewed, writable agents on this computer offer the action.
        assertEquals(setOf("codex"), repository.refreshableAgents(scope, "mac"))

        val refresh = CreationAgentRefresh(repository, scope)
        val pending = async { refresh.refresh(agent) }
        reading.await()
        assertEquals(agent, refresh.running)
        assertTrue(probes.single().readModelOptions)
        refresh.onProgress(RuntimeEvent.ProviderRefreshProgress("mac", "other", "Other", 1, 2))
        assertNull(refresh.progress)
        val frame = RuntimeEvent.ProviderRefreshProgress("mac", "codex", "GPT-6", 3, 40)
        refresh.onProgress(frame)
        assertEquals(frame, refresh.progress)
        assertNull("a second tap waits for the first", refresh.refresh(agent))
        current = fresh
        finish.complete(ProviderProbe(true, false, ProviderCapabilities()))
        assertEquals(fresh, pending.await())
        assertEquals(1, probes.size)
        assertNull(refresh.running); assertNull(refresh.progress)
        assertEquals(CreationAgentRefresh.Outcome.Done("codex"), refresh.outcome)
        owner.clear()
    }

    @Test fun agentRefreshReportsSignInAndFailuresWithoutReplacingChoices() = runTest {
        val scope = RuntimeScope("account", "workspace")
        val agent = CreationAgent("codex", "Codex", "mac", "builtin", "codex")
        var reply: () -> ProviderProbe = { ProviderProbe(false, true, ProviderCapabilities()) }
        val service = object : CreationService {
            override suspend fun options(scope: RuntimeScope, projectId: String?): CreationOptions = error("choices must not be reread")
            override suspend fun refreshAgent(scope: RuntimeScope, machineId: String, agentConfigId: String) = reply()
        }
        val refresh = CreationAgentRefresh(service, scope)
        assertNull(refresh.refresh(agent))
        assertEquals(CreationAgentRefresh.Outcome.AuthRequired("codex"), refresh.outcome)
        reply = { throw RuntimeException(RuntimeFault("machine_unavailable", RuntimeErrorCategory.BUSINESS)) }
        assertNull(refresh.refresh(agent))
        assertEquals(CreationAgentRefresh.Outcome.Failed("codex", "machine_unavailable"), refresh.outcome)
        reply = { ProviderProbe(false, false, ProviderCapabilities()) }
        assertNull(refresh.refresh(agent))
        assertEquals(CreationAgentRefresh.Outcome.Failed("codex", "provider_refresh_failed"), refresh.outcome)
        assertNull(refresh.running)
    }
}
