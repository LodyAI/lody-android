package app.lody.android.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.lody.android.ConfirmedActions
import app.lody.android.rememberConfirmedActions
import app.lody.android.R
import app.lody.android.create.CreationService
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LodyDropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem
import app.lody.android.designsystem.LodyMenuIcon
import app.lody.android.designsystem.LodyMenuIcons
import app.lody.android.designsystem.LodySettingsSwitch
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.LodyGlassButtonRole
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodyGlassPageHeader
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodyRoundGlassButton
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyBackdropSource
import app.lody.android.designsystem.lodyFloatingCapsule
import app.lody.android.designsystem.lodyFloatingSurface
import app.lody.android.designsystem.rememberLodyBackdrop
import app.lody.android.navigation.BackGestureContent
import app.lody.android.navigation.pushTransition
import app.lody.android.navigation.rememberBackGesture
import app.lody.android.runtime.ProjectDefaultMcpState
import app.lody.android.runtime.ProjectGroup
import app.lody.android.runtime.ProjectHistoryItem
import app.lody.android.runtime.ProjectHistoryItemStatus
import app.lody.android.runtime.ProjectHistoryProviderState
import app.lody.android.runtime.ProjectSettingsAction
import app.lody.android.runtime.ProjectSettingsOutcome
import app.lody.android.runtime.RuntimeCommand
import app.lody.android.runtime.RuntimeOwner
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.WorktreeScriptConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.Duration

interface ProjectSettingsService {
    suspend fun perform(scope: RuntimeScope, action: ProjectSettingsAction): ProjectSettingsOutcome
}

internal class RuntimeProjectSettingsService(private val owner: RuntimeOwner) : ProjectSettingsService {
    override suspend fun perform(scope: RuntimeScope, action: ProjectSettingsAction): ProjectSettingsOutcome =
        owner.use(scope) {
            (it.execute(RuntimeCommand.ProjectSettings(action)) as RuntimeResult.ProjectSettings).value
        }
}

internal sealed interface ProjectTarget {
    data class Local(
        val machineId: String,
        val machineName: String,
        val machineOs: String,
        val online: Boolean?,
        val localProjectId: String,
        val name: String,
        val rootPath: String,
        val owned: Boolean,
        val sharedCloud: Boolean = false,
        val visibilityRow: VisibilityRow?,
        val conversationCount: Int,
    ) : ProjectTarget {
        val canManageResources: Boolean get() = owned || sharedCloud
        /** The path is empty when the machine's catalog has no such project, so there is no name to write. */
        val canRename: Boolean get() = canManageResources && rootPath.isNotEmpty()
    }

    data class Github(val repo: GitHubProjectItem) : ProjectTarget

    val title: String
        get() = when (this) {
            is Local -> name
            is Github -> repo.name.ifEmpty { repo.repoFullName }
        }

    val location: String
        get() = when (this) {
            is Local -> if (canManageResources) rootPath else ""
            is Github -> repo.repoFullName
        }
}

private sealed interface ProjectRoute {
    val depth: Int

    data object List : ProjectRoute { override val depth = 0 }
    data class GroupDetail(val groupId: String) : ProjectRoute { override val depth = 1 }
    data class Detail(val key: ProjectTargetKey) : ProjectRoute { override val depth = 1 }
    data class Worktree(val key: ProjectTargetKey) : ProjectRoute { override val depth = 2 }
    data class DefaultMcp(val key: ProjectTargetKey) : ProjectRoute { override val depth = 2 }
    data class HistorySync(val machineId: String, val localProjectId: String) : ProjectRoute { override val depth = 2 }
}

private sealed interface ProjectTargetKey {
    data class Local(val machineId: String, val localProjectId: String) : ProjectTargetKey {
        /** The project's id in the catalog. */
        val projectId: String get() = "$machineId:local:$localProjectId"
    }
    data class Github(val repoFullName: String) : ProjectTargetKey
}

internal object ProjectSettingsHelpers {
    fun pathTail(path: String): String {
        val parts = path.split('/', '\\').filter { it.isNotEmpty() }
        return if (parts.size <= 2) path else parts.takeLast(2).joinToString("/")
    }

    fun scriptSetsEphemeralEnv(shell: String, script: String): Boolean {
        if (script.isEmpty()) return false
        return if (shell == "powershell") {
            Regex("\\\$env:[A-Za-z_]\\w*\\s*=").containsMatchIn(script) ||
                Regex("""\[Environment\]::SetEnvironmentVariable""", RegexOption.IGNORE_CASE).containsMatchIn(script)
        } else {
            Regex("""(^|[\n;&|])\s*export\s+[A-Za-z_]""").containsMatchIn(script)
        }
    }

    fun worktreePlaceholder(shell: String, phase: String): String =
        if (phase == "cleanup") {
            if (shell == "powershell") "Remove-Item -Recurse -Force node_modules -ErrorAction SilentlyContinue"
            else "rm -rf node_modules"
        } else {
            if (shell == "powershell") "Copy-Item .env.example .env\npnpm install"
            else "cp .env.example .env\npnpm install"
        }

    fun relativeTimeShort(iso: String?): String {
        if (iso.isNullOrBlank()) return ""
        return try {
            val instant = Instant.parse(iso)
            val secs = Duration.between(instant, Instant.now()).seconds.coerceAtLeast(0)
            when {
                secs < 60 -> "${secs}s"
                secs < 3600 -> "${secs / 60}m"
                secs < 86400 -> "${secs / 3600}h"
                secs < 86400 * 30 -> "${secs / 86400}d"
                else -> "${secs / (86400 * 30)}mo"
            }
        } catch (_: Exception) {
            ""
        }
    }
}

/** A name shown before the catalog carries it; a catalog name other than [base] means it moved on. */
private data class PendingProjectName(val name: String, val base: String, val id: Int, val saved: Boolean = false)

private data class ProjectRenameDraft(val key: ProjectTargetKey.Local, val typed: String? = null)

