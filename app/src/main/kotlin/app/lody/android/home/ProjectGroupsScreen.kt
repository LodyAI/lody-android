package app.lody.android.home

import androidx.compose.runtime.Composable
import app.lody.android.create.CreationService
import app.lody.android.runtime.ProjectGroup
import app.lody.android.runtime.RuntimeScope

/** Where a group runs, for Settings › Projects (iOS `ProjectGroupSections.place`). */
internal sealed interface ProjectGroupPlace {
    data class Computer(val name: String) : ProjectGroupPlace
    data object Any : ProjectGroupPlace
    /** Local members on two computers: it cannot start a conversation. */
    data object Conflict : ProjectGroupPlace
}

/** Pure projection of Settings › Projects' Project groups. */
internal object ProjectGroupsModel {
    fun sorted(groups: List<ProjectGroup>): List<ProjectGroup> =
        groups.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

    fun place(group: ProjectGroup, machineNames: Map<String, String>): ProjectGroupPlace = when {
        group.conflict -> ProjectGroupPlace.Conflict
        group.machineId.isNullOrEmpty() -> ProjectGroupPlace.Any
        else -> group.machineId.orEmpty().let { id -> ProjectGroupPlace.Computer(machineNames[id]?.takeIf { it.isNotEmpty() } ?: id) }
    }

    /** Only the group's creator edits it (web `canManageWorkspaceProject`), on desktop for now. */
    fun ownedBy(group: ProjectGroup, userId: String?): Boolean = !userId.isNullOrEmpty() && group.ownerUserId == userId
}

/**
 * Settings › Projects entry: delegates to the glass multi-level [ProjectsSettingsHost]
 * (searchable list of local projects, project groups, and enabled GitHub repos → project detail
 * → Worktree scripts, Default MCP, Conversation Sync).
 */
@Composable
internal fun ProjectGroupsScreen(
    home: ChatListUiState,
    service: CreationService?,
    scope: RuntimeScope?,
    visibilityService: ProjectVisibilityService? = null,
    store: SettingsSnapshotStore? = null,
    projectSettingsService: ProjectSettingsService? = null,
    onBack: () -> Unit,
) {
    ProjectsSettingsHost(
        home = home,
        creationService = service,
        scope = scope,
        visibilityService = visibilityService,
        projectSettingsService = projectSettingsService,
        store = store,
        onBack = onBack,
    )
}
