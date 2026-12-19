package app.lody.android.create

import app.lody.android.runtime.CatalogProject
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.AgentRole
import app.lody.android.runtime.AgentRoleTarget
import app.lody.android.runtime.CreationAgent
import app.lody.android.runtime.CreationCapability
import app.lody.android.runtime.LastTargetPrefs
import app.lody.android.runtime.RecentRunConfig
import app.lody.android.runtime.RunConfigPrefs
import app.lody.android.runtime.RunSelection

/**
 * Where a new session would run; iOS counterpart: `CreateSessionForm` + `CreateSessionContext`.
 * A local project fixes its computer; a GitHub project or a plain chat may pick any computer.
 */
data class CreateTarget(
    val chat: Boolean = false,
    val projectId: String? = null,
    val machineId: String? = null,
    /** Local projects only: start in a new git worktree. GitHub sessions always do. */
    val worktree: Boolean = false,
)

/**
 * Workspace-scoped authorization for local projects on other members' personal computers.
 * Own computers and plaintext shared workspace Cloud Machines always show all valid local projects;
 * another member's personal computer shows only projects explicitly shared with the team.
 */
data class CreateProjectVisibility(
    val ownedMachineIds: Set<String> = emptySet(),
    val sharedCloudMachineIds: Set<String> = emptySet(),
    val sharedProjectIds: Set<String> = emptySet(),
) {
    companion object {
        fun fromSnapshot(snapshot: app.lody.android.home.VisibilitySnapshot): CreateProjectVisibility {
            val owned = snapshot.ownedMachineIds.orEmpty().toMutableSet()
            val sharedProjects = mutableSetOf<String>()
            for (row in snapshot.rows) {
                if (snapshot.userId.isNotEmpty() && row.ownerUserId == snapshot.userId) {
                    owned += row.machineId
                }
                if (row.sharedWithTeam) {
                    sharedProjects += "${row.machineId}:local:${row.localProjectId}"
                }
            }
            return CreateProjectVisibility(
                ownedMachineIds = owned,
                sharedCloudMachineIds = snapshot.sharedCloudMachineIds.orEmpty(),
                sharedProjectIds = sharedProjects,
            )
        }
    }
}

object CreateSessionModel {
    /** Only resolve the initial automatic choice; never move an explicit choice or a local project. */
    fun withInitialAvailability(target: CreateTarget, options: app.lody.android.runtime.CreationOptions, explicitlySelected: Boolean = false): CreateTarget {
        if (explicitlySelected || (!target.chat && !isGithub(target.projectId))) return target
        if (options.agents.any { it.machineId == target.machineId }) return target
        return options.agents.firstOrNull()?.let { target.copy(machineId = it.machineId) } ?: target
    }

    fun isGithub(projectId: String?) = projectId?.startsWith("github:") == true
    /** A multi-repository project (web Project group); its `machineId` is empty when it runs anywhere. */
    fun isGroup(projectId: String?) = projectId?.startsWith(GROUP_PREFIX) == true
    const val GROUP_PREFIX = "group:"
    fun isChat(projectId: String) = projectId.endsWith(":unassigned")

    /**
     * Excludes `:unassigned` sentinels and pathless local project placeholders synthesized from
     * `:meta` session history before a machine's catalog syncs (or after a local folder is deleted).
     */
    fun isCreatableProject(project: CatalogProject): Boolean {
        if (project.id.isEmpty() || isChat(project.id)) return false
        if (isGithub(project.id) || isGroup(project.id)) return true
        return project.rootPath.isNotBlank()
    }

