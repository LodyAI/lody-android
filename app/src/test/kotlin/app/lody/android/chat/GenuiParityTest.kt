package app.lody.android.chat

import app.lody.android.chat.genui.GenuiBridge
import app.lody.android.chat.genui.GenuiCapabilityValidator
import app.lody.android.chat.genui.GenuiHostActions
import app.lody.android.chat.genui.GenuiHostEffect
import app.lody.android.chat.genui.GenuiHtmlActiveRegistry
import app.lody.android.chat.genui.GenuiHtmlBridgeEvent
import app.lody.android.chat.genui.GenuiHtmlBridgeGate
import app.lody.android.chat.genui.GenuiHtmlConstants
import app.lody.android.chat.genui.GenuiHtmlThemeSnapshot
import app.lody.android.chat.genui.GenuiInlineMarkdown
import app.lody.android.chat.genui.GenuiRenderedNode
import app.lody.android.chat.genui.GenuiToastTone
import app.lody.android.chat.genui.GenuiValue
import app.lody.android.chat.genui.GenuiVisualTone
import app.lody.android.chat.genui.SvgViewportProjection
import app.lody.android.chat.genui.buildGenuiHtmlDocument
import app.lody.android.chat.genui.clampGenuiHtmlHeight
import app.lody.android.chat.genui.collectSvgHitRegions
import app.lody.android.chat.genui.dispatchGenuiHostEffects
import app.lody.android.chat.genui.extractGenuiHtmlTitle
import app.lody.android.chat.genui.genuiFunction
import app.lody.android.chat.genui.genuiHtmlFenceSource
import app.lody.android.chat.genui.hitTestSvgRegions
import app.lody.android.chat.genui.parseGenuiHtmlBridgeMessage
import app.lody.android.chat.genui.pinViewportHeightUnits
import app.lody.android.chat.genui.svgPointerEventArg
import app.lody.android.home.SessionAppLink
import app.lody.android.today.TodayExternalTarget
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Behavioral tests for desktop-parity GenUI features: `genui-html`, `lody.*`, `useInterval`, SVG interaction, and inline `Progress`. */
class GenuiParityTest {
    private val bundle = File(checkNotNull(System.getProperty("genui.bundle")) { "genui.bundle not set" })

    @Test
    fun detectsGenuiHtmlFencesAndExcludesFromMarkdownFind() {
        val closed = genuiHtmlFenceSource("```genui-html\n<title>Wave Lab</title><canvas></canvas>\n```", allowUnclosed = false)
        assertNotNull(closed)
        assertTrue(closed!!.closed)
        assertEquals("Wave Lab", extractGenuiHtmlTitle(closed.source))

        assertNull(genuiHtmlFenceSource("```genui-html\n<canvas>", allowUnclosed = false))
        val open = genuiHtmlFenceSource("```genui-html\n<canvas>", allowUnclosed = true)
        assertNotNull(open)
        assertFalse(open!!.closed)

        // Plain ```html stays a normal code fence.
        assertNull(genuiHtmlFenceSource("```html\n<p>hi</p>\n```", allowUnclosed = true))

        val huge = "```genui-html\n${"x".repeat(GenuiHtmlConstants.MAX_SOURCE_BYTES + 16)}\n```"
        assertNull(genuiHtmlFenceSource(huge, allowUnclosed = false))

        val parsed = ChatMarkdownStore.parseBlock("```genui-html\n<title>Sim</title><p>ok</p>\n```")
        assertEquals("md-genui-html", parsed.contentType)
        assertNotNull(parsed.genuiHtmlFence)
        assertNull(parsed.genuiFence)
        assertTrue(MarkdownPlainText.leaves(parsed).isEmpty())
    }

