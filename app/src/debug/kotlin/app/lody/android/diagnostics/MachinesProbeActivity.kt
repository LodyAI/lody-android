package app.lody.android.diagnostics

import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.designsystem.LodyTheme
import app.lody.android.home.MachineOverlay
import app.lody.android.home.MachineSettingsFailure
import app.lody.android.home.MachineVisibilityRecord
import app.lody.android.home.MachinesScreen
import app.lody.android.home.MachinesService
import app.lody.android.home.MachinesSnapshot
import app.lody.android.runtime.MachineRuntimeAgent
import app.lody.android.runtime.MachineRuntimeItem
import app.lody.android.runtime.MachineRuntimeProject
import app.lody.android.runtime.RuntimeScope

/**
 * Debug-only Settings › Machines fixture. Scenarios: `live` (default, admin), `member`, `e2ee`,
 * `empty` (only a cloud machine, which must stay hidden), `dark` (live in dark theme) and `many`
 * (past the search threshold). Extras: `dark` (Boolean) and `failFirst` (Boolean, first load fails).
 * Every scenario except `many` carries cloud machines so the evidence proves they are filtered out.
 */
class MachinesProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scenario = intent.getStringExtra("scenario") ?: "live"
        val dark = intent.getBooleanExtra("dark", false) || scenario == "dark"
        // The fixture forces its theme, so the system bars follow it rather than the device setting.
        val bars = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        val encrypted = scenario == "e2ee"
        val failFirst = intent.getBooleanExtra("failFirst", false)

        val scope = RuntimeScope("u-me", "ws-fixture")
        val workspace = Workspace(
            id = "ws-fixture",
            name = "Fixture Team",
            slug = "fixture-team",
            image = null,
            contentMode = if (encrypted) WorkspaceContentMode.E2EE else WorkspaceContentMode.PLAINTEXT,
        )
        val service = ProbeMachinesService(scenario = scenario, encrypted = encrypted, failFirst = failFirst)

        setContent {
            LodyTheme(darkTheme = dark) {
                MachinesScreen(
                    service = service,
                    scope = scope,
                    workspace = workspace,
                    cache = null,
                    onBack = { finish() },
                )
            }
        }
    }
}