    /**
     * Whether a project may be picked in this workspace: creatable, and for local projects on
     * another member's personal computer, explicitly shared with the team.
     */
    fun isProjectVisible(
        project: CatalogProject,
        snapshot: CatalogSnapshot,
        userId: String? = null,
        workspaceId: String? = null,
        visibility: CreateProjectVisibility? = null,
    ): Boolean {
        if (!isCreatableProject(project)) return false
        if (isGithub(project.id) || isGroup(project.id)) return true
        val machineId = project.machineId
        val owner = snapshot.machineOwners[machineId].orEmpty()
        if ((!userId.isNullOrEmpty() && owner == userId) || visibility?.ownedMachineIds?.contains(machineId) == true) {
            return true
        }
        val isSharedCloudOwner = !workspaceId.isNullOrEmpty() && owner == "svc_ws_$workspaceId"
        if (isSharedCloudOwner || visibility?.sharedCloudMachineIds?.contains(machineId) == true) {
            return true
        }
        if (visibility != null) {
            return project.id in visibility.sharedProjectIds
        }
        if (owner.isNotEmpty() && !userId.isNullOrEmpty()) {
            // Another member's personal computer: fail closed until team-sharing visibility loads.
            return false
        }
        return true
    }

    /** A local project's catalog id (`machineId:local:localProjectId`): the daemon's project id, else null. */
    fun localProjectId(machineId: String?, projectId: String?): String? {
        val machine = machineId ?: return null
        val id = projectId ?: return null
        if (isGithub(id) || isGroup(id) || isChat(id)) return null
        // Match the shared runtime's machine-scoped slice: a daemon project id may itself contain ":local:".
        val prefix = "$machine:local:"
        if (!id.startsWith(prefix)) return null
        return id.removePrefix(prefix).takeIf { it.isNotEmpty() }
    }

    private const val LOCAL_BRANCH = "lody:branch:local:"
    private const val REMOTE_BRANCH = "lody:branch:remote:"

    /**
     * A branch selector's display text: `name (本地)` or `remote/name (远程)` for a local project's
     * opaque selectors, the plain name for GitHub. [local] / [remote] are the already-localized words.
     */
    fun branchLabel(selector: String, local: String, remote: String): String {
        if (selector.startsWith(LOCAL_BRANCH)) return percentDecoded(selector.removePrefix(LOCAL_BRANCH)) + " (" + local + ")"
        if (selector.startsWith(REMOTE_BRANCH)) {
            val rest = selector.removePrefix(REMOTE_BRANCH)
            val separator = rest.indexOf(':')
            if (separator < 0) return selector
            return percentDecoded(rest.substring(0, separator)) + "/" + percentDecoded(rest.substring(separator + 1)) + " (" + remote + ")"
        }
        return selector
    }

    /** `URLDecoder` treats `+` as a space; escape it first so a literal `+` from either encoder survives. */
    private fun percentDecoded(value: String): String = try {
        java.net.URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) { value }

    /**
     * Whether a local project's machine can list branches (`local-project/list-branches`).
     * Only a machine that advertises the capability shows the branch line; a daemon that reports
     * none, or reports capabilities without this one, keeps the old behaviour (a worktree from the
     * checkout's HEAD, no branch line). Web uses the same gate.
     */
    fun supportsLocalBranchListing(capabilities: Map<String, Int>?): Boolean =
        (capabilities?.get("localProjectBranchListing") ?: 0) >= 1

    /** Computers by id with their display name (the id when the catalog has none). */
    fun machines(snapshot: CatalogSnapshot, onlineMachineIds: Set<String>? = null): List<Pair<String, String>> =
        snapshot.machineIds.distinct().sortedBy { onlineMachineIds != null && it !in onlineMachineIds }.map { it to (snapshot.machineNames[it] ?: it) }

    /** Projects, most recently active first (matching Home's by-project order). */
    fun projects(snapshot: CatalogSnapshot): List<CatalogProject> {
        val latest = snapshot.sessions.groupBy { it.projectId }.mapValues { (_, sessions) ->
            sessions.maxOf { it.lastMessageAt ?: 0L }
        }
        return snapshot.projects.filter(::isCreatableProject).sortedByDescending { latest[it.id] ?: 0L }
    }

    fun initial(snapshot: CatalogSnapshot, projectId: String? = null): CreateTarget {
        val project = projects(snapshot).firstOrNull { it.id == projectId } ?: projects(snapshot).firstOrNull()
        return if (project == null) CreateTarget(chat = true, machineId = machines(snapshot).firstOrNull()?.first)
        else select(snapshot, CreateTarget(), project.id)
    }

