package app.lody.android.chat

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lody.android.designsystem.LodyTheme
import app.lody.android.diagnostics.CreateSessionProbeActivity
import app.lody.android.runtime.DirectoryListing
import app.lody.android.runtime.FileContent
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.TurnItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class HtmlFilePreviewScrollTest {
    private data class WebViewBounds(val left: Int, val top: Int, val width: Int, val height: Int) {
        val centerX: Int get() = left + width / 2
        val upperY: Int get() = top + (height * 0.25f).toInt()
        val lowerY: Int get() = top + (height * 0.78f).toInt()
    }

    private val longHtml = buildString {
        append(
            """
            <html>
            <head>
              <meta name="viewport" content="width=device-width, initial-scale=1.0">
              <style>
                body { font-family: sans-serif; margin: 0; padding: 16px; }
                .controls { position: sticky; top: 0; background: #fff; padding: 8px 0; border-bottom: 1px solid #ccc; display: flex; gap: 12px; align-items: center; }
                .section { height: 140px; border-bottom: 1px solid #eee; display: flex; align-items: center; }
              </style>
            </head>
            <body>
              <div class="controls">
                <button id="tap-btn" style="padding:10px 14px;font-size:16px;" onclick="window.__taps = (window.__taps || 0) + 1; this.textContent = 'Tapped ' + window.__taps;">Tap</button>
                <a id="jump-link" href="#section-35" style="padding:10px 8px;font-size:16px;">Jump35</a>
                <a id="ext-link" href="https://example.com/" style="padding:10px 8px;font-size:16px;">External</a>
              </div>
              <img id="blocked-subresource" src="./secret.png" onerror="window.__subresourceBlocked = true" onload="window.__subresourceLoaded = true" />
            """.trimIndent(),
        )
        for (i in 1..40) {
            append("""<div id="section-$i" class="section">Section $i — long HTML preview content</div>""")
        }
        append("</body></html>")
    }

    private val innerScrollerHtml = buildString {
        append(
            """
            <html>
            <head>
              <meta name="viewport" content="width=device-width, initial-scale=1.0">
              <style>
                html, body { height: 100%; margin: 0; overflow: hidden; font-family: sans-serif; }
                #scroller { height: 100%; overflow-y: auto; -webkit-overflow-scrolling: touch; padding: 16px; box-sizing: border-box; }
                .row { height: 140px; border-bottom: 1px solid #ddd; display: flex; align-items: center; }
              </style>
            </head>
            <body>
              <div id="scroller">
            """.trimIndent(),
        )
        for (i in 1..30) {
            append("""<div class="row">Inner scroll row $i</div>""")
        }
        append("</div></body></html>")
    }

    private fun shell(command: String): String {
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun findWebViewInWindows(): WebView? {
        fun walk(view: View): WebView? {
            if (view is WebView && view.isShown) return view
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    walk(view.getChildAt(i))?.let { return it }
                }
            }
            return null
        }
        return WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull { walk(it) }
    }

    private fun waitForWebView(scenario: ActivityScenario<CreateSessionProbeActivity>): WebView {
        val deadline = SystemClock.uptimeMillis() + 10_000
        var found: WebView? = null
        while (SystemClock.uptimeMillis() < deadline) {
            scenario.onActivity { found = findWebViewInWindows() }
            if (found != null) break
            SystemClock.sleep(100)
        }
        return checkNotNull(found) { "Expected HtmlFilePreview WebView inside sheet" }
    }

    private fun evalJs(scenario: ActivityScenario<CreateSessionProbeActivity>, webView: WebView, script: String): String? {
        val result = AtomicReference<String?>(null)
        val latch = CountDownLatch(1)
        scenario.onActivity {
            webView.evaluateJavascript(script) { value ->
                result.set(value)
                latch.countDown()
            }
        }
        assertTrue("JS evaluation timed out for: $script", latch.await(5, TimeUnit.SECONDS))
        return result.get()
    }

    private fun readNumber(scenario: ActivityScenario<CreateSessionProbeActivity>, webView: WebView, expr: String): Double =
        evalJs(scenario, webView, "Math.round($expr)")?.trim('"')?.toDoubleOrNull() ?: 0.0

    private fun waitForJsTrue(scenario: ActivityScenario<CreateSessionProbeActivity>, webView: WebView, expr: String, label: String) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (evalJs(scenario, webView, expr) == "true") return
            SystemClock.sleep(100)
        }
        assertTrue(label, false)
    }

    private fun measureWebView(scenario: ActivityScenario<CreateSessionProbeActivity>, webView: WebView): WebViewBounds {
        lateinit var bounds: WebViewBounds
        scenario.onActivity {
            val loc = IntArray(2)
            webView.getLocationOnScreen(loc)
            bounds = WebViewBounds(loc[0], loc[1], webView.width, webView.height)
        }
        assertTrue("WebView must have non-zero size, got ${bounds.width}x${bounds.height}", bounds.width > 200 && bounds.height > 400)
        return bounds
    }

    private fun assertSandboxedWebView(scenario: ActivityScenario<CreateSessionProbeActivity>, webView: WebView) {
        var url = ""
        scenario.onActivity {
            assertFalse("allowFileAccess must stay false", webView.settings.allowFileAccess)
            assertFalse("allowContentAccess must stay false", webView.settings.allowContentAccess)
            assertFalse("domStorageEnabled must stay false", webView.settings.domStorageEnabled)
            assertFalse("javaScriptCanOpenWindowsAutomatically must stay false", webView.settings.javaScriptCanOpenWindowsAutomatically)
            assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, webView.settings.mixedContentMode)
            url = webView.url ?: ""
        }
        assertTrue("Document must load from private *.lody-preview.invalid origin, got $url", ".lody-preview.invalid/" in url)
    }

    private fun swipeVertical(x: Int, fromY: Int, toY: Int, durationMs: Int) {
        shell("input swipe $x $fromY $x $toY $durationMs")
        SystemClock.sleep(450)
    }

    private fun tapElementById(
        scenario: ActivityScenario<CreateSessionProbeActivity>,
        webView: WebView,
        bounds: WebViewBounds,
        elementId: String,
    ) {
        val raw = evalJs(
            scenario,
            webView,
            "(() => { const r = document.getElementById('$elementId').getBoundingClientRect(); const s = window.devicePixelRatio || 1; return Math.round((r.left + r.width/2)*s) + ',' + Math.round((r.top + r.height/2)*s); })()",
        )?.trim('"') ?: ""
        val parts = raw.split(",")
        assertEquals("Expected coordinates for #$elementId, got $raw", 2, parts.size)
        shell("input tap ${bounds.left + parts[0].toInt()} ${bounds.top + parts[1].toInt()}")
    }

    private fun findAccessibilityBounds(predicate: (AccessibilityNodeInfo) -> Boolean): Rect? {
        fun walk(node: AccessibilityNodeInfo?): Rect? {
            if (node == null) return null
            if (predicate(node)) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (!rect.isEmpty) return rect
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i))?.let { return it }
            }
            return null
        }
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        return automation.windows.asReversed().firstNotNullOfOrNull { walk(it.root) }
            ?: walk(automation.rootInActiveWindow)
    }

    private fun waitForNodeBounds(label: String, predicate: (AccessibilityNodeInfo) -> Boolean): Rect {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            findAccessibilityBounds(predicate)?.let { return it }
            SystemClock.sleep(100)
        }
        throw AssertionError("Timed out waiting for accessibility node: $label")
    }

    private fun tapNode(label: String, predicate: (AccessibilityNodeInfo) -> Boolean) {
        val rect = waitForNodeBounds(label, predicate)
        shell("input tap ${rect.centerX()} ${rect.centerY()}")
    }

    @Test fun longHtmlPreviewOpenedFromTranscriptLinkScrollsUpAndDownAndKeepsInteractions() {
        val previewPath = mutableStateOf<String?>(null)
        var dismissed = false
        var externalOpened = false
        val entries = listOf(
            ChatEntry.Assistant.prose(
                id = "a-html",
                markdown = MarkdownBlocks(listOf("[docs/report.html](docs/report.html)"), streaming = false),
                who = TurnIdentity("Agent"),
            ),
        )

        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        val links = remember {
                            object : UriHandler {
                                override fun openUri(uri: String) {
                                    val file = ChatFileLink.parse(uri)
                                    if (file != null && file.isPreviewable) previewPath.value = file.path
                                }
                            }
                        }
                        Box(Modifier.fillMaxSize().padding(top = 80.dp)) {
                            CompositionLocalProvider(LocalUriHandler provides links) {
                                ChatTranscript(entries)
                            }
                            previewPath.value?.let { path ->
                                ProjectFilesSheet(
                                    listDir = { _, _, _ -> DirectoryListing(emptyList(), truncated = false) },
                                    readFile = { requested -> FileContent.Text(requested, longHtml, longHtml.length.toLong()) },
                                    imageCachePrefix = "test:html-preview",
                                    openExternal = { externalOpened = true },
                                    onDismiss = {
                                        dismissed = true
                                        previewPath.value = null
                                    },
                                    startFile = path,
                                )
                            }
                        }
                    }
                }
            }

            // Tap the rendered HTML file link in the transcript using real screen bounds.
            tapNode("docs/report.html transcript link") { it.text?.toString()?.contains("docs/report.html") == true }

            val webView = waitForWebView(scenario)
            assertEquals("Tapping transcript link must open docs/report.html", "docs/report.html", previewPath.value)
            waitForJsTrue(
                scenario,
                webView,
                "(document.readyState === 'complete' && document.documentElement.scrollHeight > window.innerHeight + 500)",
                "Long HTML document did not finish loading as vertically scrollable",
            )
            assertSandboxedWebView(scenario, webView)
            val bounds = measureWebView(scenario, webView)

            assertEquals("HTML document should start at top", 0.0, readNumber(scenario, webView, "window.scrollY"), 2.0)

            // Slow upward drag (1000ms) -> fast upward fling (250ms) -> slow downward drag (1000ms).
            swipeVertical(bounds.centerX, bounds.lowerY, bounds.upperY, 1000)
            assertFalse("Slow upward drag inside HTML preview must not dismiss the sheet", dismissed)
            val afterSlowDown = readNumber(scenario, webView, "window.scrollY")
            assertTrue("Slow upward drag must scroll down (got $afterSlowDown)", afterSlowDown > 200.0)

            swipeVertical(bounds.centerX, bounds.lowerY, bounds.upperY, 250)
            assertFalse("Fast upward swipe must not dismiss the sheet", dismissed)
            val afterFastDown = readNumber(scenario, webView, "window.scrollY")
            assertTrue("Fast upward swipe must scroll further down (slow=$afterSlowDown, fast=$afterFastDown)", afterFastDown > afterSlowDown + 200.0)

            swipeVertical(bounds.centerX, bounds.upperY, bounds.lowerY, 1000)
            assertFalse("Slow downward drag while scrolled must scroll up, not dismiss the sheet", dismissed)
            val afterSlowUp = readNumber(scenario, webView, "window.scrollY")
            assertTrue("Slow downward drag must scroll back up (before=$afterFastDown, after=$afterSlowUp)", afterSlowUp < afterFastDown - 200.0)

            // Interactive button, same-document anchor, and blocked external link.
            tapElementById(scenario, webView, bounds, "tap-btn")
            waitForJsTrue(scenario, webView, "(window.__taps === 1)", "Interactive HTML button tap must still fire")

            tapElementById(scenario, webView, bounds, "jump-link")
            waitForJsTrue(scenario, webView, "(window.scrollY > 2500)", "Same-document anchor #section-35 must jump down")

            tapElementById(scenario, webView, bounds, "ext-link")
            SystemClock.sleep(300)
            assertSandboxedWebView(scenario, webView)
            assertFalse("External link in HTML preview must not leave preview", externalOpened)

            // Dragging down on the sheet handle / header above the WebView still dismisses the sheet.
            swipeVertical(bounds.centerX, (bounds.top - 80).coerceAtLeast(100), bounds.top + bounds.height - 100, 300)
            assertTrue("Dragging down from the sheet header/handle must still dismiss the sheet", dismissed)
        }
    }

    @Test fun innerOverflowScrollerInHtmlPreviewScrollsUpAndDownWithoutDismissingSheet() {
        val open = mutableStateOf(true)
        var dismissed = false

        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        if (open.value) {
                            ProjectFilesSheet(
                                listDir = { _, _, _ -> DirectoryListing(emptyList(), truncated = false) },
                                readFile = { requested -> FileContent.Text(requested, innerScrollerHtml, innerScrollerHtml.length.toLong()) },
                                imageCachePrefix = "test:html-preview",
                                openExternal = {},
                                onDismiss = {
                                    dismissed = true
                                    open.value = false
                                },
                                startFile = "dashboard.html",
                            )
                        }
                    }
                }
            }

            val webView = waitForWebView(scenario)
            waitForJsTrue(
                scenario,
                webView,
                "(document.readyState === 'complete' && document.getElementById('scroller').scrollHeight > document.getElementById('scroller').clientHeight + 500)",
                "Inner overflow scroller HTML did not finish loading",
            )
            val bounds = measureWebView(scenario, webView)

            swipeVertical(bounds.centerX, bounds.lowerY, bounds.upperY, 900)
            assertFalse("Scrolling inner overflow container down must not dismiss sheet", dismissed)
            val afterDown = readNumber(scenario, webView, "document.getElementById('scroller').scrollTop")
            assertTrue("Inner scroller must scroll down (got $afterDown)", afterDown > 200.0)

            swipeVertical(bounds.centerX, bounds.upperY, bounds.lowerY, 900)
            assertFalse("Scrolling inner overflow container back up must not dismiss sheet", dismissed)
            val afterUp = readNumber(scenario, webView, "document.getElementById('scroller').scrollTop")
            assertTrue("Inner scroller must scroll back up (before=$afterDown, after=$afterUp)", afterUp < afterDown - 150.0)
        }
    }

    @Test fun uploadedHtmlFileCardOpensInAppPreviewIsolatedAndScrollableWithSourceToggle() {
        val htmlBytes = longHtml.toByteArray(Charsets.UTF_8)
        val fileItem = TurnItem.File(
            id = "turn-file-1",
            fileName = "temp-root-binary-risk.html",
            mimeType = "text/html",
            sizeBytes = htmlBytes.size.toLong(),
            fileId = "file-upload-1",
            transport = "r2",
        )
        var dismissed = false

        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        val reader = remember {
                            SessionFileReader { _, _, file, dir ->
                                dir.mkdirs()
                                File(dir, SessionFiles.safeName(file.fileName)).apply { writeBytes(htmlBytes) }
                            }
                        }
                        val opener = rememberSessionFileOpener(reader, RuntimeScope("acct", "ws"), "session-1")
                        Box(Modifier.fillMaxSize().padding(top = 100.dp)) {
                            CompositionLocalProvider(LocalSessionFiles provides opener) {
                                AgentFileCard(fileItem)
                            }
                            opener.preview?.let { previewing ->
                                key(previewing.ref) {
                                    SessionFileAttachmentSheet(previewing, opener) {
                                        dismissed = true
                                        opener.preview = null
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Tap the real AgentFileCard in-place.
            tapNode("AgentFileCard temp-root-binary-risk.html") {
                it.text?.toString()?.contains("temp-root-binary-risk.html") == true
            }

            val webView = waitForWebView(scenario)
            waitForJsTrue(
                scenario,
                webView,
                "(document.readyState === 'complete' && document.documentElement.scrollHeight > window.innerHeight + 500)",
                "Uploaded HTML file card did not open and render in-app WebView",
            )
            assertSandboxedWebView(scenario, webView)
            // Uploaded HTML uses HtmlResourceLoader.Isolated so relative subresources fail closed (404).
            waitForJsTrue(
                scenario,
                webView,
                "(window.__subresourceBlocked === true && window.__subresourceLoaded !== true)",
                "Uploaded HTML subresource ./secret.png must fail closed under HtmlResourceLoader.Isolated",
            )

            val bounds = measureWebView(scenario, webView)
            swipeVertical(bounds.centerX, bounds.lowerY, bounds.upperY, 700)
            assertFalse("Scrolling uploaded HTML down must not dismiss sheet", dismissed)
            val afterDown = readNumber(scenario, webView, "window.scrollY")
            assertTrue("Uploaded HTML preview must scroll down (got $afterDown)", afterDown > 200.0)

            swipeVertical(bounds.centerX, bounds.upperY, bounds.lowerY, 700)
            assertFalse("Scrolling uploaded HTML up must not dismiss sheet", dismissed)
            val afterUp = readNumber(scenario, webView, "window.scrollY")
            assertTrue("Uploaded HTML preview must scroll back up (before=$afterDown, after=$afterUp)", afterUp < afterDown - 150.0)

            tapElementById(scenario, webView, bounds, "tap-btn")
            waitForJsTrue(scenario, webView, "(window.__taps === 1)", "Interactive JS inside uploaded HTML preview must run")

            // Toggle Source -> Preview in the attachment sheet header.
            val sourceLabel = InstrumentationRegistry.getInstrumentation().targetContext.getString(app.lody.android.R.string.files_source)
            val previewLabel = InstrumentationRegistry.getInstrumentation().targetContext.getString(app.lody.android.R.string.files_preview)
            tapNode("Source toggle") { it.text?.toString() == sourceLabel }
            waitForNodeBounds("Rendered HTML source lines") { it.text?.toString()?.contains("<html>") == true }
            tapNode("Preview toggle") { it.text?.toString() == previewLabel }
            waitForWebView(scenario)
        }
    }

    @Test fun uploadedPdfImageAndJsonAttachmentsRenderRealContentInApp() {
        val pdfBytes = ByteArrayOutputStream().use { out ->
            val doc = PdfDocument()
            val paint = Paint().apply { color = AndroidColor.BLACK; textSize = 18f }
            for (pageNum in 1..2) {
                val page = doc.startPage(PdfDocument.PageInfo.Builder(300, 400, pageNum).create())
                page.canvas.drawColor(AndroidColor.WHITE)
                page.canvas.drawText("Synthetic PDF Page $pageNum", 24f, 60f, paint)
                doc.finishPage(page)
            }
            doc.writeTo(out)
            doc.close()
            out.toByteArray()
        }
        val pngBytes = ByteArrayOutputStream().use { out ->
            val bmp = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(AndroidColor.rgb(40, 120, 200))
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray()
        }
        val jsonBytes = """{"status":"ok","items":[1,2,3]}""".toByteArray(Charsets.UTF_8)

        val cases: List<Triple<SessionFileRef, ByteArray, Pair<String, (AccessibilityNodeInfo) -> Boolean>>> = listOf(
            Triple(
                SessionFileRef("pdf-1", "report.pdf", transport = "r2", sizeBytes = pdfBytes.size.toLong(), mimeType = "application/pdf"),
                pdfBytes,
                "rendered PDF page 1/2" to { node -> node.contentDescription?.toString() == "report.pdf (1/2)" },
            ),
            Triple(
                SessionFileRef("img-1", "diagram.png", transport = "r2", sizeBytes = pngBytes.size.toLong(), mimeType = "image/png"),
                pngBytes,
                "decoded PNG image" to { node -> node.contentDescription?.toString() == "diagram.png" },
            ),
            Triple(
                SessionFileRef("txt-1", "config.json", transport = "r2", sizeBytes = jsonBytes.size.toLong(), mimeType = "application/json"),
                jsonBytes,
                "rendered JSON text" to { node -> node.text?.toString()?.contains("\"status\":\"ok\"") == true },
            ),
        )

        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            val active = mutableStateOf<Pair<PreviewableSessionFile, ByteArray>?>(null)
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        val current = active.value
                        if (current != null) {
                            val (target, bytes) = current
                            val reader = remember(target) {
                                SessionFileReader { _, _, file, dir ->
                                    dir.mkdirs()
                                    File(dir, SessionFiles.safeName(file.fileName)).apply { writeBytes(bytes) }
                                }
                            }
                            val opener = rememberSessionFileOpener(reader, RuntimeScope("acct", "ws"), "session-1")
                            key(target.ref) {
                                SessionFileAttachmentSheet(target, opener) { active.value = null }
                            }
                        }
                    }
                }
            }

            for ((ref, bytes, assertion) in cases) {
                val target = checkNotNull(ref.asPreviewable())
                scenario.onActivity { active.value = target to bytes }
                waitForNodeBounds(assertion.first, assertion.second)
                scenario.onActivity { active.value = null }
                SystemClock.sleep(250)
            }
        }
    }
}
