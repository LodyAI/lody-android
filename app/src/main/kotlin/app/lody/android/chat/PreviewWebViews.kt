package app.lody.android.chat

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Color
import android.net.Uri
import android.webkit.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.UUID

/** Preview links: HTTPS on a `*.trycloudflare.com` quick tunnel, no credentials or port. */
object PreviewUrls {
    private val tunnelHost = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*\\.trycloudflare\\.com$")
    fun origin(url: String?): String? {
        val uri = try { Uri.parse(url ?: return null) } catch (_: Exception) { return null }
        val host = uri.host ?: return null
        return if (uri.scheme == "https" && uri.userInfo == null && uri.port == -1 && tunnelHost.matches(host)) "https://$host" else null
    }
}

internal fun blocked() = WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(byteArrayOf()))

@SuppressLint("SetJavaScriptEnabled")
internal fun WebView.previewSettings(storage: Boolean) {
    settings.apply {
        javaScriptEnabled = true; allowFileAccess = false; allowContentAccess = false; domStorageEnabled = storage
        mediaPlaybackRequiresUserGesture = false; mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        javaScriptCanOpenWindowsAutomatically = false; setSupportMultipleWindows(false)
    }
    CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
}

@Composable
private fun <T> ParkedWebView(
    slot: WebViewSlot<T>?,
    cacheTag: T,
    matchesTag: (T?) -> Boolean,
    modifier: Modifier,
    onReuse: (WebView) -> Unit = {},
    onDestroyBeforeCreate: () -> Unit = {},
    onDestroyUnparked: () -> Unit = {},
    update: (WebView) -> Unit = {},
    create: (MutableContextWrapper) -> WebView,
) = AndroidView(
    modifier = modifier,
    factory = { context ->
        slot?.takeReusable(context, matchesTag)?.also(onReuse) ?: run {
            onDestroyBeforeCreate()
            MutableContextWrapper(context).let { wrapped -> create(wrapped).also { slot?.attach(it, wrapped, cacheTag) } }
        }
    },
    update = update,
    onRelease = { view ->
        if (slot != null) slot.parkOrDestroy(view, onDestroyUnparked)
        else { onDestroyUnparked(); view.stopLoading(); view.destroy() }
    },
)

/** Managed web preview restricted to the tunnel origin; external taps open in browser, no bridge. */
@Composable
fun BrowserPreviewWebView(
    url: String,
    modifier: Modifier = Modifier,
    cached: PreviewCache.BrowserEntry? = null,
    onUrlChanged: (String) -> Unit = {},
    onTitle: (String) -> Unit = {},
) {
    val origin = remember(url) { PreviewUrls.origin(url) } ?: return
    val latestOnUrl by rememberUpdatedState(onUrlChanged)
    val latestOnTitle by rememberUpdatedState(onTitle)
    key(origin) {
        ParkedWebView(
            slot = cached?.webViewSlot, cacheTag = url, matchesTag = { PreviewUrls.origin(it) == origin }, modifier = modifier,
            onDestroyBeforeCreate = { cached?.destroyWebView() },
            update = { view ->
                if (cached != null && cached.webViewSlot.view === view && cached.webViewSlot.tag != url) {
                    cached.webViewSlot.tag = url; cached.currentUrl = url; view.loadUrl(url)
                }
            },
            create = { wrapped ->
                val appContext = wrapped.applicationContext
                val recordUrl: (String?) -> Unit = { addr -> if (addr != null && PreviewUrls.origin(addr) == origin) { cached?.currentUrl = addr; latestOnUrl(addr) } }
                WebView(wrapped).apply {
                    previewSettings(storage = true)
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val target = request.url.toString()
                            if (PreviewUrls.origin(target) == origin) return false
                            if (request.isForMainFrame && request.hasGesture() && request.url.scheme in setOf("http", "https")) openExternal(appContext, target)
                            return true
                        }
                        override fun doUpdateVisitedHistory(view: WebView, address: String?, isReload: Boolean) = recordUrl(address)
                        override fun onPageFinished(view: WebView, address: String?) {
                            recordUrl(address)
                            view.title?.takeIf { it.isNotBlank() }?.let { cached?.title = it; latestOnTitle(it) }
                        }
                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail) = true
                    }
                    cached?.currentUrl = url; loadUrl(url)
                }
            },
        )
    }
}

