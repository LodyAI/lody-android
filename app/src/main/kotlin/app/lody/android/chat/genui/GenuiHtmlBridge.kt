package app.lody.android.chat.genui

import kotlin.math.ceil
import kotlin.math.min
import org.json.JSONObject

internal sealed interface GenuiHtmlBridgeEvent {
    data class Resize(val heightDp: Int) : GenuiHtmlBridgeEvent
    data class Capability(
        val action: String,
        val args: List<String>,
        val userActivated: Boolean,
    ) : GenuiHtmlBridgeEvent
}

/** Parses and authenticates one JSON bridge frame from a sandboxed `genui-html` WebView. */
internal fun parseGenuiHtmlBridgeMessage(rawJson: String, expectedNonce: String): GenuiHtmlBridgeEvent? {
    if (rawJson.length > GenuiHtmlConstants.MAX_BRIDGE_MESSAGE_CHARS) return null
    val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
    if (obj.optString("channel") != GenuiHtmlConstants.CHANNEL) return null
    if (obj.optString("nonce") != expectedNonce) return null
    return when (obj.optString("type")) {
        "resize" -> {
            val h = obj.optDouble("height", Double.NaN)
            if (h.isFinite() && h > 0.0) GenuiHtmlBridgeEvent.Resize(ceil(h).toInt()) else null
        }
        "capability" -> {
            val action = obj.optString("action")
            if (action !in GenuiHtmlConstants.ALLOWED_BRIDGE_ACTIONS) return null
            val rawArgs = obj.optJSONArray("args")
            val args = ArrayList<String>(rawArgs?.length() ?: 0)
            if (rawArgs != null) {
                for (i in 0 until min(rawArgs.length(), 4)) {
                    val v = rawArgs.opt(i)
                    args.add(if (v == null || v === JSONObject.NULL) "" else v.toString())
                }
            }
            GenuiHtmlBridgeEvent.Capability(
                action = action,
                args = args,
                userActivated = obj.opt("userActivated") as? Boolean ?: false,
            )
        }
        else -> null
    }
}

/** Rate-limits and validates `window.lody.*` capability calls arriving from a `genui-html` sandbox. */
internal class GenuiHtmlBridgeGate(
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val activationWindowMs: Long = GenuiHtmlConstants.USER_ACTIVATION_WINDOW_MS,
) {
    private var lastActionAt = Long.MIN_VALUE / 2
    private var lastPromptAt = Long.MIN_VALUE / 2
    @Volatile private var lastUserInteractionAt = Long.MIN_VALUE / 2
    @Volatile private var hasUserInteraction = false

    /** Records a genuine native user interaction (touch, key, or accessibility click) on this card's WebView. */
    fun recordUserInteraction() {
        lastUserInteractionAt = nowMs()
        hasUserInteraction = true
    }

    /** Clears transient user activation on lifecycle pause, card release, or consumed prompt actions. */
    fun clearUserInteraction() {
        hasUserInteraction = false
        lastUserInteractionAt = Long.MIN_VALUE / 2
    }

    fun isUserActivationFresh(now: Long = nowMs()): Boolean {
        if (!hasUserInteraction) return false
        val elapsed = now - lastUserInteractionAt
        return elapsed in 0L..activationWindowMs
    }

    fun accept(event: GenuiHtmlBridgeEvent.Capability): GenuiHostEffect? {
        if (!event.userActivated) return null
        val now = nowMs()
        if (!isUserActivationFresh(now)) return null
        if (event.action !in GenuiHtmlConstants.ALLOWED_BRIDGE_ACTIONS) return null
        val first = event.args.firstOrNull()?.trim().orEmpty()
        if (first.isEmpty()) return null
        val isPrompt = event.action == "sendPrompt" || event.action == "fillPrompt"
        if (now - lastActionAt < GenuiHtmlConstants.BRIDGE_COOLDOWN_MS) return null
        if (isPrompt && now - lastPromptAt < GenuiHtmlConstants.PROMPT_BRIDGE_COOLDOWN_MS) return null
        val cap = if (isPrompt) GenuiHtmlConstants.MAX_PROMPT_ARG_CHARS else GenuiHtmlConstants.MAX_OTHER_ARG_CHARS
        val capped = first.take(cap)
        lastActionAt = now
        if (isPrompt) {
            lastPromptAt = now
            clearUserInteraction()
        }
        return when (event.action) {
            "copy" -> GenuiHostEffect.Copy(capped)
            "sendPrompt" -> GenuiHostEffect.SendPrompt(capped)
            "fillPrompt" -> GenuiHostEffect.FillPrompt(capped)
            "toast" -> GenuiHostEffect.Toast(
                message = capped,
                tone = GenuiToastTone.parse(event.args.getOrNull(1)),
            )
            else -> null
        }
    }
}

/**
 * Bounded LRU registry of simultaneously live `genui-html` WebViews so long conversations with
 * multiple Canvas/WebGL cards never exhaust memory; older surfaces sleep and can be resumed on tap.
 */
internal class GenuiHtmlActiveRegistry(
    private val maxActive: Int = GenuiHtmlConstants.DEFAULT_MAX_ACTIVE_SURFACES,
) {
    private val lock = Any()
    private val active = LinkedHashMap<String, () -> Unit>(maxActive + 1, 0.75f, false)

    val size: Int
        get() = synchronized(lock) { active.size }

    fun activate(id: String, sleep: () -> Unit) {
        val evicted = ArrayList<() -> Unit>()
        synchronized(lock) {
            active.remove(id)
            active[id] = sleep
            while (active.size > maxActive) {
                val eldest = active.entries.iterator().next()
                active.remove(eldest.key)
                evicted.add(eldest.value)
            }
        }
        for (callback in evicted) callback()
    }

    fun deactivate(id: String) {
        synchronized(lock) { active.remove(id) }
    }

    fun clear() {
        synchronized(lock) { active.clear() }
    }
}

internal val defaultGenuiHtmlActiveRegistry = GenuiHtmlActiveRegistry()
