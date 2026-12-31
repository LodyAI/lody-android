package app.lody.android.chat.genui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import app.lody.android.designsystem.LodyColors
import java.security.SecureRandom
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import org.json.JSONObject

@Immutable
internal data class GenuiHtmlFence(
    val source: String,
    val closed: Boolean,
)

@Immutable
internal data class GenuiHtmlThemeSnapshot(
    val colorScheme: String,
    val vars: Map<String, String>,
)

/**
 * Zero-network sandboxed HTML escape-hatch policy and document builder (` ```genui-html `),
 * mirroring desktop `genui-html-document.ts` (PR #5002, #5491, #5494).
 */
internal object GenuiHtmlConstants {
    const val CHANNEL = "lody-genui-html"
    const val BRIDGE_OBJECT = "LodyGenuiHtml"
    const val MIN_HEIGHT_DP = 64
    const val DEFAULT_HEIGHT_DP = 280
    const val MAX_HEIGHT_DP = 720
    const val EXPANDED_MAX_HEIGHT_DP = 960
    const val NOMINAL_VIEWPORT_HEIGHT = DEFAULT_HEIGHT_DP
    const val MAX_SOURCE_BYTES = 128 * 1024
    const val MAX_BRIDGE_MESSAGE_CHARS = 16 * 1024
    const val BRIDGE_COOLDOWN_MS = 400L
    const val PROMPT_BRIDGE_COOLDOWN_MS = 1_000L
    const val USER_ACTIVATION_WINDOW_MS = 5_000L
    const val MAX_PROMPT_ARG_CHARS = 2_000
    const val MAX_OTHER_ARG_CHARS = 4_000
    const val DEFAULT_MAX_ACTIVE_SURFACES = 3

    /** Exact zero-network CSP matching desktop `STATIC_HTML_PREVIEW_CONTENT_SECURITY_POLICY`. */
    const val CONTENT_SECURITY_POLICY =
        "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; " +
            "img-src data: blob:; font-src data:; media-src data: blob:; " +
            "connect-src 'none'; worker-src 'none'; form-action 'none'; " +
            "frame-src 'none'; object-src 'none'; base-uri 'none'"

    val ALLOWED_BRIDGE_ACTIONS: Set<String> = setOf("copy", "sendPrompt", "fillPrompt", "toast")
}

private val ClosedGenuiHtmlFence = Regex(
    "^(`{3,}|~{3,})[ \\t]*genui-html[ \\t]*\\r?\\n([\\s\\S]*?)\\r?\\n?\\1[`~]*[ \\t]*$",
    RegexOption.IGNORE_CASE,
)

private val OpenGenuiHtmlFence = Regex(
    "^(`{3,}|~{3,})[ \\t]*genui-html[ \\t]*\\r?\\n([\\s\\S]*)$",
    RegexOption.IGNORE_CASE,
)

private val HtmlTitlePattern = Regex("<title[^>]*>([^<]{1,80})</title>", RegexOption.IGNORE_CASE)
private val ViewportHeightUnitPattern = Regex(
    "(-?(?:\\d+\\.?\\d*|\\.\\d+))[sld]?v(h|b|min|max)\\b",
    RegexOption.IGNORE_CASE,
)
private val StyleBlockPattern = Regex("(<style\\b[^>]*>)([\\s\\S]*?)(</style>)", RegexOption.IGNORE_CASE)
private val InlineStyleDoublePattern = Regex("(\\bstyle\\s*=\\s*\")([^\"]*)(\")", RegexOption.IGNORE_CASE)
private val InlineStyleSinglePattern = Regex("(\\bstyle\\s*=\\s*')([^']*)(')", RegexOption.IGNORE_CASE)
private val DoctypePattern = Regex("^\\s*<!doctype\\b[^>]*>", RegexOption.IGNORE_CASE)
private val BaseTagPattern = Regex("<base\\b[^>]*>", RegexOption.IGNORE_CASE)
private val SecurityMetaPattern = Regex(
    "<meta\\b[^>]*(?:http-equiv\\s*=\\s*(?:\"\\s*(?:content-security-policy|refresh)\\s*\"|'\\s*(?:content-security-policy|refresh)\\s*'|(?:content-security-policy|refresh)\\b)|name\\s*=\\s*(?:\"\\s*referrer\\s*\"|'\\s*referrer\\s*'|referrer\\b))[^>]*>",
    RegexOption.IGNORE_CASE,
)
private val HeadOpenPattern = Regex("<head\\b[^>]*>", RegexOption.IGNORE_CASE)
private val HtmlOpenPattern = Regex("<html\\b[^>]*>", RegexOption.IGNORE_CASE)
private val ScriptClosePattern = Regex("</script", RegexOption.IGNORE_CASE)
private val SecureRng = SecureRandom()

