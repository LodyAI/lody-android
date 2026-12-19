package app.lody.android.create

import app.lody.android.cloud.CloudMachinesRepository
import app.lody.android.cloud.mergeReadyCloudCreationOptions
import app.lody.android.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*

interface CreationOptionsStore {
    suspend fun readBranches(scope: RuntimeScope, repo: String): BranchCache? = null
    suspend fun writeBranches(scope: RuntimeScope, repo: String, page: BranchPage) {}
    suspend fun selectBranch(scope: RuntimeScope, repo: String, name: String) {}

    suspend fun readRunConfigs(scope: RuntimeScope): RunConfigPrefs? = null
    suspend fun writeRunConfigs(scope: RuntimeScope, value: RunConfigPrefs) {}

    suspend fun readOptions(scope: RuntimeScope, projectId: String?): CreationOptions?
    suspend fun writeOptions(scope: RuntimeScope, projectId: String?, options: CreationOptions)

    suspend fun readRoles(scope: RuntimeScope): List<AgentRole>? = null
    suspend fun writeRoles(scope: RuntimeScope, roles: List<AgentRole>) {}
}

interface CreationService {
    suspend fun refreshCapability(scope: RuntimeScope, agentConfigId: String) {}
    /**
     * The computer's agents this account may refresh from new chat (owned, online, not awaiting
     * review, not read-only); null where unknown, which hides the action.
     */
    suspend fun refreshableAgents(scope: RuntimeScope, machineId: String): Set<String>? = null
    /** Settings › Agents' refresh: forces the agent's capabilities on its computer and reads every model's options. */
    suspend fun refreshAgent(scope: RuntimeScope, machineId: String, agentConfigId: String): ProviderProbe = error("provider_probe_unavailable")
    /** The model each running [refreshAgent] is reading. */
    fun agentRefreshProgress(scope: RuntimeScope): Flow<RuntimeEvent.ProviderRefreshProgress> = emptyFlow()
    fun observeOptions(scope: RuntimeScope): Flow<CreationOptions?> = flow { emit(options(scope, null)) }
    fun observePresence(scope: RuntimeScope): Flow<MachinePresenceInfo> = emptyFlow()
    fun observeRoles(scope: RuntimeScope): Flow<List<AgentRole>?> = flow { emit(roles(scope)) }
    fun observeMcpCatalog(scope: RuntimeScope): Flow<McpCatalog?> = flow { emit(mcpCatalog(scope)) }
    suspend fun cachedBranches(scope: RuntimeScope, repo: String): BranchCache? = null
    suspend fun branches(scope: RuntimeScope, repo: String, page: Int): BranchPage = error("branches_unavailable")
    /** Workspace-connected GitHub repositories for the full project picker; null when unconfigured. */
    suspend fun repositories(scope: RuntimeScope): List<CatalogProject>? = null
    /** A local project's branches, the worktree base choices; [cursor] is the previous page's token. */
    suspend fun localBranches(scope: RuntimeScope, machineId: String, localProjectId: String, cursor: String? = null): BranchPage = error("branches_unavailable")
    suspend fun cacheBranches(scope: RuntimeScope, repo: String, page: BranchPage) {}
    suspend fun selectBranch(scope: RuntimeScope, repo: String, name: String) {}

    suspend fun cachedOptions(scope: RuntimeScope, projectId: String?): CreationOptions? = null
    suspend fun cachedRoles(scope: RuntimeScope): List<AgentRole>? = null
    /** The last selection per computer and recently used configurations (device-local). */
    suspend fun runConfigs(scope: RuntimeScope): RunConfigPrefs? = null
    suspend fun saveRunConfigs(scope: RuntimeScope, value: RunConfigPrefs) {}
    /** The workspace's Agent Roles for the Role row; none where there is no runtime. */
    suspend fun roles(scope: RuntimeScope): List<AgentRole> = emptyList()
    /** The workspace's MCP servers and per-project default selections; empty where there is no runtime. */
    suspend fun mcpCatalog(scope: RuntimeScope): McpCatalog = McpCatalog()
    /** One mention category for the composer's @ panel; none where there is no runtime. */
    suspend fun mentions(scope: RuntimeScope, category: String, source: MentionSource): MentionCatalogPage = MentionCatalogPage(emptyList())
    /** The workspace's multi-repository projects for the picker; none without a runtime. */
    suspend fun projectGroups(scope: RuntimeScope): List<ProjectGroup> = emptyList()
    /** Team-sharing visibility for local projects on other members' computers; null when unavailable. */
    suspend fun projectVisibility(scope: RuntimeScope): CreateProjectVisibility? = null
    /** A prompt shortcut's body ({prompt, mentions}) for the composer; none without a runtime. */
    suspend fun shortcut(scope: RuntimeScope, id: String): org.json.JSONObject = throw IllegalStateException("shortcut_unavailable")
    suspend fun options(scope: RuntimeScope, projectId: String?): CreationOptions
    /** Schedule targets: the agents of every readable computer, online or not (a schedule runs later, as on Web). */
    suspend fun scheduleOptions(scope: RuntimeScope): CreationOptions = options(scope, null)
}

