package app.lody.android.home

import androidx.compose.runtime.*
import app.lody.android.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface AgentProviderService {
    fun changes(scope: RuntimeScope): Flow<String> = emptyFlow()
    fun progress(scope: RuntimeScope): Flow<RuntimeEvent.ProviderProgress> = emptyFlow()
    suspend fun detail(scope: RuntimeScope, machineId: String, id: String): ProviderDetail = error("provider_detail_unavailable")
    suspend fun probe(scope: RuntimeScope, machineId: String, id: String): ProviderProbe = error("provider_probe_unavailable")
    /** Refreshes the provider and reads every model's options; [refreshProgress] names each model. */
    suspend fun refreshModels(scope: RuntimeScope, machineId: String, id: String): ProviderProbe = probe(scope, machineId, id)
    fun refreshProgress(scope: RuntimeScope): Flow<RuntimeEvent.ProviderRefreshProgress> = emptyFlow()
    suspend fun operation(scope: RuntimeScope, machineId: String, id: String?, action: String, cliType: String? = null, agentType: String? = null): ProviderOperation = error("provider_operation_unavailable")
    suspend fun auth(scope: RuntimeScope, request: ProviderAuthRequest): ProviderAuthState = error("provider_auth_unavailable")
    suspend fun perform(scope: RuntimeScope, action: ProviderAction): AgentProviders
}
class RuntimeAgentProviderService(private val owner: RuntimeOwner) : AgentProviderService {
    override fun changes(scope: RuntimeScope): Flow<String> = owner.events.filter { it.scope == scope }.mapNotNull { (it.event as? RuntimeEvent.ProvidersChanged)?.machineId }
    override fun progress(scope: RuntimeScope): Flow<RuntimeEvent.ProviderProgress> = owner.events.filter { it.scope == scope }.mapNotNull { it.event as? RuntimeEvent.ProviderProgress }
    override suspend fun detail(scope: RuntimeScope, machineId: String, id: String) = owner.use(scope) { (it.execute(RuntimeCommand.ProviderDetail(machineId, id)) as RuntimeResult.ProviderDetail).value }
    override suspend fun probe(scope: RuntimeScope, machineId: String, id: String) = owner.use(scope) { (it.execute(RuntimeCommand.ProviderProbe(machineId, id)) as RuntimeResult.ProviderProbe).value }
    override suspend fun refreshModels(scope: RuntimeScope, machineId: String, id: String) = owner.use(scope) {
        (it.execute(RuntimeCommand.ProviderProbe(machineId, id, readModelOptions = true)) as RuntimeResult.ProviderProbe).value
    }
    override fun refreshProgress(scope: RuntimeScope): Flow<RuntimeEvent.ProviderRefreshProgress> =
        owner.events.filter { it.scope == scope }.mapNotNull { it.event as? RuntimeEvent.ProviderRefreshProgress }
    override suspend fun operation(scope: RuntimeScope, machineId: String, id: String?, action: String, cliType: String?, agentType: String?) = owner.use(scope) { (it.execute(RuntimeCommand.ProviderOperation(machineId, id, action, cliType, agentType)) as RuntimeResult.ProviderOperation).value }
    override suspend fun auth(scope: RuntimeScope, request: ProviderAuthRequest) = owner.use(scope) { (it.execute(RuntimeCommand.ProviderAuth(request)) as RuntimeResult.ProviderAuth).value }
    override suspend fun perform(scope: RuntimeScope, action: ProviderAction): AgentProviders = owner.use(scope) {
        (it.execute(RuntimeCommand.AgentProviders(action)) as RuntimeResult.AgentProviders).value
    }
}

internal data class ProviderRowActions(
    val refreshVisible: Boolean,
    val refreshEnabled: Boolean,
    val refreshing: Boolean,
    val menuVisible: Boolean,
    val menuEnabled: Boolean,
)

/** One provider on one machine; refreshes and quota reads are deduplicated per key. */
internal fun providerKey(machineId: String, id: String) = "$machineId\u0000$id"