    /**
     * Restores the last selected context (computer + project or chat-only) against [snapshot].
     * Returns null when nothing was saved or nothing saved still exists in the catalog.
     */
    fun restoreTarget(snapshot: CatalogSnapshot, saved: LastTargetPrefs?): CreateTarget? {
        if (saved == null) return null
        val knownMachines = snapshot.machineIds.toSet()
        val savedMachine = saved.machineId?.takeIf { it in knownMachines }
        if (saved.chat) {
            val machine = savedMachine ?: machines(snapshot).firstOrNull()?.first
            return CreateTarget(chat = true, projectId = null, machineId = machine)
        }
        val savedProject = saved.projectId?.let { id -> snapshot.projects.firstOrNull { it.id == id && isCreatableProject(it) } }
        if (savedProject != null) {
            return select(snapshot, CreateTarget(machineId = savedMachine), savedProject.id)
        }
        if (savedMachine != null) {
            val fallbackLocal = projects(snapshot).firstOrNull { it.machineId == savedMachine && !isGithub(it.id) && !isGroup(it.id) }
            return if (fallbackLocal != null) select(snapshot, CreateTarget(machineId = savedMachine), fallbackLocal.id)
            else CreateTarget(chat = true, projectId = null, machineId = savedMachine)
        }
        return null
    }

    /** Picks a project, keeping a chosen computer where the project allows any. */
    fun select(snapshot: CatalogSnapshot, target: CreateTarget, projectId: String): CreateTarget {
        val project = snapshot.projects.firstOrNull { it.id == projectId && isCreatableProject(it) } ?: return target
        val machine = when {
            isGithub(project.id) -> target.machineId ?: machines(snapshot).firstOrNull()?.first
            // A group runs on its local members' computer, or on any when it has none.
            isGroup(project.id) -> project.machineId.ifEmpty { null } ?: target.machineId ?: machines(snapshot).firstOrNull()?.first
            else -> project.machineId
        }
        return CreateTarget(chat = false, projectId = project.id, machineId = machine, worktree = target.worktree && !isGithub(project.id) && !isGroup(project.id))
    }

    fun chat(snapshot: CatalogSnapshot, target: CreateTarget): CreateTarget =
        CreateTarget(chat = true, machineId = target.machineId ?: machines(snapshot).firstOrNull()?.first)

    /** Every known computer is offered whenever there is more than one (web's machine menu). */
    fun machineChoosable(snapshot: CatalogSnapshot): Boolean = machines(snapshot).size > 1

    /**
     * A local project belongs to one computer: picking another moves to that computer's most
     * recent local project, or to a chat there when it has none. Chats and GitHub projects switch.
     */
    fun pickMachine(snapshot: CatalogSnapshot, target: CreateTarget, machineId: String): CreateTarget {
        if (!target.chat && isGroup(target.projectId)) {
            // A group pinned to another computer cannot run there: back to a chat on it.
            val pinned = snapshot.projects.firstOrNull { it.id == target.projectId }?.machineId.orEmpty()
            return if (pinned.isEmpty() || pinned == machineId) target.copy(machineId = machineId) else CreateTarget(chat = true, machineId = machineId)
        }
        val local = !target.chat && target.projectId != null && !isGithub(target.projectId)
        if (!local) return target.copy(machineId = machineId)
        val current = snapshot.projects.firstOrNull { it.id == target.projectId }
        if (current?.machineId == machineId) return target
        val next = projects(snapshot).firstOrNull { it.machineId == machineId && !isGithub(it.id) }
        return if (next != null) select(snapshot, target, next.id) else CreateTarget(chat = true, machineId = machineId)
    }

    const val RECENT_LIMIT = 5

    /** GitHub projects and groups without local members run on any computer. */
    fun isUsable(project: CatalogProject, target: CreateTarget): Boolean =
        isGithub(project.id) || target.machineId == null || project.machineId == target.machineId ||
            (isGroup(project.id) && project.machineId.isEmpty())

