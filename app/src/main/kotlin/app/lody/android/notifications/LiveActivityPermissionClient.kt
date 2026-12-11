package app.lody.android.notifications

import app.lody.android.BackendEnvironment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

internal interface LiveActivityPermissionResponder {
    suspend fun respond(
        token: String,
        activityId: String,
        workspaceId: String,
        sessionId: String,
        requestId: String,
        action: String,
    ): ConversationActivityPolicy.PermissionResponseState
}

/**
 * One-shot BetterAuth Bearer client for `POST /api/live-activity/permission-response`,
 * matching iOS `LodyLiveActivityPermissionResponseIntent` (10s timeout, never auto-retried).
 */
internal class LiveActivityPermissionClient(
    private val siteOrigin: String = BackendEnvironment.site,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build(),
) : LiveActivityPermissionResponder {
    override suspend fun respond(
        token: String,
        activityId: String,
        workspaceId: String,
        sessionId: String,
        requestId: String,
        action: String,
    ): ConversationActivityPolicy.PermissionResponseState = withContext(Dispatchers.IO) {
        if (action != "allow" && action != "reject") {
            return@withContext ConversationActivityPolicy.PermissionResponseState.FAILED
        }
        val base = siteOrigin.trimEnd('/')
        if (!base.startsWith("https://") && !base.startsWith("http://")) {
            return@withContext ConversationActivityPolicy.PermissionResponseState.FAILED
        }
        val payload = JSONObject()
            .put("activityId", activityId)
            .put("workspaceId", workspaceId)
            .put("sessionId", sessionId)
            .put("requestId", requestId)
            .put("action", action)
            .toString()
        val request = Request.Builder()
            .url("$base/api/live-activity/permission-response")
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        try {
            client.newCall(request).execute().use { response ->
                if (response.code in 200..299) {
                    if (action == "allow") ConversationActivityPolicy.PermissionResponseState.ALLOWED
                    else ConversationActivityPolicy.PermissionResponseState.REJECTED
                } else {
                    ConversationActivityPolicy.PermissionResponseState.FAILED
                }
            }
        } catch (_: SocketTimeoutException) {
            ConversationActivityPolicy.PermissionResponseState.TIMED_OUT
        } catch (_: InterruptedIOException) {
            ConversationActivityPolicy.PermissionResponseState.TIMED_OUT
        } catch (_: Exception) {
            ConversationActivityPolicy.PermissionResponseState.FAILED
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
