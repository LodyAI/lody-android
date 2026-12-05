package app.lody.android.auth

import app.lody.android.runtime.RetryableReadFailure
import app.lody.android.runtime.ShortLivedGrant

class Credential(val token: String) {
    init { require(token.isNotBlank() && token.length <= 16384 && token.all { it in '!'..'~' }) }
    override fun toString() = "Credential(<redacted>)"
}
/** [image] is the workspace logo (HTTPS only), null when it has none. */
/** [role] is the Better Auth organization role (comma-separated for several); null when unknown. */
data class WorkspaceMember(val id: String, val name: String, val image: String? = null, val role: String? = null) {
    /**
     * A known role without workspace write access (Lody's write roles are owner, admin and member,
     * as `code-collab.ts`). Unknown roles are not read-only; the server still enforces writes.
     */
    val readOnly: Boolean get() = role?.split(',')?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }
        ?.let { roles -> roles.isNotEmpty() && roles.none { it in WRITE_ROLES } } == true

    private companion object { val WRITE_ROLES = setOf("owner", "admin", "member") }
}
data class Workspace(val id: String, val name: String, val image: String? = null, val slug: String? = null, val contentMode: WorkspaceContentMode = WorkspaceContentMode.UNKNOWN, val genesisHash: String? = null)
/** [image] is the user's avatar (HTTPS only), null when they have none. */
data class Account(val id: String, val name: String, val workspaces: List<Workspace>, val image: String? = null, val email: String = "")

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