/** Uses the existing verified account/workspace lease; never retries a mutation. */
class CreateSessionRepository(
    private val owner: RuntimeOwner,
    private val store: CreationOptionsStore,
    private val branchLoader: suspend (RuntimeScope, String, Int) -> BranchPage = { _, _, _ -> error("branches_unavailable") },
    private val repositoryLoader: (suspend (RuntimeScope) -> List<CatalogProject>)? = null,
    private val projectVisibilityLoader: (suspend (RuntimeScope) -> CreateProjectVisibility?)? = null,
    private val cloudMachinesProvider: () -> CloudMachinesRepository? = { null },
) : CreationService {
    override suspend fun refreshCapability(scope: RuntimeScope, agentConfigId: String) {
        owner.use(scope) { it.execute(RuntimeCommand.GetCreationOptions(null, agentConfigId)) }
    }
    override suspend fun refreshableAgents(scope: RuntimeScope, machineId: String): Set<String> =
        CreationAgentRefresh.refreshable(
            owner.use(scope) { (it.execute(RuntimeCommand.AgentProviders(ProviderAction.ListMachine(machineId))) as RuntimeResult.AgentProviders).value },
            machineId,
        )
    override suspend fun refreshAgent(scope: RuntimeScope, machineId: String, agentConfigId: String): ProviderProbe = owner.use(scope) {
        (it.execute(RuntimeCommand.ProviderProbe(machineId, agentConfigId, readModelOptions = true)) as RuntimeResult.ProviderProbe).value
    }
    override fun agentRefreshProgress(scope: RuntimeScope): Flow<RuntimeEvent.ProviderRefreshProgress> =
        owner.events.filter { it.scope == scope }.mapNotNull { it.event as? RuntimeEvent.ProviderRefreshProgress }
    override fun observePresence(scope: RuntimeScope): Flow<MachinePresenceInfo> =
        combine(owner.state, owner.presence) { owned, presence ->
            if (owned.scope == scope && owned.status.phase == RuntimePhase.READY) presence else MachinePresenceInfo()
        }.distinctUntilChanged()
    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    override fun observeOptions(scope: RuntimeScope): Flow<CreationOptions?> {
        val changes = owner.events.filter {
            it.scope == scope && it.generation == owner.state.value.status.generation &&
                (it.event is RuntimeEvent.Synced || it.event is RuntimeEvent.CreationChanged || it.event is RuntimeEvent.SyncFailed)
        }.map { Unit }
        val readiness = owner.state.map { Triple(it.scope, it.status.phase, it.status.generation) }.distinctUntilChanged().map { Unit }
        val cloudChanges = cloudMachinesProvider()?.observeDisplayInfo(scope.workspaceId)?.map { Unit } ?: emptyFlow()
        return merge(changes, readiness, cloudChanges).debounce(150).transformLatest {
            if (owner.state.value.scope != scope || owner.state.value.status.phase != RuntimePhase.READY) {
                emit(null)
                return@transformLatest
            }
            var attempt = 0
            while (true) {
                if (owner.state.value.scope != scope || owner.state.value.status.phase != RuntimePhase.READY) {
                    emit(null)
                    return@transformLatest
                }
                val loaded = try {
                    loadMergedOptions(scope, null)
                        .takeUnless { it.availability == "unknown" }
                }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    if (!error.isRetryableRead()) {
                        emit(null)
                        return@transformLatest
                    }
                    null
                }
                emit(loaded)
                val wait = if (loaded == null) ReadBackoffPolicy.TransientRead.delayMs(attempt++) else null
                if (wait == null) return@transformLatest
                delay(wait)
            }
        }.distinctUntilChanged().onEach { value ->
            if (value != null) {
                try { store.writeOptions(scope, null, value) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { }
            }
        }
    }
    override suspend fun cachedBranches(scope: RuntimeScope, repo: String) = store.readBranches(scope, repo)
    override suspend fun branches(scope: RuntimeScope, repo: String, page: Int) = branchLoader(scope, repo, page)
    override suspend fun repositories(scope: RuntimeScope): List<CatalogProject>? = repositoryLoader?.invoke(scope)
    override suspend fun projectVisibility(scope: RuntimeScope): CreateProjectVisibility? = projectVisibilityLoader?.invoke(scope)
    override suspend fun localBranches(scope: RuntimeScope, machineId: String, localProjectId: String, cursor: String?): BranchPage =
        BranchJson.page(owner.use(scope) {
            (it.execute(RuntimeCommand.LocalProjectBranches(machineId, localProjectId, cursor)) as RuntimeResult.LocalProjectBranches).value
        })
    override suspend fun cacheBranches(scope: RuntimeScope, repo: String, page: BranchPage) = store.writeBranches(scope, repo, page)
    override suspend fun selectBranch(scope: RuntimeScope, repo: String, name: String) = store.selectBranch(scope, repo, name)

    override suspend fun cachedOptions(scope: RuntimeScope, projectId: String?) = store.readOptions(scope, projectId)
    override suspend fun cachedRoles(scope: RuntimeScope) = store.readRoles(scope)
    override suspend fun runConfigs(scope: RuntimeScope) = store.readRunConfigs(scope)
    override suspend fun saveRunConfigs(scope: RuntimeScope, value: RunConfigPrefs) = store.writeRunConfigs(scope, value)
    override fun observeRoles(scope: RuntimeScope): Flow<List<AgentRole>?> = owner.observeAgentRoles(scope).onEach { value ->
        if (value != null) {
            try { store.writeRoles(scope, value) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
        }
    }
    override suspend fun roles(scope: RuntimeScope): List<AgentRole> = owner.use(scope) {
        val value = (it.execute(RuntimeCommand.ListAgentRoles) as RuntimeResult.Roles).value
        try { store.writeRoles(scope, value) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Disk failure must not hide live Roles. */ }
        value
    }
    override fun observeMcpCatalog(scope: RuntimeScope): Flow<McpCatalog?> = owner.observeMcpCatalog(scope)
    override suspend fun mcpCatalog(scope: RuntimeScope): McpCatalog = owner.use(scope) {
        (it.execute(RuntimeCommand.ListMcpCatalog) as RuntimeResult.McpCatalog).value
    }
    override suspend fun projectGroups(scope: RuntimeScope): List<ProjectGroup> = owner.use(scope) {
        (it.execute(RuntimeCommand.ListProjectGroups) as RuntimeResult.ProjectGroups).value
    }
    override suspend fun shortcut(scope: RuntimeScope, id: String): org.json.JSONObject = owner.use(scope) {
        (it.execute(RuntimeCommand.ShortcutBody(id)) as RuntimeResult.Shortcut).value
    }
    override suspend fun mentions(scope: RuntimeScope, category: String, source: MentionSource): MentionCatalogPage = owner.use(scope) {
        (it.execute(RuntimeCommand.MentionCatalog(category, source)) as RuntimeResult.Mentions).value
    }
    override suspend fun options(scope: RuntimeScope, projectId: String?): CreationOptions {
        val value = loadMergedOptions(scope, projectId)
        try { if (value.availability != "unknown") store.writeOptions(scope, projectId, value) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Disk failure must not hide live choices. */ }
        return value
    }

    private suspend fun loadMergedOptions(scope: RuntimeScope, projectId: String?): CreationOptions {
        val base = owner.use(scope) { (it.execute(RuntimeCommand.GetCreationOptions(projectId)) as RuntimeResult.Options).value }
        val cloudMachines = cloudMachinesProvider()
        cloudMachines?.updateRealOnlineMachineIds(scope.workspaceId, base.onlineMachineIds)
        if (base.availability == "unknown") return base
        val readyCloud = cloudMachines?.readyCloudMachineIds(scope.workspaceId).orEmpty()
        if (readyCloud.isEmpty()) return base
        val offline = try {
            owner.use(scope) {
                (it.execute(RuntimeCommand.GetCreationOptions(projectId, includeOffline = true)) as RuntimeResult.Options).value
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return base
        }
        return mergeReadyCloudCreationOptions(
            base = base,
            offline = offline,
            readyCloudMachineIds = readyCloud,
            realOnlineMachineIds = base.onlineMachineIds,
        )
    }
    override suspend fun scheduleOptions(scope: RuntimeScope): CreationOptions = owner.use(scope) {
        (it.execute(RuntimeCommand.GetCreationOptions(null, includeOffline = true)) as RuntimeResult.Options).value
    }
}

@OptIn(FlowPreview::class)
internal fun RuntimeOwner.observeAgentRoles(scope: RuntimeScope): Flow<List<AgentRole>?> {
    val changes = events.filter {
        it.scope == scope && it.generation == state.value.status.generation &&
            (it.event is RuntimeEvent.Synced || it.event is RuntimeEvent.RolesChanged || it.event is RuntimeEvent.CreationChanged)
    }.map { Unit }
    val readiness = state.map { Triple(it.scope, it.status.phase, it.status.generation) }.distinctUntilChanged().map { Unit }
    return merge(changes, readiness).debounce(150).map {
        if (state.value.scope != scope || state.value.status.phase != RuntimePhase.READY) null
        else try {
            use(scope) { (it.execute(RuntimeCommand.ListAgentRoles) as RuntimeResult.Roles).value }
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }.distinctUntilChanged()
}

@OptIn(FlowPreview::class)
internal fun RuntimeOwner.observeMcpCatalog(scope: RuntimeScope): Flow<McpCatalog?> {
    val changes = events.filter {
        it.scope == scope && it.generation == state.value.status.generation &&
            (it.event is RuntimeEvent.Synced || it.event is RuntimeEvent.McpCatalogChanged || it.event is RuntimeEvent.CreationChanged)
    }.map { Unit }
    val readiness = state.map { Triple(it.scope, it.status.phase, it.status.generation) }.distinctUntilChanged().map { Unit }
    return merge(changes, readiness).debounce(150).map {
        if (state.value.scope != scope || state.value.status.phase != RuntimePhase.READY) null
        else try {
            use(scope) { (it.execute(RuntimeCommand.ListMcpCatalog) as RuntimeResult.McpCatalog).value }
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }.distinctUntilChanged()
}
