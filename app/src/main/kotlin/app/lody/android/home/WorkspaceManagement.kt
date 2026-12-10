package app.lody.android.home

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import app.lody.android.BackendEnvironment
import app.lody.android.auth.AccountController
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.httpsImage
import app.lody.android.chat.GitHubHttp
import app.lody.android.chat.GitHubHttpClient
import app.lody.android.cloud.WorkspaceBilling
import app.lody.android.cloud.WorkspaceBillingFailure
import app.lody.android.cloud.WorkspaceCreationAvailability
import app.lody.android.cloud.WorkspaceDeleteBillingGuard
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class WorkspaceGeneralRole {
    OWNER, ADMIN, MEMBER;

    val canEdit: Boolean get() = this == OWNER || this == ADMIN
    val canDelete: Boolean get() = this == OWNER
}

class WorkspaceManagementFailure(val code: String) : Exception(code)

interface WorkspaceManagementService {
    suspend fun creationAvailability(userId: String): WorkspaceCreationAvailability?
    suspend fun createWorkspace(userId: String, name: String): Workspace
    suspend fun role(scope: RuntimeScope): WorkspaceGeneralRole?
    suspend fun deleteBillingGuard(scope: RuntimeScope): WorkspaceDeleteBillingGuard?
    suspend fun renameWorkspace(scope: RuntimeScope, name: String)
    suspend fun uploadWorkspaceIcon(scope: RuntimeScope, jpegBytes: ByteArray): String
    suspend fun deleteWorkspace(scope: RuntimeScope, encrypted: Boolean)
}

/** Pure wire helpers for Better Auth workspace creation/update/delete and worker avatar upload. */
internal object WorkspaceManagementCloud {
    const val MAX_ICON_BYTES = 1_048_576
    const val MAX_ICON_DIMENSION = 1024
    private val workspacePattern = Regex("[A-Za-z0-9_-]{1,200}")
    private val avatarIdPattern = Regex("[A-Za-z0-9_-]{1,128}")
    private val nonSlugChars = Regex("[^a-z0-9]+")
    private val random = SecureRandom()

    fun makeWorkspaceSlug(name: String, randomSuffix: () -> String = ::randomHex): String {
        val normalized = name.trim().lowercase()
            .replace(nonSlugChars, "-")
            .trim('-')
        val base = normalized.take(40).ifEmpty { "workspace" }
        return "$base-${randomSuffix()}"
    }

    private fun randomHex(): String {
        val bytes = ByteArray(4)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    suspend fun createWorkspace(name: String, slug: String? = null, call: WorkspaceMembersCall): Workspace {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) throw WorkspaceManagementFailure("missing_name")
        val resolvedSlug = slug?.trim()?.takeIf { it.isNotEmpty() } ?: makeWorkspaceSlug(trimmed)
        val raw = call("POST", "/organization/create", JSONObject().put("name", trimmed).put("slug", resolvedSlug))
        return parseWorkspace(raw)
    }

    suspend fun updateWorkspaceName(workspaceId: String, name: String, call: WorkspaceMembersCall): Workspace {
        require(workspaceId.matches(workspacePattern))
        val trimmed = name.trim()
        if (trimmed.isEmpty()) throw WorkspaceManagementFailure("missing_name")
        val raw = call(
            "POST",
            "/organization/update",
            JSONObject().put("organizationId", workspaceId).put("data", JSONObject().put("name", trimmed)),
        )
        return parseWorkspace(raw)
    }

    suspend fun updateWorkspaceLogo(workspaceId: String, logo: String, call: WorkspaceMembersCall): Workspace {
        require(workspaceId.matches(workspacePattern))
        val raw = call(
            "POST",
            "/organization/update",
            JSONObject().put("organizationId", workspaceId).put("data", JSONObject().put("logo", logo)),
        )
        return parseWorkspace(raw)
    }

    suspend fun deleteWorkspace(workspaceId: String, call: WorkspaceMembersCall) {
        require(workspaceId.matches(workspacePattern))
        call("POST", "/organization/delete", JSONObject().put("organizationId", workspaceId))
    }

    fun parseWorkspace(raw: String): Workspace {
        return try {
            val row = JSONObject(raw)
            val id = (row.get("id") as String).also { require(it.isNotBlank()) }
            val name = (row.get("name") as String).also { require(it.isNotBlank()) }
            val logo = httpsImage((row.opt("logo") as? String))
            val slug = (row.opt("slug") as? String)?.takeIf { it.isNotBlank() && it != "null" }
            val genesis = (row.opt("genesisHash") as? String)?.takeIf { it.isNotBlank() && it != "null" }
            val mode = if (row.optString("contentMode") == "e2ee" || genesis != null) {
                WorkspaceContentMode.E2EE
            } else {
                WorkspaceContentMode.UNKNOWN
            }
            Workspace(id = id, name = name, image = logo, slug = slug, contentMode = mode, genesisHash = genesis)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw WorkspaceManagementFailure("invalid_response")
        }
    }

