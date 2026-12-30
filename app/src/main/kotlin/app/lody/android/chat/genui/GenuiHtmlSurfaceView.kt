package app.lody.android.chat.genui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.lody.android.R
import app.lody.android.chat.blocked
import app.lody.android.chat.previewSettings
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import java.io.ByteArrayInputStream
import java.util.UUID

internal fun isGenuiHtmlInteractiveKeyEvent(event: KeyEvent): Boolean {
    if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return false
    return when (event.keyCode) {
        KeyEvent.KEYCODE_BACK,
        KeyEvent.KEYCODE_HOME,
        KeyEvent.KEYCODE_APP_SWITCH,
        KeyEvent.KEYCODE_POWER,
        KeyEvent.KEYCODE_VOLUME_UP,
        KeyEvent.KEYCODE_VOLUME_DOWN,
        KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_HEADSETHOOK,
        KeyEvent.KEYCODE_CAMERA,
        KeyEvent.KEYCODE_MENU,
        -> false
        else -> true
    }
}

internal fun isGenuiHtmlInteractiveAccessibilityAction(action: Int): Boolean =
    when (action) {
        AccessibilityNodeInfo.ACTION_CLICK,
        AccessibilityNodeInfo.ACTION_LONG_CLICK,
        AccessibilityNodeInfo.ACTION_SET_TEXT,
        AccessibilityNodeInfo.ACTION_SELECT,
        AccessibilityNodeInfo.ACTION_PASTE,
        AccessibilityNodeInfo.ACTION_CUT,
        -> true
        else -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            action == android.R.id.accessibilityActionImeEnter
    }

internal class GenuiHtmlWebView @JvmOverloads constructor(
    context: Context,
    private val onUserInteraction: () -> Unit = {},
) : WebView(context) {
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                onUserInteraction()
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> onUserInteraction()
            MotionEvent.ACTION_UP -> {
                onUserInteraction()
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_OUTSIDE ->
                parent?.requestDisallowInterceptTouchEvent(false)
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isGenuiHtmlInteractiveKeyEvent(event)) {
            onUserInteraction()
        }
        return super.dispatchKeyEvent(event)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (isGenuiHtmlInteractiveAccessibilityAction(action)) {
            onUserInteraction()
        }
        return super.performAccessibilityAction(action, arguments)
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider? {
        val delegate = super.getAccessibilityNodeProvider() ?: return null
        return object : AccessibilityNodeProvider() {
            override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? =
                delegate.createAccessibilityNodeInfo(virtualViewId)

            override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
                if (isGenuiHtmlInteractiveAccessibilityAction(action)) {
                    onUserInteraction()
                }
                return delegate.performAction(virtualViewId, action, arguments)
            }

            override fun findAccessibilityNodeInfosByText(text: String?, virtualViewId: Int): List<AccessibilityNodeInfo>? =
                delegate.findAccessibilityNodeInfosByText(text, virtualViewId)

            override fun findFocus(focus: Int): AccessibilityNodeInfo? =
                delegate.findFocus(focus)

            override fun addExtraDataToAccessibilityNodeInfo(
                virtualViewId: Int,
                info: AccessibilityNodeInfo,
                extraDataKey: String,
                arguments: Bundle?,
            ) {
                delegate.addExtraDataToAccessibilityNodeInfo(virtualViewId, info, extraDataKey, arguments)
            }
        }
    }

    override fun onOverScrolled(scrollX: Int, scrollY: Int, clampedX: Boolean, clampedY: Boolean) {
        if (clampedY) parent?.requestDisallowInterceptTouchEvent(false)
        super.onOverScrolled(scrollX, scrollY, clampedX, clampedY)
    }
}

/**
 * Sandboxed inline HTML card for ` ```genui-html ` fenced blocks (desktop `GenuiHtmlSurface`).
 *
 * Waits until the fence closes, wraps the HTML in Lody's zero-network CSP and live `--lody-*`
 * theme variables, bounds simultaneously active WebViews via [registry] (default cap 3), sizes
 * strictly from content bottom (120..720/960 dp), and authenticates the narrow `window.lody.*`
 * bridge with an exact per-surface random origin + nonce.
 */
