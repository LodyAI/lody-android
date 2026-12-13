package app.lody.android.chat

import android.content.Context
import android.content.MutableContextWrapper
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.lody.android.runtime.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.net.URI

/** Background health check status for a cached managed browser preview link. */
enum class BrowserLinkStatus { IDLE, CHECKING, NEEDS_REGENERATE, REGENERATING, UNCONFIRMED }

/** The page can close and reopen while its single create request is outstanding. */
internal class BrowserPreviewPanel(
    private val tasks: CoroutineScope,
    private val cache: PreviewCache,
    private val scope: RuntimeScope,
    private val id: String,
) {
    var visible by mutableStateOf(false); private set
    var entry by mutableStateOf<PreviewCache.BrowserEntry?>(null); private set
    var failure by mutableStateOf<BrowserPreviewReply?>(null); private set
    private var request: Job? = null
    val connecting get() = request?.isActive == true

    fun open(label: String, verify: (PreviewCache.BrowserEntry) -> Unit, create: suspend () -> BrowserPreviewReply) {
        visible = true
        if (connecting) return
        failure = null
        entry = cache.browser(scope, id)?.takeIf { PreviewUrls.origin(it.url) != null }
        entry?.let { verify(it); return }
        request = tasks.launch {
            val reply = try { create() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { BrowserPreviewReply(error = "failed") }
            ensureActive()
            val url = reply.url
            if (reply.error != null || url == null || PreviewUrls.origin(url) == null) {
                failure = reply
            } else {
                entry = cache.storeBrowser(scope, id, url, PreviewCache.resolveExpiresAt(reply.expiresAt), label)
            }
        }
    }

    fun close() { visible = false }
    fun dispose() { request?.cancel(); close(); entry = null }
}

/** Owns a parked [WebView], its swappable activity context, and cache identity [tag]. */
internal class WebViewSlot<T> {
    var view: WebView? = null
    var context: MutableContextWrapper? = null
    var tag: T? = null

    fun attach(view: WebView, context: MutableContextWrapper, tag: T) {
        this.view = view; this.context = context; this.tag = tag
    }

    fun takeReusable(hostContext: Context, matches: (T?) -> Boolean): WebView? =
        view?.takeIf { matches(tag) }?.also { (it.parent as? ViewGroup)?.removeView(it); context?.baseContext = hostContext }

    fun parkOrDestroy(target: WebView, onDestroy: () -> Unit = {}) {
        if (view === target) { (target.parent as? ViewGroup)?.removeView(target); context?.baseContext = target.context.applicationContext }
        else { onDestroy(); target.stopLoading(); target.destroy() }
    }

    fun destroy() {
        val current = view; view = null; context = null; tag = null
        current?.let { (it.parent as? ViewGroup)?.removeView(it); it.stopLoading(); it.destroy() }
    }
}

private class BoundedLru<K, V>(
    private val maxSize: Int,
    private val scopeOf: (K) -> RuntimeScope,
    private val dispose: (V) -> Unit,
    private val preferEvict: (V) -> Boolean = { true },
) {
    private val map = LinkedHashMap<K, V>(maxSize + 1, 0.75f, true)
    operator fun get(key: K): V? = map[key]
    fun put(key: K, value: V) {
        map[key] = value
        while (map.size > maxSize) {
            val victim = map.entries.firstOrNull { it.key != key && preferEvict(it.value) }?.key
                ?: map.keys.firstOrNull { it != key } ?: break
            map.remove(victim)?.let(dispose)
        }
    }
    fun remove(key: K) { map.remove(key)?.let(dispose) }
    fun clearOutside(scope: RuntimeScope) = map.keys.filter { scopeOf(it) != scope }.forEach(::remove)
    fun clearAll() = map.values.toList().also { map.clear() }.forEach(dispose)
}

/** Bounded in-memory cache keeping device & browser previews alive across switches; never persisted. */
class PreviewCache(
    private val parentScope: CoroutineScope,
    private val maxDevices: Int = MAX_DEVICES,
    private val maxBrowsers: Int = MAX_BROWSERS,
) {
    data class SessionKey(val scope: RuntimeScope, val sessionId: String)
    data class DeviceKey(val scope: RuntimeScope, val sessionId: String, val platform: DevicePlatform)

    class DeviceEntry(
        val session: DevicePreviewSession,
        val bridge: DeviceViewerBridge = DeviceViewerBridge(),
        internal val entryScope: CoroutineScope,
    ) {
        var viewerState by mutableStateOf(ViewerState("connecting"))
        internal val webViewSlot = WebViewSlot<Pair<String, String>>()
        fun destroyWebView() { webViewSlot.destroy(); bridge.reset(); viewerState = ViewerState("connecting") }
        internal fun dispose() { destroyWebView(); session.close(); entryScope.cancel() }
    }

    class BrowserEntry(url: String, expiresAtMs: Long, label: String = "") {
        var url by mutableStateOf(url)
        var expiresAtMs by mutableStateOf(expiresAtMs)
        var currentUrl by mutableStateOf(url)
        var title by mutableStateOf(label)
        var linkStatus by mutableStateOf(BrowserLinkStatus.IDLE)
        internal val webViewSlot = WebViewSlot<String>()
        fun isValid(nowMs: Long = System.currentTimeMillis()) = expiresAtMs > nowMs
        fun updateLink(newUrl: String, newExpiresAtMs: Long) { url = newUrl; expiresAtMs = newExpiresAtMs }
        fun destroyWebView() = webViewSlot.destroy()
    }

    private val devices = BoundedLru<DeviceKey, DeviceEntry>(maxDevices, { it.scope }, DeviceEntry::dispose, preferEvict = { !it.session.running })
    private val browsers = BoundedLru<SessionKey, BrowserEntry>(maxBrowsers, { it.scope }, BrowserEntry::destroyWebView)

    fun device(scope: RuntimeScope, sessionId: String, platform: DevicePlatform, call: suspend (DeviceCommand) -> DeviceControlReply): DeviceEntry {
        clearOutside(scope)
        val key = DeviceKey(scope, sessionId, platform)
        devices[key]?.let { return it }
        val entryScope = CoroutineScope(SupervisorJob(parentScope.coroutineContext[Job]) + parentScope.coroutineContext.minusKey(Job))
        lateinit var entry: DeviceEntry
        val session = DevicePreviewSession(platform, call, entryScope, onStopped = { entry.destroyWebView() }, onOperationChanged = { entry.destroyWebView() })
        return DeviceEntry(session, entryScope = entryScope).also { entry = it; devices.put(key, it) }
    }

    fun cachedDevice(scope: RuntimeScope, sessionId: String, platform: DevicePlatform) = devices[DeviceKey(scope, sessionId, platform)]
    fun removeDevice(scope: RuntimeScope, sessionId: String, platform: DevicePlatform) = devices.remove(DeviceKey(scope, sessionId, platform))
    fun browser(scope: RuntimeScope, sessionId: String) = browsers[SessionKey(scope, sessionId)]

    fun storeBrowser(scope: RuntimeScope, sessionId: String, url: String, expiresAtMs: Long, label: String = ""): BrowserEntry {
        clearOutside(scope)
        val key = SessionKey(scope, sessionId)
        browsers[key]?.let { existing ->
            existing.updateLink(url, expiresAtMs)
            if (existing.title.isBlank() && label.isNotBlank()) existing.title = label
            return existing
        }
        return BrowserEntry(url, expiresAtMs, label).also { browsers.put(key, it) }
    }

    fun removeBrowser(scope: RuntimeScope, sessionId: String) = browsers.remove(SessionKey(scope, sessionId))
    fun clearOutside(scope: RuntimeScope) { devices.clearOutside(scope); browsers.clearOutside(scope) }
    fun clearAll() { devices.clearAll(); browsers.clearAll() }

    companion object {
        const val MAX_DEVICES = 4
        const val MAX_BROWSERS = 4
        const val DEFAULT_BROWSER_TTL_MS = 60L * 60_000L
        private const val TOKEN_PARAM = "__lody_preview_token"

        fun resolveExpiresAt(expiresAtMs: Long?, nowMs: Long = System.currentTimeMillis()) =
            if (expiresAtMs != null && expiresAtMs > 0L) expiresAtMs else nowMs + DEFAULT_BROWSER_TTL_MS

        /** Combines a fresh tunnel URL (new origin + token) with the browsed path, query, and fragment. */
        fun mergeRegeneratedUrl(newBaseUrl: String, previousPageUrl: String?): String {
            if (previousPageUrl.isNullOrBlank()) return newBaseUrl
            return try {
                val next = URI(newBaseUrl); val prev = URI(previousPageUrl)
                val path = prev.rawPath?.takeIf { it.startsWith("/") && !it.startsWith("//") } ?: next.rawPath ?: "/"
                val fresh = next.rawQuery.orEmpty().split("&").filter { it.startsWith("$TOKEN_PARAM=") }
                val kept = prev.rawQuery.orEmpty().split("&").filter { it.isNotEmpty() && !it.startsWith("$TOKEN_PARAM=") }
                val query = (kept + fresh).joinToString("&")
                val origin = URI(next.scheme, null, next.host, next.port, null, null, null).toASCIIString()
                val candidate = URI(buildString {
                    append(origin).append(path)
                    if (query.isNotEmpty()) append('?').append(query)
                    if (!prev.rawFragment.isNullOrEmpty()) append('#').append(prev.rawFragment)
                })
                if (candidate.scheme == next.scheme && candidate.host == next.host && candidate.port == next.port) candidate.toASCIIString() else newBaseUrl
            } catch (_: Exception) { newBaseUrl }
        }
    }
}
