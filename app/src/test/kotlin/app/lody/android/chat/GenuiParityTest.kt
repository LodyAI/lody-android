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
import app.lody.android.home.TodayExternalTargetRoute
import app.lody.android.home.resolveTodayExternalTargetRoute
import app.lody.android.today.TodayDeepLink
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
        // Omitted or non-boolean userActivated defaults to false (fail-closed).
        assertEquals(
            GenuiHtmlBridgeEvent.Capability("copy", listOf("hi"), userActivated = false),
            parseGenuiHtmlBridgeMessage("""{"channel":"lody-genui-html","nonce":"n1","type":"capability","action":"copy","args":["hi"]}""", "n1"),
        )
        assertEquals(
            GenuiHtmlBridgeEvent.Capability("copy", listOf("hi"), userActivated = false),
            parseGenuiHtmlBridgeMessage("""{"channel":"lody-genui-html","nonce":"n1","type":"capability","action":"copy","args":["hi"],"userActivated":"true"}""", "n1"),
        )

        var now = 10_000L
        val gate = GenuiHtmlBridgeGate(nowMs = { now })
        val otherCardGate = GenuiHtmlBridgeGate(nowMs = { now })
        // Rejects calls without native user interaction even when message claims userActivated = true.
        assertNull(gate.accept(GenuiHtmlBridgeEvent.Capability("copy", listOf("hi"), userActivated = true)))
        gate.recordUserInteraction()
        // Interaction on one card never activates a different card.
        assertNull(otherCardGate.accept(GenuiHtmlBridgeEvent.Capability("copy", listOf("hi"), userActivated = true)))
        // Rejects non-user-activated calls even after native interaction.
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
        // Prompt cooldown is 1000 ms, and prompt actions consume native activation until the next interaction.
        now += 500L
        assertEquals(
            GenuiHostEffect.SendPrompt("run"),
            gate.accept(GenuiHtmlBridgeEvent.Capability("sendPrompt", listOf("run"), userActivated = true)),
        )
        now += 1_500L
        assertNull(gate.accept(GenuiHtmlBridgeEvent.Capability("fillPrompt", listOf("stale"), userActivated = true)))
        gate.recordUserInteraction()
        assertEquals(
            GenuiHostEffect.FillPrompt("next"),
            gate.accept(GenuiHtmlBridgeEvent.Capability("fillPrompt", listOf("next"), userActivated = true)),
        )
        // Prompt cooldown still rejects within 1000 ms even with a fresh user interaction.
        now += 600L
        gate.recordUserInteraction()
        assertNull(gate.accept(GenuiHtmlBridgeEvent.Capability("fillPrompt", listOf("too-fast"), userActivated = true)))
        // Lifecycle pause (clearUserInteraction) and window expiry (> 5000 ms) invalidate activation.
        now += 500L
        gate.recordUserInteraction()
        gate.clearUserInteraction()
        assertNull(gate.accept(GenuiHtmlBridgeEvent.Capability("copy", listOf("after-pause"), userActivated = true)))
        gate.recordUserInteraction()
        now += GenuiHtmlConstants.USER_ACTIVATION_WINDOW_MS + 1L
        assertNull(gate.accept(GenuiHtmlBridgeEvent.Capability("copy", listOf("expired"), userActivated = true)))
    }

    @Test
    fun validatesAndDispatchesExpandedLodyCapabilities() = runBlocking {
        assertEquals("src/app.kt:12-20", GenuiCapabilityValidator.resolveOpenFileTarget("src/app.kt", 12, 20))
        // Real ChatScreen openFile consumer resolves line+endLine ranges to the clean file path.
        assertEquals(ChatFileLink("src/main.kt", 12), ChatFileLink.parse("src/main.kt:12-20"))
        assertEquals("src/main.kt", resolveGenuiPreviewFilePath(checkNotNull(GenuiCapabilityValidator.resolveOpenFileTarget("src/main.kt", 12, 20))))
        assertEquals("main.kt", resolveGenuiPreviewFilePath(checkNotNull(GenuiCapabilityValidator.resolveOpenFileTarget("main.kt", 12, 20))))
        assertEquals("/repo/src/main.kt", resolveGenuiPreviewFilePath(checkNotNull(GenuiCapabilityValidator.resolveOpenFileTarget("file:///repo/src/main.kt", 12, 20))))
        assertEquals("src/main.kt", resolveGenuiPreviewFilePath("src/main.kt#L12-L20"))
        assertEquals("src/app.kt:10", GenuiCapabilityValidator.resolveOpenFileTarget("src/app.kt:10", 99, null))
        assertEquals("C:/work/a.kt:3", GenuiCapabilityValidator.resolveOpenFileTarget("C:/work/a.kt", 3, null))
        assertNull(GenuiCapabilityValidator.resolveOpenFileTarget("https://evil.example/x", null, null))
        assertNull(GenuiCapabilityValidator.resolveOpenFileTarget("javascript:alert(1)", null, null))
        assertNull(GenuiCapabilityValidator.resolveOpenFileTarget("bad\u0000path", null, null))

        val resolvedSession = GenuiCapabilityValidator.resolveOpenSessionTarget("sess-9", "ws-1")
        assertNotNull(resolvedSession)
        assertEquals("ws-1", resolvedSession!!.workspace)
        assertEquals("sess-9", resolvedSession.sessionId)
        val crossWsSession = checkNotNull(
            GenuiCapabilityValidator.resolveOpenSessionTarget("lody://session/sess-99?workspace=ws-2", "ws-1"),
        )
        assertEquals("ws-2", crossWsSession.workspace)
        assertEquals("sess-99", crossWsSession.sessionId)
        val tabSession = checkNotNull(
            GenuiCapabilityValidator.resolveOpenSessionTarget("lody://session/root-1?workspace=ws-2&tab=child-3", "ws-1"),
        )
        assertEquals("ws-2", tabSession.workspace)
        assertEquals("child-3", tabSession.sessionId)
        val workspacelessSession = checkNotNull(
            GenuiCapabilityValidator.resolveOpenSessionTarget("lody://session/sess-88", "ws-1"),
        )
        assertEquals("ws-1", workspacelessSession.workspace)
        assertEquals("sess-88", workspacelessSession.sessionId)
        val legacySession = checkNotNull(
            GenuiCapabilityValidator.resolveOpenSessionTarget("session://legacy-7", "ws-1"),
        )
        assertEquals("ws-1", legacySession.workspace)
        assertEquals("legacy-7", legacySession.sessionId)
        assertNull(GenuiCapabilityValidator.resolveOpenSessionTarget("bad session id!", "ws-1"))
        assertNull(GenuiCapabilityValidator.resolveOpenSessionTarget("", "ws-1"))
        assertNull(GenuiCapabilityValidator.resolveOpenSessionTarget("..", "ws-1"))
        assertNull(GenuiCapabilityValidator.resolveOpenSessionTarget("lody://debug", "ws-1"))
        assertNull(GenuiCapabilityValidator.resolveOpenSessionTarget("lody://pair/12345678", "ws-1"))

        assertEquals(
            TodayExternalTarget(ownerUserId = "u1", anchorDate = "2026-12-29", focusNodeId = "3@42", workspaceId = "ws-1").copy(token = 0),
            GenuiCapabilityValidator.resolveOpenTodayTarget(
                GenuiHostEffect.OpenToday(date = "2026-12-29", focus = "3@42"),
                currentWorkspaceId = "ws-1",
                currentUserId = "u1",
            )?.copy(token = 0),
        )
        assertEquals(
            TodayExternalTarget(ownerUserId = "u1", anchorDate = "2026-12-28", focusNodeId = null, workspaceId = "ws-1").copy(token = 0),
            GenuiCapabilityValidator.resolveOpenTodayTarget(
                GenuiHostEffect.OpenToday(target = "2026-12-28"),
                currentWorkspaceId = "ws-1",
                currentUserId = "u1",
            )?.copy(token = 0),
        )
        // Cross-workspace Today deep links preserve workspaceId and route through workspace validation/switching.
        val crossWsTarget = checkNotNull(
            GenuiCapabilityValidator.resolveOpenTodayTarget(
                GenuiHostEffect.OpenToday(target = "lody://today/u2/2026-12-29?workspace=ws-2&focus=5@9"),
                currentWorkspaceId = "ws-1",
                currentUserId = "u1",
            ),
        )
        assertEquals(
            TodayExternalTarget(ownerUserId = "u2", anchorDate = "2026-12-29", focusNodeId = "5@9", workspaceId = "ws-2").copy(token = 0),
            crossWsTarget.copy(token = 0),
        )
        assertEquals(
            TodayExternalTargetRoute.SwitchWorkspace(
                TodayDeepLink(workspaceId = "ws-2", ownerUserId = "u2", date = "2026-12-29", focusNodeId = "5@9"),
            ),
            resolveTodayExternalTargetRoute(crossWsTarget, currentWorkspaceId = "ws-1", availableWorkspaceIds = setOf("ws-1", "ws-2")),
        )
        assertEquals(
            TodayExternalTargetRoute.Unavailable,
            resolveTodayExternalTargetRoute(crossWsTarget, currentWorkspaceId = "ws-1", availableWorkspaceIds = setOf("ws-1")),
        )
        assertTrue(
            resolveTodayExternalTargetRoute(crossWsTarget, currentWorkspaceId = "ws-2", availableWorkspaceIds = setOf("ws-1", "ws-2"))
                is TodayExternalTargetRoute.OpenInCurrent,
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

        // Invalid targets and unsupported hosts surface a danger toast instead of silently failing.
        val openSessionFailureToasts = mutableListOf<Pair<String, GenuiToastTone>>()
        dispatchGenuiHostEffects(
            effects = listOf(
                GenuiHostEffect.OpenSession(""),
                GenuiHostEffect.OpenSession("bad session/id"),
            ),
            host = GenuiHostActions(
                workspaceId = "ws-1",
                openSession = { error("invalid target must not navigate") },
                showToast = { msg, tone -> openSessionFailureToasts += msg to tone },
                sessionUnavailableLabel = "Session unavailable",
            ),
        )
        dispatchGenuiHostEffects(
            effects = listOf(GenuiHostEffect.OpenSession("sess-77")),
            host = GenuiHostActions(
                workspaceId = "ws-1",
                openSession = null,
                showToast = { msg, tone -> openSessionFailureToasts += msg to tone },
                sessionUnavailableLabel = "Session unavailable",
            ),
        )
        assertEquals(
            listOf(
                "Session unavailable" to GenuiToastTone.Danger,
                "Session unavailable" to GenuiToastTone.Danger,
                "Session unavailable" to GenuiToastTone.Danger,
            ),
            openSessionFailureToasts,
        )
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

            // Two equal-period intervals firing with the same generation both execute without starvation.
            val dualSource = """
                const [a, setA] = useState(0)
                const [b, setB] = useState(0)
                useInterval(() => setA((x) => x + 1), 100)
                useInterval(() => setB((x) => x + 1), 100)
                <Text>{`${'$'}{a}/${'$'}{b}`}</Text>
            """.trimIndent()
            val dualMounted = checkNotNull(bridge.mount("dual#genui.0", dualSource, false))
            val first = bridge.tickInterval("dual#genui.0", dualSource, false, dualMounted.generation, 0)
            val second = bridge.tickInterval("dual#genui.0", dualSource, false, dualMounted.generation, 1)
            assertTrue(first.changed)
            assertTrue(second.changed)
            assertEquals("1/1", checkNotNull(second.tree).nodes.single().plainText)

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

        // Path geometry reuse: relative h/v, absolute H/V, polygon interior vs empty bbox corner,
        // paint-order fallthrough, transformed relative paths, and stroked open paths.
        val hUnder = GenuiValue.FunctionRef(2, 0)
        val hTriangle = GenuiValue.FunctionRef(2, 1)
        val hRelPath = GenuiValue.FunctionRef(2, 2)
        val hAbsHvPath = GenuiValue.FunctionRef(2, 3)
        val hTransformedPath = GenuiValue.FunctionRef(2, 4)
        val hStrokedOpen = GenuiValue.FunctionRef(2, 5)
        val pathSvg = GenuiRenderedNode.Element(
            tag = "svg",
            props = mapOf("viewBox" to GenuiValue.Text("0 0 300 300")),
            children = listOf(
                GenuiRenderedNode.Element(
                    tag = "rect",
                    props = mapOf(
                        "x" to GenuiValue.Number(0.0),
                        "y" to GenuiValue.Number(0.0),
                        "width" to GenuiValue.Number(100.0),
                        "height" to GenuiValue.Number(100.0),
                        "onClick" to hUnder,
                    ),
                    children = emptyList(),
                ),
                GenuiRenderedNode.Element(
                    tag = "polygon",
                    props = mapOf(
                        "points" to GenuiValue.Text("0,0 100,0 0,100"),
                        "onClick" to hTriangle,
                    ),
                    children = emptyList(),
                ),
                GenuiRenderedNode.Element(
                    tag = "path",
                    props = mapOf(
                        "d" to GenuiValue.Text("M100 100 h40 v40 h-40 z"),
                        "onClick" to hRelPath,
                    ),
                    children = emptyList(),
                ),
                GenuiRenderedNode.Element(
                    tag = "path",
                    props = mapOf(
                        "d" to GenuiValue.Text("M160 10 H240 V50 H160 Z"),
                        "onClick" to hAbsHvPath,
                    ),
                    children = emptyList(),
                ),
                GenuiRenderedNode.Element(
                    tag = "g",
                    props = mapOf(
                        "transform" to GenuiValue.Text("translate(200, 120) rotate(90)"),
                        "onClick" to hTransformedPath,
                    ),
                    children = listOf(
                        GenuiRenderedNode.Element(
                            tag = "path",
                            props = mapOf("d" to GenuiValue.Text("M0 0 h40 v20 h-40 z")),
                            children = emptyList(),
                        ),
                    ),
                ),
                GenuiRenderedNode.Element(
                    tag = "path",
                    props = mapOf(
                        "d" to GenuiValue.Text("M10 200 l40 0 v40"),
                        "fill" to GenuiValue.Text("none"),
                        "stroke" to GenuiValue.Text("#ff0000"),
                        "stroke-width" to GenuiValue.Number(4.0),
                        "onClick" to hStrokedOpen,
                    ),
                    children = emptyList(),
                ),
            ),
        )
        val pathRegions = collectSvgHitRegions(pathSvg)
        assertEquals(6, pathRegions.size)
        // Inside triangle hits top-most triangle; empty corner of triangle bbox falls through to hUnder.
        assertEquals(hTriangle, hitTestSvgRegions(pathRegions, 20.0, 20.0))
        assertEquals(hUnder, hitTestSvgRegions(pathRegions, 85.0, 85.0))
        // Relative h/v square [100..140, 100..140] hits center and misses outside.
        assertEquals(hRelPath, hitTestSvgRegions(pathRegions, 120.0, 120.0))
        assertNull(hitTestSvgRegions(pathRegions, 150.0, 120.0))
        // Absolute H/V rect [160..240, 10..50] hits center and misses below.
        assertEquals(hAbsHvPath, hitTestSvgRegions(pathRegions, 200.0, 30.0))
        assertNull(hitTestSvgRegions(pathRegions, 200.0, 65.0))
        // Translated + rotated 90deg CW rect: local (0..40, 0..20) maps to (180..200, 120..160).
        assertEquals(hTransformedPath, hitTestSvgRegions(pathRegions, 190.0, 140.0))
        assertNull(hitTestSvgRegions(pathRegions, 220.0, 130.0))
        // Stroked open path hits on horizontal & vertical segments, misses enclosed empty area.
        assertEquals(hStrokedOpen, hitTestSvgRegions(pathRegions, 30.0, 200.0))
        assertEquals(hStrokedOpen, hitTestSvgRegions(pathRegions, 50.0, 220.0))
        assertNull(hitTestSvgRegions(pathRegions, 20.0, 230.0))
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
