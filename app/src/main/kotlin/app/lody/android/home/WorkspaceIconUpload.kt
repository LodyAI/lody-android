package app.lody.android.home

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import app.lody.android.BackendEnvironment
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
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Scales and compresses a picked image Uri to JPEG <= 1 MiB (max 1024 px), matching iOS
 * `WorkspaceIconPicker` and Web `AVATAR_MAX_SIZE_BYTES`.
 */
internal object WorkspaceIconCodec {
    const val MAX_ICON_BYTES = 1_048_576
    const val MAX_ICON_DIMENSION = 1024

    suspend fun encodeJpeg(resolver: ContentResolver, uri: Uri): ByteArray = withContext(Dispatchers.IO) {
        val decoded = decodeBitmap(resolver, uri) ?: throw WorkspaceMembersFailure("invalid_icon")
        try {
            val scaled = scaleDown(decoded, MAX_ICON_DIMENSION)
            try {
                compressToLimit(scaled, MAX_ICON_BYTES) ?: throw WorkspaceMembersFailure("invalid_icon")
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
                    if (maxSide > MAX_ICON_DIMENSION) {
                        val scale = MAX_ICON_DIMENSION.toFloat() / maxSide.toFloat()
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
        return Bitmap.createScaledBitmap(
            bitmap,
            (width * scale).toInt().coerceAtLeast(1),
            (height * scale).toInt().coerceAtLeast(1),
            true,
        )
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

/**
 * Single reusable multipart workspace avatar uploader (no redirects, no cookies, no retries,
 * upload <= 1 MiB, reply <= 256 KiB).
 */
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
        if (jpegBytes.isEmpty() || jpegBytes.size > WorkspaceIconCodec.MAX_ICON_BYTES) {
            throw WorkspaceMembersFailure("invalid_icon")
        }
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("kind", "workspace")
            .addFormDataPart("file", "workspace-icon.jpg", jpegBytes.toRequestBody("image/jpeg".toMediaType()))
            .build()
        val request = Request.Builder()
            .url("${workerOrigin.trimEnd('/')}/api/workspaces/$workspaceId/avatars/upload")
            .header("Authorization", "Bearer $token")
            .post(body)
            .build()
        val (status, reply) = suspendCancellableCoroutine<Pair<Int, String>> { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(WorkspaceMembersFailure("icon_upload_failed"))
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        try {
                            val source = it.body.source()
                            source.request(256 * 1024 + 1L)
                            if (source.buffer.size > 256 * 1024) throw WorkspaceMembersFailure("icon_upload_failed")
                            continuation.resume(it.code to source.buffer.readUtf8())
                        } catch (failure: WorkspaceMembersFailure) {
                            continuation.resumeWithException(failure)
                        } catch (_: Exception) {
                            continuation.resumeWithException(WorkspaceMembersFailure("icon_upload_failed"))
                        }
                    }
                }
            })
        }
        if (status == 401) throw WorkspaceMembersFailure("unauthorized")
        if (status !in 200..299) throw WorkspaceMembersFailure("icon_upload_failed")
        return parseUploadedAvatarUrl(reply, workerOrigin)
    }

    companion object {
        private val avatarIdPattern = Regex("[A-Za-z0-9_-]{1,128}")

        fun parseUploadedAvatarUrl(raw: String, workerOrigin: String = BackendEnvironment.worker): String {
            return try {
                val avatarId = (JSONObject(raw).getJSONObject("avatar").get("avatarId") as String).trim()
                require(avatarId.matches(avatarIdPattern))
                "${workerOrigin.trimEnd('/')}/api/avatars/$avatarId"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                throw WorkspaceMembersFailure("icon_upload_failed")
            }
        }
    }
}