    @Test
    fun pinsViewportHeightUnitsAndBuildsHardenedGenuiHtmlDocument() {
        assertEquals("height: 280px;", pinViewportHeightUnits("height: 100vh;"))
        assertEquals("height: 140px;", pinViewportHeightUnits("height: 50dvh;"))
        assertEquals("height: 70px;", pinViewportHeightUnits("height: 25vb;"))
        assertEquals("min-height: min(10vw, 28px);", pinViewportHeightUnits("min-height: 10vmin;"))
        assertEquals("margin: max(-10vw, -28px);", pinViewportHeightUnits("margin: -10vmin;"))
        assertEquals("width: max(20vw, 56px);", pinViewportHeightUnits("width: 20vmax;"))
        assertEquals("height: 1.4px;", pinViewportHeightUnits("height: .5vh;"))
        // Must not rewrite CSS custom properties or identifiers ending in vh.
        assertEquals("var(--my-100vh)", pinViewportHeightUnits("var(--my-100vh)"))
        assertEquals("foo100vh", pinViewportHeightUnits("foo100vh"))

        val theme = GenuiHtmlThemeSnapshot(
            colorScheme = "dark",
            vars = mapOf("--lody-bg" to "#111113", "--lody-text" to "#ffffff"),
        )
        val rawHtml = """
            <!doctype html>
            <html>
              <head>
                <meta http-equiv="Content-Security-Policy" content="default-src *">
                <meta http-equiv="refresh" content="0;url=https://evil.example">
                <meta name="referrer" content="unsafe-url">
                <base href="https://evil.example/">
                <style>.box { min-height: 100vh; }</style>
              </head>
              <body style="height: 50vh">
                <div id="app">hi</div>
              </body>
            </html>
        """.trimIndent()
        val doc = buildGenuiHtmlDocument(
            sourceHtml = rawHtml,
            origin = "https://abc.lody-preview.invalid",
            nonce = "deadbeef",
            theme = theme,
        )
        assertTrue(doc.startsWith("<!doctype html>"))
        assertTrue(doc.contains(GenuiHtmlConstants.CONTENT_SECURITY_POLICY))
        assertFalse(doc.contains("default-src *"))
        assertFalse(doc.contains("evil.example"))
        assertTrue(doc.contains("min-height: 280px;"))
        assertTrue(doc.contains("height: 140px"))
        assertTrue(doc.contains("--lody-bg: #111113;"))
        assertTrue(doc.contains("contentBottom"))
        assertTrue(doc.contains("\"deadbeef\""))
    }

    @Test
    fun clampsHtmlHeightBoundsActiveRegistryAndRateLimitsBridge() {
        assertEquals(64, clampGenuiHtmlHeight(40, expanded = false))
        assertEquals(360, clampGenuiHtmlHeight(360, expanded = false))
        assertEquals(720, clampGenuiHtmlHeight(900, expanded = false))
        assertEquals(900, clampGenuiHtmlHeight(900, expanded = true))
        assertEquals(960, clampGenuiHtmlHeight(1400, expanded = true))
        assertEquals(280, clampGenuiHtmlHeight(Double.NaN, expanded = false))

        val slept = mutableListOf<String>()
        val registry = GenuiHtmlActiveRegistry(maxActive = 2)
        registry.activate("a") { slept += "a" }
        registry.activate("b") { slept += "b" }
        assertEquals(2, registry.size)
        assertTrue(slept.isEmpty())
        // Re-activating "a" refreshes recency so "b" is evicted next.
        registry.activate("a") { slept += "a2" }
        registry.activate("c") { slept += "c" }
        assertEquals(listOf("b"), slept)
        assertEquals(2, registry.size)
        registry.deactivate("a")
        assertEquals(1, registry.size)

        // Bridge message verification.
        assertNull(parseGenuiHtmlBridgeMessage("""{"channel":"other","nonce":"n1","type":"resize","height":200}""", "n1"))
        assertNull(parseGenuiHtmlBridgeMessage("""{"channel":"lody-genui-html","nonce":"wrong","type":"resize","height":200}""", "n1"))
        assertEquals(
            GenuiHtmlBridgeEvent.Resize(345),
            parseGenuiHtmlBridgeMessage("""{"channel":"lody-genui-html","nonce":"n1","type":"resize","height":344.2}""", "n1"),
        )
        assertNull(parseGenuiHtmlBridgeMessage("""{"channel":"lody-genui-html","nonce":"n1","type":"capability","action":"openFile","args":["a"]}""", "n1"))

        var now = 10_000L
        val gate = GenuiHtmlBridgeGate(nowMs = { now })
        // Rejects non-user-activated calls.
        assertNull(gate.accept(GenuiHtmlBridgeEvent.Capability("copy", listOf("hi"), userActivated = false)))
        assertEquals(
            GenuiHostEffect.Copy("hi"),
            gate.accept(GenuiHtmlBridgeEvent.Capability("copy", listOf("hi"), userActivated = true)),
        )
        // General 400 ms cooldown drops burst calls.
        now += 200L
        assertNull(gate.accept(GenuiHtmlBridgeEvent.Capability("toast", listOf("msg", "success"), userActivated = true)))
        now += 300L
        assertEquals(
            GenuiHostEffect.Toast("msg", GenuiToastTone.Success),
            gate.accept(GenuiHtmlBridgeEvent.Capability("toast", listOf("msg", "success"), userActivated = true)),
        )
        // Prompt cooldown is 1000 ms.
        now += 500L
        assertEquals(
            GenuiHostEffect.SendPrompt("run"),
            gate.accept(GenuiHtmlBridgeEvent.Capability("sendPrompt", listOf("run"), userActivated = true)),
        )
        now += 600L
        assertNull(gate.accept(GenuiHtmlBridgeEvent.Capability("fillPrompt", listOf("next"), userActivated = true)))
        now += 500L
        assertEquals(
            GenuiHostEffect.FillPrompt("next"),
            gate.accept(GenuiHtmlBridgeEvent.Capability("fillPrompt", listOf("next"), userActivated = true)),
        )
    }