internal fun openExternal(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** What the device viewer reports (`lody:ios-simulator:state`): `connecting` / `ready` / `disconnected` / `error`. */
data class ViewerState(val state: String, val width: Int = 0, val height: Int = 0)

/** Native side of one viewer host page: one control at a time, bounded at 15 s like web. */
class DeviceViewerBridge {
    internal var proxy: JavaScriptReplyProxy? = null
    internal var loaded = false
    private val pending = mutableMapOf<String, CompletableDeferred<String?>>()

    /** Null on success, else `busy` / `unavailable` / `unsupported` / `failed` / `timeout`. */
    suspend fun control(control: JSONObject): String? {
        val target = proxy?.takeIf { loaded } ?: return "unavailable"
        if (pending.isNotEmpty()) return "busy"
        val id = UUID.randomUUID().toString()
        val reply = CompletableDeferred<String?>().also { pending[id] = it }
        return try {
            target.postMessage(JSONObject().put("type", "control").put("requestId", id).put("control", control).toString())
            withTimeoutOrNull(15_000) { reply.await() } ?: if (reply.isCompleted) null else "timeout"
        } finally { pending.remove(id) }
    }

    internal fun visibility(visible: Boolean) { proxy?.postMessage(JSONObject().put("type", "visibility").put("visible", visible).toString()) }
    internal fun answered(requestId: String, error: String?) { pending[requestId]?.complete(error) }
    internal fun reset() { proxy = null; loaded = false; pending.values.forEach { it.complete("unavailable") }; pending.clear() }
}

private const val HostDomain = "appassets.androidplatform.net"
private const val HostOrigin = "https://$HostDomain"
private const val HostUrl = "$HostOrigin/lody-preview/host.html"

private const val HostPageTemplate = """<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,user-scalable=no">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; frame-src https://*.trycloudflare.com; base-uri 'none'; form-action 'none'">
<style>html,body{margin:0;height:100%;overflow:hidden;background:transparent}iframe{display:block;border:0;width:100%;height:100%}</style>
<iframe id="f" sandbox="allow-scripts allow-same-origin" referrerpolicy="no-referrer" allow="autoplay"></iframe>
<script>
const host=globalThis.LodyPreview,frame=document.getElementById('f');let config=__LODY_INIT__,loaded=false;
const send=m=>host.postMessage(JSON.stringify(m));
const toViewer=m=>frame.contentWindow&&frame.contentWindow.postMessage({...m,operationId:config.operationId},config.origin);
frame.addEventListener('load',()=>{if(!config)return;loaded=true;toViewer({type:'lody:ios-simulator:init',visible:config.visible,rotateWithDevice:true});send({type:'loaded'})});
host.onmessage=e=>{let d;try{d=JSON.parse(e.data)}catch{return}
 if(d.type==='open'){if(typeof d.url!=='string'||typeof d.origin!=='string'||typeof d.operationId!=='string')return;
  if(config&&config.url===d.url&&config.origin===d.origin&&config.operationId===d.operationId)return;
  config={url:d.url,origin:d.origin,operationId:d.operationId,visible:d.visible===true};loaded=false;frame.src=d.url;return}
 if(!config)return;
 if(d.type==='visibility'&&typeof d.visible==='boolean'){config.visible=d.visible;if(loaded)toViewer({type:'lody:ios-simulator:visibility',visible:d.visible})}
 else if(d.type==='control'&&typeof d.requestId==='string'){if(!loaded)send({type:'control-result',requestId:d.requestId,error:'unavailable'});else toViewer({type:'lody:ios-simulator:control',requestId:d.requestId,control:d.control})}
};
addEventListener('message',e=>{if(!config||e.source!==frame.contentWindow||e.origin!==config.origin)return;const d=e.data;if(!d||typeof d!=='object'||d.operationId!==config.operationId)return;
 if(d.type==='lody:ios-simulator:state'&&['connecting','ready','disconnected','error'].includes(d.state))send({type:'state',state:d.state,width:Number.isInteger(d.width)?d.width:0,height:Number.isInteger(d.height)?d.height:0});
 else if(d.type==='lody:ios-simulator:control-result'&&typeof d.requestId==='string')send({type:'control-result',requestId:d.requestId,error:d.success===true?null:(typeof d.error==='string'?d.error:'failed')});
});
if(config&&typeof config.url==='string')frame.src=config.url;
send({type:'hello'});
</script>"""

private fun hostPageHtml(viewerUrl: String, origin: String, operationId: String, visible: Boolean): ByteArray {
    val init = JSONObject().put("url", viewerUrl).put("origin", origin).put("operationId", operationId).put("visible", visible).toString()
        .replace("<", "\\u003c").replace(">", "\\u003e").replace("&", "\\u0026").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
    return HostPageTemplate.replace("__LODY_INIT__", init).toByteArray()
}

/** Device viewer WebView. Injects validated initial config into `host.html` for immediate iframe load. */
@SuppressLint("RequiresFeature")
@Composable
fun DeviceViewerWebView(
    viewerUrl: String,
    operationId: String,
    visible: Boolean,
    bridge: DeviceViewerBridge,
    modifier: Modifier = Modifier,
    cached: PreviewCache.DeviceEntry? = null,
    onState: (ViewerState) -> Unit,
) {
    val origin = remember(viewerUrl) { PreviewUrls.origin(viewerUrl) }
    if (origin == null || !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
        LaunchedEffect(viewerUrl) { onState(ViewerState("error")) }; return
    }
    val latestState by rememberUpdatedState(onState)
    val latestVisible by rememberUpdatedState(visible)
    LaunchedEffect(visible) { bridge.visibility(visible) }
    val tag = viewerUrl to operationId
    key(viewerUrl, operationId) {
        ParkedWebView(
            slot = cached?.webViewSlot, cacheTag = tag, matchesTag = { it == tag }, modifier = modifier,
            onReuse = { if (bridge.loaded) bridge.visibility(latestVisible) },
            onDestroyBeforeCreate = { cached?.destroyWebView(); bridge.reset() },
            onDestroyUnparked = { bridge.reset() },
            create = { wrapped ->
                val initialVisible = latestVisible
                val pageBytes = hostPageHtml(viewerUrl, origin, operationId, initialVisible)
                val loader = WebViewAssetLoader.Builder().setDomain(HostDomain)
                    .addPathHandler("/lody-preview/", WebViewAssetLoader.PathHandler { path ->
                        if (path == "host.html") WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(pageBytes)) else blocked()
                    }).build()
                WebView(wrapped).apply {
                    previewSettings(storage = false); setBackgroundColor(Color.TRANSPARENT)
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            val url = request.url.toString()
                            if (request.url.host == HostDomain) return if (url == HostUrl && request.method == "GET") loader.shouldInterceptRequest(request.url) ?: blocked() else blocked()
                            return if (!request.isForMainFrame && PreviewUrls.origin(url) == origin) null else blocked()
                        }
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                            if (request.isForMainFrame) request.url.toString() != HostUrl else PreviewUrls.origin(request.url.toString()) != origin
                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            cached?.destroyWebView() ?: bridge.reset(); latestState(ViewerState("error")); return true
                        }
                    }
                    WebViewCompat.addWebMessageListener(this, "LodyPreview", setOf(HostOrigin)) { _, message, sourceOrigin, isMainFrame, replyProxy ->
                        if (!isMainFrame || sourceOrigin.toString().trimEnd('/') != HostOrigin) return@addWebMessageListener
                        val data = message.data?.takeIf { it.length <= 16 * 1024 } ?: return@addWebMessageListener
                        val frame = try { JSONObject(data) } catch (_: Exception) { return@addWebMessageListener }
                        when (frame.optString("type")) {
                            "hello" -> { bridge.proxy = replyProxy; if (latestVisible != initialVisible) bridge.visibility(latestVisible) }
                            "loaded" -> bridge.loaded = true
                            "state" -> ViewerState(frame.optString("state"), frame.optInt("width"), frame.optInt("height")).let { cached?.viewerState = it; latestState(it) }
                            "control-result" -> bridge.answered(frame.optString("requestId"), if (frame.isNull("error")) null else frame.optString("error"))
                        }
                    }
                    loadUrl(HostUrl)
                }
            },
        )
    }
}