/** Why this device cannot change a machine's Agents, in desktop's order (`agent-management.ts`). */
internal enum class AgentMachineBlock { NotOwner, Outdated, Offline, Encrypted }

/**
 * Not the owner, then an outdated machine, then offline (a ready cloud machine counts as online, as it wakes
 * on demand), then an encrypted workspace this app cannot reach. A display verdict only; it grants nothing.
 */
internal fun agentMachineBlock(machine: ProviderMachine, readyCloudIds: Set<String>): AgentMachineBlock? = when {
    machine.agentBlock == "not-owner" -> AgentMachineBlock.NotOwner
    machine.agentBlock == "outdated" -> AgentMachineBlock.Outdated
    machine.readOnly && machine.agentBlock == null -> AgentMachineBlock.NotOwner
    !machine.online && machine.id !in readyCloudIds -> AgentMachineBlock.Offline
    machine.agentBlock == "encrypted" -> AgentMachineBlock.Encrypted
    else -> null
}

/** What a refresh of models and modes came to, for its toast. */
internal sealed interface ProviderRefreshOutcome {
    data object Refreshed : ProviderRefreshOutcome
    data object SignIn : ProviderRefreshOutcome
    /** The machine answered but listed no models. */
    data object EmptyCatalog : ProviderRefreshOutcome
    data class Failed(val code: String) : ProviderRefreshOutcome
}

/**
 * Desktop `hasEmptyModelSelectOption`: the agent offers a model selector (`category == "model"`) but listed no
 * models; an agent with no model selector is not empty (iOS `emptyCatalog`).
 */
internal fun emptyModelCatalog(capabilities: ProviderCapabilities): Boolean =
    capabilities.options.any { it.type == "select" && it.category == "model" && it.choices.isEmpty() }

/** The list as it may be kept on disk: launch commands and arguments can carry credentials. */
internal fun cacheableProviders(value: AgentProviders): AgentProviders =
    value.copy(authRequired = false, providers = value.providers.map { it.copy(command = "", args = emptyList()) })

/**
 * Machine presence changed, including becoming unknown (null) and known again after a reconnect. The Agents list
 * carries each machine's online state, so it is read again then; workspace sync may stay live while only presence
 * moves (desktop reads the current `onlineMachineIds`).
 */
internal fun machinePresenceChanged(previous: Set<String>?, next: Set<String>?): Boolean = previous != next

internal fun providerRefreshOutcome(probe: ProviderProbe?, failureCode: String?, readModelOptions: Boolean): ProviderRefreshOutcome = when {
    probe == null -> ProviderRefreshOutcome.Failed(failureCode ?: "provider_refresh_failed")
    probe.authRequired -> ProviderRefreshOutcome.SignIn
    !probe.success -> ProviderRefreshOutcome.Failed("provider_refresh_failed")
    readModelOptions && emptyModelCatalog(probe.capabilities) -> ProviderRefreshOutcome.EmptyCatalog
    else -> ProviderRefreshOutcome.Refreshed
}

/**
 * Desktop `use-provider-refresh.tsx` toast: "Refreshed {{name}}", or "Failed to refresh {{agent}}" with the reason
 * and, when the machine had read this provider's models before, when that previous list was cached.
 */
internal data class ProviderRefreshMessage(val success: Boolean, val reason: Int?, val previousReadAt: Long?)

internal fun providerRefreshMessage(outcome: ProviderRefreshOutcome, previousReadAt: Long?): ProviderRefreshMessage = when (outcome) {
    ProviderRefreshOutcome.Refreshed -> ProviderRefreshMessage(true, null, null)
    ProviderRefreshOutcome.SignIn -> ProviderRefreshMessage(false, app.lody.android.R.string.settings_agent_refresh_sign_in, previousReadAt)
    ProviderRefreshOutcome.EmptyCatalog -> ProviderRefreshMessage(false, app.lody.android.R.string.settings_agent_refresh_empty_catalog, previousReadAt)
    is ProviderRefreshOutcome.Failed -> ProviderRefreshMessage(false, providerErrorRes(outcome.code), previousReadAt)
}