    fun parseUploadedAvatarUrl(raw: String, workerOrigin: String = BackendEnvironment.worker): String {
        return try {
            val root = JSONObject(raw)
            val avatar = root.getJSONObject("avatar")
            val avatarId = (avatar.get("avatarId") as String).trim()
            require(avatarId.matches(avatarIdPattern))
            "${workerOrigin.trimEnd('/')}/api/avatars/$avatarId"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw WorkspaceManagementFailure("icon_upload_failed")
        }
    }

    fun failure(status: Int, body: String): WorkspaceManagementFailure {
        if (status == 401) return WorkspaceManagementFailure("unauthorized")
        val code = try { JSONObject(body).optString("code") } catch (_: Exception) { "" }
        return WorkspaceManagementFailure(code.ifEmpty { "request_failed" }.lowercase())
    }
}

/** Multipart workspace avatar uploader (no redirects, no cookies, no retries, <= 1 MiB). */
internal class WorkspaceIconHttpClient(
    private val workerOrigin: String = BackendEnvironment.worker,
) {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun upload(token: String, workspaceId: String, jpegBytes: ByteArray): String {
        if (jpegBytes.isEmpty() || jpegBytes.size > WorkspaceManagementCloud.MAX_ICON_BYTES) {
            throw WorkspaceManagementFailure("invalid_icon")
        }
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("kind", "workspace")
            .addFormDataPart(
                "file",
                "workspace-icon.jpg",
                jpegBytes.toRequestBody("image/jpeg".toMediaType()),
            )
            .build()
        val url = "${workerOrigin.trimEnd('/')}/api/workspaces/$workspaceId/avatars/upload"
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .post(body)
            .build()
        val (status, reply) = suspendCancellableCoroutine<Pair<Int, String>> { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(WorkspaceManagementFailure("icon_upload_failed"))
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        try {
                            val source = it.body.source()
                            source.request(256 * 1024 + 1L)
                            if (source.buffer.size > 256 * 1024) {
                                throw WorkspaceManagementFailure("icon_upload_failed")
                            }
                            continuation.resume(it.code to source.buffer.readUtf8())
                        } catch (failure: WorkspaceManagementFailure) {
                            continuation.resumeWithException(failure)
                        } catch (_: Exception) {
                            continuation.resumeWithException(WorkspaceManagementFailure("icon_upload_failed"))
                        }
                    }
                }
            })
        }
        if (status == 401) throw WorkspaceManagementFailure("unauthorized")
        if (status !in 200..299) throw WorkspaceManagementFailure("icon_upload_failed")
        return WorkspaceManagementCloud.parseUploadedAvatarUrl(reply, workerOrigin)
    }
}

/** Scales and compresses a picked image Uri to JPEG <= 1 MiB, matching iOS `WorkspaceIconPicker`. */
internal object WorkspaceIconCodec {
    suspend fun encodeJpeg(resolver: ContentResolver, uri: Uri): ByteArray = withContext(Dispatchers.IO) {
        val decoded = decodeBitmap(resolver, uri) ?: throw WorkspaceManagementFailure("invalid_icon")
        try {
            val scaled = scaleDown(decoded, WorkspaceManagementCloud.MAX_ICON_DIMENSION)
            try {
                compressToLimit(scaled, WorkspaceManagementCloud.MAX_ICON_BYTES)
                    ?: throw WorkspaceManagementFailure("invalid_icon")
            } finally {
                if (scaled !== decoded) scaled.recycle()
            }
        } finally {
            decoded.recycle()
        }
    }

    private fun decodeBitmap(resolver: ContentResolver, uri: Uri): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(resolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val maxSide = maxOf(info.size.width, info.size.height)
                    if (maxSide > WorkspaceManagementCloud.MAX_ICON_DIMENSION) {
                        val scale = WorkspaceManagementCloud.MAX_ICON_DIMENSION.toFloat() / maxSide.toFloat()
                        decoder.setTargetSize(
                            (info.size.width * scale).toInt().coerceAtLeast(1),
                            (info.size.height * scale).toInt().coerceAtLeast(1),
                        )
                    }
                }
            } else {
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun scaleDown(bitmap: Bitmap, maxDim: Int): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        val maxSide = maxOf(width, height)
        if (maxSide <= maxDim || width <= 0 || height <= 0) return bitmap
        val scale = maxDim.toFloat() / maxSide.toFloat()
        val nextW = (width * scale).toInt().coerceAtLeast(1)
        val nextH = (height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, nextW, nextH, true)
    }

    private fun compressToLimit(bitmap: Bitmap, maxBytes: Int): ByteArray? {
        var quality = 85
        while (quality >= 20) {
            val out = ByteArrayOutputStream()
            if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out) && out.size() in 1..maxBytes) {
                return out.toByteArray()
            }
            quality -= 10
        }
        return null
    }
}