@Composable
internal fun ProjectsSettingsHost(
    home: ChatListUiState,
    creationService: CreationService?,
    scope: RuntimeScope?,
    visibilityService: ProjectVisibilityService?,
    projectSettingsService: ProjectSettingsService?,
    store: SettingsSnapshotStore?,
    onBack: () -> Unit,
) {
    val tasks = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val confirmed = rememberConfirmedActions(snackbar)
    val deletedMsg = stringResource(R.string.project_settings_delete_requested)
    var groups by remember(scope) { mutableStateOf<List<ProjectGroup>?>(null) }
    var groupsFailed by remember(scope) { mutableStateOf(false) }
    var groupsLoading by remember(scope) { mutableStateOf(false) }
    var pulling by remember { mutableStateOf(false) }
    var query by remember(scope) { mutableStateOf("") }
    var route by remember(scope) { mutableStateOf<ProjectRoute>(ProjectRoute.List) }
    var onlineMachines by remember(scope) { mutableStateOf<Set<String>?>(null) }

    // Per-project cached detail summaries for Level 2 badges
    var mcpStateByKey by remember(scope) { mutableStateOf<Map<ProjectTargetKey, ProjectDefaultMcpState>>(emptyMap()) }
    var historyByKey by remember(scope) { mutableStateOf<Map<ProjectTargetKey, List<ProjectHistoryProviderState>>>(emptyMap()) }
    var localWorktreeCountByKey by remember(scope) { mutableStateOf<Map<ProjectTargetKey, Int>>(emptyMap()) }

    val visibility = remember(visibilityService, scope, store) {
        if (visibilityService != null && scope != null) ProjectVisibilityState(visibilityService, scope, store) else null
    }

    suspend fun refreshGroups() {
        if (creationService == null || scope == null) return
        groupsLoading = true
        try {
            val next = creationService.projectGroups(scope)
            groups = next
            groupsFailed = false
            ProjectGroupsCacheStore.write(store, scope, next)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            groupsFailed = true
        } finally {
            groupsLoading = false
        }
    }

    LaunchedEffect(creationService, scope) {
        if (scope != null && groups == null) {
            ProjectGroupsCacheStore.read(store, scope)?.let { cached -> if (groups == null) groups = cached }
        }
        refreshGroups()
    }
    LaunchedEffect(visibility) { visibility?.restore(); visibility?.refresh() }
    LaunchedEffect(creationService, scope) {
        if (creationService == null || scope == null) return@LaunchedEffect
        try {
            creationService.observeOptions(scope).collect { onlineMachines = it?.onlineMachineIds }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            onlineMachines = null
        }
    }

    // Names still being saved show at once in the list and the open project.
    var pendingNames by remember(scope) { mutableStateOf<Map<ProjectTargetKey.Local, PendingProjectName>>(emptyMap()) }
    var renaming by remember(scope) { mutableStateOf<ProjectRenameDraft?>(null) }
    val renameOrder = remember(scope) { Mutex() }
    var renameCount by remember(scope) { mutableStateOf(0) }
    val renameFailMsg = stringResource(R.string.project_settings_rename_failed)
    val renameEditLabel = stringResource(R.string.settings_agent_edit)
    val catalog = home.snapshot
    LaunchedEffect(catalog, pendingNames) {
        if (pendingNames.isEmpty()) return@LaunchedEffect
        val names = catalog?.projects.orEmpty().associate { it.id to it.name }
        val left = pendingNames.filter { (key, pending) -> !pending.saved || names[key.projectId] == pending.base }
        if (left.size != pendingNames.size) pendingNames = left
    }
    @Suppress("NAME_SHADOWING")
    val home = remember(home, pendingNames) {
        val snapshot = home.snapshot
        if (snapshot == null || pendingNames.isEmpty()) home
        else {
            val names = pendingNames.entries.associate { (key, pending) -> key.projectId to pending.name }
            home.copy(snapshot = snapshot.copy(projects = snapshot.projects.map { project ->
                names[project.id]?.let { project.copy(name = it) } ?: project
            }))
        }
    }

    fun rename(key: ProjectTargetKey.Local, name: String) {
        if (projectSettingsService == null || scope == null) return
        val id = ++renameCount
        val base = catalog?.projects?.firstOrNull { it.id == key.projectId }?.name.orEmpty()
        pendingNames = pendingNames + (key to PendingProjectName(name, base, id))
        confirmed.run(
            failure = { renameFailMsg },
            action = renameEditLabel,
            onAction = { if (renaming == null) renaming = ProjectRenameDraft(key, name) },
            // A newer rename of the same project keeps its own name on screen.
            onFailure = { if (pendingNames[key]?.id == id) pendingNames = pendingNames - key },
            onSuccess = {
                pendingNames[key]?.takeIf { it.id == id }?.let { pendingNames = pendingNames + (key to it.copy(saved = true)) }
            },
        ) {
            // Renames are saved in the order they were made.
            renameOrder.withLock {
                projectSettingsService.perform(scope, ProjectSettingsAction.RenameLocalProject(key.machineId, key.localProjectId, name))
            }
        }
    }

    val presence = onlineMachines.takeIf { home.sync == HomeSyncState.Live }
    val machineNames = home.snapshot?.machineNames.orEmpty()
    val machineOs = home.snapshot?.machineOs.orEmpty()
    val sessionCounts = remember(home.snapshot) {
        val counts = mutableMapOf<String, Int>()
        home.snapshot?.sessions.orEmpty().forEach { s ->
            if (!s.archived && s.projectId.isNotEmpty()) {
                counts[s.projectId] = (counts[s.projectId] ?: 0) + 1
            }
        }
        counts
    }

    fun resolveTarget(key: ProjectTargetKey): ProjectTarget? = when (key) {
        is ProjectTargetKey.Github -> {
            val repo = visibility?.snapshot?.githubRepos?.firstOrNull { it.repoFullName == key.repoFullName }
            repo?.let { ProjectTarget.Github(it) }
        }
        is ProjectTargetKey.Local -> {
            val projects = home.snapshot?.projects.orEmpty()
            val fullId = "${key.machineId}:local:${key.localProjectId}"
            val catalogProj = projects.firstOrNull { it.id == fullId }
            val effective = visibility?.snapshot?.effectiveRows(projects).orEmpty()
            val visRow = effective.firstOrNull { it.machineId == key.machineId && it.localProjectId == key.localProjectId }
            val owned = when {
                visRow != null -> visRow.ownerUserId == visibility?.snapshot?.userId
                visibility?.snapshot?.ownedMachineIds != null -> key.machineId in visibility.snapshot!!.ownedMachineIds!!
                else -> false
            }
            val sharedCloud = visibility?.snapshot?.isSharedCloudMachine(key.machineId) == true
            val title = catalogProj?.name?.ifEmpty { null } ?: key.localProjectId
            ProjectTarget.Local(
                machineId = key.machineId,
                machineName = machineNames[key.machineId]?.takeIf { it.isNotEmpty() } ?: key.machineId,
                machineOs = machineOs[key.machineId].orEmpty(),
                online = presence?.let { key.machineId in it },
                localProjectId = key.localProjectId,
                name = title,
                rootPath = if (owned || sharedCloud) catalogProj?.rootPath.orEmpty() else "",
                owned = owned,
                sharedCloud = sharedCloud,
                visibilityRow = visRow,
                conversationCount = sessionCounts[fullId] ?: 0,
            )
        }
    }

    fun parentOf(current: ProjectRoute): ProjectRoute? = when (current) {
        ProjectRoute.List -> null
        is ProjectRoute.GroupDetail -> ProjectRoute.List
        is ProjectRoute.Detail -> ProjectRoute.List
        is ProjectRoute.Worktree -> ProjectRoute.Detail(current.key)
        is ProjectRoute.DefaultMcp -> ProjectRoute.Detail(current.key)
        is ProjectRoute.HistorySync -> ProjectRoute.Detail(ProjectTargetKey.Local(current.machineId, current.localProjectId))
    }

    val backGesture = rememberBackGesture(
        enabled = route != ProjectRoute.List,
        pages = { parentOf(route)?.let { route to it } },
        onBack = { parentOf(route)?.let { route = it } },
    )

    val pageColor = LodyTheme.colors.bgGrouped
    Box(Modifier.fillMaxSize().background(pageColor)) {
        BackGestureContent(
            route,
            backGesture,
            isRoot = { it == ProjectRoute.List },
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { pushTransition(popping = targetState.depth < initialState.depth) },
            label = "projects-navigation",
        ) { current ->
            when (current) {
                ProjectRoute.List -> ProjectsListPage(
                    home = home,
                    visibility = visibility,
                    groups = groups,
                    groupsLoading = groupsLoading,
                    groupsFailed = groupsFailed,
                    presence = presence,
                    pulling = pulling,
                    query = query,
                    onQueryChange = { query = it },
                    onRefresh = {
                        tasks.launch {
                            pulling = true
                            try {
                                launch { visibility?.refresh() }
                                refreshGroups()
                            } finally {
                                pulling = false
                            }
                        }
                    },
                    onOpenLocal = { machineId, localId ->
                        route = ProjectRoute.Detail(ProjectTargetKey.Local(machineId, localId))
                    },
                    onRenameLocal = { machineId, localId ->
                        renaming = ProjectRenameDraft(ProjectTargetKey.Local(machineId, localId))
                    },
                    onOpenGithub = { repoFullName ->
                        route = ProjectRoute.Detail(ProjectTargetKey.Github(repoFullName))
                    },
                    onOpenGroup = { groupId ->
                        route = ProjectRoute.GroupDetail(groupId)
                    },
                    onBack = onBack,
                )

                is ProjectRoute.GroupDetail -> {
                    val group = groups?.firstOrNull { it.id == current.groupId }
                    if (group == null) {
                        LaunchedEffect(current) { if (route == current) route = ProjectRoute.List }
                        Box(Modifier.fillMaxSize().background(pageColor))
                    } else {
                        ProjectGroupDetailGlassPage(
                            group = group,
                            home = home,
                            machineNames = machineNames,
                            onBack = { route = ProjectRoute.List },
                        )
                    }
                }

                is ProjectRoute.Detail -> {
                    val target = resolveTarget(current.key)
                    if (target == null) {
                        LaunchedEffect(current) { if (route == current) route = ProjectRoute.List }
                        Box(Modifier.fillMaxSize().background(pageColor))
                    } else {
                        ProjectDetailPage(
                            target = target,
                            targetKey = current.key,
                            scope = scope,
                            visibility = visibility,
                            service = projectSettingsService,
                            mcpState = mcpStateByKey[current.key],
                            historyProviders = historyByKey[current.key],
                            localWorktreeCount = localWorktreeCountByKey[current.key],
                            snackbar = snackbar,
                            confirmed = confirmed,
                            onMcpLoaded = { mcpStateByKey = mcpStateByKey + (current.key to it) },
                            onHistoryLoaded = { historyByKey = historyByKey + (current.key to it) },
                            onRename = (current.key as? ProjectTargetKey.Local)?.let { key -> { renaming = ProjectRenameDraft(key) } },
                            onOpenWorktree = { route = ProjectRoute.Worktree(current.key) },
                            onOpenDefaultMcp = { route = ProjectRoute.DefaultMcp(current.key) },
                            onOpenHistorySync = {
                                if (target is ProjectTarget.Local) {
                                    route = ProjectRoute.HistorySync(target.machineId, target.localProjectId)
                                }
                            },
                            onDeleted = {
                                if (route == current) route = ProjectRoute.List
                                tasks.launch { snackbar.showSnackbar(deletedMsg) }
                                tasks.launch { visibility?.refresh() }
                            },
                            onBack = { route = ProjectRoute.List },
                        )
                    }
                }

                is ProjectRoute.Worktree -> {
                    val target = resolveTarget(current.key)
                    if (target == null) {
                        LaunchedEffect(current) { if (route == current) route = ProjectRoute.List }
                        Box(Modifier.fillMaxSize().background(pageColor))
                    } else {
                        ProjectWorktreePage(
                            target = target,
                            scope = scope,
                            visibility = visibility,
                            service = projectSettingsService,
                            snackbar = snackbar,
                            onLocalScriptsUpdated = { setup, cleanup ->
                                val count = (if (setup.isEmpty) 0 else 1) + (if (cleanup.isEmpty) 0 else 1)
                                localWorktreeCountByKey = localWorktreeCountByKey + (current.key to count)
                            },
                            onBack = { route = ProjectRoute.Detail(current.key) },
                        )
                    }
                }

                is ProjectRoute.DefaultMcp -> {
                    val target = resolveTarget(current.key)
                    if (target == null) {
                        LaunchedEffect(current) { if (route == current) route = ProjectRoute.List }
                        Box(Modifier.fillMaxSize().background(pageColor))
                    } else {
                        ProjectDefaultMcpPage(
                            target = target,
                            scope = scope,
                            service = projectSettingsService,
                            initialState = mcpStateByKey[current.key],
                            snackbar = snackbar,
                            onStateUpdated = { mcpStateByKey = mcpStateByKey + (current.key to it) },
                            onBack = { route = ProjectRoute.Detail(current.key) },
                        )
                    }
                }

                is ProjectRoute.HistorySync -> {
                    val key = ProjectTargetKey.Local(current.machineId, current.localProjectId)
                    val target = resolveTarget(key) as? ProjectTarget.Local
                    if (target == null) {
                        LaunchedEffect(current) { if (route == current) route = ProjectRoute.List }
                        Box(Modifier.fillMaxSize().background(pageColor))
                    } else {
                        ProjectHistorySyncPage(
                            target = target,
                            scope = scope,
                            service = projectSettingsService,
                            initialProviders = historyByKey[key],
                            snackbar = snackbar,
                            onProvidersUpdated = { historyByKey = historyByKey + (key to it) },
                            onBack = { route = ProjectRoute.Detail(key) },
                        )
                    }
                }
            }
        }
        SnackbarHost(
            snackbar,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = LodySpacing.md),
        )
    }

    renaming?.let { draft ->
        val target = resolveTarget(draft.key) as? ProjectTarget.Local
        if (target == null || !target.canRename) {
            LaunchedEffect(draft) { renaming = null }
        } else {
            RenameProjectDialog(
                current = target.name,
                rootPath = target.rootPath,
                typed = draft.typed,
                onDismiss = { renaming = null },
                onSave = { name ->
                    renaming = null
                    rename(draft.key, name)
                },
            )
        }
    }
}