/** Extracts a ` ```genui-html ` (or `~~~genui-html`) fence source bounded by [GenuiHtmlConstants.MAX_SOURCE_BYTES]. */
internal fun genuiHtmlFenceSource(block: String, allowUnclosed: Boolean = false): GenuiHtmlFence? {
    val trimmed = block.trim()
    ClosedGenuiHtmlFence.matchEntire(trimmed)?.let { match ->
        val body = match.groupValues[2]
        if (body.isBlank() || body.toByteArray(Charsets.UTF_8).size > GenuiHtmlConstants.MAX_SOURCE_BYTES) return null
        return GenuiHtmlFence(source = body, closed = true)
    }
    if (!allowUnclosed) return null
    OpenGenuiHtmlFence.matchEntire(trimmed)?.let { match ->
        val body = match.groupValues[2]
        if (body.isBlank() || body.toByteArray(Charsets.UTF_8).size > GenuiHtmlConstants.MAX_SOURCE_BYTES) return null
        return GenuiHtmlFence(source = body, closed = false)
    }
    return null
}

internal fun extractGenuiHtmlTitle(sourceHtml: String): String? {
    val raw = HtmlTitlePattern.find(sourceHtml)?.groupValues?.getOrNull(1)?.trim() ?: return null
    if (raw.isEmpty()) return null
    return raw
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .trim()
        .takeIf { it.isNotEmpty() }
}

internal fun generateGenuiHtmlNonce(): String {
    val bytes = ByteArray(16)
    SecureRng.nextBytes(bytes)
    val hex = CharArray(32)
    val digits = "0123456789abcdef"
    for (i in bytes.indices) {
        val v = bytes[i].toInt() and 0xFF
        hex[i * 2] = digits[v ushr 4]
        hex[i * 2 + 1] = digits[v and 0x0F]
    }
    return String(hex)
}

internal fun clampGenuiHtmlHeight(heightDp: Double, expanded: Boolean): Int {
    val maxHeight = if (expanded) GenuiHtmlConstants.EXPANDED_MAX_HEIGHT_DP else GenuiHtmlConstants.MAX_HEIGHT_DP
    if (!heightDp.isFinite()) return GenuiHtmlConstants.DEFAULT_HEIGHT_DP
    return max(GenuiHtmlConstants.MIN_HEIGHT_DP, min(maxHeight, ceil(heightDp).toInt()))
}

internal fun clampGenuiHtmlHeight(heightDp: Int, expanded: Boolean): Int =
    clampGenuiHtmlHeight(heightDp.toDouble(), expanded)

/**
 * Resolves viewport-height CSS units (`vh`, `svh`, `lvh`, `dvh`, `vb`, `vmin`, `vmax`) against
 * the fixed 280px nominal viewport so content never chases frame height into an infinite resize loop.
 * Mirrors desktop PR #5491 / #5494 without lookbehind regexes.
 */
internal fun pinViewportHeightUnits(css: String): String {
    if (!css.contains('v', ignoreCase = true)) return css
    return ViewportHeightUnitPattern.replace(css) { match ->
        val start = match.range.first
        if (start > 0) {
            val prev = css[start - 1]
            if (prev.isLetterOrDigit() || prev == '_' || prev == '.' || prev == '-') {
                return@replace match.value
            }
        }
        val amountStr = match.groupValues[1]
        val amount = amountStr.toDoubleOrNull() ?: return@replace match.value
        val pxValue = (amount * GenuiHtmlConstants.NOMINAL_VIEWPORT_HEIGHT) / 100.0
        val pxText = if (floor(pxValue) == pxValue) pxValue.toLong().toString() else pxValue.toString()
        val pinned = "${pxText}px"
        when (val kind = match.groupValues[2].lowercase()) {
            "h", "b" -> pinned
            else -> {
                val pick = if ((kind == "min") == (amount >= 0.0)) "min" else "max"
                "$pick(${amountStr}vw, $pinned)"
            }
        }
    }
}

internal fun genuiHtmlThemeSnapshot(colors: LodyColors, isDark: Boolean): GenuiHtmlThemeSnapshot =
    GenuiHtmlThemeSnapshot(
        colorScheme = if (isDark) "dark" else "light",
        vars = linkedMapOf(
            "--lody-bg" to colorToCss(colors.bgBase),
            "--lody-surface" to colorToCss(colors.bgRaised),
            "--lody-surface-secondary" to colorToCss(colors.bgSunken),
            "--lody-text" to colorToCss(colors.textPrimary),
            "--lody-text-muted" to colorToCss(colors.textSecondary),
            "--lody-border" to colorToCss(colors.borderSubtle),
            "--lody-accent" to colorToCss(colors.accentDefault),
            "--lody-on-accent" to colorToCss(colors.textOnAccentDefault),
            "--lody-success" to colorToCss(colors.successDefault),
            "--lody-warning" to colorToCss(colors.warningDefault),
            "--lody-danger" to colorToCss(colors.dangerDefault),
            "--lody-radius" to "10px",
            "--lody-font-sans" to "Inter, Roboto, system-ui, -apple-system, sans-serif",
            "--lody-font-mono" to "ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace",
        ),
    )

