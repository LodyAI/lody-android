package app.lody.android.e2ee.join

import app.lody.android.e2ee.E2eePendingInvite
import app.lody.android.e2ee.gate.E2eeRedaction
import java.net.URI
import java.net.URLDecoder

/**
 * In-memory parsed E2EE workspace invitation from `lody://...#s=` or `https://lody.ai/...#s=`.
 * Never persisted to disk or `SavedStateHandle`; [toString] strictly redacts secret material.
 */
data class E2eeParsedInviteLink(
    val workspaceId: String?,
    val workspaceSlug: String?,
    val inviteId: String,
    val offerJson: String?,
    val secret: String,
    val workspaceNameHint: String? = null,
    val inviterHint: String? = null,
) {
    fun toPendingInvite(): E2eePendingInvite = E2eePendingInvite(
        workspaceId = workspaceId ?: workspaceSlug,
        inviteId = inviteId,
        offerJson = offerJson,
        secret = secret,
    )

    override fun toString(): String =
        "E2eeParsedInviteLink(workspaceId=$workspaceId, workspaceSlug=$workspaceSlug, inviteId=$inviteId, hasOffer=${offerJson != null}, hasSecret=true)"
}

/**
 * Parser for E2EE invite links carrying `#s=<secret>` fragments:
 * - `lody://invite/<inviteId>#s=<secret>`
 * - `lody://join/<inviteId>#s=<secret>`
 * - `lody://<workspaceSlug>/invite/<inviteId>#s=<secret>`
 * - `lody://workspace/<workspaceId>/invite/<inviteId>#s=<secret>`
 * - `https://lody.ai/invite/<inviteId>#s=<secret>`
 * - `https://lody.ai/join/<inviteId>#s=<secret>`
 * - `https://lody.ai/<workspaceSlug>/invite/<inviteId>#s=<secret>`
 * - `https://lody.ai/<workspaceSlug>/join/<inviteId>#s=<secret>`
 */
object E2eeInviteLinks {
    private const val MAX_LENGTH = 8192

    fun parse(raw: String?): E2eeParsedInviteLink? {
        if (raw.isNullOrBlank() || raw.length > MAX_LENGTH) return null
        if (raw.any { it.code < 32 || it.code == 127 || it == '\\' || it.isWhitespace() }) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (uri.rawUserInfo != null || uri.port != -1) return null

        val rawFragment = uri.rawFragment ?: return null
        val fragmentParams = parseKeyValues(rawFragment)
        val secret = fragmentParams["s"]?.takeIf { it.isNotBlank() }
            ?: fragmentParams["secret"]?.takeIf { it.isNotBlank() }
            ?: return null

        val queryParams = parseKeyValues(uri.rawQuery)
        val offerJson = (fragmentParams["offer"] ?: fragmentParams["o"] ?: queryParams["offer"])
            ?.takeIf { it.isNotBlank() }

        val rawPath = uri.rawPath.orEmpty().trim('/')
        val segments = if (rawPath.isEmpty()) emptyList() else rawPath.split('/')

        var workspaceSlug: String? = null
        var workspaceId: String? = queryParams["workspace"]?.takeIf { isSafeId(it) }
            ?: queryParams["workspaceId"]?.takeIf { isSafeId(it) }
            ?: queryParams["ws"]?.takeIf { isSafeId(it) }
        var inviteId: String? = queryParams["inviteId"]?.takeIf { isSafeId(it) }
            ?: queryParams["id"]?.takeIf { isSafeId(it) }

        val isLody = uri.scheme.equals("lody", ignoreCase = true)
        val isHttpsLody = uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals("lody.ai", ignoreCase = true)
        if (!isLody && !isHttpsLody) return null

        if (isLody) {
            val host = uri.host?.lowercase() ?: return null
            when {
                host == "invite" || host == "join" -> {
                    if (segments.size == 1 && isSafeId(segments[0])) {
                        inviteId = inviteId ?: segments[0]
                    } else if (segments.size == 2 && isSafeId(segments[0]) && isSafeId(segments[1])) {
                        workspaceId = workspaceId ?: segments[0]
                        inviteId = inviteId ?: segments[1]
                    } else if (segments.isNotEmpty()) {
                        return null
                    }
                }
                host == "workspace" && segments.size == 3 && (segments[1] == "invite" || segments[1] == "join") -> {
                    if (!isSafeId(segments[0]) || !isSafeId(segments[2])) return null
                    workspaceId = workspaceId ?: segments[0]
                    inviteId = inviteId ?: segments[2]
                }
                segments.size == 2 && (segments[0] == "invite" || segments[0] == "join") -> {
                    if (!isSafeId(host) || !isSafeId(segments[1])) return null
                    workspaceSlug = host
                    inviteId = inviteId ?: segments[1]
                }
                else -> return null
            }
        } else {
            when {
                segments.size == 2 && (segments[0] == "invite" || segments[0] == "join") -> {
                    if (!isSafeId(segments[1])) return null
                    inviteId = inviteId ?: segments[1]
                }
                segments.size == 3 && (segments[1] == "invite" || segments[1] == "join") -> {
                    val slug = decodeSegment(segments[0]) ?: return null
                    if (!isSafeId(segments[2])) return null
                    workspaceSlug = slug
                    inviteId = inviteId ?: segments[2]
                }
                else -> return null
            }
        }

        val resolvedInviteId = inviteId ?: return null
        val workspaceNameHint = (queryParams["workspaceName"] ?: queryParams["name"])
            ?.let { E2eeRedaction.sanitize(it) }
        val inviterHint = (queryParams["inviter"] ?: queryParams["from"])
            ?.let { E2eeRedaction.sanitize(it) }

        return E2eeParsedInviteLink(
            workspaceId = workspaceId,
            workspaceSlug = workspaceSlug,
            inviteId = resolvedInviteId,
            offerJson = offerJson,
            secret = secret,
            workspaceNameHint = workspaceNameHint,
            inviterHint = inviterHint,
        )
    }

    fun redactForLog(raw: String?): String = E2eeRedaction.sanitize(raw).orEmpty()

    private fun parseKeyValues(raw: String?): Map<String, String> {
        if (raw.isNullOrEmpty()) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (pair in raw.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val key = pair.substring(0, eq)
            val value = decodeSegment(pair.substring(eq + 1)) ?: continue
            result[key] = value
        }
        return result
    }

    private fun decodeSegment(raw: String): String? {
        if (raw.isEmpty() || '+' in raw) return null
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull() ?: return null
        if (decoded.isEmpty() || decoded == "." || decoded == "..") return null
        if (decoded.any { it.code < 32 || it.code == 127 }) return null
        return decoded
    }

    private fun isSafeId(raw: String): Boolean =
        raw.isNotEmpty() && raw.length <= 200 &&
            raw.all { it.code < 0x80 && (it.isLetterOrDigit() || it == '_' || it == '-') }
}
