package app.lody.android.e2ee

import app.lody.android.auth.Credential
import app.lody.android.cloud.ConvexCloud
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * The E2EE runtime's only route to Lody Cloud. Credentials stay native: the runtime names a Convex
 * function from a fixed allowlist, or a checkpoint snapshot object, and receives only the reply.
 * The allowlist mirrors iOS `E2EECloud` and `@lody/cloud-api`; a path outside it is refused before
 * any request leaves the device.
 */
internal object E2eeCloud {
    const val MAX_SNAPSHOT_MANIFEST_BYTES = 1024 * 1024
    const val MAX_SNAPSHOT_CHUNK_BYTES = 8 * 1024 * 1024

    val allowedConvexPaths: Map<String, Set<String>> = mapOf(
        "query" to setOf(
            "accountSecurityEvents:list", "e2eeAccountPairing:claim", "e2eeAccountPairing:pending", "e2eeAccountPairing:read",
            "e2eeAutomaticPairing:pending", "e2eeAutomaticPairing:read", "e2eeEpochStaging:readGroup", "e2eeJoinMailbox:claim",
            "e2eeJoinMailbox:readRequest", "e2eeJoinMailbox:status", "e2eeMachinePairing:bootstrap", "e2eeMachinePairing:inspect",
            "e2eeMachinePairing:workspaceEntitlement", "e2eeMachineSharing:listVersions", "e2eeMailbox:batchStatus", "e2eeMailbox:fetch",
            "e2eeMailbox:read", "e2eeMailbox:status", "e2eeMembers:claim", "e2eeMembers:pending", "e2eeMembers:preview",
            "e2eeMembers:read", "e2eeMembers:workspaces", "e2eeRecoveryVault:hasAccountVault", "e2eeRecoveryVault:readEntries",
            "e2eeRecoveryVault:readEntry", "e2eeRecoveryVault:readIndex", "e2eeRecoveryVault:replacementState",
            "e2eeWorkspaces:describe", "e2eeWorkspaces:ledgerHead", "e2eeWorkspaces:memberProfiles",
        ),
        "mutation" to setOf(
            "e2eeAccountPairing:decline", "e2eeAccountPairing:publish", "e2eeAccountPairing:submit", "e2eeAutomaticPairing:exchange",
            "e2eeEpochStaging:deleteGroup", "e2eeEpochStaging:releaseGroupCapacity", "e2eeEpochStaging:stageGroup",
            "e2eeJoinMailbox:begin", "e2eeJoinMailbox:cancel", "e2eeJoinMailbox:publish", "e2eeMachinePairing:authorizeExisting",
            "e2eeMachinePairing:begin", "e2eeMachinePairing:cancel", "e2eeMachinePairing:complete", "e2eeMailbox:put",
            "e2eeMailbox:repair", "e2eeMailbox:report", "e2eeMembers:createInvitation", "e2eeMembers:reject", "e2eeMembers:retire",
            "e2eeMembers:revoke", "e2eeMembers:submit", "e2eeRecoveryVault:abandonReplacement", "e2eeRecoveryVault:compareAndSwapIndex",
            "e2eeRecoveryVault:deleteUnreferenced", "e2eeRecoveryVault:finishReplacement", "e2eeRecoveryVault:putImmutable",
            "e2eeRecoveryVault:reserveReplacementVault", "e2eeWorkspaces:reportDeviceProfile",
        ),
        "action" to setOf(
            "e2eeContent:contentStreamsToken", "e2eeMachineSharing:commit", "e2eeMachineSharing:readHead", "e2eeMachineSharing:readRequest",
            "e2eeMachineSharing:readVersion", "e2eeWorkspaces:appendRecord", "e2eeWorkspaces:appendRecordsBatch", "e2eeWorkspaces:create",
            "e2eeWorkspaces:deleteWorkspace", "e2eeWorkspaces:history", "e2eeWorkspaces:historyBatch",
        ),
    )

    fun isAllowedConvexCall(kind: String, path: String) = allowedConvexPaths[kind]?.contains(path) == true

    fun isValidWorkspaceId(id: String) = id.isNotEmpty() && id.length <= 200 &&
        id.all { it.code < 128 && (it.isLetterOrDigit() || it == '_' || it == '-') }

    fun isValidStateDigest(digest: String) = digest.length == 64 && digest.all { it in '0'..'9' || it in 'a'..'f' }

    /** The checkpoint object the runtime asks for, or null when the request is malformed. */
    fun snapshotUrl(origin: String, workspaceId: String, stateDigest: String, target: String, chunkIndex: Int?): String? {
        if (!isValidWorkspaceId(workspaceId) || !isValidStateDigest(stateDigest) || !origin.startsWith("https://")) return null
        val suffix = when (target) {
            "manifest" -> if (chunkIndex == null) "manifest" else return null
            "chunk" -> if (chunkIndex != null && chunkIndex >= 0) "chunks/$chunkIndex" else return null
            else -> return null
        }
        return "$origin/e2ee/workspaces/$workspaceId/snapshots/$stateDigest/$suffix"
    }

    fun failure(status: Int?, code: String) = JSONObject().put("ok", false).put("errorCode", code).apply { status?.let { put("status", it) } }