// MARK: - Level 1: Searchable Projects List

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProjectsListPage(
    home: ChatListUiState,
    visibility: ProjectVisibilityState?,
    groups: List<ProjectGroup>?,
    groupsLoading: Boolean,
    groupsFailed: Boolean,
    presence: Set<String>?,
    pulling: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onOpenLocal: (machineId: String, localProjectId: String) -> Unit,
    onRenameLocal: (machineId: String, localProjectId: String) -> Unit,
    onOpenGithub: (repoFullName: String) -> Unit,
    onOpenGroup: (groupId: String) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val pageColor = colors.bgGrouped
    val backdrop = rememberLodyBackdrop(pageColor)
    val machineNames = home.snapshot?.machineNames.orEmpty()
    val needle = query.trim().lowercase()

    val machines = remember(visibility?.snapshot, home.snapshot, needle, machineNames) {
        val all = ProjectVisibilityModel.machines(visibility?.snapshot, home.snapshot)
        if (needle.isEmpty()) all
        else all.mapNotNull { machine ->
            val host = machineNames[machine.machineId].orEmpty()
            val matched = machine.items.filter { item ->
                item.title.lowercase().contains(needle) ||
                    item.path.orEmpty().lowercase().contains(needle) ||
                    host.lowercase().contains(needle)
            }
            if (matched.isEmpty()) null else machine.copy(items = matched)
        }
    }

    val filteredGroups = remember(groups, needle, machineNames) {
        val sorted = ProjectGroupsModel.sorted(groups.orEmpty())
        if (needle.isEmpty()) sorted
        else sorted.filter { g ->
            g.name.lowercase().contains(needle) ||
                g.members.any {
                    it.label.lowercase().contains(needle) ||
                        it.path.lowercase().contains(needle) ||
                        it.repoFullName.orEmpty().lowercase().contains(needle)
                }
        }
    }

    val filteredGithub = remember(visibility?.snapshot, needle) {
        val repos = visibility?.snapshot?.githubRepos.orEmpty()
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.repoFullName })
        if (needle.isEmpty()) repos
        else repos.filter {
            it.repoFullName.lowercase().contains(needle) || it.name.lowercase().contains(needle)
        }
    }

    val hasAnyMatches = machines.isNotEmpty() || filteredGroups.isNotEmpty() || filteredGithub.isNotEmpty()
    val isBusy = (groupsLoading || visibility?.loading == true || visibility?.writing == true) && !pulling

    CompositionLocalProvider(LocalLodyBackdrop provides backdrop, LocalLodyGlassPage provides pageColor) {
        Column(Modifier.fillMaxSize().background(pageColor)) {
            LodyGlassPageHeader(
                title = stringResource(R.string.settings_projects),
                backLabel = stringResource(R.string.settings_agent_back),
                onBack = onBack,
                pageColor = pageColor,
                trailing = {
                    if (isBusy) {
                        Box(Modifier.size(LodySize.controlMd), contentAlignment = Alignment.Center) {
                            LodyLoadingIndicator(Modifier.size(LodyIconSize.sm))
                        }
                    }
                },
            )
            // Floating glass search capsule
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.sm),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = LodySize.controlMd)
                        .lodyFloatingCapsule(fillAlpha = LodyOpacity.glassControlFill)
                        .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Icon(LodyIcons.Search, null, Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(
                                stringResource(R.string.project_settings_search_placeholder),
                                style = LodyTheme.typography.body,
                                color = colors.textPlaceholder,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = onQueryChange,
                            singleLine = true,
                            textStyle = LodyTheme.typography.body.copy(color = colors.textPrimary),
                            cursorBrush = SolidColor(colors.accentFg),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (query.isNotEmpty()) {
                        Icon(
                            LodyIcons.Close,
                            stringResource(R.string.project_settings_clear),
                            Modifier.size(LodyIconSize.sm).clickable(role = Role.Button) { onQueryChange("") },
                            tint = colors.iconTertiary,
                        )
                    }
                }
            }

            PullToRefreshBox(
                isRefreshing = pulling,
                onRefresh = onRefresh,
                modifier = Modifier.weight(1f).fillMaxWidth().lodyBackdropSource(backdrop),
            ) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = LodySpacing.xs, bottom = LodySpacing.xxl * 2),
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
                ) {
                    if (visibility?.failed == true || visibility?.unconfirmed == true || groupsFailed) {
                        item(key = "error-notice") {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = LodyLayout.screenPaddingX)
                                    .lodyFloatingCapsule(fillAlpha = LodyOpacity.glassControlFill)
                                    .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                            ) {
                                Icon(LodyIcons.Alert, null, Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary)
                                Text(
                                    stringResource(
                                        if (visibility?.unconfirmed == true) R.string.project_visibility_unconfirmed
                                        else R.string.project_visibility_load_failed
                                    ),
                                    Modifier.weight(1f),
                                    style = LodyTheme.typography.footnote,
                                    color = colors.textSecondary,
                                    maxLines = 2,
                                )
                                Icon(
                                    LodyIcons.Refresh,
                                    stringResource(R.string.chat_retry),
                                    Modifier.size(LodyIconSize.md).clickable(role = Role.Button, onClick = onRefresh),
                                    tint = colors.textPrimary,
                                )
                            }
                        }
                    }

                    // Local machines
                    machines.forEach { machine ->
                        item(key = "machine-${machine.machineId}") {
                            val name = machineNames[machine.machineId]?.takeIf { it.isNotEmpty() } ?: machine.machineId
                            val isOnline = presence?.let { machine.machineId in it }
                            ProjectSectionCard(
                                header = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                                    ) {
                                        if (isOnline != null) {
                                            Box(
                                                Modifier
                                                    .size(7.dp)
                                                    .clip(CircleShape)
                                                    .background(if (isOnline) colors.successDefault else colors.iconTertiary),
                                            )
                                        }
                                        Text(
                                            name,
                                            style = LodyTheme.typography.footnote.copy(fontWeight = FontWeight.Medium),
                                            color = colors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                },
                            ) {
                                machine.items.forEachIndexed { idx, item ->
                                    val localId = item.editable?.localProjectId
                                        ?: item.id.substringAfter(":local:", "").ifEmpty {
                                            item.id.substringAfter("\u0000", item.title)
                                        }
                                    val statusIcon = when (item.state) {
                                        ProjectVisibilityModel.State.Shared -> LodyIcons.Users
                                        ProjectVisibilityModel.State.Private -> LodyIcons.Lock
                                        ProjectVisibilityModel.State.Unknown -> LodyIcons.Info
                                    }
                                    ProjectNavRow(
                                        title = item.title,
                                        subtitle = item.path?.let(ProjectSettingsHelpers::pathTail)
                                            ?: stringResource(R.string.project_visibility_others),
                                        subtitleMono = item.path != null,
                                        leading = {
                                            Box(Modifier.size(LodyIconSize.lg), contentAlignment = Alignment.Center) {
                                                Icon(LodyIcons.Folder, null, Modifier.size(LodyIconSize.md), tint = colors.iconSecondary)
                                            }
                                        },
                                        trailingIcon = statusIcon,
                                        trailingTint = colors.iconTertiary,
                                        onRename = { onRenameLocal(machine.machineId, localId) }
                                            // A path is present only for the user's own and shared cloud computers.
                                            .takeIf { item.state != ProjectVisibilityModel.State.Unknown && !item.path.isNullOrEmpty() },
                                        onClick = { onOpenLocal(machine.machineId, localId) },
                                    )
                                    if (idx < machine.items.lastIndex) ProjectCardDivider()
                                }
                            }
                        }
                    }

                    // Project groups
                    if (filteredGroups.isNotEmpty()) {
                        item(key = "groups-section") {
                            ProjectSectionCard(
                                header = {
                                    Text(
                                        stringResource(R.string.project_groups_header),
                                        style = LodyTheme.typography.footnote.copy(fontWeight = FontWeight.Medium),
                                        color = colors.textSecondary,
                                    )
                                },
                            ) {
                                filteredGroups.forEachIndexed { idx, group ->
                                    val members = pluralStringResource(R.plurals.project_group_members, group.members.size, group.members.size)
                                    val place = when (val p = ProjectGroupsModel.place(group, machineNames)) {
                                        is ProjectGroupPlace.Computer -> p.name
                                        ProjectGroupPlace.Any -> stringResource(R.string.project_groups_any_computer)
                                        ProjectGroupPlace.Conflict -> stringResource(R.string.project_groups_conflict)
                                    }
                                    ProjectNavRow(
                                        title = group.name.ifEmpty { stringResource(R.string.project_groups_untitled) },
                                        subtitle = "$members · $place",
                                        subtitleMono = false,
                                        leading = {
                                            Box(Modifier.size(LodyIconSize.lg), contentAlignment = Alignment.Center) {
                                                Icon(LodyIcons.ProjectGroup, null, Modifier.size(LodyIconSize.md), tint = colors.iconSecondary)
                                            }
                                        },
                                        onClick = { onOpenGroup(group.id) },
                                    )
                                    if (idx < filteredGroups.lastIndex) ProjectCardDivider()
                                }
                            }
                        }
                    }

                    // GitHub repositories
                    if (filteredGithub.isNotEmpty()) {
                        item(key = "github-section") {
                            ProjectSectionCard(
                                header = {
                                    Text(
                                        "GitHub",
                                        style = LodyTheme.typography.footnote.copy(fontWeight = FontWeight.Medium),
                                        color = colors.textSecondary,
                                    )
                                },
                            ) {
                                filteredGithub.forEachIndexed { idx, repo ->
                                    ProjectNavRow(
                                        title = repo.name.ifEmpty { repo.repoFullName },
                                        subtitle = repo.owner,
                                        subtitleMono = true,
                                        leading = {
                                            RepositoryIcon(repo.repoFullName, LodyIconSize.lg, opacity = 0.85f)
                                        },
                                        trailingIcon = if (repo.private) LodyIcons.Lock else null,
                                        trailingTint = colors.iconTertiary,
                                        onClick = { onOpenGithub(repo.repoFullName) },
                                    )
                                    if (idx < filteredGithub.lastIndex) ProjectCardDivider()
                                }
                            }
                        }
                    }

                    if (!hasAnyMatches && !isBusy) {
                        item(key = "empty") {
                            Column(
                                Modifier.fillMaxWidth().padding(vertical = LodySpacing.xxl * 2, horizontal = LodySpacing.xxl),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                            ) {
                                Icon(
                                    if (needle.isNotEmpty()) LodyIcons.Search else LodyIcons.Folder,
                                    null,
                                    Modifier.size(28.dp),
                                    tint = colors.iconTertiary,
                                )
                                Text(
                                    stringResource(
                                        if (needle.isNotEmpty()) R.string.project_settings_no_matches
                                        else R.string.project_visibility_empty
                                    ),
                                    style = LodyTheme.typography.body,
                                    color = colors.textSecondary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// MARK: - Level 2: Project Detail Page

@Composable
private fun ProjectDetailPage(
    target: ProjectTarget,
    targetKey: ProjectTargetKey,
    scope: RuntimeScope?,
    visibility: ProjectVisibilityState?,
    service: ProjectSettingsService?,
    mcpState: ProjectDefaultMcpState?,
    historyProviders: List<ProjectHistoryProviderState>?,
    localWorktreeCount: Int?,
    snackbar: SnackbarHostState,
    /** Owned by the projects root, so a deletion settles there when this page is left first. */
    confirmed: ConfirmedActions,
    onMcpLoaded: (ProjectDefaultMcpState) -> Unit,
    onHistoryLoaded: (List<ProjectHistoryProviderState>) -> Unit,
    onRename: (() -> Unit)?,
    onOpenWorktree: () -> Unit,
    onOpenDefaultMcp: () -> Unit,
    onOpenHistorySync: () -> Unit,
    onDeleted: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val pageColor = colors.bgGrouped
    val backdrop = rememberLodyBackdrop(pageColor)
    val tasks = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val copiedMsg = stringResource(R.string.message_copied)
    val shareFailMsg = stringResource(R.string.project_settings_share_failed)
    val deleteFailMsg = stringResource(R.string.project_settings_delete_failed)

    var menuOpen by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    // Non-blocking background summary fetch for Level 2 pills
    LaunchedEffect(targetKey, scope, service) {
        if (service == null || scope == null) return@LaunchedEffect
        try {
            val mcpAction = when (target) {
                is ProjectTarget.Local -> ProjectSettingsAction.GetDefaultMcp("local", target.machineId, target.localProjectId)
                is ProjectTarget.Github -> ProjectSettingsAction.GetDefaultMcp("github", repoFullName = target.repo.repoFullName)
            }
            val res = service.perform(scope, mcpAction)
            if (res is ProjectSettingsOutcome.DefaultMcp) onMcpLoaded(res.state)
        } catch (_: Exception) { /* summary badge is optional */ }
        if (target is ProjectTarget.Local) {
            try {
                val res = service.perform(scope, ProjectSettingsAction.GetHistory(target.machineId, target.localProjectId))
                if (res is ProjectSettingsOutcome.History) onHistoryLoaded(res.providers)
            } catch (_: Exception) { /* summary badge is optional */ }
        }
    }

    CompositionLocalProvider(LocalLodyBackdrop provides backdrop, LocalLodyGlassPage provides pageColor) {
        Column(Modifier.fillMaxSize().background(pageColor)) {
            LodyGlassPageHeader(
                title = target.title,
                backLabel = stringResource(R.string.settings_agent_back),
                onBack = onBack,
                pageColor = pageColor,
                trailing = {
                    if (onRename != null && target is ProjectTarget.Local && target.canRename && !deleting) {
                        Box {
                            LodyRoundGlassButton(
                                icon = LodyIcons.More,
                                contentDescription = stringResource(R.string.machines_more),
                                onClick = { menuOpen = true },
                                fillAlpha = LodyOpacity.glassControlFill,
                                modifier = Modifier.testTag("project-more"),
                            )
                            LodyDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                RenameMenuItem { menuOpen = false; onRename() }
                            }
                        }
                    }
                },
            )
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .lodyBackdropSource(backdrop)
                    .verticalScroll(rememberScrollState())
                    .padding(top = LodySpacing.sm, bottom = LodySpacing.xxl * 2),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
            ) {
                // Hero identity card
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = LodyLayout.screenPaddingX)
                        .clip(RoundedCornerShape(LodyRadius.lg))
                        .background(colors.bgRaised)
                        .padding(LodySpacing.lg),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                    ) {
                        when (target) {
                            is ProjectTarget.Local -> IconTile(size = 44.dp) {
                                Icon(LodyIcons.Folder, null, Modifier.size(22.dp), tint = colors.textSecondary)
                            }
                            is ProjectTarget.Github -> IconTile(size = 44.dp) {
                                RepositoryIcon(target.repo.repoFullName, 26.dp, opacity = 0.9f)
                            }
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                target.title,
                                style = LodyTheme.typography.headline,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val loc = target.location
                            if (loc.isNotEmpty()) {
                                Row(
                                    Modifier
                                        .clip(RoundedCornerShape(LodyRadius.xs))
                                        .clickable(role = Role.Button) {
                                            clipboard.setText(AnnotatedString(loc))
                                            tasks.launch { snackbar.showSnackbar(copiedMsg) }
                                        }
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        loc,
                                        Modifier.weight(1f, fill = false),
                                        style = LodyTheme.typography.footnote.copy(fontFamily = FontFamily.Monospace),
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.MiddleEllipsis,
                                    )
                                    Icon(LodyIcons.Copy, null, Modifier.size(12.dp), tint = colors.iconTertiary)
                                }
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                when (target) {
                                    is ProjectTarget.Local -> {
                                        StatusPill(
                                            text = target.machineName,
                                            icon = if (target.online == false) LodyIcons.WifiOff else LodyIcons.Desktop,
                                            tint = colors.textSecondary,
                                            bg = colors.fillTertiary,
                                        )
                                        if (target.conversationCount > 0) {
                                            StatusPill(
                                                text = "${target.conversationCount}",
                                                icon = LodyIcons.Sessions,
                                                tint = colors.textSecondary,
                                                bg = colors.fillTertiary,
                                            )
                                        }
                                    }
                                    is ProjectTarget.Github -> {
                                        StatusPill(
                                            text = stringResource(if (target.repo.private) R.string.project_visibility_private else R.string.project_settings_public),
                                            icon = if (target.repo.private) LodyIcons.Lock else LodyIcons.Cloud,
                                            tint = colors.textSecondary,
                                            bg = colors.fillTertiary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Sharing toggle (local projects)
                if (target is ProjectTarget.Local) {
                    val visRow = target.visibilityRow
                    ProjectSectionCard {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = LodySize.controlLg)
                                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                        ) {
                            val isShared = visRow?.sharedWithTeam == true
                            Icon(
                                if (isShared) LodyIcons.Users else LodyIcons.Lock,
                                null,
                                Modifier.size(LodyIconSize.md),
                                tint = colors.iconSecondary,
                            )
                            Text(
                                stringResource(R.string.project_settings_share_team),
                                Modifier.weight(1f),
                                style = LodyTheme.typography.body,
                                color = colors.textPrimary,
                            )
                            if (visRow != null && target.owned && visibility != null) {
                                if (visibility.writing) {
                                    LodyLoadingIndicator(Modifier.size(LodyIconSize.sm))
                                }
                                LodySettingsSwitch(
                                    checked = visRow.sharedWithTeam,
                                    enabled = visibility.editable && !deleting,
                                    onCheckedChange = { checked ->
                                        tasks.launch {
                                            visibility.set(visRow, checked)
                                            if (visibility.unconfirmed) snackbar.showSnackbar(shareFailMsg)
                                        }
                                    },
                                )
                            } else {
                                StatusPill(
                                    text = stringResource(
                                        when {
                                            visRow == null -> R.string.project_visibility_unknown
                                            visRow.sharedWithTeam -> R.string.project_visibility_shared_short
                                            else -> R.string.project_visibility_private
                                        }
                                    ),
                                    tint = colors.textSecondary,
                                    bg = colors.fillTertiary,
                                )
                            }
                        }
                    }
                }

                // Configuration navigation group
                val worktreeConfiguredCount = when (target) {
                    is ProjectTarget.Github -> (if (target.repo.worktreeSetup.isEmpty) 0 else 1) + (if (target.repo.worktreeCleanup.isEmpty) 0 else 1)
                    is ProjectTarget.Local -> localWorktreeCount ?: 0
                }
                ProjectSectionCard {
                    ProjectDetailNavRow(
                        title = stringResource(R.string.project_settings_worktree),
                        icon = LodyIcons.Terminal,
                        badge = {
                            if (worktreeConfiguredCount > 0) {
                                StatusPill(
                                    text = "$worktreeConfiguredCount",
                                    icon = LodyIcons.Check,
                                    tint = colors.textSecondary,
                                    bg = colors.fillTertiary,
                                )
                            } else if (target is ProjectTarget.Local && target.online == false) {
                                Icon(LodyIcons.WifiOff, null, Modifier.size(14.dp), tint = colors.iconTertiary)
                            }
                        },
                        onClick = onOpenWorktree,
                    )
                    ProjectCardDivider()
                    ProjectDetailNavRow(
                        title = stringResource(R.string.project_settings_default_mcp),
                        icon = LodyIcons.Plug,
                        badge = {
                            if (mcpState != null && (mcpState.selectedIds.isNotEmpty() || mcpState.customized)) {
                                StatusPill(
                                    text = if (mcpState.selectedIds.isNotEmpty()) "${mcpState.selectedIds.size}" else "0",
                                    tint = colors.textSecondary,
                                    bg = colors.fillTertiary,
                                )
                            }
                        },
                        onClick = onOpenDefaultMcp,
                    )
                    if (target is ProjectTarget.Local) {
                        ProjectCardDivider()
                        val sessions = historyProviders?.flatMap { it.sessions }.orEmpty()
                        val conflicts = sessions.count { it.status == ProjectHistoryItemStatus.SyncConflict }
                        val available = sessions.count { it.status == ProjectHistoryItemStatus.Available }
                        ProjectDetailNavRow(
                            title = stringResource(R.string.project_settings_conversation_sync),
                            icon = LodyIcons.Refresh,
                            badge = {
                                when {
                                    conflicts > 0 -> StatusPill(
                                        text = "$conflicts",
                                        icon = LodyIcons.Alert,
                                        tint = colors.textSecondary,
                                        bg = colors.fillTertiary,
                                    )
                                    available > 0 -> StatusPill(
                                        text = "$available",
                                        tint = colors.textSecondary,
                                        bg = colors.fillTertiary,
                                    )
                                }
                            },
                            onClick = onOpenHistorySync,
                        )
                    }
                }

                // Danger zone (owned or shared Cloud Machine local projects)
                if (target is ProjectTarget.Local && target.canManageResources) {
                    ProjectSectionCard {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = LodySize.controlLg)
                                .clickable(enabled = !deleting, role = Role.Button) { showDeleteConfirm = true }
                                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                        ) {
                            Icon(LodyIcons.Trash, null, Modifier.size(LodyIconSize.md), tint = colors.dangerDefault)
                            Text(
                                stringResource(R.string.project_settings_delete),
                                Modifier.weight(1f),
                                style = LodyTheme.typography.body,
                                color = colors.dangerDefault,
                            )
                            if (deleting) LodyLoadingIndicator(Modifier.size(LodyIconSize.sm), color = colors.dangerDefault)
                        }
                    }
                }
            }
        }
    }

    if (showDeleteConfirm && target is ProjectTarget.Local) {
        GlassConfirmDialog(
            title = stringResource(R.string.project_settings_delete_confirm_title),
            body = stringResource(R.string.project_settings_delete_confirm_body),
            confirmLabel = stringResource(R.string.project_settings_delete),
            destructive = true,
            onDismiss = { showDeleteConfirm = false },
            onConfirm = {
                if (service == null || scope == null) return@GlassConfirmDialog
                showDeleteConfirm = false
                deleting = true
                confirmed.run(
                    failure = { deleteFailMsg },
                    onFailure = { deleting = false },
                    onSuccess = onDeleted,
                ) {
                    service.perform(
                        scope,
                        ProjectSettingsAction.DeleteLocalProject(
                            machineId = target.machineId,
                            localProjectId = target.localProjectId,
                            projectName = target.name.ifEmpty { null },
                            originalRootPath = target.rootPath.ifEmpty { null },
                        ),
                    )
                }
            },
        )
    }
}

// MARK: - Level 3A: Worktree Scripts Page

@Composable
private fun ProjectWorktreePage(
    target: ProjectTarget,
    scope: RuntimeScope?,
    visibility: ProjectVisibilityState?,
    service: ProjectSettingsService?,
    snackbar: SnackbarHostState,
    onLocalScriptsUpdated: (WorktreeScriptConfig, WorktreeScriptConfig) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val pageColor = colors.bgGrouped
    val backdrop = rememberLodyBackdrop(pageColor)
    val tasks = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val copiedMsg = stringResource(R.string.message_copied)
    val savedMsg = stringResource(R.string.project_settings_saved)
    val saveFailMsg = stringResource(R.string.project_settings_worktree_save_failed)
    val loadFailMsg = stringResource(R.string.project_settings_worktree_load_failed)

    val isLocal = target is ProjectTarget.Local
    val isOffline = target is ProjectTarget.Local && target.online == false
    var phase by remember { mutableStateOf("setup") }
    var shell by remember(target) {
        mutableStateOf(if (target is ProjectTarget.Local && target.machineOs == "win32") "powershell" else "bash")
    }
    var savedSetup by remember(target) {
        mutableStateOf(if (target is ProjectTarget.Github) target.repo.worktreeSetup else WorktreeScriptConfig())
    }
    var savedCleanup by remember(target) {
        mutableStateOf(if (target is ProjectTarget.Github) target.repo.worktreeCleanup else WorktreeScriptConfig())
    }
    var draftSetup by remember(target) { mutableStateOf(savedSetup) }
    var draftCleanup by remember(target) { mutableStateOf(savedCleanup) }
    var loading by remember(target) { mutableStateOf(isLocal && !isOffline) }
    var saving by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(target, scope, service) {
        if (target !is ProjectTarget.Local || isOffline || service == null || scope == null) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        loadError = null
        try {
            val res = service.perform(scope, ProjectSettingsAction.GetWorktree(target.machineId, target.localProjectId))
            if (res is ProjectSettingsOutcome.Worktree) {
                shell = res.shell
                savedSetup = res.setup
                savedCleanup = res.cleanup
                draftSetup = res.setup
                draftCleanup = res.cleanup
                onLocalScriptsUpdated(res.setup, res.cleanup)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadError = loadFailMsg
        } finally {
            loading = false
        }
    }

    val currentConfig = if (phase == "cleanup") draftCleanup else draftSetup
    val savedConfig = if (phase == "cleanup") savedCleanup else savedSetup
    val currentText = if (shell == "powershell") currentConfig.powershell.orEmpty() else currentConfig.bash.orEmpty()
    val dirty = currentConfig.bash.orEmpty().trim() != savedConfig.bash.orEmpty().trim() ||
        currentConfig.powershell.orEmpty().trim() != savedConfig.powershell.orEmpty().trim()
    val canEdit = !loading && !saving && when (target) {
        is ProjectTarget.Local -> target.canManageResources && !isOffline
        is ProjectTarget.Github -> true
    }

    fun updateText(value: String) {
        if (phase == "cleanup") {
            draftCleanup = if (shell == "powershell") draftCleanup.copy(powershell = value) else draftCleanup.copy(bash = value)
        } else {
            draftSetup = if (shell == "powershell") draftSetup.copy(powershell = value) else draftSetup.copy(bash = value)
        }
    }

    fun save() {
        if (!canEdit || !dirty) return
        val phaseToSave = phase
        val configToSave = if (phaseToSave == "cleanup") draftCleanup else draftSetup
        tasks.launch {
            saving = true
            loadError = null
            try {
                when (target) {
                    is ProjectTarget.Local -> {
                        if (service == null || scope == null) throw IllegalStateException("unavailable")
                        val res = service.perform(
                            scope,
                            ProjectSettingsAction.SetWorktree(target.machineId, target.localProjectId, phaseToSave, configToSave),
                        )
                        val normalized = (res as? ProjectSettingsOutcome.WorktreeSaved)?.config ?: configToSave
                        if (phaseToSave == "cleanup") {
                            savedCleanup = normalized; draftCleanup = normalized
                        } else {
                            savedSetup = normalized; draftSetup = normalized
                        }
                        onLocalScriptsUpdated(savedSetup, savedCleanup)
                    }
                    is ProjectTarget.Github -> {
                        if (visibility == null) throw IllegalStateException("unavailable")
                        val snap = visibility.setGithubWorktree(target.repo.repoFullName, phaseToSave, configToSave)
                        val fresh = snap.githubRepos.firstOrNull { it.repoFullName == target.repo.repoFullName }
                        if (fresh != null) {
                            savedSetup = fresh.worktreeSetup
                            savedCleanup = fresh.worktreeCleanup
                            if (phaseToSave == "cleanup") draftCleanup = savedCleanup else draftSetup = savedSetup
                        } else {
                            if (phaseToSave == "cleanup") savedCleanup = configToSave else savedSetup = configToSave
                        }
                    }
                }
                snackbar.showSnackbar(savedMsg)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                loadError = saveFailMsg
                snackbar.showSnackbar(saveFailMsg)
            } finally {
                saving = false
            }
        }
    }

    CompositionLocalProvider(LocalLodyBackdrop provides backdrop, LocalLodyGlassPage provides pageColor) {
        Column(Modifier.fillMaxSize().background(pageColor)) {
            LodyGlassPageHeader(
                title = stringResource(R.string.project_settings_worktree),
                backLabel = stringResource(R.string.settings_agent_back),
                onBack = onBack,
                pageColor = pageColor,
                trailing = {
                    if (currentText.isNotBlank() && !loading) {
                        LodyRoundGlassButton(
                            icon = LodyIcons.Copy,
                            contentDescription = stringResource(R.string.chat_image_copy),
                            onClick = {
                                clipboard.setText(AnnotatedString(currentText))
                                tasks.launch { snackbar.showSnackbar(copiedMsg) }
                            },
                            visualSize = LodySize.controlMd,
                            fillAlpha = LodyOpacity.glassControlFill,
                        )
                    }
                    if (canEdit && currentText.isNotBlank()) {
                        LodyRoundGlassButton(
                            icon = LodyIcons.Trash,
                            contentDescription = stringResource(R.string.project_settings_clear),
                            onClick = { updateText("") },
                            visualSize = LodySize.controlMd,
                            fillAlpha = LodyOpacity.glassControlFill,
                        )
                    }
                    if (saving) {
                        Box(Modifier.size(LodySize.controlMd), contentAlignment = Alignment.Center) {
                            LodyLoadingIndicator(Modifier.size(LodyIconSize.sm))
                        }
                    } else {
                        LodyRoundGlassButton(
                            icon = LodyIcons.Check,
                            contentDescription = stringResource(R.string.settings_agent_save),
                            onClick = ::save,
                            enabled = canEdit && dirty,
                            visualSize = LodySize.controlMd,
                            fillAlpha = LodyOpacity.glassControlFill,
                        )
                    }
                },
            )
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .lodyBackdropSource(backdrop)
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.sm),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                // Phase segmented switcher (Setup | Cleanup)
                SegmentedPillRow(
                    options = listOf(
                        "setup" to stringResource(R.string.project_settings_worktree_setup),
                        "cleanup" to stringResource(R.string.project_settings_worktree_cleanup),
                    ),
                    selected = phase,
                    onSelect = { phase = it },
                )

                // Shell badge / switcher + offline pill
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    if (isLocal) {
                        StatusPill(
                            text = if (shell == "powershell") "PowerShell" else "Bash",
                            icon = LodyIcons.Terminal,
                            tint = colors.textSecondary,
                            bg = colors.fillTertiary,
                        )
                    } else {
                        SegmentedPillRow(
                            options = listOf("bash" to "Bash", "powershell" to "PowerShell"),
                            selected = shell,
                            onSelect = { shell = it },
                            modifier = Modifier.widthIn(max = 220.dp),
                        )
                    }
                    if (isOffline) {
                        StatusPill(
                            text = stringResource(R.string.home_offline),
                            icon = LodyIcons.WifiOff,
                            tint = colors.textSecondary,
                            bg = colors.fillTertiary,
                        )
                    }
                }

                // Monospace script editor card
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(260.dp)
                        .clip(RoundedCornerShape(LodyRadius.lg))
                        .background(colors.bgRaised)
                        .padding(LodySpacing.lg),
                ) {
                    if (loading) {
                        LodyLoadingIndicator(Modifier.align(Alignment.Center))
                    } else {
                        if (currentText.isEmpty()) {
                            Text(
                                ProjectSettingsHelpers.worktreePlaceholder(shell, phase),
                                style = LodyTheme.typography.footnote.copy(fontFamily = FontFamily.Monospace),
                                color = colors.textPlaceholder,
                            )
                        }
                        BasicTextField(
                            value = currentText,
                            onValueChange = ::updateText,
                            enabled = canEdit,
                            textStyle = LodyTheme.typography.footnote.copy(
                                fontFamily = FontFamily.Monospace,
                                color = if (canEdit) colors.textPrimary else colors.textSecondary,
                            ),
                            cursorBrush = SolidColor(colors.accentFg),
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                if (ProjectSettingsHelpers.scriptSetsEphemeralEnv(shell, currentText)) {
                    StatusPill(
                        text = stringResource(R.string.project_settings_worktree_env_hint),
                        icon = LodyIcons.Info,
                        tint = colors.textSecondary,
                        bg = colors.fillTertiary,
                    )
                }

                loadError?.let { msg ->
                    Text(msg, style = LodyTheme.typography.footnote, color = colors.dangerDefault)
                }
            }
        }
    }
}

// MARK: - Level 3B: Default MCP Page

@Composable
private fun ProjectDefaultMcpPage(
    target: ProjectTarget,
    scope: RuntimeScope?,
    service: ProjectSettingsService?,
    initialState: ProjectDefaultMcpState?,
    snackbar: SnackbarHostState,
    onStateUpdated: (ProjectDefaultMcpState) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val pageColor = colors.bgGrouped
    val backdrop = rememberLodyBackdrop(pageColor)
    val tasks = rememberCoroutineScope()
    val saveFailMsg = stringResource(R.string.project_settings_mcp_save_failed)

    var state by remember(target) { mutableStateOf(initialState) }
    var loading by remember(target) { mutableStateOf(initialState == null) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    suspend fun load() {
        if (service == null || scope == null) {
            loading = false; failed = state == null; return
        }
        loading = state == null
        failed = false
        try {
            val action = when (target) {
                is ProjectTarget.Local -> ProjectSettingsAction.GetDefaultMcp("local", target.machineId, target.localProjectId)
                is ProjectTarget.Github -> ProjectSettingsAction.GetDefaultMcp("github", repoFullName = target.repo.repoFullName)
            }
            val res = service.perform(scope, action)
            if (res is ProjectSettingsOutcome.DefaultMcp) {
                state = res.state
                onStateUpdated(res.state)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = state == null
        } finally {
            loading = false
        }
    }

    LaunchedEffect(target, scope, service) { load() }

    fun toggle(serverId: String, enabled: Boolean) {
        val current = state ?: return
        if (!current.canManage || saving || service == null || scope == null) return
        val previous = current
        val nextIds = current.selectedIds.filterNot { it == serverId } + if (enabled) listOf(serverId) else emptyList()
        state = current.copy(selectedIds = nextIds, customized = true)
        tasks.launch {
            saving = true
            try {
                val action = when (target) {
                    is ProjectTarget.Local -> ProjectSettingsAction.SetDefaultMcp("local", target.machineId, target.localProjectId, serverIds = nextIds)
                    is ProjectTarget.Github -> ProjectSettingsAction.SetDefaultMcp("github", repoFullName = target.repo.repoFullName, serverIds = nextIds)
                }
                val res = service.perform(scope, action)
                if (res is ProjectSettingsOutcome.DefaultMcp) {
                    state = res.state
                    onStateUpdated(res.state)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                state = previous
                snackbar.showSnackbar(saveFailMsg)
            } finally {
                saving = false
            }
        }
    }

    CompositionLocalProvider(LocalLodyBackdrop provides backdrop, LocalLodyGlassPage provides pageColor) {
        Column(Modifier.fillMaxSize().background(pageColor)) {
            LodyGlassPageHeader(
                title = stringResource(R.string.project_settings_default_mcp),
                backLabel = stringResource(R.string.settings_agent_back),
                onBack = onBack,
                pageColor = pageColor,
            )
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .lodyBackdropSource(backdrop)
                    .verticalScroll(rememberScrollState())
                    .padding(top = LodySpacing.sm, bottom = LodySpacing.xxl * 2),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                val current = state
                when {
                    loading -> Box(Modifier.fillMaxWidth().padding(LodySpacing.xxl), contentAlignment = Alignment.Center) {
                        LodyLoadingIndicator()
                    }
                    failed && current == null -> Box(Modifier.fillMaxWidth().padding(LodySpacing.xxl), contentAlignment = Alignment.Center) {
                        LodyGlassCapsuleButton(
                            text = stringResource(R.string.chat_retry),
                            onClick = { tasks.launch { load() } },
                        )
                    }
                    current != null -> {
                        Row(
                            Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val (scopeText, scopeIcon) = when {
                                current.customized -> stringResource(R.string.project_settings_mcp_scope_custom) to LodyIcons.Settings
                                current.inheritingMachineDefault -> stringResource(R.string.project_settings_mcp_scope_machine) to LodyIcons.Desktop
                                else -> stringResource(R.string.project_settings_mcp_scope_workspace) to LodyIcons.ProjectGroup
                            }
                            StatusPill(
                                text = scopeText,
                                icon = scopeIcon,
                                tint = colors.textSecondary,
                                bg = colors.fillTertiary,
                            )
                            if (!current.canManage) {
                                StatusPill(
                                    text = stringResource(R.string.project_settings_read_only),
                                    icon = LodyIcons.Lock,
                                    tint = colors.textSecondary,
                                    bg = colors.fillTertiary,
                                )
                            }
                        }

                        if (current.servers.isEmpty()) {
                            Column(
                                Modifier.fillMaxWidth().padding(vertical = LodySpacing.xxl * 2),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                            ) {
                                Icon(LodyIcons.Plug, null, Modifier.size(28.dp), tint = colors.iconTertiary)
                                Text(
                                    stringResource(R.string.project_settings_mcp_empty),
                                    style = LodyTheme.typography.body,
                                    color = colors.textSecondary,
                                )
                            }
                        } else {
                            val selected = remember(current.selectedIds) { current.selectedIds.toSet() }
                            ProjectSectionCard {
                                current.servers.forEachIndexed { idx, server ->
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = LodySize.controlLg)
                                            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                                    ) {
                                        Icon(
                                            if (server.transport == "http") LodyIcons.Cloud else LodyIcons.Terminal,
                                            null,
                                            Modifier.size(LodyIconSize.md),
                                            tint = if (server.configured) colors.iconSecondary else colors.iconTertiary,
                                        )
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                server.name,
                                                style = LodyTheme.typography.body,
                                                color = if (current.canManage) colors.textPrimary else colors.textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            val subtitle = when {
                                                !server.configured -> stringResource(R.string.project_settings_mcp_unconfigured)
                                                !server.connectionSummary.isNullOrBlank() -> server.connectionSummary
                                                else -> server.description.orEmpty()
                                            }
                                            if (subtitle.isNotEmpty()) {
                                                Text(
                                                    subtitle,
                                                    style = LodyTheme.typography.footnote.copy(
                                                        fontFamily = if (server.configured && !server.connectionSummary.isNullOrBlank()) FontFamily.Monospace else FontFamily.Default,
                                                    ),
                                                    color = if (server.configured) colors.textSecondary else colors.iconTertiary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.MiddleEllipsis,
                                                )
                                            }
                                        }
                                        LodySettingsSwitch(
                                            checked = server.id in selected,
                                            enabled = current.canManage && !saving,
                                            onCheckedChange = { toggle(server.id, it) },
                                        )
                                    }
                                    if (idx < current.servers.lastIndex) ProjectCardDivider()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// MARK: - Level 3C: Conversation Sync Page

private enum class HistoryFilter { All, Available, Imported, Conflict }

@Composable
private fun ProjectHistorySyncPage(
    target: ProjectTarget.Local,
    scope: RuntimeScope?,
    service: ProjectSettingsService?,
    initialProviders: List<ProjectHistoryProviderState>?,
    snackbar: SnackbarHostState,
    onProvidersUpdated: (List<ProjectHistoryProviderState>) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val pageColor = colors.bgGrouped
    val backdrop = rememberLodyBackdrop(pageColor)
    val tasks = rememberCoroutineScope()
    val syncFailMsg = stringResource(R.string.project_settings_sync_failed)
    val importFailMsg = stringResource(R.string.project_settings_import_failed)

    var providers by remember(target) { mutableStateOf(initialProviders.orEmpty()) }
    var activeKey by remember(target) { mutableStateOf(initialProviders?.firstOrNull()?.providerKey) }
    var filter by remember { mutableStateOf(HistoryFilter.All) }
    var query by remember { mutableStateOf("") }
    var selectedByKey by remember { mutableStateOf<Map<String, Set<String>>>(emptyMap()) }
    var loading by remember(target) { mutableStateOf(initialProviders == null) }
    var loadFailed by remember(target) { mutableStateOf(false) }
    var loadAttempt by remember(target) { mutableStateOf(0) }
    var syncing by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var resolvingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var conflictTarget by remember { mutableStateOf<ProjectHistoryItem?>(null) }

    val machineOnline = target.online != false

    LaunchedEffect(target, scope, service, loadAttempt) {
        loadFailed = false
        loading = providers.isEmpty()
        try {
            if (service == null || scope == null) {
                loadFailed = true
                return@LaunchedEffect
            }
            val res = service.perform(scope, ProjectSettingsAction.GetHistory(target.machineId, target.localProjectId))
            if (res is ProjectSettingsOutcome.History) {
                providers = res.providers
                if (activeKey == null || res.providers.none { it.providerKey == activeKey }) {
                    activeKey = res.providers.firstOrNull()?.providerKey
                }
                onProvidersUpdated(res.providers)
            } else {
                loadFailed = true
            }
        } catch (_: Exception) {
            ensureActive()
            loadFailed = true
        } finally {
            loading = false
        }
    }

    val active = providers.firstOrNull { it.providerKey == activeKey } ?: providers.firstOrNull()
    val allSessions = active?.sessions.orEmpty()
    val availableCount = allSessions.count { it.status == ProjectHistoryItemStatus.Available }
    val importedCount = allSessions.count { it.status == ProjectHistoryItemStatus.Imported }
    val conflictCount = allSessions.count { it.status == ProjectHistoryItemStatus.SyncConflict }
    if (filter == HistoryFilter.Conflict && conflictCount == 0) filter = HistoryFilter.All

    val needle = query.trim().lowercase()
    val filtered = remember(allSessions, filter, needle) {
        allSessions.filter { item ->
            val okFilter = when (filter) {
                HistoryFilter.All -> true
                HistoryFilter.Available -> item.status == ProjectHistoryItemStatus.Available
                HistoryFilter.Imported -> item.status == ProjectHistoryItemStatus.Imported
                HistoryFilter.Conflict -> item.status == ProjectHistoryItemStatus.SyncConflict
            }
            okFilter && (needle.isEmpty() || item.title.lowercase().contains(needle))
        }
    }
    val selected = active?.let { selectedByKey[it.providerKey] }.orEmpty()
    val shownSelectable = remember(filtered) {
        filtered.filter { it.status == ProjectHistoryItemStatus.Available }.map { it.acpSessionId }
    }

    fun replaceProvider(next: ProjectHistoryProviderState) {
        val updated = if (providers.any { it.providerKey == next.providerKey }) {
            providers.map { if (it.providerKey == next.providerKey) next else it }
        } else {
            providers + next
        }
        providers = updated
        onProvidersUpdated(updated)
    }

    fun syncNow() {
        val current = active ?: return
        if (!current.canSync || syncing || importing || !machineOnline || service == null || scope == null) return
        tasks.launch {
            syncing = true
            try {
                val res = service.perform(
                    scope,
                    ProjectSettingsAction.SyncHistory(target.machineId, target.localProjectId, current.provider),
                )
                if (res is ProjectSettingsOutcome.HistorySynced) {
                    replaceProvider(res.provider)
                    selectedByKey = selectedByKey + (res.provider.providerKey to emptySet())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                snackbar.showSnackbar(syncFailMsg)
            } finally {
                syncing = false
            }
        }
    }

    val importedToastTemplate = stringResource(R.string.project_settings_imported_toast)
    fun importSelected() {
        val current = active ?: return
        val ids = selected.toList()
        if (!current.canSync || ids.isEmpty() || syncing || importing || !machineOnline || service == null || scope == null) return
        tasks.launch {
            importing = true
            try {
                val res = service.perform(
                    scope,
                    ProjectSettingsAction.ImportHistory(target.machineId, target.localProjectId, current.provider, ids),
                )
                if (res is ProjectSettingsOutcome.HistoryImported) {
                    replaceProvider(res.provider)
                    selectedByKey = selectedByKey + (res.provider.providerKey to emptySet())
                    val count = res.summary.imported + res.summary.refreshed
                    snackbar.showSnackbar(String.format(importedToastTemplate, count))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                snackbar.showSnackbar(importFailMsg)
            } finally {
                importing = false
            }
        }
    }

    CompositionLocalProvider(LocalLodyBackdrop provides backdrop, LocalLodyGlassPage provides pageColor) {
        Box(Modifier.fillMaxSize().background(pageColor)) {
            Column(Modifier.fillMaxSize()) {
                LodyGlassPageHeader(
                    title = stringResource(R.string.project_settings_conversation_sync),
                    backLabel = stringResource(R.string.settings_agent_back),
                    onBack = onBack,
                    pageColor = pageColor,
                    trailing = {
                        if (active?.canSync == true) {
                            if (syncing) {
                                Box(Modifier.size(LodySize.controlMd), contentAlignment = Alignment.Center) {
                                    LodyLoadingIndicator(Modifier.size(LodyIconSize.sm))
                                }
                            } else {
                                LodyRoundGlassButton(
                                    icon = LodyIcons.Refresh,
                                    contentDescription = stringResource(R.string.project_settings_sync),
                                    onClick = ::syncNow,
                                    enabled = !importing && machineOnline,
                                    visualSize = LodySize.controlMd,
                                    fillAlpha = LodyOpacity.glassControlFill,
                                )
                            }
                        }
                    },
                )

                // Provider pill strip
                if (providers.size > 1) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.xs),
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        providers.forEach { p ->
                            val isActive = p.providerKey == active?.providerKey
                            Row(
                                Modifier
                                    .clip(CircleShape)
                                    .background(if (isActive) colors.textPrimary else colors.fillTertiary)
                                    .clickable(role = Role.Button) { activeKey = p.providerKey; filter = HistoryFilter.All }
                                    .padding(horizontal = LodySpacing.md, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                AgentMark(
                                    p.provider.cliType,
                                    p.provider.agentType,
                                    if (isActive) colors.bgBase else colors.textPrimary,
                                    Modifier.size(14.dp),
                                )
                                Text(
                                    p.label,
                                    style = LodyTheme.typography.footnote.copy(fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium),
                                    color = if (isActive) colors.bgBase else colors.textPrimary,
                                )
                            }
                        }
                    }
                }

                // Search & filter chips when sessions exist
                if (allSessions.isNotEmpty()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.xs)
                            .lodyFloatingCapsule(fillAlpha = LodyOpacity.glassControlFill)
                            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        Icon(LodyIcons.Search, null, Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary)
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) {
                                Text(
                                    stringResource(R.string.project_settings_search_conversations),
                                    style = LodyTheme.typography.body,
                                    color = colors.textPlaceholder,
                                )
                            }
                            BasicTextField(
                                value = query,
                                onValueChange = { query = it },
                                singleLine = true,
                                textStyle = LodyTheme.typography.body.copy(color = colors.textPrimary),
                                cursorBrush = SolidColor(colors.accentFg),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (query.isNotEmpty()) {
                            Icon(
                                LodyIcons.Close,
                                stringResource(R.string.project_settings_clear),
                                Modifier.size(LodyIconSize.sm).clickable(role = Role.Button) { query = "" },
                                tint = colors.iconTertiary,
                            )
                        }
                    }

                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.xs),
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        val chips = buildList {
                            add(Triple(HistoryFilter.All, stringResource(R.string.project_settings_filter_all), allSessions.size))
                            add(Triple(HistoryFilter.Available, stringResource(R.string.project_settings_filter_available), availableCount))
                            add(Triple(HistoryFilter.Imported, stringResource(R.string.project_settings_filter_imported), importedCount))
                            if (conflictCount > 0) {
                                add(Triple(HistoryFilter.Conflict, stringResource(R.string.project_settings_filter_conflicts), conflictCount))
                            }
                        }
                        chips.forEach { (kind, label, count) ->
                            val isSelected = filter == kind
                            Box(
                                Modifier
                                    .clip(CircleShape)
                                    .background(if (isSelected) colors.textPrimary else colors.fillTertiary)
                                    .clickable(role = Role.Button) { filter = kind }
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    "$label $count",
                                    style = LodyTheme.typography.footnote.copy(fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium),
                                    color = if (isSelected) colors.bgBase else colors.textSecondary,
                                )
                            }
                        }
                    }
                }

                // Body
                Box(Modifier.weight(1f).fillMaxWidth().lodyBackdropSource(backdrop)) {
                    when {
                        loading || (syncing && allSessions.isEmpty()) -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            LodyLoadingIndicator()
                        }
                        active == null -> EmptyHistoryBlock(
                            icon = if (loadFailed) LodyIcons.Refresh else LodyIcons.Cpu,
                            title = stringResource(
                                if (loadFailed) R.string.settings_agent_load_failed
                                else R.string.project_settings_history_no_agents
                            ),
                            action = {
                                LodyGlassCapsuleButton(
                                    text = stringResource(R.string.chat_retry),
                                    onClick = { loadAttempt++ },
                                )
                            },
                        )
                        allSessions.isEmpty() -> EmptyHistoryBlock(
                            icon = LodyIcons.Refresh,
                            title = stringResource(
                                if (active.lastListedAt != null) R.string.project_settings_history_empty
                                else R.string.project_settings_history_not_synced
                            ),
                            action = if (active.canSync && machineOnline) {
                                {
                                    LodyGlassCapsuleButton(
                                        text = stringResource(R.string.project_settings_sync),
                                        onClick = ::syncNow,
                                        loading = syncing,
                                    )
                                }
                            } else null,
                        )
                        filtered.isEmpty() -> EmptyHistoryBlock(
                            icon = LodyIcons.Search,
                            title = stringResource(R.string.project_settings_no_matches),
                        )
                        else -> LazyColumn(
                            Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = LodyLayout.screenPaddingX,
                                end = LodyLayout.screenPaddingX,
                                top = LodySpacing.sm,
                                bottom = 96.dp,
                            ),
                        ) {
                            itemsIndexed(filtered, key = { _, item -> item.acpSessionId }) { index, item ->
                                val isFirst = index == 0
                                val isLast = index == filtered.lastIndex
                                val shape = RoundedCornerShape(
                                    topStart = if (isFirst) LodyRadius.lg else 0.dp,
                                    topEnd = if (isFirst) LodyRadius.lg else 0.dp,
                                    bottomStart = if (isLast) LodyRadius.lg else 0.dp,
                                    bottomEnd = if (isLast) LodyRadius.lg else 0.dp,
                                )
                                val selectable = item.status == ProjectHistoryItemStatus.Available && active.canSync && !importing
                                val isChecked = item.acpSessionId in selected
                                val isResolving = item.acpSessionId in resolvingIds
                                Column(Modifier.clip(shape).background(colors.bgRaised)) {
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 56.dp)
                                            .clickable(enabled = selectable, role = Role.Checkbox) {
                                                val key = active.providerKey
                                                val cur = selectedByKey[key].orEmpty()
                                                val next = if (isChecked) cur - item.acpSessionId else cur + item.acpSessionId
                                                selectedByKey = selectedByKey + (key to next)
                                            }
                                            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                                    ) {
                                        when (item.status) {
                                            ProjectHistoryItemStatus.Available -> {
                                                Box(
                                                    Modifier
                                                        .size(22.dp)
                                                        .clip(CircleShape)
                                                        .background(if (isChecked) colors.textPrimary else Color.Transparent)
                                                        .border(
                                                            width = if (isChecked) 0.dp else 1.5.dp,
                                                            color = if (isChecked) Color.Transparent else colors.iconTertiary,
                                                            shape = CircleShape,
                                                        ),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    if (isChecked) {
                                                        Icon(LodyIcons.Check, null, Modifier.size(13.dp), tint = colors.bgBase)
                                                    }
                                                }
                                            }
                                            ProjectHistoryItemStatus.Imported -> {
                                                Box(
                                                    Modifier
                                                        .size(22.dp)
                                                        .clip(CircleShape)
                                                        .border(1.dp, colors.borderSubtle, CircleShape),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Icon(LodyIcons.Check, null, Modifier.size(13.dp), tint = colors.iconTertiary)
                                                }
                                            }
                                            ProjectHistoryItemStatus.SyncConflict -> {
                                                Icon(LodyIcons.Alert, null, Modifier.size(20.dp), tint = colors.iconSecondary)
                                            }
                                        }
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                item.title,
                                                style = LodyTheme.typography.body,
                                                color = if (item.status == ProjectHistoryItemStatus.Imported) colors.textSecondary else colors.textPrimary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            val rel = ProjectSettingsHelpers.relativeTimeShort(item.updatedAt)
                                            if (rel.isNotEmpty()) {
                                                Text(rel, style = LodyTheme.typography.footnote, color = colors.textSecondary)
                                            }
                                        }
                                        if (item.status == ProjectHistoryItemStatus.SyncConflict) {
                                            if (isResolving) {
                                                LodyLoadingIndicator(Modifier.size(LodyIconSize.sm))
                                            } else if (active.canSync && !importing && !syncing && machineOnline && item.importedSessionId != null) {
                                                Box(
                                                    Modifier
                                                        .clip(CircleShape)
                                                        .background(colors.fillTertiary)
                                                        .clickable(role = Role.Button) { conflictTarget = item }
                                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                                ) {
                                                    Icon(LodyIcons.Refresh, stringResource(R.string.project_settings_reimport), Modifier.size(14.dp), tint = colors.textPrimary)
                                                }
                                            }
                                        }
                                    }
                                    if (!isLast) ProjectCardDivider()
                                }
                            }
                        }
                    }
                }
            }

            // Floating bottom glass import bar
            val showBar = active?.canSync == true && (shownSelectable.isNotEmpty() || selected.isNotEmpty())
            if (showBar) {
                val allSelected = shownSelectable.isNotEmpty() && shownSelectable.all { it in selected }
                Row(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.md)
                        .fillMaxWidth()
                        .lodyFloatingCapsule(fillAlpha = LodyOpacity.glassControlFill)
                        .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        Modifier
                            .clip(CircleShape)
                            .clickable(enabled = shownSelectable.isNotEmpty() && !importing, role = Role.Button) {
                                val key = active.providerKey
                                val cur = selectedByKey[key].orEmpty()
                                val next = if (allSelected) cur - shownSelectable.toSet() else cur + shownSelectable
                                selectedByKey = selectedByKey + (key to next)
                            }
                            .padding(horizontal = LodySpacing.sm, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(if (allSelected) colors.textPrimary else Color.Transparent)
                                .border(
                                    width = if (allSelected) 0.dp else 1.5.dp,
                                    color = if (allSelected) Color.Transparent else colors.iconSecondary,
                                    shape = CircleShape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (allSelected) Icon(LodyIcons.Check, null, Modifier.size(12.dp), tint = colors.bgBase)
                        }
                        Text("${shownSelectable.size}", style = LodyTheme.typography.body, color = colors.textPrimary)
                    }
                    LodyGlassCapsuleButton(
                        text = if (selected.isNotEmpty()) {
                            stringResource(R.string.project_settings_import_count, selected.size)
                        } else {
                            stringResource(R.string.project_settings_import)
                        },
                        enabled = selected.isNotEmpty() && !importing && !syncing && machineOnline,
                        loading = importing,
                        onClick = ::importSelected,
                    )
                }
            }
        }
    }

    val pendingConflict = conflictTarget
    if (pendingConflict != null && active != null && pendingConflict.importedSessionId != null) {
        GlassConfirmDialog(
            title = stringResource(R.string.project_settings_reimport_title),
            body = stringResource(R.string.project_settings_reimport_confirm, active.label),
            confirmLabel = stringResource(R.string.project_settings_reimport),
            destructive = true,
            onDismiss = { conflictTarget = null },
            onConfirm = {
                if (service == null || scope == null) return@GlassConfirmDialog
                val item = pendingConflict
                conflictTarget = null
                tasks.launch {
                    resolvingIds = resolvingIds + item.acpSessionId
                    try {
                        val res = service.perform(
                            scope,
                            ProjectSettingsAction.ResolveHistoryConflict(
                                machineId = target.machineId,
                                localProjectId = target.localProjectId,
                                provider = active.provider,
                                sessionId = item.importedSessionId,
                                acpSessionId = item.acpSessionId,
                            ),
                        )
                        if (res is ProjectSettingsOutcome.HistoryConflictResolved) replaceProvider(res.provider)
                    } catch (_: Exception) {
                        snackbar.showSnackbar(importFailMsg)
                    } finally {
                        resolvingIds = resolvingIds - item.acpSessionId
                    }
                }
            },
        )
    }
}

