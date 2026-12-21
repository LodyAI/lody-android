package app.lody.android.notifications

import java.util.Base64

/** What to display for one sealed push; `decrypted` false means the generic fallback. */
internal data class SealedDisplay(
    val title: String,
    val body: String,
    val route: String?,
    val decrypted: Boolean,
    /** Generic text for secure lock screens that hide sensitive content (Android system setting). */
    val publicTitle: String,
    val publicBody: String,
)

/**
 * Resolve a direct-FCM data message of `type=sealed`. Returns null only when the message is not
 * addressed to the verified account (never display it). Any decryption problem yields the
 * fallback text the relay supplied, never nothing and never partial plaintext.
 */
internal fun resolveSealedPush(
    data: Map<String, String>,
    accountId: String?,
    keys: SealedNotificationKeys,
    /** Localized body used only when the relay sent no `fallbackBody`. */
    defaultBody: String,
): SealedDisplay? {
    val recipient = data["recipientUserId"]
    if (recipient.isNullOrBlank() || recipient != accountId) return null
    val fallbackTitle = data["fallbackTitle"] ?: "Lody"
    val fallbackBody = data["fallbackBody"] ?: defaultBody
    val route = data["route"]?.takeIf { PushRoute.fromPath(it) != null }
    fun fallback() = SealedDisplay(fallbackTitle, fallbackBody, route, false, fallbackTitle, fallbackBody)
    val eventId = data["eventId"] ?: return fallback()
    val frame = try { Base64.getUrlDecoder().decode(data["lodySealed"] ?: return fallback()) } catch (_: Exception) { return fallback() }
    val epoch = SealedNotification.epochOf(frame) ?: return fallback()
    for ((genesis, key) in keys.candidates(epoch)) {
        val content = SealedNotification.open(key, genesis, frame, recipient, eventId) ?: continue
        return SealedDisplay(content.title, content.body, route, true, fallbackTitle, fallbackBody)
    }
    return fallback()
}

/**
 * The public (lock-screen) version for a sealed notification: decrypted text is always posted
 * `VISIBILITY_PRIVATE` with the relay's generic text, so Android's own lock-screen privacy setting
 * decides whether it appears. The generic fallback is already public, so it needs none.
 */
internal fun SealedDisplay.lockScreenPublicVersion(): Pair<String, String>? =
    if (decrypted) publicTitle to publicBody else null
