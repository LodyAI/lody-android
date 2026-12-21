package app.lody.android.home

import app.lody.android.BackendEnvironment
import app.lody.android.auth.AccountController
import app.lody.android.chat.GitHubHttp
import app.lody.android.chat.GitHubHttpClient
import app.lody.android.cloud.CloudMachineDisplayInfo
import app.lody.android.cloud.CloudMachineDisplayState
import app.lody.android.runtime.MachineRuntimeAgent
import app.lody.android.runtime.MachineRuntimeItem
import app.lody.android.runtime.MachineRuntimeProject
import app.lody.android.runtime.MachineSettingsAction
import app.lody.android.runtime.RuntimeCommand
import app.lody.android.runtime.RuntimeOwner
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

data class MachineVisibilityRecord(
    val machineId: String,
    val ownerUserId: String,
    val sharedWithTeam: Boolean,
    val updatedAt: Double,
)

data class MachineOverlay(
    val visibility: List<MachineVisibilityRecord> = emptyList(),
    val memberNames: Map<String, String> = emptyMap(),
    val isWorkspaceAdmin: Boolean = false,
    val isMultiMember: Boolean = false,
    val visibilityLoaded: Boolean = false,
)

data class MachinesSnapshot(
    val userId: String,
    val workspaceId: String,
    val encrypted: Boolean,
    val presenceState: String,
    val machines: List<MachineRuntimeItem>,
    val overlay: MachineOverlay,
) {
    val presenceLive: Boolean get() = presenceState == "live"
}

enum class MachinePresence { ONLINE, OFFLINE, UNKNOWN }

enum class MachineOsKind { MAC, WINDOWS, OTHER }

/** One machine (personal or Cloud Compute) as the mobile list and detail show it. */
data class ResolvedMachine(
    val item: MachineRuntimeItem,
    val ownerUserId: String,
    val isOwn: Boolean,
    val ownerDisplayName: String?,
    val sharedWithTeam: Boolean,
    /** Own, unshared, in a plaintext multi-member workspace whose visibility loaded: the list's lock. */
    val isPrivate: Boolean,
    val presence: MachinePresence,
    val isCloud: Boolean = false,
    val cloud: CloudMachineDisplayInfo? = null,
) {
    val id: String get() = item.id
    val displayName: String get() = cloud?.displayName?.takeIf { it.isNotBlank() } ?: item.name.ifBlank { item.id }
    val isOnline: Boolean get() = cloud?.let { it.displayState == CloudMachineDisplayState.AWAKE } ?: (presence == MachinePresence.ONLINE)

    val osKind: MachineOsKind
        get() = when (item.os.lowercase()) {
            "darwin" -> MachineOsKind.MAC
            "win32", "windows" -> MachineOsKind.WINDOWS
            else -> MachineOsKind.OTHER
        }

    val osLabel: String
        get() = when (item.os.lowercase()) {
            "darwin" -> "macOS"
            "linux" -> "Linux"
            "win32", "windows" -> "Windows"
            else -> item.os
        }

    /** `macOS · v0.120.0`, without empty parts. */
    val systemLine: String
        get() = listOfNotNull(
            osLabel.takeIf { it.isNotBlank() },
            item.cliVersion.takeIf { it.isNotBlank() }?.let { "v$it" },
        ).joinToString(" · ")
}

data class MachineGroups(val mine: List<ResolvedMachine>, val teammates: List<ResolvedMachine>) {
    val all: List<ResolvedMachine> get() = mine + teammates
    val count: Int get() = mine.size + teammates.size
}