// MARK: - Project Group Detail (Glass Styled)

@Composable
private fun ProjectGroupDetailGlassPage(
    group: ProjectGroup,
    home: ChatListUiState,
    machineNames: Map<String, String>,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val pageColor = colors.bgGrouped
    val backdrop = rememberLodyBackdrop(pageColor)
    val creator = when {
        ProjectGroupsModel.ownedBy(group, home.userId) -> stringResource(R.string.project_groups_owner_you)
        else -> home.members[group.ownerUserId]?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.project_groups_owner_member)
    }
    val place = when (val p = ProjectGroupsModel.place(group, machineNames)) {
        is ProjectGroupPlace.Computer -> p.name
        ProjectGroupPlace.Any -> stringResource(R.string.project_groups_any_computer)
        ProjectGroupPlace.Conflict -> stringResource(R.string.project_groups_conflict)
    }

    CompositionLocalProvider(LocalLodyBackdrop provides backdrop, LocalLodyGlassPage provides pageColor) {
        Column(Modifier.fillMaxSize().background(pageColor)) {
            LodyGlassPageHeader(
                title = group.name,
                backLabel = stringResource(R.string.settings_agent_back),
                onBack = onBack,
                pageColor = pageColor,
            )
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .lodyBackdropSource(backdrop)
                    .verticalScroll(rememberScrollState())
                    .padding(top = LodySpacing.sm, bottom = LodySpacing.xxl * 2),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
            ) {
                ProjectSectionCard {
                    ProjectDetailNavRow(title = stringResource(R.string.project_groups_computer), icon = LodyIcons.Desktop, showChevron = false, badge = {
                        Text(place, style = LodyTheme.typography.body, color = colors.textSecondary)
                    }, onClick = null)
                    ProjectCardDivider()
                    ProjectDetailNavRow(title = stringResource(R.string.project_groups_owner), icon = LodyIcons.User, showChevron = false, badge = {
                        Text(creator, style = LodyTheme.typography.body, color = colors.textSecondary)
                    }, onClick = null)
                }
                ProjectSectionCard(
                    header = {
                        Text(
                            pluralStringResource(R.plurals.project_group_members, group.members.size, group.members.size),
                            style = LodyTheme.typography.footnote.copy(fontWeight = FontWeight.Medium),
                            color = colors.textSecondary,
                        )
                    },
                ) {
                    group.members.forEachIndexed { idx, member ->
                        val local = member.kind == "local"
                        val machine = member.machineId?.let { machineNames[it] ?: it }.orEmpty()
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = LodySize.controlLg).padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                        ) {
                            if (local) Box(Modifier.size(LodyIconSize.lg), contentAlignment = Alignment.Center) {
                                Icon(LodyIcons.Folder, null, Modifier.size(LodyIconSize.md), tint = colors.iconSecondary)
                            }
                            else RepositoryIcon(member.repoFullName ?: member.label, LodyIconSize.lg, opacity = 0.85f)
                            Column(Modifier.weight(1f)) {
                                Text(member.label, style = LodyTheme.typography.body, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                                val sub = listOf(member.path, if (local) machine else "").filter { it.isNotEmpty() }.joinToString(" · ")
                                if (sub.isNotEmpty()) {
                                    Text(sub, style = LodyTheme.typography.footnote.copy(fontFamily = FontFamily.Monospace), color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                                }
                            }
                        }
                        if (idx < group.members.lastIndex) ProjectCardDivider()
                    }
                }
            }
        }
    }
}