    /**
     * The project menu's recent part: the five most recent projects usable on the chosen
     * computer (its local projects and any GitHub project); a selected project outside them
     * still shows so the check matches the line.
     */
    fun recent(snapshot: CatalogSnapshot, target: CreateTarget): List<CatalogProject> {
        val usable = projects(snapshot).filter { isUsable(it, target) }
        val recent = usable.take(RECENT_LIMIT)
        val current = usable.firstOrNull { it.id == target.projectId && !target.chat }
        return if (current == null || recent.any { it.id == current.id }) recent else listOf(current) + recent
    }

    /**
     * Merges freshly added local projects (before catalog sync reflects them) and live project groups
     * onto [base], deduplicating by project id while preserving base rows when already synced, and
     * filtering out pathless placeholders and unshared local projects on others' computers.
     */
    fun catalogWith(
        base: CatalogSnapshot,
        added: List<CatalogProject> = emptyList(),
        groups: List<CatalogProject> = emptyList(),
        readyCloudNames: Map<String, String> = emptyMap(),
        userId: String? = null,
        workspaceId: String? = null,
        visibility: CreateProjectVisibility? = null,
    ): CatalogSnapshot {
        val baseWithoutGroups = base.projects.filter {
            !isGroup(it.id) && isProjectVisible(it, base, userId, workspaceId, visibility)
        }
        val knownIds = (baseWithoutGroups + groups).mapTo(HashSet()) { it.id }
        val extra = added.filter { it.id !in knownIds && isCreatableProject(it) }.distinctBy { it.id }
        val knownMachines = base.machineIds.toSet()
        // The workspace cloud list can arrive before the machine catalog.
        val extraMachines = (extra.map { it.machineId } + readyCloudNames.keys).filter { it.isNotEmpty() && it !in knownMachines }.distinct()
        return base.copy(
            projects = baseWithoutGroups + groups + extra,
            machineNames = if (readyCloudNames.isEmpty()) base.machineNames else readyCloudNames + base.machineNames,
            machineIds = if (extraMachines.isEmpty()) base.machineIds else base.machineIds + extraMachines,
        )
    }

    /** The computer's icon kind, by OS and (for Macs) name; iOS `CreateSessionContext.machineGlyph`. */
    enum class MachineKind { Laptop, Desktop, Server }

    fun machineKind(os: String?, name: String): MachineKind {
        val lower = name.lowercase()
        return when (os) {
            "darwin" -> if (listOf("imac", "mini", "studio", "mac pro").any { it in lower }) MachineKind.Desktop else MachineKind.Laptop
            "win32" -> MachineKind.Desktop
            "linux" -> MachineKind.Server
            else -> MachineKind.Laptop
        }
    }

    fun machineKind(snapshot: CatalogSnapshot, id: String?): MachineKind {
        if (id == null) return MachineKind.Laptop
        return machineKind(snapshot.machineOs[id], snapshot.machineNames[id].orEmpty())
    }

    // ── Last selection per computer and recently used configurations (web `lib/recent-run-configs.ts`) ──

    /** Stored deeper than shown, so one one-off run cannot evict a combination used every day. */
    const val MAX_STORED_RECENTS = 12
    const val MAX_VISIBLE_RECENTS = 3

    /** Two runs are the same configuration only when every value matches. */
    fun recentKey(machineId: String, selection: RunSelection, agentRoleId: String?): String =
        listOf(
            machineId,
            selection.agentId,
            selection.modelId.orEmpty(),
            selection.modeId.orEmpty(),
            selection.effort.orEmpty(),
            selection.permissionOptionId.orEmpty(),
            selection.permissionOptionValue.orEmpty(),
            agentRoleId.orEmpty(),
        ).joinToString("\u0000")

    fun recentKey(record: RecentRunConfig) = recentKey(record.machineId, record.selection, record.agentRoleId)