/** What the detail page may offer for one machine; rows outside these are not drawn. */
data class MachinePermissions(
    val canRename: Boolean,
    val canShare: Boolean,
    val canPing: Boolean,
    /** Revoke also needs a revocable credential count above zero, read separately. */
    val canRevoke: Boolean,
    val canRemove: Boolean,
) {
    companion object {
        fun resolve(machine: ResolvedMachine, snapshot: MachinesSnapshot, live: Boolean): MachinePermissions {
            if (machine.isCloud) {
                return MachinePermissions(
                    canRename = false,
                    canShare = false,
                    // Like desktop: only your own cloud machine, and only while it is awake.
                    canPing = live && snapshot.userId.isNotEmpty() && machine.ownerUserId == snapshot.userId &&
                        machine.cloud?.displayState == CloudMachineDisplayState.AWAKE,
                    canRevoke = false,
                    canRemove = false,
                )
            }
            val own = machine.isOwn && live
            val plaintext = !snapshot.encrypted
            val offline = machine.presence == MachinePresence.OFFLINE
            return MachinePermissions(
                canRename = own,
                canShare = own && plaintext && snapshot.overlay.isMultiMember && snapshot.overlay.visibilityLoaded,
                canPing = own && machine.isOnline,
                canRevoke = own && plaintext,
                canRemove = live && offline && (machine.isOwn || snapshot.overlay.isWorkspaceAdmin),
            )
        }
    }
}

internal object MachinesProjection {
    /** Mobile hides cloud machines entirely: declared cloud hosts and the workspace service principal. */
    fun isCloud(item: MachineRuntimeItem, ownerUserId: String): Boolean =
        item.hostType.equals("cloud", ignoreCase = true) ||
            ownerUserId.startsWith("svc_ws_") ||
            item.ownerUserId.startsWith("svc_ws_")

    fun resolve(
        snapshot: MachinesSnapshot,
        cloudInfoById: Map<String, CloudMachineDisplayInfo> = emptyMap(),
        allowCloud: Boolean = !snapshot.encrypted,
    ): List<ResolvedMachine> {
        val visById = snapshot.overlay.visibility.associateBy { it.machineId }
        val separatesPrivate = !snapshot.encrypted && snapshot.overlay.isMultiMember && snapshot.overlay.visibilityLoaded
        val cloudEnabled = !snapshot.encrypted && allowCloud
        val activeCloudById = if (cloudEnabled) cloudInfoById else emptyMap()
        val fromCatalog = snapshot.machines.mapNotNull { item ->
            val vis = visById[item.id]
            val owner = (vis?.ownerUserId?.takeIf { it.isNotBlank() } ?: item.ownerUserId).trim()
            val cloudInfo = activeCloudById[item.id]
            val cloudMachine = isCloud(item, owner) || cloudInfo != null
            if (!cloudEnabled && cloudMachine) return@mapNotNull null
            if (cloudMachine) {
                return@mapNotNull ResolvedMachine(
                    item = item,
                    ownerUserId = owner,
                    isOwn = false,
                    ownerDisplayName = null,
                    sharedWithTeam = vis?.sharedWithTeam ?: true,
                    isPrivate = false,
                    presence = when {
                        cloudInfo != null ->
                            if (cloudInfo.displayState == CloudMachineDisplayState.AWAKE) MachinePresence.ONLINE else MachinePresence.OFFLINE
                        !snapshot.presenceLive -> MachinePresence.UNKNOWN
                        item.online -> MachinePresence.ONLINE
                        else -> MachinePresence.OFFLINE
                    },
                    isCloud = true,
                    cloud = cloudInfo,
                )
            }
            val isOwn = snapshot.userId.isNotEmpty() && owner == snapshot.userId
            val shared = vis?.sharedWithTeam ?: false
            ResolvedMachine(
                item = item,
                ownerUserId = owner,
                isOwn = isOwn,
                ownerDisplayName = if (isOwn) null else snapshot.overlay.memberNames[owner]?.takeIf { it.isNotBlank() },
                sharedWithTeam = shared,
                isPrivate = isOwn && !shared && separatesPrivate,
                presence = when {
                    !snapshot.presenceLive -> MachinePresence.UNKNOWN
                    item.online -> MachinePresence.ONLINE
                    else -> MachinePresence.OFFLINE
                },
            )
        }
        val catalogIds = fromCatalog.mapTo(hashSetOf()) { it.id }
        val placeholders = activeCloudById.values.mapNotNull { info ->
            if (info.machineId in catalogIds) return@mapNotNull null
            val syntheticItem = MachineRuntimeItem(
                id = info.machineId,
                name = info.displayName,
                os = "linux",
                cliVersion = "",
                ownerUserId = "",
                hostType = "cloud",
                online = info.displayState == CloudMachineDisplayState.AWAKE,
            )
            ResolvedMachine(
                item = syntheticItem,
                ownerUserId = "",
                isOwn = false,
                ownerDisplayName = null,
                sharedWithTeam = true,
                isPrivate = false,
                presence = if (info.displayState == CloudMachineDisplayState.AWAKE) MachinePresence.ONLINE else MachinePresence.OFFLINE,
                isCloud = true,
                cloud = info,
            )
        }
        return fromCatalog + placeholders
    }