internal class LiveWorkspaceManagementService(
    private val account: AccountController,
    private val billing: WorkspaceBilling,
    private val select: (Workspace) -> Unit,
    private val reads: GitHubHttp = GitHubHttpClient(),
    private val writes: GitHubHttp = GitHubHttpClient(retryOnConnectionFailure = false),
    private val iconUpload: suspend (token: String, workspaceId: String, jpegBytes: ByteArray) -> String = { token, id, bytes ->
        WorkspaceIconHttpClient().upload(token, id, bytes)
    },
) : WorkspaceManagementService {

    override suspend fun creationAvailability(userId: String): WorkspaceCreationAvailability? {
        return try {
            account.withVerifiedIdentity(userId) { credential ->
                billing.creationAvailability(credential)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun createWorkspace(userId: String, name: String): Workspace {
        val created = account.withVerifiedIdentity(userId) { credential ->
            WorkspaceManagementCloud.createWorkspace(name) { method, path, body ->
                send(writes, method, path, credential.token, body)
            }
        }
        val adopted = account.adoptCreatedWorkspace(userId, created) ?: return created
        select(adopted)
        return adopted
    }

    override suspend fun role(scope: RuntimeScope): WorkspaceGeneralRole? {
        return try {
            val team = account.withVerifiedIdentity(scope.accountId) { credential ->
                WorkspaceMembersCloud.team(scope.workspaceId) { method, path, body ->
                    send(reads, method, path, credential.token, body)
                }
            }
            val me = team.me(scope.accountId) ?: return null
            when {
                me.isOwner -> WorkspaceGeneralRole.OWNER
                me.isAdmin -> WorkspaceGeneralRole.ADMIN
                else -> WorkspaceGeneralRole.MEMBER
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun deleteBillingGuard(scope: RuntimeScope): WorkspaceDeleteBillingGuard? {
        return try {
            account.withVerifiedIdentity(scope.accountId) { credential ->
                billing.deleteBillingGuard(credential, scope.workspaceId)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun renameWorkspace(scope: RuntimeScope, name: String) {
        val updated = account.withVerifiedIdentity(scope.accountId) { credential ->
            WorkspaceManagementCloud.updateWorkspaceName(scope.workspaceId, name) { method, path, body ->
                send(writes, method, path, credential.token, body)
            }
        }
        account.replaceWorkspaceMetadata(scope, name = updated.name)
    }

    override suspend fun uploadWorkspaceIcon(scope: RuntimeScope, jpegBytes: ByteArray): String {
        val imageUrl = account.withVerifiedIdentity(scope.accountId) { credential ->
            val uploaded = iconUpload(credential.token, scope.workspaceId, jpegBytes)
            WorkspaceManagementCloud.updateWorkspaceLogo(scope.workspaceId, uploaded) { method, path, body ->
                send(writes, method, path, credential.token, body)
            }
            uploaded
        }
        account.replaceWorkspaceMetadata(scope, image = imageUrl)
        return imageUrl
    }

    override suspend fun deleteWorkspace(scope: RuntimeScope, encrypted: Boolean) {
        account.withVerifiedIdentity(scope.accountId) { credential ->
            if (encrypted) {
                try {
                    billing.deleteEncryptedWorkspace(credential, scope.workspaceId)
                } catch (failure: WorkspaceBillingFailure) {
                    throw WorkspaceManagementFailure(failure.code)
                }
            } else {
                WorkspaceManagementCloud.deleteWorkspace(scope.workspaceId) { method, path, body ->
                    send(writes, method, path, credential.token, body)
                }
            }
        }
        account.forgetWorkspace(scope) { fallback -> fallback?.let(select) }
    }

    private suspend fun send(http: GitHubHttp, method: String, path: String, token: String, body: JSONObject?): String {
        val (status, reply) = http.request(method, "${BackendEnvironment.site}/api/auth$path", token, body)
        if (status !in 200..299) throw WorkspaceManagementCloud.failure(status, reply)
        return reply
    }
}
