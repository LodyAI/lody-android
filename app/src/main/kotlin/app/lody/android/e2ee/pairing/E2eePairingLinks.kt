package app.lody.android.e2ee.pairing

import app.lody.android.e2ee.gate.E2eeRedaction
import java.net.URI
import java.net.URLDecoder

/**
 * Crockford Base32 encoding/validation for 28-character E2EE device pairing codes.
 */
object CrockfordBase32 {
    const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    const val PAIRING_CODE_LENGTH = 28

    private val allowedChars = ALPHABET.toSet()

    /** Normalizes user or scanned input: uppercase, strips separators, maps O->0 and I/L->1. */
    fun normalize(raw: String): String {
        val out = StringBuilder(raw.length)
        for (ch in raw) {
            if (ch == '-' || ch.isWhitespace()) continue
            val mapped = when (ch.uppercaseChar()) {
                'O' -> '0'
                'I', 'L' -> '1'
                else -> ch.uppercaseChar()
            }
            out.append(mapped)
        }
        return out.toString()
    }

    /** True when [raw] normalizes to an exact 28-character Crockford Base32 pairing code. */
    fun isValidPairingCode(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val normalized = normalize(raw)
        return normalized.length == PAIRING_CODE_LENGTH && normalized.all { it in allowedChars }
    }

    /** Formats a Crockford pairing code into 4-character hyphen-separated groups for readability. */
    fun formatGrouped(raw: String): String {
        val normalized = normalize(raw)
        if (normalized.isEmpty()) return ""
        return normalized.chunked(4).joinToString("-")
    }
}

/**
 * In-memory parsed pairing payload; redacts the pairing secret in [toString].
 */
data class E2eeParsedPairingLink(
    val code: String,
    val lookupId: String? = null,
) {
    override fun toString(): String =
        "E2eeParsedPairingLink(code=<redacted>, hasLookupId=${lookupId != null})"
}

/**
 * Strict parser for `lody://pair/...` deep links and scanned/entered 28-character Crockford pairing codes.
 */
object E2eePairingLinks {
    private const val MAX_LENGTH = 4096

    fun parseDeepLink(raw: String?): E2eeParsedPairingLink? {
        if (raw.isNullOrBlank() || raw.length > MAX_LENGTH) return null
        if (raw.any { it.code < 32 || it.code == 127 || it == '\\' || it.isWhitespace() }) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (uri.rawUserInfo != null || uri.port != -1) return null

        val isLodyPair = uri.scheme.equals("lody", ignoreCase = true) && uri.host.equals("pair", ignoreCase = true)
        val isHttpsPair = uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals("lody.ai", ignoreCase = true) &&
            (uri.rawPath?.startsWith("/pair") == true)
        if (!isLodyPair && !isHttpsPair) return null

        var codeCandidate: String? = null
        var lookupId: String? = null

        val rawPath = uri.rawPath.orEmpty().trim('/')
        val segments = if (rawPath.isEmpty()) emptyList() else rawPath.split('/')
        if (isLodyPair && segments.size == 1) {
            codeCandidate = decodeSegment(segments[0])
        } else if (isHttpsPair && segments.size == 2 && segments[0] == "pair") {
            codeCandidate = decodeSegment(segments[1])
        } else if (segments.isNotEmpty() && !(isHttpsPair && segments.size == 1 && segments[0] == "pair")) {
            return null
        }

        val queryPairs = parseParams(uri.rawQuery)
        val fragPairs = parseParams(uri.rawFragment)
        for ((k, v) in queryPairs + fragPairs) {
            when (k.lowercase()) {
                "code", "c" -> if (codeCandidate == null) codeCandidate = v
                "lookup", "lookupid" -> if (lookupId == null && isSafeId(v)) lookupId = v
            }
        }

        val candidate = codeCandidate ?: return null
        if (!CrockfordBase32.isValidPairingCode(candidate)) return null
        return E2eeParsedPairingLink(
            code = CrockfordBase32.normalize(candidate),
            lookupId = lookupId,
        )
    }

    fun parseQrOrManualInput(raw: String?): E2eeParsedPairingLink? {
        if (raw.isNullOrBlank() || raw.length > MAX_LENGTH) return null
        val trimmed = raw.trim()
        if (trimmed.startsWith("lody://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return parseDeepLink(trimmed)
        }
        if (trimmed.any { it.code < 32 || it.code == 127 }) return null
        if (!CrockfordBase32.isValidPairingCode(trimmed)) return null
        return E2eeParsedPairingLink(code = CrockfordBase32.normalize(trimmed))
    }

    fun buildPairingUri(code: String): String {
        val normalized = CrockfordBase32.normalize(code)
        return "lody://pair/$normalized"
    }

    fun redactForLog(raw: String?): String = E2eeRedaction.sanitize(raw).orEmpty()

    private fun parseParams(raw: String?): List<Pair<String, String>> {
        if (raw.isNullOrEmpty()) return emptyList()
        return raw.split('&').mapNotNull { pair ->
            val eq = pair.indexOf('=')
            if (eq <= 0) return@mapNotNull null
            val key = pair.substring(0, eq)
            val value = decodeSegment(pair.substring(eq + 1)) ?: return@mapNotNull null
            key to value
        }
    }

    private fun decodeSegment(raw: String): String? {
        if (raw.isEmpty() || '+' in raw) return null
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull() ?: return null
        if (decoded.isEmpty() || decoded == "." || decoded == "..") return null
        if (decoded.any { it.code < 32 || it.code == 127 || it == '/' || it == '\\' }) return null
        return decoded
    }

    private fun isSafeId(raw: String): Boolean =
        raw.isNotEmpty() && raw.length <= 200 &&
            raw.all { it.code < 0x80 && (it.isLetterOrDigit() || it == '_' || it == '-') }
}