@SuppressLint("RequiresFeature")
@Composable
internal fun GenuiHtmlBlock(
    surfaceId: String,
    source: String,
    streaming: Boolean,
    modifier: Modifier = Modifier,
    registry: GenuiHtmlActiveRegistry = defaultGenuiHtmlActiveRegistry,
    fallback: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val isDark = colors.bgBase.luminance() < 0.5f
    val themeSnapshot = remember(colors, isDark) { genuiHtmlThemeSnapshot(colors, isDark) }
    val hostActions by rememberUpdatedState(LocalGenuiHostActions.current)
    val fallbackSendPrompt by rememberUpdatedState(LocalGenuiSendPrompt.current)
    val onInteraction by rememberUpdatedState(LocalGenuiInteraction.current)

    val defaultTitle = stringResource(R.string.genui_html_title)
    val title = remember(source, defaultTitle) { extractGenuiHtmlTitle(source) ?: defaultTitle }
    val lineCount = remember(source) { if (source.isEmpty()) 0 else source.count { it == '\n' } + 1 }

    var sleeping by remember(surfaceId) { mutableStateOf(false) }
    var showSource by remember(surfaceId) { mutableStateOf(false) }
    var expanded by remember(surfaceId) { mutableStateOf(false) }
    var resetCount by remember(surfaceId) { mutableIntStateOf(0) }
    var measuredHeightDp by remember(surfaceId) { mutableIntStateOf(GenuiHtmlConstants.DEFAULT_HEIGHT_DP) }
    var heightDp by remember(surfaceId) { mutableIntStateOf(GenuiHtmlConstants.DEFAULT_HEIGHT_DP) }

    val canMountFrame = !streaming && !sleeping && !showSource

    DisposableEffect(canMountFrame, surfaceId, registry) {
        if (!canMountFrame) {
            registry.deactivate(surfaceId)
            return@DisposableEffect onDispose {}
        }
        registry.activate(surfaceId) { sleeping = true }
        onDispose { registry.deactivate(surfaceId) }
    }

    val shape = RoundedCornerShape(LodyRadius.md)
    val headerBg = colors.textPrimary.copy(alpha = if (isDark) 0.04f else 0.03f)
    val animatedHeight by animateDpAsState(
        targetValue = heightDp.dp,
        animationSpec = tween(durationMillis = 120),
        label = "genuiHtmlHeight",
    )

    val resetIcon = remember { GenuiIconRegistry.resolve("rotate-ccw") ?: LodyIcons.Refresh }
    val codeIcon = remember { GenuiIconRegistry.resolve("code") ?: LodyIcons.FileCode }
    val collapseIcon = remember { GenuiIconRegistry.resolve("minimize-2") ?: LodyIcons.Maximize2 }

    DisableSelection {
        BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
            val containerWidthDp = maxWidth.value.toInt()
            val compactHeader = maxWidth < 360.dp
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(colors.bgRaised)
                    .border(1.dp, colors.borderSubtle, shape)
                    .testTag("genui-html-surface"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(headerBg)
                        .heightIn(min = 36.dp)
                        .padding(horizontal = LodySpacing.sm, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = title,
                        style = type.footnote.copy(fontWeight = FontWeight.Medium),
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).padding(end = LodySpacing.xs),
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (canMountFrame) {
                            GenuiHtmlHeaderAction(
                                icon = resetIcon,
                                label = if (compactHeader) null else stringResource(R.string.genui_html_reset),
                                contentDescription = stringResource(R.string.genui_html_reset),
                                onClick = {
                                    sleeping = false
                                    showSource = false
                                    measuredHeightDp = GenuiHtmlConstants.DEFAULT_HEIGHT_DP
                                    heightDp = GenuiHtmlConstants.DEFAULT_HEIGHT_DP
                                    resetCount += 1
                                },
                            )
                            val expandLabel = stringResource(
                                if (expanded) R.string.genui_html_collapse else R.string.genui_html_expand,
                            )
                            GenuiHtmlHeaderAction(
                                icon = if (expanded) collapseIcon else LodyIcons.Maximize2,
                                label = null,
                                contentDescription = expandLabel,
                                onClick = {
                                    val next = !expanded
                                    expanded = next
                                    heightDp = clampGenuiHtmlHeight(measuredHeightDp, next)
                                },
                            )
                        }
                        val toggleLabel = stringResource(
                            if (showSource) R.string.genui_html_preview else R.string.genui_html_source,
                        )
                        GenuiHtmlHeaderAction(
                            icon = if (showSource) LodyIcons.Eye else codeIcon,
                            label = toggleLabel,
                            contentDescription = toggleLabel,
                            onClick = { showSource = !showSource },
                        )
                    }
                }
                HorizontalDivider(thickness = 1.dp, color = colors.borderSubtle)

                when {
                    showSource -> {
                        Box(Modifier.fillMaxWidth().padding(LodySpacing.xs)) {
                            fallback()
                        }
                    }
                    streaming -> {
                        GenuiHtmlPlaceholder(
                            title = stringResource(R.string.genui_html_streaming_title),
                            hint = stringResource(R.string.genui_html_streaming_hint, lineCount),
                            actionLabel = null,
                            onAction = null,
                            tag = "genui-html-streaming",
                        )
                    }
                    sleeping -> {
                        GenuiHtmlPlaceholder(
                            title = stringResource(R.string.genui_html_paused_title),
                            hint = stringResource(R.string.genui_html_paused_hint),
                            actionLabel = stringResource(R.string.genui_html_resume),
                            onAction = {
                                sleeping = false
                                showSource = false
                            },
                            tag = "genui-html-paused",
                        )
                    }
                    else -> {
                        GenuiHtmlSandboxedWebView(
                            source = source,
                            resetCount = resetCount,
                            theme = themeSnapshot,
                            containerWidthDp = containerWidthDp,
                            onHeightMeasured = { rawHeight ->
                                measuredHeightDp = rawHeight
                                heightDp = clampGenuiHtmlHeight(rawHeight, expanded)
                            },
                            onCapability = { effect ->
                                onInteraction?.invoke()
                                dispatchGenuiHostEffects(
                                    effects = listOf(effect),
                                    host = hostActions,
                                    fallbackSendPrompt = fallbackSendPrompt,
                                    fallbackCopyText = { text -> copyTextToClipboard(context, text) },
                                )
                            },
                            onRenderProcessGone = { sleeping = true },
                            modifier = Modifier.fillMaxWidth().height(animatedHeight),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GenuiHtmlHeaderAction(
    icon: ImageVector,
    label: String?,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(LodyRadius.xs))
            .clickable(role = Role.Button, onClickLabel = contentDescription, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = if (label == null) contentDescription else null,
            tint = colors.textSecondary,
            modifier = Modifier.size(13.dp),
        )
        if (label != null) Text(label, style = type.footnote, color = colors.textSecondary, maxLines = 1)
    }
}

@Composable
private fun GenuiHtmlPlaceholder(
    title: String,
    hint: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    tag: String,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Row(
        modifier = Modifier.fillMaxWidth().padding(LodySpacing.md).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier.weight(1f).padding(end = if (actionLabel != null) LodySpacing.sm else 0.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = type.bodySmall.copy(fontWeight = FontWeight.Medium), color = colors.textPrimary)
            Text(hint, style = type.footnote, color = colors.textSecondary)
        }
        if (actionLabel != null && onAction != null) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(LodyRadius.sm))
                    .background(colors.fillSecondary)
                    .border(1.dp, colors.borderDefault, RoundedCornerShape(LodyRadius.sm))
                    .clickable(role = Role.Button, onClick = onAction)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(LodyIcons.Play, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(12.dp))
                Text(actionLabel, style = type.footnote.copy(fontWeight = FontWeight.Medium), color = colors.textPrimary)
            }
        }
    }
}

