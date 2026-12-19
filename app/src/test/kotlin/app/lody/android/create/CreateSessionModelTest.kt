package app.lody.android.create

import app.lody.android.runtime.CatalogProject
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.CreationCapability
import app.lody.android.runtime.CreationChoice
import app.lody.android.runtime.CreationConfigOption
import app.lody.android.runtime.CreationSelectOption
import app.lody.android.runtime.LastTargetPrefs
import app.lody.android.runtime.RunConfigPrefs
import app.lody.android.runtime.RunSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CreateSessionModelTest {
    @Test
    fun recentProjectsDoNotRestoreASelectionFromAnotherComputer() {
        val catalog = snapshot.copy(projects = snapshot.projects + listOf(
            CatalogProject("m2:local:b", "m2", "beta", "/b"),
            CatalogProject("group:bound", "m1", "Bound", ""),
            CatalogProject("group:any", "", "Anywhere", ""),
        ))
        for (selected in listOf("m1:local:a", "group:bound")) {
            val target = CreateTarget(projectId = selected, machineId = "m2")
            assertEquals(listOf("github:lody/web", "m2:local:b", "group:any"),
                CreateSessionModel.recent(catalog, target).map { it.id })
        }
    }

    @Test
    fun newChatSendsPlanAndFastPickedOnThePage() {
        val claude = CreationCapability(
            "m1", "builtin", "claude", emptyList(), emptyList(), emptyMap(), defaultModelId = "sonnet",
            switches = listOf(
                CreationConfigOption("plan_mode", null, "boolean", false),
                CreationConfigOption("fast", "model_config", "boolean", false),
            ),
            fastModes = mapOf("opus" to true, "sonnet" to false),
        )
        val role = mapOf<String, Any>("fast" to true, "verbosity" to "low")
        // Untouched switches keep the Role's pins.
        assertEquals(role, CreateSessionModel.optionValues(claude, role, "opus", null, null))
        // Picks override the pins and reach the request.
        assertEquals(mapOf("fast" to false, "verbosity" to "low", "plan_mode" to true),
            CreateSessionModel.optionValues(claude, role, "opus", plan = true, fast = false))
        assertEquals(false, claude.fastOn(mapOf("fast" to false), "opus"))
        // A model without Fast neither offers the switch nor sends a pick for it.
        assertEquals(null, claude.fastOn(emptyMap(), "sonnet"))
        assertEquals(mapOf("plan_mode" to true), CreateSessionModel.optionValues(claude, emptyMap(), "sonnet", true, true))
    }

    private val snapshot = CatalogSnapshot(
        revision = 1,
        projects = listOf(
            CatalogProject("m1:local:a", "m1", "alpha", "/a"),
            CatalogProject("github:lody/web", "", "lody/web", ""),
            CatalogProject("m1:unassigned", "m1", "", ""),
        ),
        sessions = listOf(
            CatalogSession("s1", "m1", "github:lody/web", "t", "idle", false, false, "2026", lastMessageAt = 20),
            CatalogSession("s2", "m1", "m1:local:a", "t", "idle", false, false, "2026", lastMessageAt = 10),
        ),
        machineIds = listOf("m1", "m2"),
        machineNames = mapOf("m1" to "MacBook"),
    )

    @Test
    fun sleepingCloudCanBePickedBeforeCatalogSyncAndKeepsItsSelection() {
        val local = snapshot.copy(machineIds = listOf("m1"))
        val catalog = CreateSessionModel.catalogWith(local, readyCloudNames = mapOf("cloud" to "Runner"))
        assertTrue(CreateSessionModel.machineChoosable(catalog))
        assertTrue(CreateSessionModel.machines(catalog, emptySet()).contains("cloud" to "Runner"))
        val chosen = CreateSessionModel.pickMachine(catalog, CreateTarget(chat = true, machineId = "m1"), "cloud")
        assertEquals("cloud", chosen.machineId)
        val synced = CreateSessionModel.catalogWith(catalog, readyCloudNames = mapOf("cloud" to "Runner"))
        assertEquals(1, synced.machineIds.count { it == "cloud" })
        assertEquals(chosen, CreateSessionModel.pickMachine(synced, chosen, "cloud"))
    }

    @Test
    fun projectsSkipChatsAndPutTheMostRecentFirst() {
        assertEquals(listOf("github:lody/web", "m1:local:a"), CreateSessionModel.projects(snapshot).map { it.id })
        assertEquals(listOf("m1" to "MacBook", "m2" to "m2"), CreateSessionModel.machines(snapshot))
    }

    @Test
    fun machinesKeepStableOrderWithinPresenceGroups() {
        val catalog = snapshot.copy(machineIds = listOf("offline", "m2", "m1", "offline"))
        assertEquals(listOf("m2", "m1", "offline"), CreateSessionModel.machines(catalog, setOf("m1", "m2")).map { it.first })
        assertEquals(listOf("offline", "m2", "m1"), CreateSessionModel.machines(catalog).map { it.first })
        assertEquals(listOf("offline", "m2", "m1"), CreateSessionModel.machines(catalog, emptySet()).map { it.first })
    }

    @Test
    fun localProjectsFixTheirComputerAndOnlyLocalOnesKeepWorktree() {
        val github = CreateSessionModel.initial(snapshot)
        assertEquals("github:lody/web", github.projectId)
        assertTrue(CreateSessionModel.machineChoosable(snapshot))
        val local = CreateSessionModel.select(snapshot, github.copy(machineId = "m2"), "m1:local:a").copy(worktree = true)
        assertEquals("m1", local.machineId)
        // Another computer has no local project here, so the target becomes a chat on it.
        val moved = CreateSessionModel.pickMachine(snapshot, local, "m2")
        assertTrue(moved.chat)
        assertEquals("m2", moved.machineId)
        assertEquals(listOf("github:lody/web"), CreateSessionModel.recent(snapshot, moved).map { it.id })
        assertFalse(CreateSessionModel.select(snapshot, local, "github:lody/web").worktree)
        val chat = CreateSessionModel.chat(snapshot, local)
        assertTrue(chat.chat)
        assertEquals("m1", chat.machineId)
    }

    @Test
    fun machineKindFollowsOsAndMacName() {
        val machines = snapshot.copy(
            machineIds = listOf("mb", "imac", "win", "box", "unknown"),
            machineNames = mapOf("mb" to "zx-MacBook-Pro", "imac" to "Studio iMac", "win" to "Desk", "box" to "build"),
            machineOs = mapOf("mb" to "darwin", "imac" to "darwin", "win" to "win32", "box" to "linux"),
        )
        fun kind(id: String?) = CreateSessionModel.machineKind(machines, id)
        assertEquals(CreateSessionModel.MachineKind.Laptop, kind("mb"))
        assertEquals(CreateSessionModel.MachineKind.Desktop, kind("imac"))
        assertEquals(CreateSessionModel.MachineKind.Desktop, kind("win"))
        assertEquals(CreateSessionModel.MachineKind.Server, kind("box"))
        assertEquals(CreateSessionModel.MachineKind.Laptop, kind("unknown"))
        assertEquals(CreateSessionModel.MachineKind.Laptop, kind(null))
    }
    @Test fun initialAvailabilityUsesAnOnlineComputerWithoutMovingLocalProjects() {
        val options = app.lody.android.runtime.CreationOptions(listOf(app.lody.android.runtime.CreationAgent("a", "Codex", "m2", "builtin", "codex")), emptyList())
        val github = CreateTarget(projectId = "github:lody/web", machineId = "m1")
        assertEquals("m2", CreateSessionModel.withInitialAvailability(github, options).machineId)
        val local = CreateTarget(projectId = "m1:local:a", machineId = "m1")
        assertEquals(local, CreateSessionModel.withInitialAvailability(local, options))
        assertEquals(github, CreateSessionModel.withInitialAvailability(github, options.copy(agents = emptyList())))
        assertEquals(github, CreateSessionModel.withInitialAvailability(github, options, explicitlySelected = true))
    }
    @Test fun localProjectIdsComeFromTheCatalogIdAndSelectorsBecomeLabels() {
        assertEquals("p", CreateSessionModel.localProjectId("m1", "m1:local:p"))
        assertEquals("folder:with:colons", CreateSessionModel.localProjectId("m1", "m1:local:folder:with:colons"))
        // The daemon id may itself contain ":local:"; only the machine scope is the separator.
        assertEquals("foo:local:bar", CreateSessionModel.localProjectId("m1", "m1:local:foo:local:bar"))
        assertEquals(null, CreateSessionModel.localProjectId("m2", "m1:local:p"))
        assertEquals(null, CreateSessionModel.localProjectId("m1", "github:lody/web"))
        assertEquals(null, CreateSessionModel.localProjectId("m1", "group:g"))
        assertEquals(null, CreateSessionModel.localProjectId("m1", "m1:unassigned"))
        assertEquals(null, CreateSessionModel.localProjectId("m1", null))
        assertEquals(null, CreateSessionModel.localProjectId(null, "m1:local:p"))
        assertEquals("feature/x (本地)", CreateSessionModel.branchLabel("lody:branch:local:feature%2Fx", "本地", "远程"))
        assertEquals("origin/fix+a (remote)", CreateSessionModel.branchLabel("lody:branch:remote:origin:fix%2Ba", "local", "remote"))
        assertEquals("main", CreateSessionModel.branchLabel("main", "本地", "远程"))
    }
    @Test fun localBranchListingNeedsTheAdvertisedCapability() {
        assertFalse(CreateSessionModel.supportsLocalBranchListing(null))
        assertTrue(CreateSessionModel.supportsLocalBranchListing(mapOf("messageQuotes" to 1, "localProjectBranchListing" to 1)))
        assertFalse(CreateSessionModel.supportsLocalBranchListing(mapOf("messageQuotes" to 1)))
    }

    @Test fun restoresLastSelectedMachineProjectAndChatTargetWithCleanFallbacks() {
        val catalog = snapshot.copy(projects = snapshot.projects + listOf(
            CatalogProject("m2:local:b", "m2", "beta", "/b"),
            CatalogProject("group:bound", "m1", "Bound", ""),
            CatalogProject("group:any", "", "Anywhere", ""),
        ))
        // Local project on m2 wins over m1's newer session.
        assertEquals(
            CreateTarget(chat = false, projectId = "m2:local:b", machineId = "m2"),
            CreateSessionModel.restoreTarget(catalog, LastTargetPrefs(chat = false, projectId = "m2:local:b", machineId = "m2")),
        )
        // GitHub project keeps the remembered machine m2 instead of defaulting to m1.
        assertEquals(
            CreateTarget(chat = false, projectId = "github:lody/web", machineId = "m2"),
            CreateSessionModel.restoreTarget(catalog, LastTargetPrefs(chat = false, projectId = "github:lody/web", machineId = "m2")),
        )
        // Chat-only ("No project") keeps chat mode and the remembered machine m2.
        assertEquals(
            CreateTarget(chat = true, projectId = null, machineId = "m2"),
            CreateSessionModel.restoreTarget(catalog, LastTargetPrefs(chat = true, projectId = null, machineId = "m2")),
        )
        // Unbound project group keeps saved machine m2; bound group uses its owning machine m1.
        assertEquals(
            CreateTarget(chat = false, projectId = "group:any", machineId = "m2"),
            CreateSessionModel.restoreTarget(catalog, LastTargetPrefs(chat = false, projectId = "group:any", machineId = "m2")),
        )
        assertEquals(
            CreateTarget(chat = false, projectId = "group:bound", machineId = "m1"),
            CreateSessionModel.restoreTarget(catalog, LastTargetPrefs(chat = false, projectId = "group:bound", machineId = "m2")),
        )
        // Deleted project on an existing machine keeps that machine (local project fallback, else chat).
        assertEquals(
            CreateTarget(chat = false, projectId = "m2:local:b", machineId = "m2"),
            CreateSessionModel.restoreTarget(catalog, LastTargetPrefs(chat = false, projectId = "m2:local:gone", machineId = "m2")),
        )
        assertEquals(
            CreateTarget(chat = true, projectId = null, machineId = "m2"),
            CreateSessionModel.restoreTarget(snapshot, LastTargetPrefs(chat = false, projectId = "m2:local:gone", machineId = "m2")),
        )
        // Deleted machine with an existing GitHub repo keeps the repo on the first known machine.
        assertEquals(
            CreateTarget(chat = false, projectId = "github:lody/web", machineId = "m1"),
            CreateSessionModel.restoreTarget(catalog, LastTargetPrefs(chat = false, projectId = "github:lody/web", machineId = "m9")),
        )
        // Neither saved project nor saved machine exists: let initial() decide.
        assertNull(CreateSessionModel.restoreTarget(catalog, LastTargetPrefs(chat = false, projectId = "m9:local:gone", machineId = "m9")))
        assertNull(CreateSessionModel.restoreTarget(catalog, null))
    }

    @Test fun recordsSelectionsWithoutPollutingRecentsAndFiltersDroppedCapabilities() {
        val target = CreateTarget(chat = false, projectId = "github:lody/web", machineId = "m2")
        val selection = RunSelection(
            agentId = "claude",
            modelId = "opus",
            modeId = null,
            effort = "high",
            permissionOptionId = "permission_mode",
            permissionOptionValue = "auto",
            agentRoleId = "role-1",
        )
        val afterTarget = CreateSessionModel.withTarget(RunConfigPrefs(), target)
        assertEquals(LastTargetPrefs(chat = false, projectId = "github:lody/web", machineId = "m2"), afterTarget.lastTarget)
        assertTrue(afterTarget.recents.isEmpty())

        val afterSelection = CreateSessionModel.withMachineSelection(afterTarget, "m2", selection)
        assertEquals(selection, afterSelection.machines["m2"])
        assertEquals(afterTarget.lastTarget, afterSelection.lastTarget)
        assertTrue(afterSelection.recents.isEmpty())

        val started = CreateSessionModel.started(afterSelection, "m2", selection, "role-1", 1000L, target = target)
        assertEquals(1, started.recents.size)
        assertEquals("role-1", started.recents.single().agentRoleId)
        assertNull(started.recents.single().selection.agentRoleId)
        assertEquals("role-1", started.machines["m2"]?.agentRoleId)
        assertEquals(LastTargetPrefs(chat = false, projectId = "github:lody/web", machineId = "m2"), started.lastTarget)

        // Different permission values create distinct recent keys.
        val yoloKey = CreateSessionModel.recentKey("m2", selection.copy(permissionOptionValue = "yolo"), "role-1")
        val autoKey = CreateSessionModel.recentKey("m2", selection, "role-1")
        assertTrue(yoloKey != autoKey)

        // Capability filtering preserves supported values and drops removed ones.
        val fullCapability = CreationCapability(
            machineId = "m2", cliType = "builtin", agentType = "claude",
            models = listOf(CreationChoice("opus", "Opus")),
            modes = emptyList(),
            efforts = mapOf("opus" to listOf("low", "high")),
            permissionOption = CreationSelectOption("permission_mode", "Permission", "_permission", "default", listOf(CreationChoice("default", "Default"), CreationChoice("auto", "Auto"))),
        )
        assertEquals(selection, CreateSessionModel.applicable(selection, null))
        assertEquals(selection, CreateSessionModel.applicable(selection, fullCapability))

        val narrowed = fullCapability.copy(
            efforts = mapOf("opus" to listOf("low")),
            permissionOption = fullCapability.permissionOption?.copy(options = listOf(CreationChoice("default", "Default"))),
        )
        assertEquals(
            RunSelection(agentId = "claude", modelId = "opus", modeId = null, effort = null, permissionOptionId = null, permissionOptionValue = null, agentRoleId = "role-1"),
            CreateSessionModel.applicable(selection, narrowed),
        )
    }

    @Test fun projectPickerSplitsLocalAndGithubFallsBackBeforeLoadAndFilters() {
        val local = CatalogProject("m1:local:app", "m1", "Lody", "/Users/alice/dev/lody")
        val group = CatalogProject("group:g1", "m1", "Monorepo", "2 repositories")
        val cachedRepo = CatalogProject("github:LodyAI/Old", "", "LodyAI/Old", "", repoFullName = "LodyAI/Old")
        val liveRepos = listOf(
            CatalogProject("github:LodyAI/Fresh", "", "LodyAI/Fresh", "", repoFullName = "LodyAI/Fresh"),
            CatalogProject("github:LodyAI/Android", "", "LodyAI/Android", "", repoFullName = "LodyAI/Android"),
        )
        val projects = listOf(local, group, cachedRepo)

        assertEquals(ProjectPickerTab.Local, CreateProjectPickerModel.initialTab(null))
        assertEquals(ProjectPickerTab.Local, CreateProjectPickerModel.initialTab(local.id))
        assertEquals(ProjectPickerTab.GitHub, CreateProjectPickerModel.initialTab(cachedRepo.id))

        assertEquals(listOf(local, group), CreateProjectPickerModel.localProjects(projects))
        assertEquals(listOf(cachedRepo), CreateProjectPickerModel.githubProjects(projects, null))
        assertEquals(liveRepos, CreateProjectPickerModel.githubProjects(projects, liveRepos))

        assertEquals(listOf(local), CreateProjectPickerModel.filter(listOf(local, group), "alice/dev"))
        assertEquals(listOf(liveRepos[1]), CreateProjectPickerModel.filter(liveRepos, "android"))
        assertEquals(liveRepos, CreateProjectPickerModel.filter(liveRepos, "   "))

        assertEquals("MacBook · ~/dev/lody", CreateProjectPickerModel.subtitle(local, mapOf("m1" to "MacBook")))
        assertEquals("", CreateProjectPickerModel.subtitle(cachedRepo, mapOf("m1" to "MacBook")))
    }

    @Test
    fun catalogWithMergesAddedLocalProjectsWithoutDuplicatesAndReplacesGroups() {
        val existing = snapshot.projects.first()
        val fresh = CatalogProject("m2:local:fresh", "m2", "fresh", "/Users/dev/fresh")
        val group = CatalogProject("${CreateSessionModel.GROUP_PREFIX}g1", "m1", "Monorepo", "2 repos")

        val merged = CreateSessionModel.catalogWith(
            base = snapshot,
            added = listOf(existing.copy(name = "Stale override"), fresh, fresh),
            groups = listOf(group),
        )
        assertEquals(1, merged.projects.count { it.id == existing.id })
        assertEquals(existing.name, merged.projects.first { it.id == existing.id }.name)
        assertEquals(1, merged.projects.count { it.id == fresh.id })
        assertEquals(1, merged.projects.count { it.id == group.id })

        val selected = CreateSessionModel.select(merged, CreateSessionModel.initial(snapshot), fresh.id)
        assertFalse(selected.chat)
        assertEquals(fresh.id, selected.projectId)
        assertEquals("m2", selected.machineId)
    }

    @Test
    fun filtersPathlessPlaceholdersAndEnforcesSharedMachineProjectVisibility() {
        val placeholder = CatalogProject("m4:local:p1", "m4", "Local project", "")
        val blankPath = CatalogProject("m4:local:p2", "m4", "Blank", "   ")
        val shared = CatalogProject("m4:local:p1", "m4", "Shared App", "/Users/other/shared")
        val unshared = CatalogProject("m4:local:p3", "m4", "Private App", "/Users/other/private")
        val own = CatalogProject("m1:local:mine", "m1", "My App", "/Users/me/app")
        val cloud = CatalogProject("m-cloud:local:svc", "m-cloud", "Cloud App", "/workspace/app")
        val github = CatalogProject("github:LodyAI/Lody", "", "LodyAI/Lody", "")

        assertFalse(CreateSessionModel.isCreatableProject(placeholder))
        assertFalse(CreateSessionModel.isCreatableProject(blankPath))
        assertTrue(CreateSessionModel.isCreatableProject(shared))
        assertTrue(CreateSessionModel.isCreatableProject(github))

        val base = CatalogSnapshot(
            revision = 2,
            projects = listOf(placeholder, blankPath, shared, unshared, own, cloud, github),
            sessions = emptyList(),
            machineIds = listOf("m1", "m4", "m-cloud"),
            machineNames = mapOf("m1" to "My Mac", "m4" to "m4", "m-cloud" to "Cloud"),
            machineOwners = mapOf("m1" to "u-me", "m4" to "u-other", "m-cloud" to "svc_ws_ws-1"),
        )

        // Before visibility loads: own and shared cloud machines stay visible; another member's
        // personal machine fails closed and pathless placeholders stay hidden.
        val pendingCatalog = CreateSessionModel.catalogWith(
            base = base,
            userId = "u-me",
            workspaceId = "ws-1",
            visibility = null,
        )
        assertEquals(listOf("m1:local:mine", "m-cloud:local:svc", "github:LodyAI/Lody"), pendingCatalog.projects.map { it.id })

        // Once visibility loads, only explicitly shared projects on m4 become selectable.
        val visibility = CreateProjectVisibility.fromSnapshot(
            app.lody.android.home.VisibilitySnapshot(
                userId = "u-me",
                rows = listOf(
                    app.lody.android.home.VisibilityRow("m4", "p1", "u-other", sharedWithTeam = true, updatedAt = 1.0),
                    app.lody.android.home.VisibilityRow("m4", "p3", "u-other", sharedWithTeam = false, updatedAt = 1.0),
                ),
                ownedMachineIds = setOf("m1"),
                sharedCloudMachineIds = setOf("m-cloud"),
            ),
        )
        val loadedCatalog = CreateSessionModel.catalogWith(
            base = base,
            userId = "u-me",
            workspaceId = "ws-1",
            visibility = visibility,
        )
        assertEquals(
            listOf("m4:local:p1", "m1:local:mine", "m-cloud:local:svc", "github:LodyAI/Lody"),
            loadedCatalog.projects.map { it.id },
        )
        assertEquals(
            listOf("m4:local:p1", "github:LodyAI/Lody"),
            CreateSessionModel.recent(loadedCatalog, CreateTarget(chat = true, machineId = "m4")).map { it.id },
        )

        // Pathless placeholders are never restored or selected directly.
        val placeholderOnly = base.copy(projects = listOf(placeholder, github))
        assertEquals(
            CreateTarget(chat = true, projectId = null, machineId = "m4"),
            CreateSessionModel.restoreTarget(placeholderOnly, LastTargetPrefs(chat = false, projectId = "m4:local:p1", machineId = "m4")),
        )
    }
}
