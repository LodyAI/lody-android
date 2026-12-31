package app.lody.android.auth

import app.lody.android.cloud.ROUTE_ORIGINS
import app.lody.android.runtime.ShortLivedGrant
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

internal class HttpReply(val status: Int, val body: String)
internal fun interface AuthTransport { suspend fun request(path: String, credential: Credential?, body: String?): HttpReply }
internal class CloudAuthHttp(
    private val pins: WorkspaceModePins,
    /** Localized display name for an account whose profile has no name. */
    private val unnamedAccount: () -> String,
    private val transport: AuthTransport,
) : CloudAuthApi {
    override fun workspaceMode(workspaceId: String) = pins.mode(workspaceId)
    private suspend fun request(path: String, credential: Credential? = null, body: JSONObject? = null, polling: Boolean = false): String {
        val reply = transport.request(path, credential, body?.toString())
        if (!polling && reply.status == 401) throw AuthFailure("auth_expired")
        if (reply.status !in 200..299 && !(polling && reply.status in 400..499)) throw AuthFailure("request_failed")
        return reply.body
    }
    private fun <T> decode(block: () -> T): T = try { block() } catch (_: Exception) { throw AuthFailure("invalid_auth_response") }
    private fun JSONObject.text(key: String): String = (get(key) as String).also { require(it.isNotBlank() && it.length <= 16384) }
    private fun JSONObject.seconds(key: String, maximum: Int): Int = (get(key) as Number).toInt().also { require(it in 1..maximum) }
    private suspend fun nativeRequest(path: String, body: JSONObject): JSONObject {
        val reply = transport.request(path, null, body.toString())
        if (reply.status !in 200..299) {
            val code = try { JSONObject(reply.body).optString("code") } catch (_: Exception) { "" }
            throw AuthFailure(when (code) {
                "INVALID_EMAIL_OR_PASSWORD", "INVALID_PASSWORD", "USER_NOT_FOUND" -> "invalid_credentials"
                "EMAIL_NOT_VERIFIED" -> "email_not_verified"
                "USER_ALREADY_EXISTS", "USER_ALREADY_EXISTS_USE_ANOTHER_EMAIL" -> "email_in_use"
                "PASSWORD_TOO_SHORT", "PASSWORD_TOO_LONG" -> "invalid_password"
                "INVALID_EMAIL" -> "invalid_email"
                else -> if (reply.status == 429) "rate_limited" else "request_failed"
            })
        }
        return decode { JSONObject(reply.body) }
    }
    private fun JSONObject.credential(): Credential = decode { Credential(text("token")) }
    override suspend fun exchange(code: String, verifier: String): Credential =
        nativeRequest("/api/auth/mobile/exchange", JSONObject().put("code", code).put("code_verifier", verifier).put("redirect_uri", NATIVE_CALLBACK)).credential()
    override suspend fun email(email: String, password: String): Credential =
        nativeRequest("/api/auth/sign-in/email", JSONObject().put("email", email).put("password", password).put("callbackURL", "${app.lody.android.BackendEnvironment.site}/api/auth/mobile/email-verified")).credential()
    override suspend fun register(name: String, email: String, password: String): Credential? {
        val data = nativeRequest("/api/auth/sign-up/email", JSONObject().put("name", name).put("email", email).put("password", password).put("callbackURL", "${app.lody.android.BackendEnvironment.site}/api/auth/mobile/email-verified"))
        return if (data.isNull("token") || !data.has("token")) {
            sendVerification(email)
            null
        } else data.credential()
    }
    override suspend fun google(idToken: String, nonce: String): Credential =
        nativeRequest("/api/auth/sign-in/social", JSONObject().put("provider", "google").put("idToken", JSONObject().put("token", idToken).put("nonce", nonce))).credential()
    override suspend fun sendVerification(email: String) {
        nativeRequest("/api/auth/send-verification-email", JSONObject().put("email", email).put("callbackURL", "${app.lody.android.BackendEnvironment.site}/api/auth/mobile/email-verified"))
    }
    override suspend fun requestReset(email: String) {
        if (app.lody.android.BackendEnvironment.site != "https://backend.lody.ai") throw AuthFailure("unsupported_local_reset")
        nativeRequest("/api/auth/request-password-reset", JSONObject().put("email", email).put("redirectTo", "https://lody.ai/reset-password"))
    }
    override suspend fun account(credential: Credential): Account = coroutineScope {
        val sessionCall = async { request("/api/auth/get-session", credential) }
        val workspacesCall = async { request("/api/auth/organization/list", credential) }
        val jwtCall = async {
            try { request("/api/auth/convex/token", credential) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        }
        val session = try {
            sessionCall.await()
        } catch (error: Throwable) {
            workspacesCall.cancel()
            jwtCall.cancel()
            throw error
        }
        if (session == "null") {
            workspacesCall.cancel()
            jwtCall.cancel()
            throw AuthFailure("auth_expired")
        }
        val workspaces = try {
            workspacesCall.await()
        } catch (error: Throwable) {
            jwtCall.cancel()
            throw error
        }
        val account = decode {
            val user = JSONObject(session).getJSONObject("user")
            Account(
                user.text("id"),
                user.optString("name").takeUnless { it == "null" }.orEmpty().ifBlank { unnamedAccount() },
                organizations(workspaces),
                httpsImage(user.optString("image")),
                user.optString("email").takeUnless { it == "null" }.orEmpty(),
            )
        }
        // Saving an organization-only account would discard an invited workspace selection
        // before the foreground subscription can reconcile it. Share the prefetched token
        // and run both reads together, even when there are no organizations to describe.
        val memberships = async { readEncryptedMemberships { jwtCall.await() } }
        val rows = resolveWorkspaceModes(credential, account.workspaces, jwtCall)
        val encrypted = memberships.await()?.map(::observeMode)
        jwtCall.cancel()
        account.copy(
            workspaces = mergeMemberships(rows, encrypted, previous = emptyList()),
            workspacesConfirmed = encrypted != null,
        )
    }
    private fun organizations(raw: String): List<Workspace> {
        val list = JSONArray(raw)
        require(list.length() <= 1000)
        val rows = linkedMapOf<String, Workspace>()
        repeat(list.length()) { index ->
            val row = parseOrganizationWorkspace(list.getJSONObject(index))
            val old = rows[row.id]
            // Keep encrypted evidence even if two membership records disagree.
            if (old == null || (row.contentMode == WorkspaceContentMode.E2EE && old.genesisHash == null)) {
                rows[row.id] = row
            }
        }
        return rows.values.toList()
    }

    internal fun membershipChanges(credential: Credential) = workspaceMembershipChanges {
        JSONObject(request("/api/auth/convex/token", credential)).text("token")
    }

    override suspend fun joinedWorkspaces(credential: Credential, previous: List<Workspace>): List<Workspace> {
        val raw = request("/api/auth/organization/list", credential)
        val organizations = decode { organizations(raw) }
        val encrypted = readEncryptedMemberships { request("/api/auth/convex/token", credential) }
        val listed = mergeMemberships(organizations, encrypted, previous)
        // An account with only encrypted workspaces looks empty here; let the caller retry.
        if (encrypted == null && listed.isEmpty()) throw AuthFailure("workspace_list_unconfirmed")

        // A metadata refresh must not issue a descriptor query for every known workspace.
        val known = previous.associateBy { it.id }
        val pending = listed.filter { row ->
            val old = known[row.id]
            old == null || old.contentMode == WorkspaceContentMode.UNKNOWN ||
                old.contentMode != pins.mode(row.id) ||
                (row.contentMode == WorkspaceContentMode.E2EE && old.contentMode != row.contentMode) ||
                (row.genesisHash != null && row.genesisHash != old.genesisHash)
        }
        val resolved = workspaceModes(credential, pending).associateBy { it.id }
        return listed.map { row ->
            resolved[row.id] ?: known.getValue(row.id).copy(name = row.name, slug = row.slug, image = row.image)
        }
    }

    private fun mergeMemberships(
        organizations: List<Workspace>,
        encrypted: List<Workspace>?,
        previous: List<Workspace>,
    ): List<Workspace> {
        val listed = organizations.associateByTo(linkedMapOf()) { it.id }
        // Only foreground refresh has previously verified rows. Never promote disk
        // context to verified membership when the encrypted directory is unavailable.
        if (encrypted == null) {
            previous.filter { it.contentMode != WorkspaceContentMode.PLAINTEXT }
                .forEach { listed.putIfAbsent(it.id, it) }
        } else for (member in encrypted) {
            val organization = listed[member.id]
            listed[member.id] = organization?.copy(
                name = member.name, slug = member.slug ?: organization.slug, image = member.image ?: organization.image,
                contentMode = WorkspaceContentMode.E2EE,
                genesisHash = member.genesisHash ?: organization.genesisHash,
            ) ?: member
        }

        return listed.values.toList()
    }

    private suspend fun readEncryptedMemberships(jwt: suspend () -> String?): List<Workspace>? {
        val encrypted = try {
            withTimeoutOrNull(6000) {
                val raw = jwt() ?: return@withTimeoutOrNull null
                encryptedMemberships(Credential(JSONObject(raw).text("token")))
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        currentCoroutineContext().ensureActive()
        return encrypted
    }

    private suspend fun encryptedMemberships(bearer: Credential): List<Workspace> {
        val raw = request("/api/query", bearer, JSONObject().put("path", "e2eeMembers:workspaces")
            .put("format", "convex_encoded_json").put("args", JSONArray().put(JSONObject())))
        val reply = JSONObject(raw)
        require(reply.getString("status") == "success")
        val values = reply.getJSONArray("value")
        require(values.length() <= 1000)
        return List(values.length()) { index ->
            val item = values.getJSONObject(index)
            val id = item.text("id")
            val slug = (item.opt("slug") as? String)?.takeIf { it.isNotBlank() }
            val name = (item.opt("name") as? String)?.takeIf { it.isNotBlank() } ?: slug ?: id
            Workspace(id, name, image = httpsImage(item.opt("logo") as? String), slug = slug, contentMode = WorkspaceContentMode.E2EE,
                genesisHash = (item.opt("genesisHash") as? String)?.takeIf { it.isNotBlank() })
        }
    }

    private fun observeMode(row: Workspace): Workspace {
        val encrypted = row.contentMode == WorkspaceContentMode.E2EE || row.genesisHash != null
        val mode = try {
            pins.observe(row.id, if (encrypted) WorkspaceContentMode.E2EE else WorkspaceContentMode.UNKNOWN, row.genesisHash)
        } catch (_: Exception) { pins.mode(row.id) }
        return row.copy(contentMode = mode)
    }

    override suspend fun workspaceModes(credential: Credential, workspaces: List<Workspace>): List<Workspace> =
        resolveWorkspaceModes(credential, workspaces, prefetchedJwt = null)
    private suspend fun resolveWorkspaceModes(
        credential: Credential,
        workspaces: List<Workspace>,
        prefetchedJwt: Deferred<String?>?,
    ): List<Workspace> {
        val rows = workspaces.map(::observeMode)
        if (rows.all { it.contentMode == WorkspaceContentMode.E2EE }) return rows
        // One budget includes JWT acquisition, semaphore wait and each workspace query.
        return try { withTimeout(6000) {
            val rawJwt = prefetchedJwt?.await() ?: request("/api/auth/convex/token", credential)
            val auth = JSONObject(rawJwt)
            val bearer = Credential(auth.text("token"))
            val permits = Semaphore(4)
            coroutineScope {
                rows.map { row -> async {
                    if (row.contentMode == WorkspaceContentMode.E2EE) row
                    else permits.withPermit {
                        try {
                            val (mode, genesis) = describe(bearer, row.id)
                            currentCoroutineContext().ensureActive()
                            if (mode == WorkspaceContentMode.UNKNOWN) pins.rejectPlaintext(row.id)
                            row.copy(contentMode = pins.observe(row.id, mode, genesis), genesisHash = genesis ?: row.genesisHash)
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { row.copy(contentMode = pins.mode(row.id)) }
                    }
                } }.awaitAll()
            }
        } } catch (_: TimeoutCancellationException) { currentCoroutineContext().ensureActive(); rows.map { it.copy(contentMode = pins.mode(it.id)) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { rows.map { it.copy(contentMode = pins.mode(it.id)) } }
    }
    private suspend fun describe(bearer: Credential, id: String): Pair<WorkspaceContentMode, String?> {
        val raw = request("/api/query", bearer, JSONObject().put("path", "e2eeWorkspaces:describe")
            .put("format", "convex_encoded_json").put("args", JSONArray().put(JSONObject().put("workspaceId", id))))
        return decode {
            val reply = JSONObject(raw)
            require(reply.getString("status") == "success")
            val value = reply.getJSONObject("value")
            require(value.getString("workspaceId") == id)
            val genesis = value.optString("genesisHash").takeUnless { it.isBlank() || it == "null" }
            val noCrypto = !value.has("genesisHash") && !value.has("cryptoOrgId")
            val mode = when {
                value.optString("contentMode") == "e2ee" || genesis != null -> WorkspaceContentMode.E2EE
                value.optString("contentMode") == "plaintext" && value.optInt("contentModeVersion") == 1 && noCrypto && !value.has("admission") -> WorkspaceContentMode.PLAINTEXT
                value.optString("admission") == "legacy-unclassified" && noCrypto && !value.has("contentMode") && !value.has("contentModeVersion") -> WorkspaceContentMode.PLAINTEXT
                else -> WorkspaceContentMode.UNKNOWN
            }
            mode to genesis
        }
    }
    override suspend fun grant(credential: Credential, workspaceId: String): ShortLivedGrant {
        if (pins.mode(workspaceId) != WorkspaceContentMode.PLAINTEXT) throw AuthFailure("workspace_mode_unconfirmed")
        val body = request("/api/loro-streams/token", credential, JSONObject().put("workspaceId", workspaceId))
        return decode {
            val data = JSONObject(body)
            val shardHostSuffix = data.optString("shardHostSuffix", "").trim().takeIf { it.isNotEmpty() }
            ShortLivedGrant(data.text("token"), data.text("gatewayBaseUrl").trimEnd('/'), data.seconds("expiresIn", 86_400), shardHostSuffix = shardHostSuffix, routeCandidates = routeCandidates(data))
        }
    }
    override suspend fun members(credential: Credential, workspaceId: String): List<WorkspaceMember> {
        require(workspaceId.matches(Regex("[A-Za-z0-9_-]{1,200}")))
        val result = linkedMapOf<String, WorkspaceMember>()
        var offset = 0
        while (offset < 10000) {
            val raw = request("/api/auth/organization/list-members?organizationId=$workspaceId&limit=100&offset=$offset", credential)
            val page = decode {
                val data = JSONObject(raw)
                val rows = data.getJSONArray("members")
                val total = data.getInt("total").also { require(it in 0..10000) }
                require(rows.length() <= 100)
                val members = (0 until rows.length()).map { index ->
                    val row = rows.getJSONObject(index)
                    val user = row.getJSONObject("user")
                    val id = row.text("userId")
                    require(user.text("id") == id)
                    WorkspaceMember(id, user.optString("name").takeUnless { it == "null" }.orEmpty(), httpsImage(user.optString("image")), (row.opt("role") as? String)?.takeIf { it.isNotBlank() && it.length <= 200 })
                }
                members to total
            }
            page.first.forEach { result[it.id] = it }
            offset += page.first.size
            if (offset >= page.second) return result.values.toList()
            if (page.first.isEmpty()) throw AuthFailure("incomplete_members")
        }
        throw AuthFailure("members_too_large")
    }
    override suspend fun signOut(credential: Credential) { request("/api/auth/sign-out", credential, JSONObject()) }
}

/** Known short route names only; anything else in the grant is ignored. */
internal fun routeCandidates(data: JSONObject): List<String> {
    val values = data.optJSONArray("routeCandidates") ?: return emptyList()
    return (0 until minOf(values.length(), 8)).mapNotNull { values.opt(it) as? String }.filter { it in ROUTE_ORIGINS }.distinct()
}
