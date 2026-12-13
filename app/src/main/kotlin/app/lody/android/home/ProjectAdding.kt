package app.lody.android.home

import app.lody.android.auth.AccountController
import app.lody.android.auth.Credential
import app.lody.android.chat.GitHubHttp
import app.lody.android.cloud.CloudMachinesRepository
import app.lody.android.runtime.CatalogProject
import app.lody.android.runtime.RuntimeCommand
import app.lody.android.runtime.RuntimeException as LodyRuntimeException
import app.lody.android.runtime.RuntimeOwner
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID

data class AddMachine(
    val id: String,
    val name: String,
    val os: String? = null,
    val online: Boolean? = null,
    val supportsCreateDirectory: Boolean = false,
    val canAdd: Boolean = true,
    val readyCloud: Boolean = false,
) {
    val selectable: Boolean get() = canAdd && (online != false || readyCloud)
}

data class FolderRoots(
    val platform: String,
    val pathSeparator: String,
    val homeDir: String,
    val drives: List<String> = emptyList(),
)

data class FolderEntry(
    val name: String,
    val path: String,
    val unreadable: Boolean,
    val isGit: Boolean = false,
    val hidden: Boolean = false,
    val registeredProjectId: String? = null,
)

data class FolderListing(
    val path: String,
    val parent: String?,
    val entries: List<FolderEntry>,
    val next: String?,
)

data class AddedLocalProject(
    val project: CatalogProject,
    val alreadyRegistered: Boolean = false,
)

data class GitHubRepo(val fullName: String, val private: Boolean, val enabled: Boolean)

/** The workspace's GitHub App repositories; [canManage] (admin / owner) may add them. Null: not installed. */
data class GitHubRepoList(val canManage: Boolean, val repositories: List<GitHubRepo>?)

class ProjectAddFailure(val code: String) : Exception(code)

/**
 * Add a local folder or a GitHub repository (iOS `LocalProjects` / `DirectoryController`).
 * Local folders go through the shared runtime's `localProjects` (the computer derives the
 * project id from the path, so a folder that is already a project comes back as it is); GitHub
 * repositories are enabled for the workspace (`github:setRepoEnabled`), which is all web's
 * "add" is. Credentials stay native.
 */
interface ProjectAdding {
    suspend fun machines(scope: RuntimeScope, browser: String): List<AddMachine>
    suspend fun roots(scope: RuntimeScope, browser: String, machineId: String): FolderRoots
    suspend fun browse(scope: RuntimeScope, browser: String, machineId: String, path: String?, cursor: String? = null): FolderListing
    /** Creates a single remote subfolder under [parentPath] and returns its absolute path. Never retried. */
    suspend fun createDirectory(scope: RuntimeScope, browser: String, machineId: String, parentPath: String, name: String): String
    /** Registers [path] as a project and returns it. A write: never retried. */
    suspend fun add(scope: RuntimeScope, browser: String, machineId: String, path: String): AddedLocalProject
    /** Fire-and-forget cancellation of in-flight browser RPCs; runs on a long-lived scope so disposal never aborts it. */
    fun cancel(scope: RuntimeScope, browser: String)
    suspend fun repositories(scope: RuntimeScope): GitHubRepoList
    suspend fun enable(scope: RuntimeScope, repo: String)
    /** The GitHub App's install / configure page, carrying a workspace state token. */
    suspend fun installUrl(scope: RuntimeScope): String

    companion object {
        fun browserId(): String = "android-projects-${System.currentTimeMillis()}-${UUID.randomUUID()}"

        fun isValidFolderName(name: String): Boolean {
            if (name.isEmpty() || name.length > 255) return false
            if (name != name.trim()) return false
            if (name == "." || name == "..") return false
            if ('/' in name || '\\' in name) return false
            return name.none { it.code < 32 }
        }

        fun isSameBrowsePath(left: String, right: String, separator: String): Boolean {
            fun normalize(value: String): String {
                val trimmed = value.trimEnd('/', '\\')
                if (trimmed.isEmpty()) return value.take(1)
                if (trimmed.length == 2 && trimmed[0].isLetter() && trimmed[1] == ':') {
                    return "$trimmed$separator"
                }
                return trimmed
            }
            val a = normalize(left)
            val b = normalize(right)
            return if (separator == "\\") a.equals(b, ignoreCase = true) else a == b
        }
    }
}