    private val order = compareByDescending<ResolvedMachine> { it.isOnline }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.displayName }
        .thenBy { it.id }

    fun groups(machines: List<ResolvedMachine>): MachineGroups = MachineGroups(
        mine = machines.filter { it.isOwn }.sortedWith(order),
        teammates = machines.filterNot { it.isOwn }.sortedWith(order),
    )

    fun search(groups: MachineGroups, query: String): MachineGroups {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return groups
        fun matches(machine: ResolvedMachine) = listOfNotNull(
            machine.displayName,
            machine.ownerDisplayName,
            machine.osLabel,
            machine.item.cliVersion,
            if (machine.isCloud) "cloud" else null,
            machine.cloud?.shape?.wire,
            machine.cloud?.region,
        ).any { it.lowercase().contains(needle) }
        return MachineGroups(groups.mine.filter(::matches), groups.teammates.filter(::matches))
    }

    /** The list shows a search field only past this many machines. */
    const val SEARCH_THRESHOLD = 8
}

class MachineSettingsFailure(val code: String) : Exception(code)

/** The runtime or service error code behind a failed write, for the toast copy. */
internal fun machineFailureCode(error: Throwable): String =
    (error as? app.lody.android.runtime.RuntimeException)?.fault?.code
        ?: (error as? MachineSettingsFailure)?.code
        ?: "machine_write_unknown"

/** One Ping as desktop runs it: the round trip in ms, a failure, or no reply within [MACHINE_PING_TIMEOUT_MS]. */
internal sealed interface MachinePingOutcome {
    data class Reached(val ms: Int) : MachinePingOutcome
    data object Failed : MachinePingOutcome
    data object TimedOut : MachinePingOutcome
}

internal const val MACHINE_PING_TIMEOUT_MS = 30_000L

internal suspend fun machinePingOutcome(ping: suspend () -> Int): MachinePingOutcome = try {
    withTimeoutOrNull(MACHINE_PING_TIMEOUT_MS) { ping() }?.let { MachinePingOutcome.Reached(it) } ?: MachinePingOutcome.TimedOut
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    if ("timeout" in machineFailureCode(error)) MachinePingOutcome.TimedOut else MachinePingOutcome.Failed
}

/** The last Ping latency per machine, in process memory only; Machines rows and the AI Providers page share it. */
internal object MachinePingLatencies {
    private val values = mutableStateMapOf<String, Int>()
    private fun key(scope: RuntimeScope, machineId: String) = "${scope.accountId}\u0000${scope.workspaceId}\u0000$machineId"
    fun get(scope: RuntimeScope, machineId: String): Int? = values[key(scope, machineId)]
    fun record(scope: RuntimeScope, machineId: String, outcome: MachinePingOutcome) {
        if (outcome is MachinePingOutcome.Reached) values[key(scope, machineId)] = outcome.ms
    }
}

/** `machine/ping` through the runtime's Machines settings command (the Machines page and the AI Providers page). */
internal suspend fun RuntimeOwner.pingMachine(scope: RuntimeScope, machineId: String): Int {
    val result = use(scope) {
        (it.execute(RuntimeCommand.MachineSettings(MachineSettingsAction.Ping(machineId))) as RuntimeResult.MachineSettings).value
    }
    return result.latencyMs ?: throw MachineSettingsFailure("machine_ping_failed")
}

interface MachinesService {
    suspend fun load(scope: RuntimeScope, encrypted: Boolean): MachinesSnapshot
    suspend fun rename(scope: RuntimeScope, machineId: String, expectedName: String, newName: String)
    suspend fun removeOffline(scope: RuntimeScope, machineId: String, allowAdmin: Boolean)
    suspend fun ping(scope: RuntimeScope, machineId: String): Int
    suspend fun setShared(scope: RuntimeScope, machineId: String, shared: Boolean)
    suspend fun credentialCount(scope: RuntimeScope, machineId: String): Int
    suspend fun revokeCredentials(scope: RuntimeScope, machineId: String): Int
}