@SuppressLint("RequiresFeature")
@Composable
private fun GenuiHtmlSandboxedWebView(
    source: String,
    resetCount: Int,
    theme: GenuiHtmlThemeSnapshot,
    containerWidthDp: Int,
    onHeightMeasured: (Int) -> Unit,
    onCapability: (GenuiHostEffect) -> Unit,
    onRenderProcessGone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestHeight by rememberUpdatedState(onHeightMeasured)
    val latestCapability by rememberUpdatedState(onCapability)
    val latestCrash by rememberUpdatedState(onRenderProcessGone)
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    key(source, resetCount) {
        val nonce = remember { generateGenuiHtmlNonce() }
        val host = remember { "${UUID.randomUUID()}.lody-preview.invalid" }
        val origin = remember(host) { "https://$host" }
        val documentUrl = remember(origin) { "$origin/index.html" }
        val initialTheme = remember { theme }
        val documentBytes = remember(source, origin, nonce, initialTheme) {
            buildGenuiHtmlDocument(source, origin, nonce, initialTheme).toByteArray(Charsets.UTF_8)
        }
        val gate = remember { GenuiHtmlBridgeGate() }

        var activeView by remember { mutableStateOf<WebView?>(null) }
        var replyProxy by remember { mutableStateOf<JavaScriptReplyProxy?>(null) }

        DisposableEffect(lifecycle, activeView, gate) {
            val view = activeView ?: return@DisposableEffect onDispose {}
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> view.onResume()
                    Lifecycle.Event.ON_PAUSE -> {
                        gate.clearUserInteraction()
                        view.onPause()
                    }
                    else -> Unit
                }
            }
            lifecycle.addObserver(observer)
            onDispose {
                gate.clearUserInteraction()
                lifecycle.removeObserver(observer)
            }
        }

        // Re-measure content height when a foldable folds/unfolds or split pane resizes.
        LaunchedEffect(containerWidthDp, activeView) {
            activeView?.evaluateJavascript("window.dispatchEvent(new Event('resize'));", null)
        }

        // Sync live light/dark theme token updates without reloading the widget.
        LaunchedEffect(theme, activeView, replyProxy) {
            if (theme == initialTheme) return@LaunchedEffect
            val payload = buildGenuiHtmlThemeMessage(nonce, theme)
            val proxy = replyProxy
            if (proxy != null) {
                runCatching { proxy.postMessage(payload) }
            } else {
                activeView?.evaluateJavascript(
                    "window.postMessage($payload, '*');",
                    null,
                )
            }
        }

        AndroidView(
            modifier = modifier.fillMaxSize(),
            factory = { context ->
                GenuiHtmlWebView(context, onUserInteraction = gate::recordUserInteraction).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    previewSettings(storage = false)
                    settings.mediaPlaybackRequiresUserGesture = true
                    setBackgroundColor(AndroidColor.TRANSPARENT)

                    if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                        WebViewCompat.addWebMessageListener(
                            this,
                            GenuiHtmlConstants.BRIDGE_OBJECT,
                            setOf(origin),
                        ) { _, message, sourceOrigin, isMainFrame, proxy ->
                            if (!isMainFrame || sourceOrigin.toString().trimEnd('/') != origin) {
                                return@addWebMessageListener
                            }
                            replyProxy = proxy
                            val raw = message.data ?: return@addWebMessageListener
                            when (val parsed = parseGenuiHtmlBridgeMessage(raw, nonce)) {
                                is GenuiHtmlBridgeEvent.Resize -> latestHeight(parsed.heightDp)
                                is GenuiHtmlBridgeEvent.Capability -> {
                                    gate.accept(parsed)?.let { effect -> latestCapability(effect) }
                                }
                                null -> Unit
                            }
                        }
                    }

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val url = request.url
                            val sameDocAnchor = request.isForMainFrame &&
                                request.method == "GET" &&
                                url.fragment != null &&
                                url.host == host &&
                                url.path == "/index.html"
                            return !sameDocAnchor
                        }

                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest,
                        ): WebResourceResponse {
                            val url = request.url
                            if (request.method == "GET" && url.host == host && url.path == "/index.html") {
                                return WebResourceResponse(
                                    "text/html",
                                    "UTF-8",
                                    200,
                                    "OK",
                                    mapOf("Cache-Control" to "no-store"),
                                    ByteArrayInputStream(documentBytes),
                                )
                            }
                            // Strictly zero-network sandbox: every external or subresource fetch is blocked.
                            return blocked()
                        }

                        override fun onRenderProcessGone(
                            view: WebView,
                            detail: RenderProcessGoneDetail,
                        ): Boolean {
                            latestCrash()
                            return true
                        }
                    }

                    activeView = this
                    loadUrl(documentUrl)
                }
            },
            onRelease = { view ->
                gate.clearUserInteraction()
                replyProxy = null
                activeView = null
                view.stopLoading()
                view.destroy()
            },
        )
    }
}