    @Test
    fun validatesAndDispatchesExpandedLodyCapabilities() = runBlocking {
        assertEquals("src/app.kt:12-20", GenuiCapabilityValidator.resolveOpenFileTarget("src/app.kt", 12, 20))
        assertEquals("src/app.kt:10", GenuiCapabilityValidator.resolveOpenFileTarget("src/app.kt:10", 99, null))
        assertEquals("C:/work/a.kt:3", GenuiCapabilityValidator.resolveOpenFileTarget("C:/work/a.kt", 3, null))
        assertNull(GenuiCapabilityValidator.resolveOpenFileTarget("https://evil.example/x", null, null))
        assertNull(GenuiCapabilityValidator.resolveOpenFileTarget("javascript:alert(1)", null, null))
        assertNull(GenuiCapabilityValidator.resolveOpenFileTarget("bad\u0000path", null, null))

        val resolvedSession = GenuiCapabilityValidator.resolveOpenSessionTarget("sess-9", "ws-1")
        assertNotNull(resolvedSession)
        assertEquals("ws-1", resolvedSession!!.workspace)
        assertEquals("sess-9", resolvedSession.sessionId)
        assertNull(GenuiCapabilityValidator.resolveOpenSessionTarget("bad session id!", "ws-1"))

        assertEquals(
            TodayExternalTarget(ownerUserId = "u1", anchorDate = "2026-12-29", focusNodeId = "3@42").copy(token = 0),
            GenuiCapabilityValidator.resolveOpenTodayTarget(
                GenuiHostEffect.OpenToday(date = "2026-12-29", focus = "3@42"),
                currentWorkspaceId = "ws-1",
                currentUserId = "u1",
            )?.copy(token = 0),
        )
        assertEquals(
            TodayExternalTarget(ownerUserId = "u1", anchorDate = "2026-12-28", focusNodeId = null).copy(token = 0),
            GenuiCapabilityValidator.resolveOpenTodayTarget(
                GenuiHostEffect.OpenToday(target = "2026-12-28"),
                currentWorkspaceId = "ws-1",
                currentUserId = "u1",
            )?.copy(token = 0),
        )

        assertEquals("-report-2026.csv", GenuiCapabilityValidator.sanitizeDownloadFilename("../report/2026.csv"))
        assertEquals("download.txt", GenuiCapabilityValidator.sanitizeDownloadFilename("..."))
        assertEquals("text/csv", GenuiCapabilityValidator.resolveDownloadMimeType("report.csv"))
        assertEquals("text/plain", GenuiCapabilityValidator.resolveDownloadMimeType("widget.html"))

        val filled = mutableListOf<String>()
        val openedFiles = mutableListOf<String>()
        val openedSessions = mutableListOf<SessionAppLink>()
        val openedToday = mutableListOf<TodayExternalTarget>()
        val downloads = mutableListOf<Triple<String, String, String>>()
        val toasts = mutableListOf<Pair<String, GenuiToastTone>>()
        val host = GenuiHostActions(
            workspaceId = "ws-1",
            currentUserId = "u1",
            fillPrompt = { filled += it },
            copyText = { true },
            openFile = { openedFiles += it },
            openSession = { openedSessions += it },
            openToday = { openedToday += it },
            downloadText = { f, c, m -> downloads += Triple(f, c, m) },
            showToast = { msg, tone -> toasts += msg to tone },
            copiedLabel = "Copied",
            downloadTooLargeLabel = "Too big",
        )

        GenuiBridge { bundle.readText() }.use { bridge ->
            val source = """
                <Button onClick={() => {
                  lody.fillPrompt("hello draft");
                  lody.copy("clip");
                  lody.openFile("src/Main.kt", { line: 42 });
                  lody.openSession("sess-77");
                  lody.openToday("2026-12-29");
                  lody.downloadText("data.json", "{}");
                  lody.toast("Done", "success");
                }}>Go</Button>
            """.trimIndent()
            val mounted = checkNotNull(bridge.mount("cap#genui.0", source, false))
            val btn = mounted.nodes.single() as GenuiRenderedNode.Element
            val res = bridge.invokeAndMount("cap#genui.0", source, false, checkNotNull(btn.props.genuiFunction("onClick")))
            dispatchGenuiHostEffects(res.effects, host)
        }

        assertEquals(listOf("hello draft"), filled)
        assertEquals(listOf("src/Main.kt:42"), openedFiles)
        assertEquals(listOf("sess-77"), openedSessions.map { it.sessionId })
        assertEquals(listOf("2026-12-29"), openedToday.map { it.anchorDate })
        assertEquals(listOf(Triple("data.json", "{}", "application/json")), downloads)
        assertEquals(listOf("Copied" to GenuiToastTone.Success, "Done" to GenuiToastTone.Success), toasts)

        // Oversized download triggers toast instead of invoking downloadText.
        val oversizedToasts = mutableListOf<String>()
        dispatchGenuiHostEffects(
            effects = listOf(GenuiHostEffect.DownloadText("big.txt", "a".repeat(GenuiCapabilityValidator.MAX_DOWNLOAD_CONTENT_CHARS + 1))),
            host = GenuiHostActions(
                downloadText = { _, _, _ -> error("should not download") },
                showToast = { msg, _ -> oversizedToasts += msg },
                downloadTooLargeLabel = "Too big",
            ),
        )
        assertEquals(listOf("Too big"), oversizedToasts)
    }

