package app.lody.android.auth

import app.lody.android.cloud.StreamAccess
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.ShortLivedGrant
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Base64

/**
 * Persistent encrypted cache for the latest short-lived workspace Streams grant.
 * Reuses the Android Keystore AES-GCM noBackupFilesDir boundary under its own alias
 * (scoped by [app.lody.android.BackendEnvironment.storageSuffix]) and binds every record
 * strictly to `(site, SHA256(authToken), accountId, workspaceId)`.
 */
internal class StreamsGrantCache(
    private val encrypted: CredentialStore,
    private val site: String = app.lody.android.BackendEnvironment.site,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val nowNanos: () -> Long = System::nanoTime,
) {
    suspend fun read(scope: RuntimeScope, authToken: String): ShortLivedGrant? {
        if (authToken.isBlank()) return null
        val saved = try {
            encrypted.read()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        } ?: return null

        val json = try {
            val raw = Base64.getUrlDecoder().decode(saved.token)
            JSONObject(String(raw, Charsets.UTF_8))
        } catch (_: Exception) {
            clear()
            return null
        }

        if (json.optInt("v", 0) != VERSION) {
            clear()
            return null
        }
        if (json.optString("site") != site) return null
        if (json.optString("accountId") != scope.accountId) return null
        if (json.optString("workspaceId") != scope.workspaceId) return null
        val storedDigest = json.optString("authDigest")
        val expectedDigest = sha256Hex(authToken)
        if (!MessageDigest.isEqual(storedDigest.toByteArray(Charsets.UTF_8), expectedDigest.toByteArray(Charsets.UTF_8))) {
            return null
        }

        val token = (json.opt("token") as? String)?.takeIf { it.isNotBlank() } ?: return null
        val gatewayBaseUrl = (json.opt("gatewayBaseUrl") as? String)?.takeIf { it.isNotBlank() } ?: return null
        val shardHostSuffix = (json.opt("shardHostSuffix") as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val access = try {
            StreamAccess(scope.workspaceId, gatewayBaseUrl, shardHostSuffix)
        } catch (_: Exception) {
            return null
        }

        val expiresAtMs = (json.opt("expiresAtMs") as? Number)?.toLong() ?: return null
        val remainingMs = expiresAtMs - nowMillis()
        if (remainingMs <= MIN_REMAINING_SECONDS * 1_000L || remainingMs > MAX_LIFETIME_SECONDS * 1_000L) {
            return null
        }
        val remainingSeconds = (remainingMs / 1_000L).toInt().coerceIn(1, MAX_LIFETIME_SECONDS.toInt())
        return ShortLivedGrant(
            token = token,
            gatewayBaseUrl = access.origin,
            expiresIn = remainingSeconds,
            receivedAtNanos = nowNanos(),
            shardHostSuffix = access.shardHostSuffix,
            routeCandidates = routeCandidates(json),
        )
    }

    suspend fun save(scope: RuntimeScope, authToken: String, grant: ShortLivedGrant) {
        save(
            scope = scope,
            authToken = authToken,
            token = grant.token,
            gatewayBaseUrl = grant.gatewayBaseUrl,
            expiresInSeconds = grant.remainingSeconds(nowNanos()).toLong(),
            shardHostSuffix = grant.shardHostSuffix,
            routeCandidates = grant.routeCandidates,
        )
    }

    internal suspend fun save(
        scope: RuntimeScope,
        authToken: String,
        token: String,
        gatewayBaseUrl: String,
        expiresInSeconds: Long,
        shardHostSuffix: String? = null,
        routeCandidates: List<String> = emptyList(),
    ) {
        if (authToken.isBlank() || token.isBlank() || expiresInSeconds <= MIN_REMAINING_SECONDS) return
        val access = try {
            StreamAccess(scope.workspaceId, gatewayBaseUrl, shardHostSuffix)
        } catch (_: Exception) {
            return
        }
        val clampedLifetimeSeconds = expiresInSeconds.coerceAtMost(MAX_LIFETIME_SECONDS)
        val payload = JSONObject()
            .put("v", VERSION)
            .put("site", site)
            .put("authDigest", sha256Hex(authToken))
            .put("accountId", scope.accountId)
            .put("workspaceId", scope.workspaceId)
            .put("token", token)
            .put("gatewayBaseUrl", access.origin)
            .put("expiresAtMs", nowMillis() + clampedLifetimeSeconds * 1_000L)
        access.shardHostSuffix?.let { payload.put("shardHostSuffix", it) }
        if (routeCandidates.isNotEmpty()) payload.put("routeCandidates", JSONArray(routeCandidates))

        val encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(payload.toString().toByteArray(Charsets.UTF_8))
        if (encoded.length > MAX_ENCODED_LENGTH) return
        try {
            encrypted.write(Credential(encoded))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Cache persistence is best-effort; callers still hold the live grant.
        }
    }

    suspend fun clear() {
        try {
            encrypted.clear()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Best-effort clear.
        }
    }

    companion object {
        private const val VERSION = 1
        internal const val MIN_REMAINING_SECONDS = 60L
        internal const val MAX_LIFETIME_SECONDS = 86_400L
        private const val MAX_ENCODED_LENGTH = 16_384

        private fun sha256Hex(value: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            val out = CharArray(bytes.size * 2)
            val digits = "0123456789abcdef"
            for (i in bytes.indices) {
                val b = bytes[i].toInt() and 0xff
                out[i * 2] = digits[b ushr 4]
                out[i * 2 + 1] = digits[b and 0x0f]
            }
            return String(out)
        }
    }
}
