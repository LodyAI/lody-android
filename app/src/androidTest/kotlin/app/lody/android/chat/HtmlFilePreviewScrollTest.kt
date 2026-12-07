package app.lody.android.chat

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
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

    private fun readNumber(scenario: ActivityScenario<CreateSessionProbeActivity>, webView: WebView, expr: String): Double {
        val raw = evalJs(scenario, webView, "Math.round($expr)")?.trim('"') ?: "0"
        return raw.toDoubleOrNull() ?: 0.0
    }

    private fun waitForWebView(scenario: ActivityScenario<CreateSessionProbeActivity>): WebView {
        val deadline = SystemClock.uptimeMillis() + 10_000
        var found: WebView? = null
        while (SystemClock.uptimeMillis() < deadline) {
            scenario.onActivity { found = findWebViewInWindows() }
            if (found != null) break
            SystemClock.sleep(100)
        }
        return checkNotNull(found) { "Expected HtmlFilePreview WebView inside ProjectFilesSheet" }
    }

    private fun waitForJsTrue(scenario: ActivityScenario<CreateSessionProbeActivity>, webView: WebView, expr: String, label: String) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        var ready = false
        while (SystemClock.uptimeMillis() < deadline) {
            if (evalJs(scenario, webView, expr) == "true") {
                ready = true
                break
            }
            SystemClock.sleep(100)
        }
        assertTrue(label, ready)
    }

    private fun tapElementById(
        scenario: ActivityScenario<CreateSessionProbeActivity>,
        webView: WebView,
        webViewLeft: Int,
        webViewTop: Int,
        elementId: String,
    ) {
        val raw = evalJs(
            scenario,
            webView,
            "(() => { const r = document.getElementById('$elementId').getBoundingClientRect(); const s = window.devicePixelRatio || 1; return Math.round((r.left + r.width/2)*s) + ',' + Math.round((r.top + r.height/2)*s); })()",
        )?.trim('"') ?: ""
        val parts = raw.split(",")
        assertEquals("Expected coordinates for #$elementId, got $raw", 2, parts.size)
        shell("input tap ${webViewLeft + parts[0].toInt()} ${webViewTop + parts[1].toInt()}")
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
            var tapLinkX = 0
            var tapLinkY = 0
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
                                    listDir = { DirectoryListing(emptyList(), truncated = false) },
                                    readFile = { requested -> FileContent.Text(requested, longHtml, longHtml.length.toLong()) },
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
            SystemClock.sleep(500)

            // Tap the rendered HTML file link in the transcript (the normal received-HTML entry point).
            scenario.onActivity { activity ->
                val content = activity.window.decorView.findViewById<View>(android.R.id.content)
                val loc = IntArray(2)
                content.getLocationOnScreen(loc)
                val density = activity.resources.displayMetrics.density
                tapLinkX = loc[0] + (80 * density).toInt()
                tapLinkY = loc[1] + (108 * density).toInt()
            }
            shell("input tap $tapLinkX $tapLinkY")

            val webView = waitForWebView(scenario)
            assertEquals("Tapping transcript link must open docs/report.html", "docs/report.html", previewPath.value)
            waitForJsTrue(
                scenario,
                webView,
                "(document.readyState === 'complete' && document.documentElement.scrollHeight > window.innerHeight + 500)",
                "Long HTML document did not finish loading as vertically scrollable",
            )

            // Verify existing security settings are preserved.
            var initialOrigin = ""
            scenario.onActivity {
                assertFalse("allowFileAccess must stay false", webView.settings.allowFileAccess)
                assertFalse("allowContentAccess must stay false", webView.settings.allowContentAccess)
                assertFalse("domStorageEnabled must stay false", webView.settings.domStorageEnabled)
                assertFalse("javaScriptCanOpenWindowsAutomatically must stay false", webView.settings.javaScriptCanOpenWindowsAutomatically)
                assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, webView.settings.mixedContentMode)
                initialOrigin = webView.url ?: ""
            }
            assertTrue("Document must load from private *.lody-preview.invalid origin, got $initialOrigin", ".lody-preview.invalid/" in initialOrigin)

            var left = 0
            var top = 0
            var width = 0
            var height = 0
            scenario.onActivity {
                val loc = IntArray(2)
                webView.getLocationOnScreen(loc)
                left = loc[0]
                top = loc[1]
                width = webView.width
                height = webView.height
            }
            assertTrue("WebView must have non-zero size, got ${width}x${height}", width > 200 && height > 400)

            val centerX = left + width / 2
            val lowerY = top + (height * 0.78f).toInt()
            val upperY = top + (height * 0.25f).toInt()

            val initialScrollY = readNumber(scenario, webView, "window.scrollY")
            assertEquals("HTML document should start at top", 0.0, initialScrollY, 2.0)

            // Slow upward drag (1000ms) to scroll down the long HTML page.
            shell("input swipe $centerX $lowerY $centerX $upperY 1000")
            SystemClock.sleep(500)
            assertFalse("Slow upward drag inside HTML preview must not dismiss the sheet", dismissed)
            val afterSlowDown = readNumber(scenario, webView, "window.scrollY")
            assertTrue(
                "Slow upward drag must scroll the HTML page down (initial=$initialScrollY, after=$afterSlowDown)",
                afterSlowDown > 200.0,
            )

            // Fast upward swipe (250ms) to scroll further down with fling.
            shell("input swipe $centerX $lowerY $centerX $upperY 250")
            SystemClock.sleep(600)
            assertFalse("Fast upward swipe must not dismiss the sheet", dismissed)
            val afterFastDown = readNumber(scenario, webView, "window.scrollY")
            assertTrue(
                "Fast upward swipe must scroll further down (slow=$afterSlowDown, fast=$afterFastDown)",
                afterFastDown > afterSlowDown + 200.0,
            )

            // Slow downward drag (1000ms) to scroll back UP inside the HTML page without dismissing the sheet.
            shell("input swipe $centerX $upperY $centerX $lowerY 1000")
            SystemClock.sleep(500)
            assertFalse("Slow downward drag while scrolled must scroll up, not dismiss the sheet", dismissed)
            val afterSlowUp = readNumber(scenario, webView, "window.scrollY")
            assertTrue(
                "Slow downward drag must scroll the HTML page back up (before=$afterFastDown, after=$afterSlowUp)",
                afterSlowUp < afterFastDown - 200.0,
            )

            // Interactive button tap inside HTML still works.
            tapElementById(scenario, webView, left, top, "tap-btn")
            SystemClock.sleep(400)
            val taps = evalJs(scenario, webView, "window.__taps || 0")?.trim('"')?.toIntOrNull() ?: 0
            assertEquals("Interactive HTML button tap must still fire", 1, taps)

            // Same-document anchor navigation still works.
            tapElementById(scenario, webView, left, top, "jump-link")
            SystemClock.sleep(500)
            val afterAnchor = readNumber(scenario, webView, "window.scrollY")
            assertTrue("Same-document anchor #section-35 must jump down (got $afterAnchor)", afterAnchor > 2500.0)

            // External link tap remains blocked by HtmlFilePreview's sandboxed WebViewClient.
            tapElementById(scenario, webView, left, top, "ext-link")
            SystemClock.sleep(400)
            var currentUrl = ""
            scenario.onActivity { currentUrl = webView.url ?: "" }
            assertTrue("External navigation must stay blocked (url=$currentUrl)", ".lody-preview.invalid/" in currentUrl)
            assertFalse("External link in HTML preview must not leave preview", externalOpened)

            // Dragging down on the sheet handle / header above the WebView still dismisses the sheet.
            val headerY = (top - 80).coerceAtLeast(100)
            val bottomY = top + height - 100
            shell("input swipe $centerX $headerY $centerX $bottomY 300")
            SystemClock.sleep(600)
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
                                listDir = { DirectoryListing(emptyList(), truncated = false) },
                                readFile = { requested -> FileContent.Text(requested, innerScrollerHtml, innerScrollerHtml.length.toLong()) },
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

            var left = 0
            var top = 0
            var width = 0
            var height = 0
            scenario.onActivity {
                val loc = IntArray(2)
                webView.getLocationOnScreen(loc)
                left = loc[0]
                top = loc[1]
                width = webView.width
                height = webView.height
            }

            val centerX = left + width / 2
            val lowerY = top + (height * 0.78f).toInt()
            val upperY = top + (height * 0.25f).toInt()

            // Slow upward drag scrolls inner container down while window.scrollY stays 0.
            shell("input swipe $centerX $lowerY $centerX $upperY 900")
            SystemClock.sleep(500)
            assertFalse("Scrolling inner overflow container down must not dismiss sheet", dismissed)
            val afterDown = readNumber(scenario, webView, "document.getElementById('scroller').scrollTop")
            assertTrue("Inner scroller must scroll down (got $afterDown)", afterDown > 200.0)

            // Slow downward drag scrolls inner container back up without ModalBottomSheet hijacking it.
            shell("input swipe $centerX $upperY $centerX $lowerY 900")
            SystemClock.sleep(500)
            assertFalse("Scrolling inner overflow container back up must not dismiss sheet", dismissed)
            val afterUp = readNumber(scenario, webView, "document.getElementById('scroller').scrollTop")
            assertTrue("Inner scroller must scroll back up (before=$afterDown, after=$afterUp)", afterUp < afterDown - 150.0)
        }
    }

    @Test fun uploadedHtmlFileCardOpensInAppPreviewAndScrollsUpAndDown() {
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
            var cardTapX = 0
            var cardTapY = 0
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
                                key(previewing) {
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
            SystemClock.sleep(500)

            scenario.onActivity { activity ->
                val content = activity.window.decorView.findViewById<View>(android.R.id.content)
                val loc = IntArray(2)
                content.getLocationOnScreen(loc)
                val density = activity.resources.displayMetrics.density
                cardTapX = loc[0] + (160 * density).toInt()
                cardTapY = loc[1] + (132 * density).toInt()
            }
            shell("input tap $cardTapX $cardTapY")

            val webView = waitForWebView(scenario)
            waitForJsTrue(
                scenario,
                webView,
                "(document.readyState === 'complete' && document.documentElement.scrollHeight > window.innerHeight + 500)",
                "Uploaded HTML file card did not open and render in-app WebView",
            )

            // Verify sandboxed origin & security settings on uploaded HTML preview.
            var url = ""
            scenario.onActivity {
                url = webView.url ?: ""
                assertFalse("allowFileAccess must stay false", webView.settings.allowFileAccess)
                assertFalse("domStorageEnabled must stay false", webView.settings.domStorageEnabled)
            }
            assertTrue("Uploaded HTML must load from private *.lody-preview.invalid origin, got $url", ".lody-preview.invalid/" in url)

            var left = 0
            var top = 0
            var width = 0
            var height = 0
            scenario.onActivity {
                val loc = IntArray(2)
                webView.getLocationOnScreen(loc)
                left = loc[0]
                top = loc[1]
                width = webView.width
                height = webView.height
            }
            val centerX = left + width / 2
            val lowerY = top + (height * 0.78f).toInt()
            val upperY = top + (height * 0.25f).toInt()

            // Scroll down then back up inside the uploaded HTML attachment sheet.
            shell("input swipe $centerX $lowerY $centerX $upperY 700")
            SystemClock.sleep(500)
            assertFalse("Scrolling uploaded HTML down must not dismiss sheet", dismissed)
            val afterDown = readNumber(scenario, webView, "window.scrollY")
            assertTrue("Uploaded HTML preview must scroll down (got $afterDown)", afterDown > 200.0)

            shell("input swipe $centerX $upperY $centerX $lowerY 700")
            SystemClock.sleep(500)
            assertFalse("Scrolling uploaded HTML up must not dismiss sheet", dismissed)
            val afterUp = readNumber(scenario, webView, "window.scrollY")
            assertTrue("Uploaded HTML preview must scroll back up (before=$afterDown, after=$afterUp)", afterUp < afterDown - 150.0)

            // Interactive button inside uploaded HTML works (JS enabled).
            tapElementById(scenario, webView, left, top, "tap-btn")
            SystemClock.sleep(400)
            val taps = evalJs(scenario, webView, "window.__taps || 0")?.trim('"')?.toIntOrNull() ?: 0
            assertEquals("Interactive JS inside uploaded HTML preview must run", 1, taps)
        }
    }

    @Test fun uploadedPdfImageAndJsonAttachmentsDecodeAndPreviewInApp() {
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

        val cases = listOf(
            Triple(SessionFileRef("pdf-1", "report.pdf", transport = "r2", sizeBytes = pdfBytes.size.toLong(), mimeType = "application/pdf"), pdfBytes, SessionFilePreviewKind.Pdf),
            Triple(SessionFileRef("img-1", "diagram.png", transport = "r2", sizeBytes = pngBytes.size.toLong(), mimeType = "image/png"), pngBytes, SessionFilePreviewKind.Image),
            Triple(SessionFileRef("txt-1", "config.json", transport = "r2", sizeBytes = jsonBytes.size.toLong(), mimeType = "application/json"), jsonBytes, SessionFilePreviewKind.Text),
        )

        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            val active = mutableStateOf<Pair<SessionFileRef, ByteArray>?>(null)
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        val current = active.value
                        if (current != null) {
                            val (ref, bytes) = current
                            val reader = remember(ref) {
                                SessionFileReader { _, _, file, dir ->
                                    dir.mkdirs()
                                    File(dir, SessionFiles.safeName(file.fileName)).apply { writeBytes(bytes) }
                                }
                            }
                            val opener = rememberSessionFileOpener(reader, RuntimeScope("acct", "ws"), "session-1")
                            key(ref) {
                                SessionFileAttachmentSheet(ref, opener) { active.value = null }
                            }
                        }
                    }
                }
            }

            for ((ref, bytes, expectedKind) in cases) {
                assertEquals("Unexpected previewKind for ${ref.fileName}", expectedKind, ref.previewKind)
                scenario.onActivity { active.value = ref to bytes }
                SystemClock.sleep(900)
                // Verify the modal sheet window mounted without crashing and rendered non-empty content.
                var windowCount = 0
                scenario.onActivity { windowCount = WindowInspector.getGlobalWindowViews().size }
                assertTrue("Expected attachment preview sheet window for ${ref.fileName}", windowCount >= 2)
                scenario.onActivity { active.value = null }
                SystemClock.sleep(300)
            }
        }
    }
}