// MARK: - Shared UI Primitives

@Composable
private fun ProjectSectionCard(
    header: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = LodyLayout.screenPaddingX),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        if (header != null) {
            Box(Modifier.padding(start = LodySpacing.sm, bottom = 2.dp)) { header() }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(LodyRadius.lg))
                .background(LodyTheme.colors.bgRaised),
            content = content,
        )
    }
}

@Composable
private fun ProjectCardDivider() {
    HorizontalDivider(
        Modifier.padding(start = LodySpacing.lg),
        thickness = androidx.compose.ui.unit.Dp.Hairline,
        color = LodyTheme.colors.borderSubtle,
    )
}

@Composable
private fun IconTile(size: androidx.compose.ui.unit.Dp = 32.dp, content: @Composable () -> Unit) {
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(LodyRadius.sm))
            .background(LodyTheme.colors.fillTertiary),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun RenameMenuItem(onClick: () -> Unit) {
    LodyDropdownMenuItem(
        text = { Text(stringResource(R.string.session_action_rename)) },
        leadingIcon = { LodyMenuIcon(LodyMenuIcons.Pencil) },
        onClick = onClick,
        modifier = Modifier.testTag("project-rename"),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProjectNavRow(
    title: String,
    subtitle: String,
    subtitleMono: Boolean,
    leading: @Composable () -> Unit,
    trailingIcon: ImageVector? = null,
    trailingTint: Color = LodyTheme.colors.iconTertiary,
    /** Offered from a long press. */
    onRename: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    val haptics = LocalHapticFeedback.current
    var menuOpen by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .combinedClickable(
                    role = Role.Button,
                    onLongClickLabel = stringResource(R.string.session_action_rename).takeIf { onRename != null },
                    onLongClick = onRename?.let {
                        {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            menuOpen = true
                        }
                    },
                    onClick = onClick,
                )
                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
        ) {
            leading()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = LodyTheme.typography.body, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotEmpty()) {
                    Text(
                        subtitle,
                        style = LodyTheme.typography.footnote.copy(fontFamily = if (subtitleMono) FontFamily.Monospace else FontFamily.Default),
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis,
                    )
                }
            }
            if (trailingIcon != null) {
                Icon(trailingIcon, null, Modifier.size(15.dp), tint = trailingTint)
            }
            Icon(LodyIcons.Forward, null, Modifier.size(LodyIconSize.sm), tint = colors.iconTertiary)
        }
        if (onRename != null) {
            LodyDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                RenameMenuItem { menuOpen = false; onRename() }
            }
        }
    }
}