    @Test
    fun runsUseIntervalAndSvgPointerObjectArgsThroughQuickJsBridge() = runBlocking {
        GenuiBridge { bundle.readText() }.use { bridge ->
            val timerSource = """
                const [n, setN] = useState(0)
                useInterval(() => setN((v) => v + 1), 100)
                <Text>{`Tick ${'$'}{n}`}</Text>
            """.trimIndent()
            val mounted = checkNotNull(bridge.mount("t#genui.0", timerSource, false))
            assertEquals(listOf(100), mounted.intervals)
            val ticked = bridge.tickInterval("t#genui.0", timerSource, false, mounted.generation, 0)
            assertTrue(ticked.changed)
            assertEquals("Tick 1", checkNotNull(ticked.tree).nodes.single().plainText)

            val svgSource = """
                const [pos, setPos] = useState('none')
                <Column>
                  <Text>{pos}</Text>
                  <svg viewBox="0 0 200 100" onPointerDown={(p) => setPos(`${'$'}{p.x},${'$'}{p.y},${'$'}{p.pressed}`)}>
                    <circle cx="50" cy="50" r="20" />
                  </svg>
                </Column>
            """.trimIndent()
            val svgMounted = checkNotNull(bridge.mount("svg#genui.0", svgSource, false))
            val col = svgMounted.nodes.single() as GenuiRenderedNode.Element
            val svgEl = col.children[1] as GenuiRenderedNode.Element
            val ptrRef = checkNotNull(svgEl.props.genuiFunction("onPointerDown"))
            val updated = bridge.invokeAndMount(
                "svg#genui.0",
                svgSource,
                false,
                ptrRef,
                listOf(svgPointerEventArg(12.5, 48.25, pressed = true)),
            )
            assertTrue(updated.changed)
            assertEquals("12.5,48.25,true", (checkNotNull(updated.tree).nodes.single() as GenuiRenderedNode.Element).children[0].plainText)
        }
    }

