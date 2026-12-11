package app.lody.android.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.lody.android.BackendEnvironment
import app.lody.android.auth.AccountController
import app.lody.android.auth.WORKSPACE_ID_PATTERN
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceRole
import app.lody.android.auth.httpsImage
import app.lody.android.auth.parseOrganizationWorkspace
import app.lody.android.chat.GitHubHttp
import app.lody.android.chat.GitHubHttpClient
import app.lody.android.cloud.ConvexCloud
import app.lody.android.cloud.ConvexFailure
import app.lody.android.cloud.WorkspaceBilling
import app.lody.android.cloud.WorkspaceCreationAvailability
import app.lody.android.cloud.WorkspaceDeleteBillingGuard
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.time.Instant

enum class WorkspaceTeamRole(val wire: String) { MEMBER("member"), ADMIN("admin") }

/** [id] is the membership id that role changes and removal address; [role] is Better Auth's comma list. */
data class WorkspaceTeamMember(val id: String, val userId: String, val name: String, val email: String, val image: String?, val role: String) {
    val resolvedRole: WorkspaceRole get() = WorkspaceRole.parse(role) ?: WorkspaceRole.MEMBER
    val isOwner get() = resolvedRole == WorkspaceRole.OWNER
    val isAdmin get() = resolvedRole.canEditWorkspace
    val displayRole get() = resolvedRole.wire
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

sealed interface WorkspaceDeletePolicy {
    data object Allowed : WorkspaceDeletePolicy
    data class CancelScheduled(val endDateMillis: Long?) : WorkspaceDeletePolicy
    data object BlockedActiveSubscription : WorkspaceDeletePolicy

    companion object {
        fun fromGuard(guard: WorkspaceDeleteBillingGuard?): WorkspaceDeletePolicy = when (guard) {
            WorkspaceDeleteBillingGuard.ActiveSubscription -> BlockedActiveSubscription
            is WorkspaceDeleteBillingGuard.CancelScheduled -> CancelScheduled(guard.endDateMillis)
            null -> Allowed
        }
    }
}

/**
 * Atomic access snapshot for Settings › General: `Owner` cannot be constructed before the billing
 * guard has resolved, making the unguarded-Delete window unrepresentable by type.
 */
sealed interface WorkspaceGeneralAccess {
    data object Loading : WorkspaceGeneralAccess
    data object Failed : WorkspaceGeneralAccess

    sealed interface Ready : WorkspaceGeneralAccess {
        val canEdit: Boolean

        data object ReadOnly : Ready {
            override val canEdit = false
        }

        data object Editor : Ready {
            override val canEdit = true
        }

        data class Owner(val deletePolicy: WorkspaceDeletePolicy) : Ready {
            override val canEdit = true
        }
    }

    companion object {
        fun resolve(role: WorkspaceRole, guard: WorkspaceDeleteBillingGuard?): Ready = when {
            role.canDeleteWorkspace -> Ready.Owner(WorkspaceDeletePolicy.fromGuard(guard))
            role.canEditWorkspace -> Ready.Editor
            else -> Ready.ReadOnly
        }
    }
}

class WorkspaceMembersFailure(val code: String) : Exception(code) {
    private val normalized get() = code.trim().lowercase()
    val isFreeLimitReached get() = normalized == "free_workspace_limit_reached" || normalized == "workspace_limit_reached"
    val isDeletionInProgress get() = normalized == "workspace_deletion_in_progress"
    val isActiveSubscription get() = normalized == "active_subscription" || normalized == "workspace_active_subscription"
}

/**
 * Unified Better Auth organization service covering Settings › Members, Settings › General, and
 * Create Workspace through a single shared network/auth boundary.
 */
interface WorkspaceOrganizationService {
    suspend fun team(scope: RuntimeScope): WorkspaceTeam
    suspend fun invite(scope: RuntimeScope, email: String, role: WorkspaceTeamRole)
    suspend fun cancelInvitation(scope: RuntimeScope, invitationId: String)
    suspend fun updateRole(scope: RuntimeScope, memberId: String, role: WorkspaceTeamRole)
    suspend fun remove(scope: RuntimeScope, memberId: String)
    suspend fun leave(scope: RuntimeScope)
    suspend fun creationAvailability(userId: String): WorkspaceCreationAvailability?
    suspend fun createWorkspace(userId: String, name: String): Workspace
    suspend fun loadGeneralAccess(scope: RuntimeScope): WorkspaceGeneralAccess.Ready?
    suspend fun renameWorkspace(scope: RuntimeScope, name: String)
    suspend fun uploadWorkspaceIcon(scope: RuntimeScope, jpegBytes: ByteArray): String
    suspend fun deleteWorkspace(scope: RuntimeScope, encrypted: Boolean)
}

/** `method`, path below `/api/auth`, optional JSON body; answers the reply body or throws [WorkspaceMembersFailure]. */
internal typealias WorkspaceMembersCall = suspend (method: String, path: String, body: JSONObject?) -> String

/** Pure Better Auth organization wire helpers shared by Members, General, and Create Workspace. */
internal object WorkspaceMembersCloud {
    private val nonSlugChars = Regex("[^a-z0-9]+")
    private val random = SecureRandom()