private class ProbeMachinesService(
    scenario: String,
    private val encrypted: Boolean,
    private var failFirst: Boolean,
) : MachinesService {
    private val isAdmin = scenario != "member"

    private val cloudMachines = listOf(
        // Workspace cloud machine: service-principal owner and cloud host type.
        machine("m-cloud-1", "Lody Cloud Machine", "linux", "svc_ws_ws-fixture", online = true, hostType = "cloud",
            agents = listOf(MachineRuntimeAgent("a-cloud", "Lody Agent", "lody", "lody"))),
        // Declared cloud host owned by the current user: still hidden.
        machine("m-cloud-2", "Cloud Runner", "linux", "u-me", online = false, hostType = "cloud"),
    )

    private val machines: MutableList<MachineRuntimeItem> = when (scenario) {
        "empty" -> cloudMachines.toMutableList()
        "many" -> (
            listOf(
                machine("m-studio", "Studio Mac", "darwin", "u-me", online = true),
                machine("m-air", "MacBook Air", "darwin", "u-me", online = false),
                machine("m-win", "Gaming PC", "win32", "u-me", online = true),
                machine("m-pi", "Raspberry Pi", "linux", "u-me", online = false),
            ) + listOf("Alpha", "Bravo", "Charlie", "Delta", "Echo", "Foxtrot", "Golf", "Hotel").mapIndexed { i, name ->
                machine("m-team-$i", "$name Workstation", if (i % 3 == 0) "win32" else if (i % 3 == 1) "darwin" else "linux",
                    if (i % 2 == 0) "u-alice" else "u-bob", online = i % 3 != 2)
            }
            ).toMutableList()
        else -> (
            listOf(
                machine(
                    "m-studio", "Studio Mac", "darwin", "u-me", online = true,
                    projects = listOf(
                        MachineRuntimeProject("m-studio:local:p1", "p1", "lody-ios", "/Users/leon/lody-ios"),
                        MachineRuntimeProject("m-studio:local:p2", "p2", "lody-android", "/Users/leon/lody-android"),
                    ),
                    agents = listOf(
                        MachineRuntimeAgent("a1", "Claude Code", "claude", "claude"),
                        MachineRuntimeAgent("a2", "Codex", "codex", "codex"),
                        MachineRuntimeAgent("a3", "Team Helper", "custom", null),
                    ),
                ),
                machine(
                    "m-build", "Build Box", "linux", "u-me", online = false, version = "0.119.0",
                    projects = listOf(MachineRuntimeProject("m-build:local:p3", "p3", "ci-runner", "/srv/ci-runner")),
                ),
                machine(
                    "m-alice", "Alice MacBook", "darwin", "u-alice", online = true,
                    projects = listOf(MachineRuntimeProject("m-alice:local:p4", "p4", "design-kit", "/Users/alice/design-kit")),
                    agents = listOf(MachineRuntimeAgent("a4", "Claude Code", "claude", "claude")),
                ),
                machine("m-bob", "Bob Workstation", "win32", "u-bob", online = false, version = "0.118.2"),
            ) + cloudMachines
            ).toMutableList()
    }

    private val visibility: MutableList<MachineVisibilityRecord> = if (encrypted) mutableListOf() else mutableListOf(
        MachineVisibilityRecord("m-studio", "u-me", true, 1000.0),
        MachineVisibilityRecord("m-build", "u-me", false, 1000.0),
        MachineVisibilityRecord("m-alice", "u-alice", true, 1000.0),
        MachineVisibilityRecord("m-bob", "u-bob", true, 1000.0),
        MachineVisibilityRecord("m-cloud-1", "svc_ws_ws-fixture", true, 1000.0),
        MachineVisibilityRecord("m-air", "u-me", false, 1000.0),
    )

    private val credentials = mutableMapOf("m-studio" to 2, "m-build" to 1)

    override suspend fun load(scope: RuntimeScope, encrypted: Boolean): MachinesSnapshot {
        if (failFirst) {
            failFirst = false
            throw MachineSettingsFailure("unavailable")
        }
        return MachinesSnapshot(
            userId = scope.accountId,
            workspaceId = scope.workspaceId,
            encrypted = this.encrypted,
            presenceState = "live",
            machines = machines.toList(),
            overlay = MachineOverlay(
                visibility = visibility.toList(),
                memberNames = mapOf("u-me" to "Leon", "u-alice" to "Alice", "u-bob" to "Bob"),
                isWorkspaceAdmin = isAdmin,
                isMultiMember = true,
                visibilityLoaded = !this.encrypted,
            ),
        )
    }

    override suspend fun rename(scope: RuntimeScope, machineId: String, expectedName: String, newName: String) {
        val idx = machines.indexOfFirst { it.id == machineId }
        if (idx < 0 || machines[idx].name != expectedName) throw MachineSettingsFailure("machine_conflict")
        machines[idx] = machines[idx].copy(name = newName)
    }

    override suspend fun removeOffline(scope: RuntimeScope, machineId: String, allowAdmin: Boolean) {
        if (machines.firstOrNull { it.id == machineId }?.online == true) throw MachineSettingsFailure("machine_online")
        machines.removeAll { it.id == machineId }
        visibility.removeAll { it.machineId == machineId }
    }

    override suspend fun ping(scope: RuntimeScope, machineId: String): Int = 36

    override suspend fun setShared(scope: RuntimeScope, machineId: String, shared: Boolean) {
        val idx = visibility.indexOfFirst { it.machineId == machineId }
        if (idx >= 0) visibility[idx] = visibility[idx].copy(sharedWithTeam = shared)
        else visibility += MachineVisibilityRecord(machineId, "u-me", shared, 2000.0)
    }

    override suspend fun credentialCount(scope: RuntimeScope, machineId: String): Int = credentials[machineId] ?: 0

    override suspend fun revokeCredentials(scope: RuntimeScope, machineId: String): Int {
        val count = credentials[machineId] ?: 0
        credentials[machineId] = 0
        return count
    }

    private companion object {
        fun machine(
            id: String,
            name: String,
            os: String,
            owner: String,
            online: Boolean,
            version: String = "0.120.0",
            hostType: String = "personal",
            projects: List<MachineRuntimeProject> = emptyList(),
            agents: List<MachineRuntimeAgent> = emptyList(),
        ) = MachineRuntimeItem(id, name, os, version, owner, hostType, online, projects, agents)
    }
}
