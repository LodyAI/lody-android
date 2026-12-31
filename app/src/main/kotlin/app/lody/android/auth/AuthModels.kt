package app.lody.android.auth

import app.lody.android.runtime.RetryableReadFailure
import app.lody.android.runtime.ShortLivedGrant
import org.json.JSONObject

class Credential(val token: String) {
    init { require(token.isNotBlank() && token.length <= 16384 && token.all { it in '!'..'~' }) }
    override fun toString() = "Credential(<redacted>)"
}

/** Better Auth organization role priority (`owner` > `admin` > `member` > other). */
enum class WorkspaceRole(val wire: String) {
    OWNER("owner"),
    ADMIN("admin"),
    MEMBER("member"),
    OTHER("member");

    val canEditWorkspace: Boolean get() = this == OWNER || this == ADMIN
    val canDeleteWorkspace: Boolean get() = this == OWNER

    companion object {
        fun parse(raw: String?): WorkspaceRole? {
            val roles = raw?.split(',')?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }?.toSet()
                ?: return null
            if (roles.isEmpty()) return null
            return when {
                "owner" in roles -> OWNER
                "admin" in roles -> ADMIN
                "member" in roles -> MEMBER
                else -> OTHER
            }
        }
    }
}

/** [image] is the workspace logo (HTTPS only), null when it has none. */
/** [role] is the Better Auth organization role (comma-separated for several); null when unknown. */
data class WorkspaceMember(val id: String, val name: String, val image: String? = null, val role: String? = null) {
    /**
     * A known role without workspace write access (Lody's write roles are owner, admin and member,
     * as `code-collab.ts`). Unknown roles are not read-only; the server still enforces writes.
     */
    val readOnly: Boolean get() = WorkspaceRole.parse(role) == WorkspaceRole.OTHER
}
data class Workspace(val id: String, val name: String, val image: String? = null, val slug: String? = null, val contentMode: WorkspaceContentMode = WorkspaceContentMode.UNKNOWN, val genesisHash: String? = null)
/** [image] is the user's avatar (HTTPS only), null when they have none. */
data class Account(
    val id: String,
    val name: String,
    val workspaces: List<Workspace>,
    val image: String? = null,
    val email: String = "",
    /** False when the encrypted directory could not be read, so an empty [workspaces] proves nothing. */
    val workspacesConfirmed: Boolean = true,
) {
    val hasNoWorkspace: Boolean get() = workspacesConfirmed && workspaces.isEmpty()
}

internal val WORKSPACE_ID_PATTERN = Regex("[A-Za-z0-9_-]{1,200}")

/** Canonical Better Auth organization JSON parser shared by sign-in/restore and org create/update. */
internal fun parseOrganizationWorkspace(row: JSONObject): Workspace {
    val id = (row.get("id") as String).also { require(it.isNotBlank() && it.length <= 16384) }
    val name = (row.get("name") as String).also { require(it.isNotBlank() && it.length <= 16384) }
    val logo = httpsImage(row.opt("logo") as? String)
    val slug = (row.opt("slug") as? String)?.takeIf { it.isNotBlank() && it != "null" }
    val genesis = (row.opt("genesisHash") as? String)?.takeIf { it.isNotBlank() && it != "null" }
    val mode = if (row.optString("contentMode") == "e2ee" || genesis != null) {
        WorkspaceContentMode.E2EE
    } else {
        WorkspaceContentMode.UNKNOWN
    }
    return Workspace(id = id, name = name, image = logo, slug = slug, contentMode = mode, genesisHash = genesis)
}

/** Avatar URLs are display data: keep only HTTPS, as iOS `AuthAPI.optionalHTTPS`. */
internal fun httpsImage(value: String?): String? =
    value?.trim()?.takeIf { it.length <= 2048 && it.startsWith("https://", ignoreCase = true) }
class AuthFailure(val code: String) : Exception(code), RetryableReadFailure {
    override val readRetryable: Boolean get() = code == "network_unavailable"
}
interface CloudAuthApi {
    suspend fun exchange(code: String, verifier: String): Credential = throw AuthFailure("not_configured")
    suspend fun email(email: String, password: String): Credential = throw AuthFailure("not_configured")
    suspend fun register(name: String, email: String, password: String): Credential? = throw AuthFailure("not_configured")
    suspend fun google(idToken: String, nonce: String): Credential = throw AuthFailure("not_configured")
    suspend fun sendVerification(email: String) { throw AuthFailure("not_configured") }
    suspend fun requestReset(email: String) { throw AuthFailure("not_configured") }
    fun workspaceMode(workspaceId: String): WorkspaceContentMode? = null
    suspend fun workspaceModes(credential: Credential, workspaces: List<Workspace>): List<Workspace> = account(credential).workspaces
    suspend fun joinedWorkspaces(credential: Credential, previous: List<Workspace>): List<Workspace> =
        account(credential).workspaces
    suspend fun account(credential: Credential): Account
    suspend fun grant(credential: Credential, workspaceId: String): ShortLivedGrant
    suspend fun members(credential: Credential, workspaceId: String): List<WorkspaceMember> = throw AuthFailure("members_unavailable")
    suspend fun signOut(credential: Credential)
}
interface CredentialStore {
    suspend fun read(): Credential?
    suspend fun write(credential: Credential)
    suspend fun clear()
}