    @Test
    fun projectsSvgViewportCoordinatesAndHitTestsTransformedShapes() {
        val proj = SvgViewportProjection(viewBoxX = 0f, viewBoxY = 0f, viewBoxWidth = 200f, viewBoxHeight = 100f)
        // 400x200 canvas -> exact 2x scale, center (200, 100) maps to (100, 50).
        assertEquals(100.0 to 50.0, proj.project(200f, 100f, 400f, 200f))

        val stretched = SvgViewportProjection(0f, 0f, 200f, 100f, preserveAspectRatioNone = true)
        assertEquals(100.0 to 50.0, stretched.project(100f, 100f, 200f, 200f))

        val hBack = GenuiValue.FunctionRef(1, 0)
        val hFront = GenuiValue.FunctionRef(1, 1)
        val hGroup = GenuiValue.FunctionRef(1, 2)
        val svgRoot = GenuiRenderedNode.Element(
            tag = "svg",
            props = mapOf("viewBox" to GenuiValue.Text("0 0 200 200")),
            children = listOf(
                GenuiRenderedNode.Element(
                    tag = "rect",
                    props = mapOf(
                        "x" to GenuiValue.Number(10.0),
                        "y" to GenuiValue.Number(10.0),
                        "width" to GenuiValue.Number(80.0),
                        "height" to GenuiValue.Number(80.0),
                        "onClick" to hBack,
                    ),
                    children = emptyList(),
                ),
                GenuiRenderedNode.Element(
                    tag = "circle",
                    props = mapOf(
                        "cx" to GenuiValue.Number(50.0),
                        "cy" to GenuiValue.Number(50.0),
                        "r" to GenuiValue.Number(15.0),
                        "onClick" to hFront,
                    ),
                    children = emptyList(),
                ),
                GenuiRenderedNode.Element(
                    tag = "g",
                    props = mapOf(
                        "transform" to GenuiValue.Text("translate(100, 100)"),
                        "onClick" to hGroup,
                    ),
                    children = listOf(
                        GenuiRenderedNode.Element(
                            tag = "rect",
                            props = mapOf(
                                "x" to GenuiValue.Number(0.0),
                                "y" to GenuiValue.Number(0.0),
                                "width" to GenuiValue.Number(40.0),
                                "height" to GenuiValue.Number(40.0),
                            ),
                            children = emptyList(),
                        ),
                    ),
                ),
            ),
        )
        val regions = collectSvgHitRegions(svgRoot)
        assertEquals(3, regions.size)
        // Center of overlapping circle hits top-most hFront.
        assertEquals(hFront, hitTestSvgRegions(regions, 50.0, 50.0))
        // Corner of rect outside circle hits hBack.
        assertEquals(hBack, hitTestSvgRegions(regions, 15.0, 15.0))
        // Translated group child at (120, 120) hits inherited hGroup.
        assertEquals(hGroup, hitTestSvgRegions(regions, 120.0, 120.0))
        // Empty space returns null.
        assertNull(hitTestSvgRegions(regions, 195.0, 195.0))
    }

    @Test
    fun tokenizesInlineProgressTagWithLiteralPropsOnly() {
        val segments = GenuiInlineMarkdown.tokenize(
            """Build <Progress value={75} max={100} tone="success" /> and <Progress indeterminate /> complete""",
        )
        assertEquals(5, segments.size)
        val progress = segments[1] as GenuiInlineMarkdown.Segment.InlineProgress
        assertEquals(75.0, progress.value, 0.001)
        assertEquals(100.0, progress.max, 0.001)
        assertEquals(GenuiVisualTone.Success, progress.tone)
        assertFalse(progress.indeterminate)

        val indet = segments[3] as GenuiInlineMarkdown.Segment.InlineProgress
        assertTrue(indet.indeterminate)

        val rejected = GenuiInlineMarkdown.tokenize("""Build <Progress value={x + 1} />""")
        assertTrue(rejected.all { it is GenuiInlineMarkdown.Segment.Plain })
    }
}