/**
 * The `machines` settings snapshot. Version 2 dropped every cloud field; older rows still decode,
 * and their cloud machines are filtered out by [MachinesProjection] like live ones.
 */
internal object MachinesSnapshotJson {
    const val VERSION = 2

    fun encode(snapshot: MachinesSnapshot): JSONObject = JSONObject()
        .put("version", VERSION)
        .put("userId", snapshot.userId)
        .put("workspaceId", snapshot.workspaceId)
        .put("encrypted", snapshot.encrypted)
        .put("presenceState", snapshot.presenceState)
        .put("machines", JSONArray(snapshot.machines.map { m ->
            JSONObject()
                .put("id", m.id).put("name", m.name).put("os", m.os)
                .put("cliVersion", m.cliVersion).put("ownerUserId", m.ownerUserId)
                .put("hostType", m.hostType).put("online", m.online)
                .put("projects", JSONArray(m.projects.map { p ->
                    JSONObject().put("id", p.id).put("localProjectId", p.localProjectId).put("name", p.name).put("rootPath", p.rootPath)
                }))
                .put("agents", JSONArray(m.agents.map { a ->
                    JSONObject().put("id", a.id).put("name", a.name).apply {
                        a.cliType?.let { put("cliType", it) }
                        a.agentType?.let { put("agentType", it) }
                    }
                }))
        }))
        .put("visibility", JSONArray(snapshot.overlay.visibility.map { v ->
            JSONObject().put("machineId", v.machineId).put("ownerUserId", v.ownerUserId)
                .put("sharedWithTeam", v.sharedWithTeam).put("updatedAt", v.updatedAt)
        }))
        .put("memberNames", JSONObject().apply { snapshot.overlay.memberNames.forEach { (id, name) -> put(id, name) } })
        .put("isWorkspaceAdmin", snapshot.overlay.isWorkspaceAdmin)
        .put("isMultiMember", snapshot.overlay.isMultiMember)
        .put("visibilityLoaded", snapshot.overlay.visibilityLoaded)

    fun decode(json: JSONObject): MachinesSnapshot? = try {
        if (json.optInt("version", 1) > VERSION) throw IllegalStateException("future")
        val machines = json.optJSONArray("machines")?.let { arr ->
            (0 until arr.length()).map { idx ->
                val row = arr.getJSONObject(idx)
                val projects = row.optJSONArray("projects")?.let { pArr ->
                    (0 until pArr.length()).map { pIdx ->
                        val p = pArr.getJSONObject(pIdx)
                        MachineRuntimeProject(p.getString("id"), p.optString("localProjectId"), p.optString("name"), p.optString("rootPath"))
                    }
                }.orEmpty()
                val agents = row.optJSONArray("agents")?.let { aArr ->
                    (0 until aArr.length()).map { aIdx ->
                        val a = aArr.getJSONObject(aIdx)
                        MachineRuntimeAgent(a.getString("id"), a.optString("name"), a.optString("cliType").ifBlank { null }, a.optString("agentType").ifBlank { null })
                    }
                }.orEmpty()
                MachineRuntimeItem(
                    id = row.getString("id"),
                    name = row.optString("name"),
                    os = row.optString("os"),
                    cliVersion = row.optString("cliVersion"),
                    ownerUserId = row.optString("ownerUserId"),
                    hostType = row.optString("hostType", "personal"),
                    online = row.optBoolean("online", false),
                    projects = projects,
                    agents = agents,
                )
            }
        }.orEmpty()
        val visibility = json.optJSONArray("visibility")?.let { arr ->
            (0 until arr.length()).map { idx ->
                val v = arr.getJSONObject(idx)
                MachineVisibilityRecord(v.getString("machineId"), v.getString("ownerUserId"), v.optBoolean("sharedWithTeam"), v.optDouble("updatedAt", 0.0))
            }
        }.orEmpty()
        val names = json.optJSONObject("memberNames")?.let { obj ->
            obj.keys().asSequence().mapNotNull { key -> obj.optString(key).takeIf { it.isNotBlank() }?.let { key to it } }.toMap()
        }.orEmpty()
        MachinesSnapshot(
            userId = json.getString("userId"),
            workspaceId = json.getString("workspaceId"),
            encrypted = json.optBoolean("encrypted", false),
            presenceState = json.optString("presenceState", "unknown"),
            machines = machines,
            overlay = MachineOverlay(
                visibility = visibility,
                memberNames = names,
                isWorkspaceAdmin = json.optBoolean("isWorkspaceAdmin", false),
                isMultiMember = json.optBoolean("isMultiMember", false),
                visibilityLoaded = json.optBoolean("visibilityLoaded", false),
            ),
        )
    } catch (_: Exception) {
        null
    }
}