private fun colorToCss(color: Color): String {
    val argb = color.toArgb()
    val a = (argb ushr 24) and 0xFF
    val r = (argb ushr 16) and 0xFF
    val g = (argb ushr 8) and 0xFF
    val b = argb and 0xFF
    return if (a == 0xFF) {
        String.format("#%02x%02x%02x", r, g, b)
    } else {
        val alpha = ((a / 255.0) * 1000.0).toInt() / 1000.0
        "rgba($r, $g, $b, $alpha)"
    }
}

internal fun formatGenuiHtmlThemeCss(theme: GenuiHtmlThemeSnapshot): String {
    val decls = theme.vars.entries.joinToString("\n") { (k, v) -> "  $k: $v;" }
    return buildString {
        append(":root {\n")
        append("  color-scheme: ").append(theme.colorScheme).append(";\n")
        append(decls).append("\n")
        append("}\n")
        append("*, *::before, *::after { box-sizing: border-box; }\n")
        append("html, body {\n")
        append("  margin: 0;\n")
        append("  padding: 0;\n")
        append("  background: transparent;\n")
        append("  color: var(--lody-text);\n")
        append("  font-family: var(--lody-font-sans);\n")
        append("  font-size: 13px;\n")
        append("  line-height: 1.5;\n")
        append("  -webkit-font-smoothing: antialiased;\n")
        append("}\n")
        append("html {\n")
        append("  height: ").append(GenuiHtmlConstants.NOMINAL_VIEWPORT_HEIGHT).append("px !important;\n")
        append("  min-height: 0 !important;\n")
        append("}\n")
        append("body { display: flow-root; }")
    }
}

private fun escapeInlineScript(script: String): String =
    ScriptClosePattern.replace(script, "<\\\\/script")

private fun buildGenuiHtmlBridgeScript(nonce: String): String {
    val channel = JSONObject.quote(GenuiHtmlConstants.CHANNEL)
    val token = JSONObject.quote(nonce)
    val bridgeObj = GenuiHtmlConstants.BRIDGE_OBJECT
    val nominalHeight = GenuiHtmlConstants.NOMINAL_VIEWPORT_HEIGHT
    return """
(function(){
  var CHANNEL = $channel;
  var NONCE = $token;
  var host = globalThis.$bridgeObj;
  function send(payload) {
    try {
      if (host && typeof host.postMessage === 'function') {
        host.postMessage(JSON.stringify(Object.assign({ channel: CHANNEL, nonce: NONCE }, payload)));
      }
    } catch (_) {}
  }
  function callCapability(action, args) {
    var active = navigator.userActivation ? Boolean(navigator.userActivation.isActive) : true;
    send({ type: 'capability', action: action, args: args, userActivated: active });
  }
  try {
    Object.defineProperty(window, 'lody', {
      value: Object.freeze({
        copy: function(text) { callCapability('copy', [String(text == null ? '' : text)]); },
        sendPrompt: function(text) { callCapability('sendPrompt', [String(text == null ? '' : text)]); },
        fillPrompt: function(text) { callCapability('fillPrompt', [String(text == null ? '' : text)]); },
        toast: function(message, tone) { callCapability('toast', [String(message == null ? '' : message), tone == null ? '' : String(tone)]); }
      }),
      configurable: false,
      writable: false
    });
  } catch (_) {}

  function applyTheme(d) {
    if (!d || d.channel !== CHANNEL || d.nonce !== NONCE || d.type !== 'theme') return;
    if (!d.vars || typeof d.vars !== 'object') return;
    var root = document.documentElement;
    if (d.colorScheme === 'light' || d.colorScheme === 'dark') {
      root.style.colorScheme = d.colorScheme;
    }
    var keys = Object.keys(d.vars);
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      if (k.indexOf('--lody-') === 0 && typeof d.vars[k] === 'string') {
        root.style.setProperty(k, d.vars[k]);
      }
    }
  }
  if (host) {
    host.onmessage = function(ev) {
      try { applyTheme(JSON.parse(ev.data)); } catch (_) {}
    };
  }
  window.addEventListener('message', function(ev) {
    if (ev && ev.data && typeof ev.data === 'object') applyTheme(ev.data);
  });

  try {
    Object.defineProperty(window, 'innerHeight', { get: function() { return $nominalHeight; } });
  } catch (_) {}

  function contentBottom(element) {
    var rect = element.getBoundingClientRect();
    var style = getComputedStyle(element);
    if (style.display === 'none' || style.position === 'fixed') return 0;
    var bottom = rect.height > 0 ? rect.bottom : 0;
    if (style.overflowY !== 'visible' && element !== document.body) return bottom;
    if (element instanceof SVGElement) return bottom;
    for (var i = 0; i < element.children.length; i++) {
      bottom = Math.max(bottom, contentBottom(element.children[i]));
    }
    return bottom;
  }

  var lastHeight = 0;
  var scheduled = false;
  function measureHeight() {
    scheduled = false;
    var body = document.body;
    if (!body) return;
    var margin = parseFloat(getComputedStyle(body).marginBottom) || 0;
    var h = Math.ceil(contentBottom(body) + window.scrollY + margin);
    if (h > 0 && Math.abs(h - lastHeight) >= 2) {
      lastHeight = h;
      send({ type: 'resize', height: h });
    }
  }
  function scheduleMeasure() {
    if (scheduled) return;
    scheduled = true;
    if (typeof requestAnimationFrame === 'function') requestAnimationFrame(measureHeight);
    else setTimeout(measureHeight, 16);
  }
  window.addEventListener('load', scheduleMeasure);
  window.addEventListener('resize', scheduleMeasure);
  document.addEventListener('DOMContentLoaded', function() {
    scheduleMeasure();
    if (typeof ResizeObserver === 'function') {
      try {
        var ro = new ResizeObserver(scheduleMeasure);
        if (document.body) ro.observe(document.body);
        if (document.documentElement) ro.observe(document.documentElement);
      } catch (_) {}
    }
  });
})();
""".trimIndent()
}