    /** Updates the remembered computer and project (or chat-only) target without touching recents. */
    fun withTarget(prefs: RunConfigPrefs, target: CreateTarget): RunConfigPrefs = prefs.copy(
        lastTarget = LastTargetPrefs(
            chat = target.chat,
            projectId = target.projectId.takeUnless { target.chat },
            machineId = target.machineId,
        ),
    )

    /** Updates one computer's remembered agent and run configuration without touching recents. */
    fun withMachineSelection(prefs: RunConfigPrefs, machineId: String, selection: RunSelection): RunConfigPrefs =
        prefs.copy(machines = prefs.machines + (machineId to selection))

    /** Records a started chat: its target, its computer's last selection, and the newest recent entry (deduplicated, capped). */
    fun started(
        prefs: RunConfigPrefs,
        machineId: String,
        selection: RunSelection,
        agentRoleId: String?,
        usedAt: Long,
        target: CreateTarget? = null,
    ): RunConfigPrefs {
        val recentSelection = selection.copy(agentRoleId = null)
        val record = RecentRunConfig(machineId, recentSelection, agentRoleId, usedAt)
        val key = recentKey(record)
        val machineSelection = selection.copy(agentRoleId = agentRoleId)
        val nextTarget = target?.let { t ->
            LastTargetPrefs(
                chat = t.chat,
                projectId = t.projectId.takeUnless { t.chat },
                machineId = machineId,
            )
        } ?: prefs.lastTarget
        return RunConfigPrefs(
            machines = prefs.machines + (machineId to machineSelection),
            recents = (listOf(record) + prefs.recents.filter { recentKey(it) != key }).take(MAX_STORED_RECENTS),
            lastTarget = nextTarget,
        )
    }

    /**
     * Recent configurations offered now (web `buildRecentRunConfigItems`): on [machineId], with the
     * agent still online and a recorded Role still runnable, excluding the current one.
     */
    fun recentItems(recents: List<RecentRunConfig>, machineId: String?, onlineAgents: List<CreationAgent>, roleItems: List<RoleItem>, currentKey: String?): List<RecentRunConfig> {
        if (machineId == null) return emptyList()
        val runnableRoles = roleItems.filter { it.unavailable == null }.map { it.role.id }.toSet()
        return recents.asSequence()
            .filter { it.machineId == machineId && onlineAgents.any { agent -> agent.machineId == machineId && agent.id == it.selection.agentId } }
            .filter { it.agentRoleId == null || it.agentRoleId in runnableRoles }
            .filter { recentKey(it) != currentKey }
            .distinctBy { recentKey(it) }
            .take(MAX_VISIBLE_RECENTS)
            .toList()
    }

    /**
     * A remembered selection limited to what the agent offers now: a model, mode, permission or
     * reasoning effort it dropped is left out rather than forced back in. Without capabilities yet, kept.
     */
    fun applicable(selection: RunSelection, capability: CreationCapability?): RunSelection {
        if (capability == null) return selection
        val modelId = selection.modelId?.takeIf { id -> capability.models.any { it.id == id } }
        val legacyModes = capability.legacyModes ?: capability.modes
        val modeId = selection.modeId?.takeIf { id ->
            legacyModes.any { it.id == id } || capability.modeOption?.options?.any { it.id == id } == true
        }
        val validPermission = if (selection.permissionOptionId != null && selection.permissionOptionValue != null) {
            val option = when (selection.permissionOptionId) {
                capability.permissionOption?.id -> capability.permissionOption
                capability.modeOption?.id -> capability.modeOption
                else -> null
            }
            option?.options?.any { it.id == selection.permissionOptionValue } == true
        } else false
        return RunSelection(
            agentId = selection.agentId,
            modelId = modelId,
            modeId = modeId,
            effort = selection.effort?.takeIf { it in capability.effortsFor(modelId) },
            permissionOptionId = selection.permissionOptionId.takeIf { validPermission },
            permissionOptionValue = selection.permissionOptionValue.takeIf { validPermission },
            agentRoleId = selection.agentRoleId,
        )
    }

    // ── Agent Roles (web chat landing, `composer-agent-roles.ts`) ──