/**
 * Disk snapshot cache boundary for Settings › Machines.
 * Skips unencrypted reads/writes for E2EE scopes and deletes any stale cached snapshot for them.
 */
internal object MachinesSnapshotCachePolicy {
    const val CACHE_KIND = "machines"

    suspend fun read(
        cache: SettingsSnapshotStore?,
        scope: RuntimeScope,
        encrypted: Boolean,
    ): MachinesSnapshot? {
        if (cache == null) return null
        if (encrypted) {
            cache.deleteSettings(scope, CACHE_KIND)
            return null
        }
        val decoded = cache.readSettings(scope, CACHE_KIND)?.let(MachinesSnapshotJson::decode) ?: return null
        if (decoded.encrypted || decoded.userId != scope.accountId || decoded.workspaceId != scope.workspaceId) {
            if (decoded.encrypted) {
                cache.deleteSettings(scope, CACHE_KIND)
            }
            return null
        }
        return decoded
    }

    suspend fun write(
        cache: SettingsSnapshotStore?,
        scope: RuntimeScope,
        snapshot: MachinesSnapshot,
    ) {
        if (cache == null) return
        if (snapshot.encrypted) {
            cache.deleteSettings(scope, CACHE_KIND)
            return
        }
        cache.writeSettings(scope, CACHE_KIND, MachinesSnapshotJson.encode(snapshot))
    }
}

