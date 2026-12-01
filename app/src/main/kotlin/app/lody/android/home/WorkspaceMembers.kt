package app.lody.android.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.lody.android.BackendEnvironment
import app.lody.android.auth.AccountController
import app.lody.android.auth.Workspace
import app.lody.android.auth.httpsImage
import app.lody.android.chat.GitHubHttp
import app.lody.android.chat.GitHubHttpClient
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

enum class WorkspaceTeamRole(val wire: String) { MEMBER("member"), ADMIN("admin") }

/** [id] is the membership id that role changes and removal address; [role] is Better Auth's comma list. */
data class WorkspaceTeamMember(val id: String, val userId: String, val name: String, val email: String, val image: String?, val role: String) {
    private val roles get() = role.split(',').map { it.trim() }.toSet()
    val isOwner get() = "owner" in roles
    val isAdmin get() = isOwner || "admin" in roles
    val displayRole get() = when { isOwner -> "owner"; "admin" in roles -> "admin"; else -> "member" }
}

data class WorkspaceInvitation(val id: String, val email: String, val role: String, val status: String, val expiresAt: Instant?) {
    /** Web `getAppShareUrl('/invite/:id')` on official Lody Cloud, as the invitation email. */
    val link get() = "https://lody.ai/invite/$id"
}

/** Web Settings › Members rules; the server still authorizes every write. */
data class WorkspaceTeam(val members: List<WorkspaceTeamMember>, val invitations: List<WorkspaceInvitation>) {
    fun sorted(userId: String) = members.filter { it.userId == userId } + members.filter { it.userId != userId }
    fun pending(now: Instant = Instant.now()) = invitations.filter { it.status == "pending" && (it.expiresAt?.isAfter(now) ?: true) }
    fun me(userId: String) = members.firstOrNull { it.userId == userId }
    /** Owners and admins manage everyone except owners and themselves, in plaintext workspaces only. */
    fun canManage(member: WorkspaceTeamMember, userId: String, encrypted: Boolean) =
        !encrypted && me(userId)?.isAdmin == true && !member.isOwner && member.userId != userId
    fun canInvite(userId: String, encrypted: Boolean) = !encrypted && me(userId)?.isAdmin == true
    /** Better Auth refuses the only owner, and encrypted removal belongs to the desktop console. */
    fun canLeave(userId: String, encrypted: Boolean) = !encrypted && me(userId)?.isOwner == false
}

class WorkspaceMembersFailure(val code: String) : Exception(code)

interface WorkspaceMembersService {
    suspend fun team(scope: RuntimeScope): WorkspaceTeam
    suspend fun invite(scope: RuntimeScope, email: String, role: WorkspaceTeamRole)
    suspend fun cancelInvitation(scope: RuntimeScope, invitationId: String)
    suspend fun updateRole(scope: RuntimeScope, memberId: String, role: WorkspaceTeamRole)
    suspend fun remove(scope: RuntimeScope, memberId: String)
    suspend fun leave(scope: RuntimeScope)
}

/** `method`, path below `/api/auth`, optional JSON body; answers the reply body or throws [WorkspaceMembersFailure]. */
internal typealias WorkspaceMembersCall = suspend (method: String, path: String, body: JSONObject?) -> String

/** iOS `AuthAPI.team`: the Better Auth organization endpoints with the verified session token. */
internal object WorkspaceMembersCloud {
    private val workspacePattern = Regex("[A-Za-z0-9_-]{1,200}")

    suspend fun team(workspace: String, call: WorkspaceMembersCall): WorkspaceTeam {
        require(workspace.matches(workspacePattern))
        val members = mutableListOf<WorkspaceTeamMember>()
        var offset = 0
        while (true) {
            val page = parse { JSONObject(call("GET", "/organization/list-members?organizationId=$workspace&limit=100&offset=$offset", null)) }
            val rows = parse { page.getJSONArray("members").also { require(it.length() <= 100) } }
            val total = parse { page.getInt("total").also { require(it in 0..10000) } }
            members += parse { objects(rows).map(::member) }
            offset += rows.length()
            if (offset >= total) break
            if (rows.length() == 0) throw WorkspaceMembersFailure("invalid")
        }
        val invitations = parse { objects(JSONArray(call("GET", "/organization/list-invitations?organizationId=$workspace", null))).map(::invitation) }
        return WorkspaceTeam(members, invitations)
    }

    suspend fun invite(workspace: String, email: String, role: WorkspaceTeamRole, call: WorkspaceMembersCall) {
        require(workspace.matches(workspacePattern))
        call("POST", "/organization/invite-member", JSONObject().put("organizationId", workspace).put("email", email).put("role", role.wire))
    }

    suspend fun cancelInvitation(id: String, call: WorkspaceMembersCall) {
        call("POST", "/organization/cancel-invitation", JSONObject().put("invitationId", id))
    }

    suspend fun updateRole(workspace: String, memberId: String, role: WorkspaceTeamRole, call: WorkspaceMembersCall) {
        require(workspace.matches(workspacePattern))
        call("POST", "/organization/update-member-role", JSONObject().put("organizationId", workspace).put("memberId", memberId).put("role", role.wire))
    }

