package app.lody.android.e2ee.join

import app.lody.android.auth.Workspace
import app.lody.android.e2ee.E2eePendingInvite
import app.lody.android.e2ee.gate.E2eeRedaction
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

/**
 * In-memory parsed E2EE workspace invitation from `lody://...#s=` or `https://lody.ai/...#s=`.
 * Never persisted to disk or `SavedStateHandle`; [toString] strictly redacts secret material.
 *
 * [memberOffer] is web's opaque member offer (`#e2ee=<offer>&s=<secret>`, `e2ee-member-offer.ts`).
 * The locked SDK has no native member-join submit path, so such invites hand off to [webUrl]: the
 * original HTTPS link with its fragment, or the canonical `https://lody.ai/join/<id>#...` for a
 * custom-scheme link.
 */
data class E2eeParsedInviteLink(
    val workspaceId: String?,
    val workspaceSlug: String?,
    val inviteId: String,
    val offerJson: String?,
    val secret: String,
    val workspaceNameHint: String? = null,
    val inviterHint: String? = null,
    val memberOffer: String? = null,
    val webUrl: String? = null,
) {
    /**
     * The workspace id to accept into. A slug is untrusted link text and is never used as an id:
     * it only resolves through [knownWorkspaces] (slug -> id). Otherwise the id stays `null`, so
     * `acceptInvite` fails closed with `invalid_invite_workspace`.
     */
    fun resolveWorkspaceId(knownWorkspaces: List<Workspace> = emptyList()): String? {
        workspaceId?.takeIf { it.isNotBlank() }?.let { return it }
        val slug = workspaceSlug?.takeIf { it.isNotBlank() } ?: return null
        return knownWorkspaces.singleOrNull { it.slug == slug }?.id
    }

    fun toPendingInvite(knownWorkspaces: List<Workspace> = emptyList()): E2eePendingInvite = E2eePendingInvite(
        workspaceId = resolveWorkspaceId(knownWorkspaces),
        inviteId = inviteId,
        offerJson = offerJson,
        secret = secret,
        memberOffer = memberOffer,
        webUrl = webUrl,
    )

    override fun toString(): String =
        "E2eeParsedInviteLink(workspaceId=$workspaceId, workspaceSlug=$workspaceSlug, inviteId=$inviteId, hasOffer=${offerJson != null}, hasMemberOffer=${memberOffer != null}, hasWebUrl=${webUrl != null}, hasSecret=true)"
}

/**
 * Parser and canonical builder for E2EE invite links carrying `#s=<secret>` fragments:
 * - `lody://e2ee/join#s=<base64urlBundle>` (canonical app-generated format)
 * - `lody://e2ee/invite#s=<base64urlBundle>`
 * - `lody://invite/<inviteId>#s=<secret>`
 * - `lody://join/<inviteId>#s=<secret>`
 * - `lody://<workspaceSlug>/invite/<inviteId>#s=<secret>`
 * - `lody://workspace/<workspaceId>/invite/<inviteId>#s=<secret>`
 * - `https://lody.ai/e2ee/join#s=<base64urlBundle>`
 * - `https://lody.ai/invite/<inviteId>#s=<secret>`
 * - `https://lody.ai/join/<inviteId>#s=<secret>`
 * - `https://lody.ai/<workspaceSlug>/invite/<inviteId>#s=<secret>`
 * - `https://lody.ai/<workspaceSlug>/join/<inviteId>#s=<secret>`
 * - any of the `invite`/`join` forms with web's member offer: `#e2ee=<offer>&s=<secret>`
 */
object E2eeInviteLinks {
    private const val MAX_LENGTH = 8192

    fun buildBundleJoinLink(
        workspaceId: String,
        genesisHash: String,
        inviteId: String,
        offerCborB64: String,
        signatureB64: String,
    ): String {
        val bundle = JSONObject()
            .put("workspaceId", workspaceId)
            .put("genesisHash", genesisHash)
            .put("tokenHex", inviteId)
            .put("offerCborB64", offerCborB64)
            .put("signatureB64", signatureB64)
        val secretPayload = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(bundle.toString().toByteArray(Charsets.UTF_8))
        return "lody://e2ee/join#s=$secretPayload"
    }

    internal fun decodeSecretBundle(secret: String?): JSONObject? {
        val raw = secret?.takeIf { it.isNotBlank() } ?: return null
        val decoded = runCatching { Base64.getUrlDecoder().decode(raw) }.getOrNull() ?: return null
        val text = runCatching { decoded.toString(Charsets.UTF_8) }.getOrNull() ?: return null
        if (!text.trimStart().startsWith("{")) return null
        return runCatching { JSONObject(text) }.getOrNull()
    }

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

        val memberOffer = fragmentParams["e2ee"]?.takeIf { it.isNotBlank() }
        val queryParams = parseKeyValues(uri.rawQuery)
        var offerJson = (fragmentParams["offer"] ?: fragmentParams["o"] ?: queryParams["offer"])
            ?.takeIf { it.isNotBlank() }
        val secretBundle = decodeSecretBundle(secret)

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

        var bundleEnabled = false
        if (isLody) {
            val host = uri.host?.lowercase() ?: return null
            when {
                host == "e2ee" -> {
                    when {
                        segments.size == 1 && (segments[0] == "join" || segments[0] == "invite") -> {
                            bundleEnabled = true
                        }
                        segments.size == 2 && (segments[0] == "join" || segments[0] == "invite") && isSafeId(segments[1]) -> {
                            bundleEnabled = true
                            inviteId = inviteId ?: segments[1]
                        }
                        else -> return null
                    }
                }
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
                segments.size == 2 && segments[0] == "e2ee" && (segments[1] == "join" || segments[1] == "invite") -> {
                    bundleEnabled = true
                }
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

        if (bundleEnabled && secretBundle != null) {
            val bundleInviteId = (secretBundle.opt("tokenHex") as? String)?.takeIf { isSafeId(it) }
                ?: (secretBundle.opt("inviteId") as? String)?.takeIf { isSafeId(it) }
                ?: (secretBundle.opt("id") as? String)?.takeIf { isSafeId(it) }
            val bundleWorkspaceId = (secretBundle.opt("workspaceId") as? String)?.takeIf { isSafeId(it) }
            inviteId = inviteId ?: bundleInviteId
            workspaceId = workspaceId ?: bundleWorkspaceId
            if (offerJson == null) {
                offerJson = secretBundle.toString()
            }
        }

        val resolvedInviteId = inviteId ?: return null
        // Web finishes what Android cannot: keep the whole HTTPS link (fragment included) so the
        // browser receives the same offer and secret. Never hand off a custom-scheme URL.
        val webUrl = when {
            isHttpsLody -> raw
            memberOffer != null -> "https://lody.ai/join/$resolvedInviteId#$rawFragment"
            else -> null
        }
        // Ignore unverified query-string workspaceName/name/inviter/from hints to prevent spoofing.
        return E2eeParsedInviteLink(
            workspaceId = workspaceId,
            workspaceSlug = workspaceSlug,
            inviteId = resolvedInviteId,
            offerJson = offerJson,
            secret = secret,
            workspaceNameHint = null,
            inviterHint = null,
            memberOffer = memberOffer,
            webUrl = webUrl,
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