internal class LiveProjectAdding(
    private val owner: RuntimeOwner,
    private val account: AccountController,
    private val http: GitHubHttp,
    private val tasks: CoroutineScope,
    private val cloudMachinesProvider: () -> CloudMachinesRepository? = { null },
) : ProjectAdding {
    private suspend fun local(scope: RuntimeScope, browser: String, action: RuntimeCommand.LocalProjectsAction): JSONObject = try {
        owner.use(scope) { (it.execute(RuntimeCommand.LocalProjects(browser, action)) as RuntimeResult.LocalProjects).value }
    } catch (error: LodyRuntimeException) {
        throw ProjectAddFailure(error.fault.code)
    }

    override suspend fun machines(scope: RuntimeScope, browser: String): List<AddMachine> {
        val readyCloudIds = cloudMachinesProvider()?.readyCloudMachineIds(scope.workspaceId).orEmpty()
        val rows = local(scope, browser, RuntimeCommand.LocalProjectsAction.Machines).optJSONArray("machines") ?: JSONArray()
        return (0 until rows.length()).map { rows.getJSONObject(it) }.map { row ->
            val id = row.getString("id")
            AddMachine(
                id = id,
                name = row.optString("name").ifBlank { id },
                os = row.optString("os").ifEmpty { null },
                online = if (row.has("online") && !row.isNull("online")) row.optBoolean("online") else null,
                supportsCreateDirectory = row.optBoolean("supportsCreateDirectory", false),
                canAdd = if (row.has("canAdd") && !row.isNull("canAdd")) row.optBoolean("canAdd", true) else true,
                readyCloud = id in readyCloudIds,
            )
        }
    }

    override suspend fun roots(scope: RuntimeScope, browser: String, machineId: String): FolderRoots {
        cloudMachinesProvider()?.ensureAwakeForExplicitAction(scope, machineId)
        val value = local(scope, browser, RuntimeCommand.LocalProjectsAction.Roots(machineId))
        if (value.optString("outcome") != "roots") throw ProjectAddFailure("invalid_roots")
        val drivesArray = value.optJSONArray("drives")
        val drives = if (drivesArray != null) {
            (0 until drivesArray.length()).mapNotNull { drivesArray.optString(it).ifEmpty { null } }
        } else {
            emptyList()
        }
        return FolderRoots(
            platform = value.getString("platform"),
            pathSeparator = value.getString("pathSeparator"),
            homeDir = value.getString("homeDir"),
            drives = drives,
        )
    }

    override suspend fun browse(scope: RuntimeScope, browser: String, machineId: String, path: String?, cursor: String?): FolderListing {
        cloudMachinesProvider()?.ensureAwakeForExplicitAction(scope, machineId)
        val value = local(scope, browser, RuntimeCommand.LocalProjectsAction.Browse(machineId, path, cursor))
        if (value.optString("outcome") != "directory") throw ProjectAddFailure("read_failed")
        val rows = value.optJSONArray("entries") ?: JSONArray()
        return FolderListing(
            path = value.getString("path"),
            parent = value.optString("parentPath").takeIf { !value.isNull("parentPath") && it.isNotEmpty() },
            entries = (0 until rows.length()).map { rows.getJSONObject(it) }.map { entry ->
                FolderEntry(
                    name = entry.getString("name"),
                    path = entry.getString("absolutePath"),
                    unreadable = entry.has("error") && !entry.isNull("error"),
                    isGit = entry.optBoolean("isGit", false),
                    hidden = entry.optBoolean("hidden", false),
                    registeredProjectId = entry.optString("registeredProjectId").takeIf {
                        !entry.isNull("registeredProjectId") && it.isNotEmpty()
                    },
                )
            },
            next = value.optString("nextCursor").ifEmpty { null },
        )
    }

    override suspend fun createDirectory(
        scope: RuntimeScope,
        browser: String,
        machineId: String,
        parentPath: String,
        name: String,
    ): String {
        cloudMachinesProvider()?.ensureAwakeForExplicitAction(scope, machineId)
        val value = local(scope, browser, RuntimeCommand.LocalProjectsAction.CreateDirectory(machineId, parentPath, name))
        if (value.optString("outcome") != "directoryCreated") throw ProjectAddFailure("create_failed")
        return value.optString("path").ifBlank { throw ProjectAddFailure("create_failed") }
    }

    override suspend fun add(scope: RuntimeScope, browser: String, machineId: String, path: String): AddedLocalProject {
        cloudMachinesProvider()?.ensureAwakeForExplicitAction(scope, machineId)
        val value = local(scope, browser, RuntimeCommand.LocalProjectsAction.Add(machineId, path))
        val project = value.optJSONObject("project") ?: throw ProjectAddFailure("register_failed")
        val id = project.optString("id").ifBlank { throw ProjectAddFailure("register_failed") }
        val resolvedMachineId = project.optString("machineId").ifBlank { machineId }
        val resolvedRootPath = project.optString("rootPath").ifBlank { path }
        val name = project.optString("name").ifBlank { resolvedRootPath.substringAfterLast('/').substringAfterLast('\\') }
        return AddedLocalProject(
            project = CatalogProject(
                id = id,
                machineId = resolvedMachineId,
                name = name,
                rootPath = resolvedRootPath,
            ),
            alreadyRegistered = value.optBoolean("alreadyRegistered", false),
        )
    }

    override fun cancel(scope: RuntimeScope, browser: String) {
        tasks.launch {
            runCatching { local(scope, browser, RuntimeCommand.LocalProjectsAction.Cancel) }
        }
    }

    private suspend fun <T> withAccount(scope: RuntimeScope, block: suspend (Credential) -> T): T = account.withVerifiedAccount(scope, block)

    override suspend fun repositories(scope: RuntimeScope): GitHubRepoList = withAccount(scope) { credential ->
        val manage = canManage(credential, scope.workspaceId)
        val raw = convex(credential, "query", "github:listWorkspaceReposWithStatus", JSONObject().put("workspaceId", scope.workspaceId))
        val rows = raw as? JSONArray
        GitHubRepoList(manage, rows?.let { list ->
            (0 until list.length()).map { list.getJSONObject(it) }.mapNotNull { row ->
                val name = row.optString("repoFullName")
                if (!validRepository(name)) null else GitHubRepo(name, row.optBoolean("private"), row.optBoolean("enabled"))
            }
        })
    }

    override suspend fun enable(scope: RuntimeScope, repo: String) {
        if (!validRepository(repo)) throw ProjectAddFailure("invalid_request")
        withAccount(scope) { credential ->
            if (!canManage(credential, scope.workspaceId)) throw ProjectAddFailure("forbidden")
            val args = JSONObject().put("workspaceId", scope.workspaceId)
            val current = convex(credential, "query", "github:listWorkspaceReposWithStatus", args) as? JSONArray
            if (current == null || (0 until current.length()).none { current.getJSONObject(it).optString("repoFullName") == repo }) throw ProjectAddFailure("not_found")
            convex(credential, "mutation", "github:setRepoEnabled", JSONObject().put("workspaceId", scope.workspaceId).put("repoFullName", repo).put("enabled", true))
            // Read back, as iOS: the write counts only once the workspace lists it enabled.
            val readback = convex(credential, "query", "github:listWorkspaceReposWithStatus", args) as? JSONArray
            if (readback == null || (0 until readback.length()).none { readback.getJSONObject(it).let { row -> row.optString("repoFullName") == repo && row.optBoolean("enabled") } }) {
                throw ProjectAddFailure("add_unknown")
            }
        }
    }

    override suspend fun installUrl(scope: RuntimeScope): String = withAccount(scope) { credential ->
        if (!canManage(credential, scope.workspaceId)) throw ProjectAddFailure("forbidden")
        GitHubSettingsCloud.installationUrl(scope.workspaceId) { kind, path, args ->
            convex(credential, kind, path, args)
        }
    }

    /** Admins and owners manage the workspace's GitHub (iOS `WorkspaceSettingsCloud.github`). */
    private suspend fun canManage(credential: Credential, workspace: String): Boolean {
        val session = JSONObject(expect(http.request("GET", "${app.lody.android.BackendEnvironment.site}/api/auth/get-session", credential.token, null)))
        val user = session.optJSONObject("user")?.optString("id").orEmpty()
        if (user.isEmpty()) throw ProjectAddFailure("unauthorized")
        val organization = runCatching {
            JSONObject(expect(http.request("GET",
                "${app.lody.android.BackendEnvironment.site}/api/auth/organization/get-full-organization?organizationId=" + URLEncoder.encode(workspace, "UTF-8"),
                credential.token, null)))
        }.getOrNull() ?: return false
        if (organization.optString("id") != workspace) return false
        val members = organization.optJSONArray("members") ?: return false
        val role = (0 until members.length()).map { members.getJSONObject(it) }.firstOrNull { it.optString("userId") == user }?.optString("role").orEmpty()
        return role.split(",").map { it.trim() }.any { it == "admin" || it == "owner" }
    }

    private suspend fun convex(credential: Credential, kind: String, path: String, args: JSONObject): Any? {
        val auth = JSONObject(expect(http.request("GET", "${app.lody.android.BackendEnvironment.site}/api/auth/convex/token", credential.token, null)))
        val jwt = auth.optString("token").ifEmpty { throw ProjectAddFailure("unauthorized") }
        val response = JSONObject(expect(http.request("POST", "${app.lody.android.BackendEnvironment.convex}/api/$kind", jwt,
            JSONObject().put("path", path).put("format", "convex_encoded_json").put("args", JSONArray().put(args)))))
        if (response.optString("status") != "success") throw ProjectAddFailure("request_failed")
        return response.opt("value")
    }

    private fun expect(response: Pair<Int, String>): String {
        val (status, body) = response
        if (status in 200..299) return body
        throw ProjectAddFailure(if (status == 401) "unauthorized" else if (status == 403) "forbidden" else "request_failed")
    }

    private fun validRepository(repo: String) =
        repo.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_.-]{1,100}")) && repo.substringAfter('/') !in listOf(".", "..")
}