internal class LiveMachinesService(
    private val runtimeOwner: RuntimeOwner,
    private val account: AccountController,
    private val http: GitHubHttp = GitHubHttpClient(),
) : MachinesService {
    private suspend fun convexCall(scope: RuntimeScope, kind: String, path: String, args: JSONObject): Any? =
        account.withVerifiedAccount(scope) { credential ->
            val authRes = http.request("GET", "${BackendEnvironment.site}/api/auth/convex/token", credential.token, null)
            if (authRes.first !in 200..299) throw MachineSettingsFailure("unavailable")
            val token = (JSONObject(authRes.second).opt("token") as? String)?.takeIf { it.isNotBlank() }
                ?: throw MachineSettingsFailure("unavailable")
            val res = http.request(
                "POST",
                "${BackendEnvironment.convex}/api/$kind",
                token,
                JSONObject().put("path", path).put("format", "convex_encoded_json").put("args", JSONArray().put(args)),
            )
            if (res.first !in 200..299) throw MachineSettingsFailure("unavailable")
            val body = JSONObject(res.second)
            if (body.optString("status") != "success") throw MachineSettingsFailure("unavailable")
            body.opt("value")
        }

    private suspend fun fetchOrganization(scope: RuntimeScope): Triple<Map<String, String>, Boolean, Int>? = try {
        account.withVerifiedAccount(scope) { credential ->
            val res = http.request(
                "GET",
                "${BackendEnvironment.site}/api/auth/organization/get-full-organization?organizationId=${scope.workspaceId}",
                credential.token,
                null,
            )
            if (res.first !in 200..299) return@withVerifiedAccount null
            val org = JSONObject(res.second)
            if (org.optString("id") != scope.workspaceId) return@withVerifiedAccount null
            val members = org.optJSONArray("members") ?: return@withVerifiedAccount null
            val names = mutableMapOf<String, String>()
            var isAdmin = false
            for (i in 0 until members.length()) {
                val member = members.optJSONObject(i) ?: continue
                val uid = member.optString("userId").takeIf { it.isNotBlank() } ?: continue
                val user = member.optJSONObject("user")
                val name = user?.optString("name")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: user?.optString("email")?.trim()?.takeIf { it.isNotEmpty() }
                if (name != null) names[uid] = name
                if (uid == scope.accountId) {
                    val roles = member.optString("role").split(",").map { it.trim().lowercase() }.toSet()
                    isAdmin = "owner" in roles || "admin" in roles
                }
            }
            Triple(names, isAdmin, members.length())
        }
    } catch (_: Exception) {
        null
    }

    override suspend fun load(scope: RuntimeScope, encrypted: Boolean): MachinesSnapshot {
        val runtimeResult = runtimeOwner.use(scope) {
            (it.execute(RuntimeCommand.MachineSettings(MachineSettingsAction.List)) as RuntimeResult.MachineSettings).value
        }
        val org = fetchOrganization(scope)
        var overlay = MachineOverlay(
            memberNames = org?.first.orEmpty(),
            isWorkspaceAdmin = org?.second ?: false,
            isMultiMember = (org?.third ?: 0) > 1,
        )
        if (!encrypted) {
            val wsArgs = JSONObject().put("workspaceId", scope.workspaceId)
            val visRows = try { convexCall(scope, "query", "machines:listVisibleMachines", wsArgs) as? JSONArray } catch (_: Exception) { null }
            if (visRows != null) {
                overlay = overlay.copy(visibility = parseVisibility(visRows), visibilityLoaded = true)
            }
        }
        return MachinesSnapshot(
            userId = scope.accountId,
            workspaceId = scope.workspaceId,
            encrypted = encrypted,
            presenceState = runtimeResult.presenceState,
            machines = runtimeResult.machines,
            overlay = overlay,
        )
    }

    override suspend fun rename(scope: RuntimeScope, machineId: String, expectedName: String, newName: String) {
        runtimeOwner.use(scope) {
            it.execute(RuntimeCommand.MachineSettings(MachineSettingsAction.Rename(machineId, expectedName, newName)))
        }
    }

    override suspend fun removeOffline(scope: RuntimeScope, machineId: String, allowAdmin: Boolean) {
        runtimeOwner.use(scope) {
            it.execute(RuntimeCommand.MachineSettings(MachineSettingsAction.Remove(machineId, allowAdmin)))
        }
    }

    override suspend fun ping(scope: RuntimeScope, machineId: String): Int = runtimeOwner.pingMachine(scope, machineId)

    override suspend fun setShared(scope: RuntimeScope, machineId: String, shared: Boolean) {
        convexCall(
            scope,
            "mutation",
            "machines:setMachineSharedWithTeam",
            JSONObject().put("workspaceId", scope.workspaceId).put("machineId", machineId).put("sharedWithTeam", shared),
        )
        val rows = convexCall(scope, "query", "machines:listVisibleMachines", JSONObject().put("workspaceId", scope.workspaceId)) as? JSONArray
            ?: throw MachineSettingsFailure("unavailable")
        if (parseVisibility(rows).none { it.machineId == machineId && it.sharedWithTeam == shared }) {
            throw MachineSettingsFailure("unavailable")
        }
    }

    override suspend fun credentialCount(scope: RuntimeScope, machineId: String): Int {
        val obj = convexCall(
            scope,
            "query",
            "machineCredentials:getMachineCredentialState",
            JSONObject().put("workspaceId", scope.workspaceId).put("machineId", machineId),
        ) as? JSONObject ?: return 0
        return obj.optInt("revocableCount", 0).coerceAtLeast(0)
    }

    override suspend fun revokeCredentials(scope: RuntimeScope, machineId: String): Int {
        val obj = convexCall(
            scope,
            "mutation",
            "machineCredentials:revokeMachineCredentials",
            JSONObject().put("workspaceId", scope.workspaceId).put("machineId", machineId),
        ) as? JSONObject ?: throw MachineSettingsFailure("unavailable")
        return obj.optInt("revokedCount", 1).coerceAtLeast(0)
    }

    private fun parseVisibility(rows: JSONArray): List<MachineVisibilityRecord> =
        (0 until rows.length()).mapNotNull { idx ->
            val row = rows.optJSONObject(idx) ?: return@mapNotNull null
            val id = row.optString("machineId").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val owner = row.optString("ownerUserId").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            MachineVisibilityRecord(id, owner, row.optBoolean("sharedWithTeam"), row.optDouble("updatedAt", 0.0))
        }
}