    /** Category of a transport failure; the platform's own text can carry the address and is never passed on. */
    fun networkCode(error: Throwable): String = when (error) {
        is java.net.UnknownHostException -> "e2ee_network_dns"
        is java.net.SocketTimeoutException -> "e2ee_network_timeout"
        is javax.net.ssl.SSLException -> "e2ee_network_tls"
        is java.net.ConnectException -> "e2ee_network_connection_lost"
        else -> "e2ee_network_failed"
    }
}

/** Reads one snapshot object without redirects, compression or caching, bounded before it is held. */
internal class E2eeSnapshotHttp {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()

    class Reply(val status: Int, val body: ByteArray?, val encoding: String?, val oversize: Boolean, val errorBody: String?)

    suspend fun get(url: String, credential: Credential, e2eeCredential: String?, limit: Int): Reply = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(url).get()
            .header("Authorization", "Bearer ${credential.token}")
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-cache")
            .apply { if (!e2eeCredential.isNullOrEmpty()) header("x-lody-e2ee-credential", e2eeCredential) }
            .build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (continuation.isActive) continuation.resumeWith(Result.failure(e)) }
            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        val encoding = it.header("Content-Encoding")
                        val source = it.body.source()
                        if (it.code != 200) {
                            source.request(4097)
                            continuation.resume(Reply(it.code, null, encoding, false, if (source.buffer.size <= 4096) source.buffer.readUtf8() else null))
                            return
                        }
                        if (!encoding.isNullOrEmpty() && !encoding.equals("identity", true)) { continuation.resume(Reply(200, null, encoding, false, null)); return }
                        source.request(limit + 1L)
                        if (source.buffer.size > limit) { continuation.resume(Reply(200, null, encoding, true, null)); return }
                        continuation.resume(Reply(200, source.buffer.readByteArray(), encoding, false, null))
                    }
                } catch (error: IOException) { if (continuation.isActive) continuation.resumeWith(Result.failure(error)) }
            }
        })
    }
}

/** Executes `hostCalls.e2eeCloud` for one verified account. */
internal class E2eeCloudExecutor(
    private val convex: ConvexCloud,
    private val snapshots: E2eeSnapshotHttp = E2eeSnapshotHttp(),
    private val origin: String = app.lody.android.BackendEnvironment.site,
) {
    suspend fun execute(credential: Credential, params: JSONObject): JSONObject = when (params.optString("transport")) {
        "convex" -> convex(credential, params)
        "snapshot" -> snapshot(credential, params)
        else -> E2eeCloud.failure(400, "e2ee_invalid_args")
    }

    private suspend fun convex(credential: Credential, params: JSONObject): JSONObject {
        val kind = params.optString("kind")
        val path = params.optString("path")
        if (!E2eeCloud.isAllowedConvexCall(kind, path)) return E2eeCloud.failure(403, "e2ee_path_not_allowed")
        params.optString("workspaceId").takeIf { params.has("workspaceId") }?.let {
            if (!E2eeCloud.isValidWorkspaceId(it)) return E2eeCloud.failure(400, "e2ee_invalid_workspace")
        }
        val args = params.optJSONObject("args") ?: return E2eeCloud.failure(400, "e2ee_invalid_args")
        return try {
            val reply = convex.raw(credential, kind, path, args)
            if (reply.ok) JSONObject().put("ok", true).put("status", reply.status).put("value", reply.value ?: JSONObject.NULL)
            else E2eeCloud.failure(reply.status, reply.errorCode ?: "e2ee_cloud_failed")
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (error: Exception) { E2eeCloud.failure(null, E2eeCloud.networkCode(error)) }
    }

    private suspend fun snapshot(credential: Credential, params: JSONObject): JSONObject {
        val target = params.optString("target")
        val url = E2eeCloud.snapshotUrl(
            origin, params.optString("workspaceId"), params.optString("stateDigest"), target,
            if (params.has("chunkIndex")) params.optInt("chunkIndex", -1).takeIf { it >= 0 } ?: return E2eeCloud.failure(400, "e2ee_invalid_snapshot_request") else null,
        ) ?: return E2eeCloud.failure(400, "e2ee_invalid_snapshot_request")
        val limit = if (target == "manifest") E2eeCloud.MAX_SNAPSHOT_MANIFEST_BYTES else E2eeCloud.MAX_SNAPSHOT_CHUNK_BYTES
        return try {
            val reply = snapshots.get(url, credential, params.optString("credential").ifEmpty { null }, limit)
            when {
                reply.status != 200 -> E2eeCloud.failure(reply.status, reply.errorBody?.let { ConvexCloud.sanitizeCode(runCatching { JSONObject(it).optString("code") }.getOrNull()) } ?: "http_${reply.status}")
                reply.oversize -> E2eeCloud.failure(200, "oversize")
                reply.body == null -> E2eeCloud.failure(200, "encoded").put("contentEncoding", reply.encoding ?: "")
                else -> JSONObject().put("ok", true).put("status", 200).put("contentLength", reply.body.size)
                    .put("bodyBase64", java.util.Base64.getEncoder().encodeToString(reply.body))
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { E2eeCloud.failure(null, "unavailable") }
    }
}