@Composable
private fun ProjectDetailNavRow(
    title: String,
    icon: ImageVector,
    showChevron: Boolean = true,
    badge: @Composable () -> Unit = {},
    onClick: (() -> Unit)?,
) {
    val colors = LodyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlLg)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Icon(icon, null, Modifier.size(LodyIconSize.md), tint = colors.iconSecondary)
        Text(title, Modifier.weight(1f), style = LodyTheme.typography.body, color = colors.textPrimary)
        badge()
        if (showChevron) {
            Icon(LodyIcons.Forward, null, Modifier.size(LodyIconSize.sm), tint = colors.iconTertiary)
        }
    }
}

@Composable
private fun StatusPill(
    text: String,
    icon: ImageVector? = null,
    tint: Color,
    bg: Color,
) {
    Row(
        Modifier
            .clip(CircleShape)
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(11.dp), tint = tint)
        Text(text, style = LodyTheme.typography.footnote.copy(fontWeight = FontWeight.Medium), color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SegmentedPillRow(
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(LodyRadius.md))
            .background(colors.fillTertiary)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEach { (id, label) ->
            val active = id == selected
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(LodyRadius.sm))
                    .background(if (active) colors.bgRaised else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(id) }
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = LodyTheme.typography.footnote.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium),
                    color = if (active) colors.textPrimary else colors.textSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun EmptyHistoryBlock(
    icon: ImageVector,
    title: String,
    action: (@Composable () -> Unit)? = null,
) {
    val colors = LodyTheme.colors
    Column(
        Modifier.fillMaxSize().padding(LodySpacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(LodySpacing.md, Alignment.CenterVertically),
    ) {
        Icon(icon, null, Modifier.size(28.dp), tint = colors.iconTertiary)
        Text(title, style = LodyTheme.typography.body, color = colors.textSecondary)
        action?.invoke()
    }
}

@Composable
private fun GlassConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    destructive: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = LodyTheme.colors
    Dialog(
        onDismissRequest = onDismiss,
    ) {
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides colors.bgBase) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .lodyFloatingSurface(shape = RoundedCornerShape(LodyRadius.xl), fillAlpha = LodyOpacity.glassControlFill)
                    .padding(LodySpacing.xl),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                Text(title, style = LodyTheme.typography.headline, color = colors.textPrimary)
                Text(body, style = LodyTheme.typography.subhead, color = colors.textSecondary)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm, Alignment.End),
                ) {
                    LodyGlassCapsuleButton(
                        text = stringResource(R.string.settings_agent_cancel),
                        onClick = onDismiss,
                    )
                    LodyGlassCapsuleButton(
                        text = confirmLabel,
                        role = if (destructive) LodyGlassButtonRole.Destructive else LodyGlassButtonRole.Primary,
                        onClick = onConfirm,
                    )
                }
            }
        }
    }
}