internal fun buildGenuiHtmlThemeMessage(nonce: String, theme: GenuiHtmlThemeSnapshot): String {
    val varsObj = JSONObject()
    for ((k, v) in theme.vars) varsObj.put(k, v)
    return JSONObject()
        .put("channel", GenuiHtmlConstants.CHANNEL)
        .put("nonce", nonce)
        .put("type", "theme")
        .put("colorScheme", theme.colorScheme)
        .put("vars", varsObj)
        .toString()
}

/**
 * Wraps self-contained model HTML in Lody's zero-network CSP, `--lody-*` theme tokens, pinned
 * 280px viewport height units, ResizeObserver height reporting, and nonce-authenticated `window.lody`.
 */
internal fun buildGenuiHtmlDocument(
    sourceHtml: String,
    origin: String,
    nonce: String,
    theme: GenuiHtmlThemeSnapshot,
): String {
    var body = DoctypePattern.replaceFirst(sourceHtml, "")
    body = BaseTagPattern.replace(body, "")
    body = SecurityMetaPattern.replace(body, "")
    body = StyleBlockPattern.replace(body) { match ->
        match.groupValues[1] + pinViewportHeightUnits(match.groupValues[2]) + match.groupValues[3]
    }
    body = InlineStyleDoublePattern.replace(body) { match ->
        match.groupValues[1] + pinViewportHeightUnits(match.groupValues[2]) + match.groupValues[3]
    }
    body = InlineStyleSinglePattern.replace(body) { match ->
        match.groupValues[1] + pinViewportHeightUnits(match.groupValues[2]) + match.groupValues[3]
    }

    val safeOrigin = origin.trimEnd('/') + "/"
    val preamble = buildString {
        append("<meta charset=\"utf-8\">")
        append("<meta http-equiv=\"Content-Security-Policy\" content=\"")
        append(GenuiHtmlConstants.CONTENT_SECURITY_POLICY)
        append("\">")
        append("<meta name=\"referrer\" content=\"no-referrer\">")
        append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
        append("<base href=\"").append(safeOrigin).append("\">")
        append("<style data-lody-genui-theme=\"true\">")
        append(formatGenuiHtmlThemeCss(theme))
        append("</style>")
        append("<script data-lody-genui-bridge=\"true\">")
        append(escapeInlineScript(buildGenuiHtmlBridgeScript(nonce)))
        append("</script>")
    }

    val headMatch = HeadOpenPattern.find(body)
    if (headMatch != null) {
        val inserted = body.substring(0, headMatch.range.last + 1) + preamble + body.substring(headMatch.range.last + 1)
        return "<!doctype html>\n$inserted"
    }
    val htmlMatch = HtmlOpenPattern.find(body)
    if (htmlMatch != null) {
        val inserted = body.substring(0, htmlMatch.range.last + 1) + "<head>$preamble</head>" + body.substring(htmlMatch.range.last + 1)
        return "<!doctype html>\n$inserted"
    }
    return "<!doctype html>\n<html data-lody-genui-html=\"true\"><head>$preamble</head><body>$body</body></html>"
}