    enum class RoleUnavailable { Machine, Agent, Offline }

    /** A Role offered on the selected computer: bound to that machine's target, listed even when it cannot run. */
    data class RoleItem(val role: AgentRole, val target: AgentRoleTarget, val unavailable: RoleUnavailable?)

    /** What picking a Role sets: its pinned model, mode and reasoning, and any other pinned options. */
    data class RoleChoice(val modelId: String?, val modeId: String?, val effort: String?, val options: Map<String, Any>)

    /** The reasoning option a Role pins; Android sends it as `effort` (runtime `reasoning_effort`). */
    const val EFFORT_OPTION = "reasoning_effort"

    /**
     * Option values a new chat sends beyond model / mode / effort: the applied Role's pins, then
     * the Plan and Fast switches picked on the page ([plan] / [fast] null = untouched). A switch
     * the agent or [modelId] does not offer is dropped, as web's run-config sheet.
     */
    fun optionValues(
        capability: CreationCapability?, roleOptions: Map<String, Any>, modelId: String?, plan: Boolean?, fast: Boolean?,
        permission: Pair<String, String>? = null,
        extraOptions: Map<String, Any> = emptyMap(),
    ): Map<String, Any> = roleOptions + extraOptions + listOfNotNull(
        permission,
        plan?.let { capability?.planValue(it) },
        fast?.let { capability?.fastValue(it, modelId) },
    )

    /** Roles with a target on [machineId], by name; one whose agent is gone or offline says why. */
    fun roleItems(roles: List<AgentRole>, machineId: String?, onlineAgents: List<CreationAgent>): List<RoleItem> {
        if (machineId == null) return emptyList()
        return roles.mapNotNull { role ->
            val target = role.targets.firstOrNull { it.machineId == machineId } ?: return@mapNotNull null
            val reason = when {
                target.state == "machineUnavailable" -> RoleUnavailable.Machine
                target.state == "agentUnavailable" -> RoleUnavailable.Agent
                onlineAgents.none { it.machineId == machineId && it.id == target.agentConfigId } -> RoleUnavailable.Offline
                else -> null
            }
            RoleItem(role, target, reason)
        }.sortedWith(compareBy<RoleItem, String>(String.CASE_INSENSITIVE_ORDER) { it.role.name }.thenBy { it.role.id })
    }

    fun roleChoice(target: AgentRoleTarget, effortId: String? = null): RoleChoice {
        val pinned = target.runConfig
        val keys = app.lody.android.runtime.reasoningEffortOptionKeys(effortId)
        val effort = keys.firstNotNullOfOrNull { pinned.options[it] as? String }
        return RoleChoice(pinned.modelId, pinned.modeId, effort, pinned.options - keys.toSet())
    }

    /**
     * Web `isComposerAgentRoleApplied`: the Role names the composer only while its agent and every
     * non-Plan value it pins are what will run.
     */
    fun roleApplied(
        item: RoleItem,
        agentId: String?,
        modelId: String?,
        modeId: String?,
        effort: String?,
        options: Map<String, Any>? = null,
        effortId: String? = null,
    ): Boolean {
        if (item.unavailable != null || agentId != item.target.agentConfigId) return false
        val pinned = item.target.runConfig
        if (pinned.modelId != null && pinned.modelId != modelId) return false
        if (pinned.modeId != null && pinned.modeId != modeId) return false
        val keys = app.lody.android.runtime.reasoningEffortOptionKeys(effortId)
        val pinnedEffort = keys.firstNotNullOfOrNull { pinned.options[it] }
        val selectedEffort = effort?.takeIf { it.isNotBlank() }
            ?: keys.firstNotNullOfOrNull { key -> options?.get(key)?.takeUnless { it is String && it.isBlank() } }
        if (pinnedEffort != null && pinnedEffort != selectedEffort) return false
        if (options != null) {
            for ((key, value) in pinned.options) {
                if (key in keys || key == "plan_mode" || key == "collaboration_mode") continue
                if (options[key] != value) return false
            }
        }
        return true
    }
}