    suspend fun remove(workspace: String, memberId: String, call: WorkspaceMembersCall) {
        require(workspace.matches(workspacePattern))
        call("POST", "/organization/remove-member", JSONObject().put("organizationId", workspace).put("memberIdOrEmail", memberId))
    }

    suspend fun leave(workspace: String, call: WorkspaceMembersCall) {
        require(workspace.matches(workspacePattern))
        call("POST", "/organization/leave", JSONObject().put("organizationId", workspace))
    }

    /** A non-2xx reply's Better Auth `code`, else the HTTP class. */
    fun failure(status: Int, body: String): WorkspaceMembersFailure {
        if (status == 401) return WorkspaceMembersFailure("unauthorized")
        val code = try { JSONObject(body).optString("code") } catch (_: Exception) { "" }
        return WorkspaceMembersFailure(code.ifEmpty { "request_failed" })
    }

    private fun member(row: JSONObject): WorkspaceTeamMember {
        val user = row.getJSONObject("user")
        val userId = row.text("userId")
        require(user.text("id") == userId)
        return WorkspaceTeamMember(row.text("id"), userId, user.optional("name"), user.optional("email"), httpsImage(user.optional("image")), row.optional("role"))
    }

    private fun invitation(row: JSONObject) = WorkspaceInvitation(
        row.text("id"), row.text("email"), row.optional("role").ifEmpty { "member" }, row.optional("status"),
        row.optional("expiresAt").takeIf { it.isNotEmpty() }?.let { runCatching { Instant.parse(it) }.getOrNull() },
    )

    private fun objects(array: JSONArray) = (0 until array.length()).map { array.getJSONObject(it) }
    private fun JSONObject.text(key: String) = (get(key) as String).also { require(it.isNotBlank()) }
    private fun JSONObject.optional(key: String) = (opt(key) as? String).orEmpty()
    private inline fun <T> parse(block: () -> T): T = try { block() }
        catch (failure: WorkspaceMembersFailure) { throw failure }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { throw WorkspaceMembersFailure("invalid") }
}

/**
 * Reads only need the verified account, so encrypted workspaces still list their members;
 * writes also require the plaintext admission and are never retried.
 */
internal class LiveWorkspaceMembersService(
    private val account: AccountController,
    private val select: (Workspace) -> Unit,
    private val reads: GitHubHttp = GitHubHttpClient(),
    private val writes: GitHubHttp = GitHubHttpClient(retryOnConnectionFailure = false),
) : WorkspaceMembersService {
    override suspend fun team(scope: RuntimeScope) = account.withVerifiedIdentity(scope.accountId) { credential ->
        WorkspaceMembersCloud.team(scope.workspaceId) { method, path, body -> send(reads, method, path, credential.token, body) }
    }
    override suspend fun invite(scope: RuntimeScope, email: String, role: WorkspaceTeamRole) = write(scope) { WorkspaceMembersCloud.invite(scope.workspaceId, email, role, it) }
    override suspend fun cancelInvitation(scope: RuntimeScope, invitationId: String) = write(scope) { WorkspaceMembersCloud.cancelInvitation(invitationId, it) }
    override suspend fun updateRole(scope: RuntimeScope, memberId: String, role: WorkspaceTeamRole) = write(scope) { WorkspaceMembersCloud.updateRole(scope.workspaceId, memberId, role, it) }
    override suspend fun remove(scope: RuntimeScope, memberId: String) = write(scope) { WorkspaceMembersCloud.remove(scope.workspaceId, memberId, it) }
    override suspend fun leave(scope: RuntimeScope) {
        write(scope) { WorkspaceMembersCloud.leave(scope.workspaceId, it) }
        account.forgetWorkspace(scope) { fallback -> fallback?.let(select) }
    }

    private suspend fun write(scope: RuntimeScope, block: suspend (WorkspaceMembersCall) -> Unit) = account.withVerifiedAccount(scope) { credential ->
        block { method, path, body -> send(writes, method, path, credential.token, body) }
    }

    private suspend fun send(http: GitHubHttp, method: String, path: String, token: String, body: JSONObject?): String {
        val (status, reply) = http.request(method, "${BackendEnvironment.site}/api/auth$path", token, body)
        if (status !in 200..299) throw WorkspaceMembersCloud.failure(status, reply)
        return reply
    }
}

/** One page's read and write state; writes re-read the team afterwards, whatever their outcome. */
internal class WorkspaceMembersState(private val service: WorkspaceMembersService, val scope: RuntimeScope) {
    var team by mutableStateOf<WorkspaceTeam?>(null); private set
    var loading by mutableStateOf(false); private set
    var failed by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    private var version = 0

    suspend fun refresh() {
        val id = ++version
        loading = true
        try {
            val next = service.team(scope)
            if (id == version) { team = next; failed = false }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (id == version) failed = true }
        finally { if (id == version) loading = false }
    }

    /** Runs [block]; answers the failure code (null on success) and re-reads unless the workspace was left. */
    suspend fun write(reread: Boolean = true, block: suspend (WorkspaceMembersService) -> Unit): String? {
        if (busy) return "busy"
        busy = true
        val failure = try { block(service); null }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: WorkspaceMembersFailure) { error.code }
            catch (_: Exception) { "request_failed" }
            finally { busy = false }
        if (reread || failure != null) refresh()
        return failure
    }
}