/** Providers whose quota the page re-reads by itself, as desktop's `use-provider-quota-refresh.ts` does. */
internal fun quotaAutoRefreshTargets(live: Boolean, machine: ProviderMachine?, providers: List<AgentProvider>, readyCloudIds: Set<String>): List<AgentProvider> =
    if (!live || machine == null || agentMachineBlock(machine, readyCloudIds) != null) emptyList()
    else providers.filter { it.machineId == machine.id && it.quotaRefreshable && !it.needsReview && !it.readOnly }

/** One screen/scope owns reads; writes are never replayed, and stale display never grants editing. */
internal class AgentSettingsState(
    private val service: AgentProviderService,
    private val scope: RuntimeScope,
    private val store: SettingsSnapshotStore? = null,
) {
    private val operations = Mutex()
    /** The last accepted list for this scope shows at once; it never grants editing ([live]). */
    var snapshot by mutableStateOf(remembered?.takeIf { it.first == scope }?.second); private set
    var busy by mutableStateOf(false); private set
    var live by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var authRequired by mutableStateOf(false); private set
    /** Providers ([providerKey]) whose models are being read; rows refresh in parallel. */
    var refreshingKeys by mutableStateOf<Set<String>>(emptySet()); private set
    /** The model each refreshing provider is reading right now, once the machine names one. */
    var refreshProgress by mutableStateOf<Map<String, RuntimeEvent.ProviderRefreshProgress>>(emptyMap()); private set
    private val quotaInFlight = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    fun isRefreshing(provider: AgentProvider) = providerKey(provider.machineId, provider.id) in refreshingKeys
    fun progressFor(provider: AgentProvider) = refreshProgress[providerKey(provider.machineId, provider.id)]
    fun onRefreshProgress(progress: RuntimeEvent.ProviderRefreshProgress) {
        val key = providerKey(progress.machineId, progress.id)
        if (key in refreshingKeys) refreshProgress = refreshProgress + (key to progress)
    }
    var readyCloudIds: Set<String> = emptySet()

    /** Restores the persisted display snapshot when nothing is in memory yet; never marks [live]. */
    suspend fun restore() {
        if (store == null || snapshot != null || live) return
        val cached = try { store.readSettings(scope, CACHE_KIND) }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null } ?: return
        val decoded = try { AgentProviderJson.result(cached) } catch (_: Exception) { return }
        if (snapshot == null && !live) snapshot = decoded.copy(authRequired = false)
    }

    /**
     * Refreshes one provider (every model's options with [readModelOptions]), then reads its machine's list
     * again. One refresh per provider at a time; null when one is already running. Never replayed.
     */
    suspend fun refreshModels(provider: AgentProvider, readModelOptions: Boolean = true): Pair<ProviderRefreshOutcome, ProviderProbe?>? {
        if (!live) return null
        val key = providerKey(provider.machineId, provider.id)
        if (key in refreshingKeys) return null
        refreshingKeys = refreshingKeys + key
        var failure: String? = null
        val result = try {
            if (readModelOptions) service.refreshModels(scope, provider.machineId, provider.id)
            else service.probe(scope, provider.machineId, provider.id)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            failure = (error as? app.lody.android.runtime.RuntimeException)?.fault?.code ?: "provider_refresh_failed"
            null
        } finally {
            refreshingKeys = refreshingKeys - key
            refreshProgress = refreshProgress - key
        }
        refresh(provider.machineId)
        return providerRefreshOutcome(result, failure, readModelOptions) to result
    }

    /** Asks the machine to re-read one provider's quota; one request per provider at a time, failures silent. */
    suspend fun refreshQuota(provider: AgentProvider): Boolean {
        val key = providerKey(provider.machineId, provider.id)
        if (!quotaInFlight.add(key)) return false
        return try {
            service.operation(scope, provider.machineId, provider.id, "rate-limits-refresh", provider.cliType, provider.agentType).success
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
        finally { quotaInFlight.remove(key) }
    }

    suspend fun refresh(machineId: String? = null) = operations.withLock {
        busy = true
        try {
            val result = service.perform(scope, machineId?.let { ProviderAction.ListMachine(it) } ?: ProviderAction.List)
            merge(result, machineId)
            live = true; error = null
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { live = false; error = "provider_load_failed" }
        finally { busy = false }
    }
    fun rowActions(
        machine: ProviderMachine?,
        provider: AgentProvider,
        readyCloudIds: Set<String> = this.readyCloudIds,
    ): ProviderRowActions {
        // A blocked machine shows its providers read-only: no refresh and no menu.
        val open = live && machine != null && agentMachineBlock(machine, readyCloudIds) == null && !provider.readOnly
        val refreshing = isRefreshing(provider)
        val refreshVisible = open && !provider.needsReview
        return ProviderRowActions(
            refreshVisible = refreshVisible,
            refreshEnabled = refreshVisible && !refreshing,
            refreshing = refreshing,
            menuVisible = open,
            menuEnabled = open && !refreshing,
        )
    }
    fun canManage(machine: ProviderMachine?, readyCloudIds: Set<String> = this.readyCloudIds) =
        live && !busy && machine != null && !machine.readOnly && (machine.online || machine.id in readyCloudIds)
    /** Adding, editing and removing Agents or their setups; the machine may refuse these though it is online. */
    fun canChange(machine: ProviderMachine?, readyCloudIds: Set<String> = this.readyCloudIds) =
        canManage(machine, readyCloudIds) && machine?.agentBlock == null
    suspend fun perform(action: ProviderAction): Boolean {
        if (busy || !live || action == ProviderAction.List) return false
        val machineId = when (action) {
            is ProviderAction.Save -> action.machineId
            is ProviderAction.Delete -> action.base.machineId
            is ProviderAction.Refresh -> action.base.machineId
            is ProviderAction.RetrySetup -> action.setup.machineId
            is ProviderAction.DeleteSetup -> action.setup.machineId
            ProviderAction.List, is ProviderAction.ListMachine -> return false
        }
        val target = snapshot?.machines?.find { it.id == machineId }
        if (!(if (action is ProviderAction.Refresh) canManage(target) else canChange(target))) return false
        if (!operations.tryLock()) return false
        busy = true; error = null
        val previous = snapshot
        // Deletions leave the list at once and come back if the write fails.
        when (action) {
            is ProviderAction.Delete -> snapshot = previous?.copy(providers = previous.providers.filterNot { it.id == action.base.id && it.machineId == machineId })
            is ProviderAction.DeleteSetup -> snapshot = previous?.copy(setups = previous.setups.filterNot { it.id == action.setup.id && it.machineId == machineId })
            else -> Unit
        }
        try {
            val result = service.perform(scope, action)
            authRequired = result.authRequired
            merge(result, machineId)
            live = true
            return true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            snapshot = previous
            live = false
            error = (failure as? app.lody.android.runtime.RuntimeException)?.fault?.code ?: "provider_write_unknown"
            return false
        } finally { busy = false; operations.unlock() }
    }
    private suspend fun merge(result: AgentProviders, machineId: String?) {
        snapshot = if (machineId == null) result else {
            val retained = result.machines.map { it.id }.toSet() - machineId
            result.copy(
                providers = snapshot?.providers.orEmpty().filter { it.machineId in retained } + result.providers.filter { it.machineId == machineId },
                setups = snapshot?.setups.orEmpty().filter { it.machineId in retained } + result.setups.filter { it.machineId == machineId },
            )
        }
        val accepted = snapshot!!.copy(authRequired = false)
        remembered = scope to accepted
        if (store != null) {
            try { store.writeSettings(scope, CACHE_KIND, AgentProviderJson.encode(cacheableProviders(accepted))) }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { /* Only the cache is lost. */ }
        }
    }

    private companion object {
        /** Process memory only (one scope): reopening the page shows the last list while it refreshes. */
        @Volatile var remembered: Pair<RuntimeScope, AgentProviders>? = null
        /** Persisted with the other settings snapshots (display only; cleared on sign-out). */
        const val CACHE_KIND = "agent-providers"
    }

}