    fun makeWorkspaceSlug(name: String, randomSuffix: () -> String = ::randomHex): String {
        val normalized = name.trim().lowercase().replace(nonSlugChars, "-").trim('-')
        val base = normalized.take(40).ifEmpty { "workspace" }
        return "$base-${randomSuffix()}"
    }

    private fun randomHex(): String {
        val bytes = ByteArray(4)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    suspend fun team(workspace: String, call: WorkspaceMembersCall): WorkspaceTeam {
        require(workspace.matches(WORKSPACE_ID_PATTERN))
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

    /** Single-call live role lookup via Better Auth `/organization/get-full-organization`. */
    suspend fun myRole(workspace: String, userId: String, call: WorkspaceMembersCall): WorkspaceRole? {
        require(workspace.matches(WORKSPACE_ID_PATTERN))
        val org = parse { JSONObject(call("GET", "/organization/get-full-organization?organizationId=$workspace", null)) }
        if (org.optString("id") != workspace) return null
        val rows = org.optJSONArray("members") ?: return null
        val rawRole = (0 until rows.length())
            .mapNotNull { rows.optJSONObject(it) }
            .firstOrNull { it.optString("userId") == userId }
            ?.optString("role")
        return WorkspaceRole.parse(rawRole)
    }

    suspend fun createWorkspace(name: String, slug: String? = null, call: WorkspaceMembersCall): Workspace {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) throw WorkspaceMembersFailure("missing_name")
        val resolvedSlug = slug?.trim()?.takeIf { it.isNotEmpty() } ?: makeWorkspaceSlug(trimmed)
        val raw = call("POST", "/organization/create", JSONObject().put("name", trimmed).put("slug", resolvedSlug))
        return parse { parseOrganizationWorkspace(JSONObject(raw)) }
    }

    suspend fun updateWorkspaceName(workspace: String, name: String, call: WorkspaceMembersCall): Workspace {
        require(workspace.matches(WORKSPACE_ID_PATTERN))
        val trimmed = name.trim()
        if (trimmed.isEmpty()) throw WorkspaceMembersFailure("missing_name")
        val raw = call("POST", "/organization/update", JSONObject().put("organizationId", workspace).put("data", JSONObject().put("name", trimmed)))
        return parse { parseOrganizationWorkspace(JSONObject(raw)) }
    }

    suspend fun updateWorkspaceLogo(workspace: String, logo: String, call: WorkspaceMembersCall): Workspace {
        require(workspace.matches(WORKSPACE_ID_PATTERN))
        val raw = call("POST", "/organization/update", JSONObject().put("organizationId", workspace).put("data", JSONObject().put("logo", logo)))
        return parse { parseOrganizationWorkspace(JSONObject(raw)) }
    }

    suspend fun deleteWorkspace(workspace: String, call: WorkspaceMembersCall) {
        require(workspace.matches(WORKSPACE_ID_PATTERN))
        call("POST", "/organization/delete", JSONObject().put("organizationId", workspace))
    }

    suspend fun invite(workspace: String, email: String, role: WorkspaceTeamRole, call: WorkspaceMembersCall) {
        require(workspace.matches(WORKSPACE_ID_PATTERN))
        call("POST", "/organization/invite-member", JSONObject().put("organizationId", workspace).put("email", email).put("role", role.wire))
    }

    suspend fun cancelInvitation(id: String, call: WorkspaceMembersCall) {
        call("POST", "/organization/cancel-invitation", JSONObject().put("invitationId", id))
    }

    suspend fun updateRole(workspace: String, memberId: String, role: WorkspaceTeamRole, call: WorkspaceMembersCall) {
        require(workspace.matches(WORKSPACE_ID_PATTERN))
        call("POST", "/organization/update-member-role", JSONObject().put("organizationId", workspace).put("memberId", memberId).put("role", role.wire))
    }

    suspend fun remove(workspace: String, memberId: String, call: WorkspaceMembersCall) {
        require(workspace.matches(WORKSPACE_ID_PATTERN))
        call("POST", "/organization/remove-member", JSONObject().put("organizationId", workspace).put("memberIdOrEmail", memberId))
    }

    suspend fun leave(workspace: String, call: WorkspaceMembersCall) {
        require(workspace.matches(WORKSPACE_ID_PATTERN))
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
 * Single live Better Auth + Convex workspace organization service.
 * Shares one `reads` client, one non-retried `writes` client, and one `WorkspaceIconHttpClient`.
 *
 * Invariants:
 * - Member mutations and Leave require plaintext admission (`withVerifiedAccount`).
 * - Org reads, rename, icon upload, and E2EE deletion require verified account + workspace
 *   membership (`withVerifiedWorkspace(requirePlaintext = false)`).
 * - E2EE deletion routes exclusively through Convex action `e2eeWorkspaces:deleteWorkspace`
 *   (verifying `deleted == true`) and never hits Better Auth `/organization/delete`.
 */
internal class LiveWorkspaceOrganizationService(
    private val account: AccountController,
    private val billing: WorkspaceBilling,
    private val convex: ConvexCloud,
    private val select: (Workspace) -> Unit,
    private val reads: GitHubHttp = GitHubHttpClient(),
    private val writes: GitHubHttp = GitHubHttpClient(retryOnConnectionFailure = false),
    private val iconUploader: WorkspaceIconHttpClient = WorkspaceIconHttpClient(),
    private val uploadIconBytes: (suspend (token: String, workspaceId: String, jpegBytes: ByteArray) -> String)? = null,
    /** Called once the cloud confirmed an encrypted workspace's deletion, so its device keys are wiped too. */
    private val onEncryptedWorkspaceDeleted: (RuntimeScope) -> Unit = {},
) : WorkspaceOrganizationService {
    override suspend fun team(scope: RuntimeScope) = account.withVerifiedWorkspace(scope, requirePlaintext = false) { credential ->
        WorkspaceMembersCloud.team(scope.workspaceId) { method, path, body -> send(reads, method, path, credential.token, body) }
    }
    override suspend fun invite(scope: RuntimeScope, email: String, role: WorkspaceTeamRole) = writePlaintext(scope) { WorkspaceMembersCloud.invite(scope.workspaceId, email, role, it) }
    override suspend fun cancelInvitation(scope: RuntimeScope, invitationId: String) = writePlaintext(scope) { WorkspaceMembersCloud.cancelInvitation(invitationId, it) }
    override suspend fun updateRole(scope: RuntimeScope, memberId: String, role: WorkspaceTeamRole) = writePlaintext(scope) { WorkspaceMembersCloud.updateRole(scope.workspaceId, memberId, role, it) }
    override suspend fun remove(scope: RuntimeScope, memberId: String) = writePlaintext(scope) { WorkspaceMembersCloud.remove(scope.workspaceId, memberId, it) }
    override suspend fun leave(scope: RuntimeScope) {
        writePlaintext(scope) { WorkspaceMembersCloud.leave(scope.workspaceId, it) }
        account.forgetWorkspace(scope) { fallback -> fallback?.let(select) }
    }

    override suspend fun creationAvailability(userId: String): WorkspaceCreationAvailability? = try {
        account.withVerifiedIdentity(userId) { credential -> billing.creationAvailability(credential) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    override suspend fun createWorkspace(userId: String, name: String): Workspace {
        val created = account.withVerifiedIdentity(userId) { credential ->
            WorkspaceMembersCloud.createWorkspace(name) { method, path, body -> send(writes, method, path, credential.token, body) }
        }
        val adopted = account.adoptCreatedWorkspace(userId, created) ?: return created
        select(adopted)
        return adopted
    }

    override suspend fun loadGeneralAccess(scope: RuntimeScope): WorkspaceGeneralAccess.Ready? = try {
        account.withVerifiedWorkspace(scope, requirePlaintext = false) { credential ->
            val role = WorkspaceMembersCloud.myRole(scope.workspaceId, scope.accountId) { method, path, body ->
                send(reads, method, path, credential.token, body)
            } ?: return@withVerifiedWorkspace null
            val guard = if (role.canDeleteWorkspace) billing.deleteBillingGuard(credential, scope.workspaceId) else null
            WorkspaceGeneralAccess.resolve(role, guard)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    override suspend fun renameWorkspace(scope: RuntimeScope, name: String) {
        val updated = account.withVerifiedWorkspace(scope, requirePlaintext = false) { credential ->
            WorkspaceMembersCloud.updateWorkspaceName(scope.workspaceId, name) { method, path, body -> send(writes, method, path, credential.token, body) }
        }
        account.replaceWorkspaceMetadata(scope, name = updated.name)
    }

    override suspend fun uploadWorkspaceIcon(scope: RuntimeScope, jpegBytes: ByteArray): String {
        val imageUrl = account.withVerifiedWorkspace(scope, requirePlaintext = false) { credential ->
            val uploaded = uploadIconBytes?.invoke(credential.token, scope.workspaceId, jpegBytes)
                ?: iconUploader.upload(credential.token, scope.workspaceId, jpegBytes)
            WorkspaceMembersCloud.updateWorkspaceLogo(scope.workspaceId, uploaded) { method, path, body -> send(writes, method, path, credential.token, body) }
            uploaded
        }
        account.replaceWorkspaceMetadata(scope, image = imageUrl)
        return imageUrl
    }

    override suspend fun deleteWorkspace(scope: RuntimeScope, encrypted: Boolean) {
        account.withVerifiedWorkspace(scope, requirePlaintext = false) { credential ->
            if (encrypted) {
                val result = try {
                    convex.action(credential, "e2eeWorkspaces:deleteWorkspace", JSONObject().put("workspaceId", scope.workspaceId))
                } catch (failure: ConvexFailure) {
                    throw WorkspaceMembersFailure(failure.code)
                }
                if (result.opt("deleted") != true) throw WorkspaceMembersFailure("invalid")
                onEncryptedWorkspaceDeleted(scope)
            } else {
                WorkspaceMembersCloud.deleteWorkspace(scope.workspaceId) { method, path, body -> send(writes, method, path, credential.token, body) }
            }
        }
        account.forgetWorkspace(scope) { fallback -> fallback?.let(select) }
    }

    private suspend fun writePlaintext(scope: RuntimeScope, block: suspend (WorkspaceMembersCall) -> Unit) = account.withVerifiedAccount(scope) { credential ->
        block { method, path, body -> send(writes, method, path, credential.token, body) }
    }

    private suspend fun send(http: GitHubHttp, method: String, path: String, token: String, body: JSONObject?): String {
        val (status, reply) = http.request(method, "${BackendEnvironment.site}/api/auth$path", token, body)
        if (status !in 200..299) throw WorkspaceMembersCloud.failure(status, reply)
        return reply
    }
}

/** One page's read and write state; writes re-read the team afterwards, whatever their outcome. */
internal class WorkspaceMembersState(private val service: WorkspaceOrganizationService, val scope: RuntimeScope) {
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
    suspend fun write(reread: Boolean = true, block: suspend (WorkspaceOrganizationService) -> Unit): String? {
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