/** Shared disk cache helper reused by ProjectsSettingsHost (compatible with existing `project-groups` cache). */
internal object ProjectGroupsCacheStore {
    private const val KIND = "project-groups"

    suspend fun read(store: SettingsSnapshotStore?, scope: RuntimeScope): List<ProjectGroup>? = try {
        store?.readSettings(scope, KIND)?.getJSONArray("groups")?.let { rows ->
            (0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                val members = row.getJSONArray("members")
                ProjectGroup(
                    row.getString("id"), row.optString("name"), row.optString("machineId").ifEmpty { null }, row.optBoolean("conflict"),
                    (0 until members.length()).map { m ->
                        val member = members.getJSONObject(m)
                        app.lody.android.runtime.ProjectGroupMember(
                            member.getString("id"), member.getString("kind"), member.optString("label"), member.optString("path"),
                            member.optString("repoFullName").ifEmpty { null }, member.optString("machineId").ifEmpty { null },
                        )
                    },
                    row.optString("ownerUserId"),
                )
            }
        }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }

    suspend fun write(store: SettingsSnapshotStore?, scope: RuntimeScope, groups: List<ProjectGroup>) {
        store ?: return
        val value = org.json.JSONObject().put("groups", org.json.JSONArray(groups.map { group ->
            org.json.JSONObject().put("id", group.id).put("name", group.name).put("machineId", group.machineId.orEmpty()).put("conflict", group.conflict)
                .put("ownerUserId", group.ownerUserId)
                .put("members", org.json.JSONArray(group.members.map { member ->
                    org.json.JSONObject().put("id", member.id).put("kind", member.kind).put("label", member.label).put("path", member.path)
                        .put("repoFullName", member.repoFullName.orEmpty()).put("machineId", member.machineId.orEmpty())
                }))
        }))
        try { store.writeSettings(scope, KIND, value) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Only the cache is lost. */ }
    }
}
