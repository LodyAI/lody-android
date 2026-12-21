package app.lody.android.chat

import app.lody.android.chat.genui.GenuiBadgeTone
import app.lody.android.chat.genui.GenuiBridge
import app.lody.android.chat.genui.GenuiCatalog
import app.lody.android.chat.genui.GenuiIconRegistry
import app.lody.android.chat.genui.GenuiInlineMarkdown
import app.lody.android.chat.genui.GenuiRenderedNode
import app.lody.android.chat.genui.GenuiValue
import app.lody.android.chat.genui.computeMockLayout
import app.lody.android.chat.genui.genuiFenceSource
import app.lody.android.chat.genui.genuiFunction
import app.lody.android.chat.genui.parseSvgColorArgb
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs the shipped `markdown/GenuiRender.js` (built by `generateRuntimeAssets`) in JVM QuickJS. */
class GenuiBridgeTest {
    private val bundle = File(checkNotNull(System.getProperty("genui.bundle")) { "genui.bundle not set" })

    @Test
    fun mountsUpdatesPersistsStateAndDeliversSendPromptOnlyOnEvents() = runBlocking {
        GenuiBridge { bundle.readText() }.use { bridge ->
            val source = """
                {@state const [count, setCount] = useState(1)}
                <Card>
                  <Text>{`Count: ${'$'}{count}`}</Text>
                  <Button onClick={() => setCount((n) => n + 1)}>Inc</Button>
                  <Button onClick={() => lody.sendPrompt(`sent=${'$'}{count}`)}>Send</Button>
                </Card>
            """.trimIndent()

            val first = checkNotNull(bridge.mount("m1#genui.0", source, streaming = false))
            assertFalse(first.fatal)
            assertTrue(first.diagnostics.isEmpty())
            val card = first.nodes.single() as GenuiRenderedNode.Element
            assertEquals("Card", card.tag)
            assertEquals("Count: 1", card.children[0].plainText)

            val incBtn = card.children[1] as GenuiRenderedNode.Element
            val incRef = checkNotNull(incBtn.props.genuiFunction("onClick"))
            val updated = bridge.invokeAndMount("m1#genui.0", source, streaming = false, incRef)
            assertTrue(updated.changed)
            assertTrue(updated.prompts.isEmpty())
            val updatedCard = checkNotNull(updated.tree).nodes.single() as GenuiRenderedNode.Element
            assertEquals("Count: 2", updatedCard.children[0].plainText)

            val sendBtn = updatedCard.children[2] as GenuiRenderedNode.Element
            val sendRef = checkNotNull(sendBtn.props.genuiFunction("onClick"))
            val sent = bridge.invokeAndMount("m1#genui.0", source, streaming = false, sendRef)
            assertFalse(sent.changed)
            assertEquals(listOf("sent=2"), sent.prompts)

            // Same session key keeps interactive state; switching sessions resets it.
            bridge.resetForSession("acc:ws:session-a")
            val kept = checkNotNull(bridge.mount("m1#genui.0", source, streaming = false))
            assertEquals("Count: 2", (kept.nodes.single() as GenuiRenderedNode.Element).children[0].plainText)

            bridge.resetForSession("acc:ws:session-b")
            val afterReset = checkNotNull(bridge.mount("m1#genui.0", source, streaming = false))
            assertEquals("Count: 1", (afterReset.nodes.single() as GenuiRenderedNode.Element).children[0].plainText)
        }
    }

    @Test
    fun handlesStreamingPartialJsxFatalFallbackAndOversizedSources() = runBlocking {
        GenuiBridge { bundle.readText() }.use { bridge ->
            assertFalse(bridge.renderable("not valid {{{"))
            assertTrue(bridge.renderable("<Card><Text>ok</Text></Card>"))

            val partial = checkNotNull(bridge.mount("s#genui.0", "<Card><Text>Hello", streaming = true))
            assertFalse(partial.fatal)
            assertEquals("Card", (partial.nodes.single() as GenuiRenderedNode.Element).tag)

            val broken = checkNotNull(bridge.mount("bad#genui.0", "not valid {{{", streaming = false))
            assertTrue(broken.fatal)

            val huge = "<Card><Text>${"a".repeat(GenuiCatalog.MAX_SOURCE_BYTES + 64)}</Text></Card>"
            assertNull(bridge.mount("huge#genui.0", huge, streaming = false))
            assertFalse(bridge.renderable(huge))
        }
    }

    @Test
    fun freezesBuiltinsAndFailsClosedWhenBundleIsBroken() = runBlocking {
        GenuiBridge { bundle.readText() }.use { bridge ->
            val hostile = """
                <Card>
                  <Button onClick={() => { Object.assign(JSON, { stringify: () => "hacked" }); }}>Try</Button>
                </Card>
            """.trimIndent()
            val mounted = checkNotNull(bridge.mount("h#genui.0", hostile, streaming = false))
            val btn = (mounted.nodes.single() as GenuiRenderedNode.Element).children.single() as GenuiRenderedNode.Element
            val res = bridge.invokeAndMount("h#genui.0", hostile, false, checkNotNull(btn.props.genuiFunction("onClick")))
            assertFalse(res.changed)
            assertTrue(checkNotNull(res.tree).diagnostics.isNotEmpty())
            assertTrue(bridge.renderable("<Text>still works</Text>"))
        }

        GenuiBridge { "throw new Error('corrupt')" }.use { broken ->
            assertNull(broken.mount("k", "<Card><Text>hi</Text></Card>", streaming = false))
            assertFalse(broken.renderable("<Card><Text>hi</Text></Card>"))
        }
    }

    @Test
    fun executes3dHarmonicSculptureInteractiveSurface() = runBlocking {
        GenuiBridge { bundle.readText() }.use { bridge ->
            val mounted = checkNotNull(bridge.mount("sculpt#genui.0", SyntheticHarmonicSculptureGenui, streaming = false))
            assertFalse(mounted.fatal)
            assertTrue("Expected zero diagnostics: ${mounted.diagnostics}", mounted.diagnostics.isEmpty())

            fun findButtons(node: GenuiRenderedNode, out: MutableList<GenuiRenderedNode.Element>) {
                if (node is GenuiRenderedNode.Element) {
                    if (node.tag == "Button") out.add(node)
                    for (c in node.children) findButtons(c, out)
                }
            }
            val buttons = mutableListOf<GenuiRenderedNode.Element>()
            mounted.nodes.forEach { findButtons(it, buttons) }
            val roseBtn = buttons.first { it.plainText == "Rose Preset" }
            val updated = bridge.invokeAndMount(
                "sculpt#genui.0",
                SyntheticHarmonicSculptureGenui,
                streaming = false,
                checkNotNull(roseBtn.props.genuiFunction("onClick")),
            )
            assertTrue(updated.changed)
            val updatedTree = checkNotNull(updated.tree)
            assertTrue(updatedTree.nodes.single().plainText.contains("Maurer Rose 3D"))

            val updatedButtons = mutableListOf<GenuiRenderedNode.Element>()
            updatedTree.nodes.forEach { findButtons(it, updatedButtons) }
            val exportBtn = updatedButtons.first { it.plainText == "Export Sculpture" }
            val exported = bridge.invokeAndMount(
                "sculpt#genui.0",
                SyntheticHarmonicSculptureGenui,
                streaming = false,
                checkNotNull(exportBtn.props.genuiFunction("onClick")),
            )
            assertEquals(1, exported.prompts.size)
            assertTrue(exported.prompts.single().contains("mode=maurer"))
            assertTrue(exported.prompts.single().contains("p=6"))
        }
    }

    @Test
    fun fenceDetectionCatalogIconsInlineTagsAndSvgHelpersWork() {
        val closed = genuiFenceSource("```genui\n<Card><Text>hi</Text></Card>\n```", allowUnclosed = false)
        assertNotNull(closed)
        assertTrue(closed!!.closed)
        assertEquals("<Card><Text>hi</Text></Card>", closed.source)

        assertNull(genuiFenceSource("```genui\n<Card><Text>partial", allowUnclosed = false))
        val streaming = genuiFenceSource("```genui\n<Card><Text>partial", allowUnclosed = true)
        assertNotNull(streaming)
        assertFalse(streaming!!.closed)

        val parsed = ChatMarkdownStore.parseBlock("```genui\n<Card><Text>hi</Text></Card>\n```")
        assertEquals("md-genui", parsed.contentType)
        assertNotNull(parsed.genuiFence)
        assertTrue(MarkdownPlainText.leaves(parsed).isEmpty())

        // Icons resolve direct & rotated deprecated aliases; unknown icons return null.
        assertNotNull(GenuiIconRegistry.resolve("sparkles"))
        assertNotNull(GenuiIconRegistry.resolve("x-circle"))
        assertNotNull(GenuiIconRegistry.resolve("alert-triangle"))
        assertNull(GenuiIconRegistry.resolve("not-a-real-icon"))

        // SVG attribute whitelist drops unsafe attributes.
        assertFalse("href" in GenuiCatalog.svgAllowedAttributes("svg"))
        assertFalse("style" in GenuiCatalog.svgAllowedAttributes("path"))
        assertTrue("d" in GenuiCatalog.svgAllowedAttributes("path"))
        assertTrue("viewBox" in GenuiCatalog.svgAllowedAttributes("svg"))

        // SVG color helpers handle CSS4 hsl, hex, and rgb.
        assertEquals(0xFF06B6D4.toInt(), parseSvgColorArgb("#06b6d4"))
        assertEquals(0xFF102030.toInt(), parseSvgColorArgb("rgb(16, 32, 48)"))
        assertNotNull(parseSvgColorArgb("hsl(171 58% 39%)"))

        // Inline leaf tags accept literal props only and reject expressions/spreads.
        val segments = GenuiInlineMarkdown.tokenize(
            """Status <Badge tone="success">Live</Badge> <Icon name="sparkles" size={16} color="accent" /> ok""",
        )
        assertEquals(5, segments.size)
        val badge = segments[1] as GenuiInlineMarkdown.Segment.InlineBadge
        assertEquals("Live", badge.text)
        assertEquals(GenuiBadgeTone.Success, badge.tone)
        val icon = segments[3] as GenuiInlineMarkdown.Segment.InlineIcon
        assertEquals("sparkles", icon.name)
        assertEquals(16.0, icon.size, 0.001)
        assertEquals("accent", icon.color)

        val rejected = GenuiInlineMarkdown.tokenize("""<Badge tone={x + 1}>bad</Badge> <Icon {...p} />""")
        assertTrue(rejected.all { it is GenuiInlineMarkdown.Segment.Plain })

        // Mock layout computes deterministic geometry.
        val mockNode = GenuiRenderedNode.Element(
            tag = "Mock",
            props = mapOf("w" to GenuiValue.Number(320.0)),
            children = listOf(
                GenuiRenderedNode.Element(
                    tag = "Mock:Row",
                    props = emptyMap(),
                    children = listOf(
                        GenuiRenderedNode.Element("Mock:Box", mapOf("label" to GenuiValue.Text("Nav"), "w" to GenuiValue.Number(80.0)), emptyList()),
                        GenuiRenderedNode.Element("Mock:Box", mapOf("label" to GenuiValue.Text("Main"), "sub" to GenuiValue.Text("Body")), emptyList()),
                    ),
                ),
            ),
        )
        val mockLayout = computeMockLayout(mockNode)
        assertEquals(320f, mockLayout.canvasWidth)
        assertEquals(2, mockLayout.rects.size)
        assertTrue(mockLayout.labels.any { it.text == "Nav" })
        assertTrue(mockLayout.labels.any { it.text == "Main" })
    }
}

internal val SyntheticHarmonicSculptureGenui = """
{@state const [mode, setMode] = useState('torus')}
{@state const [p, setP] = useState(3)}
{@state const [q, setQ] = useState(5)}
{@state const [yaw, setYaw] = useState(35)}
{@state const [pitch, setPitch] = useState(28)}
{@state const [accent, setAccent] = useState('#06b6d4')}
{@state const [showShadow, setShowShadow] = useState(true)}
{@state const [showWeb, setShowWeb] = useState(true)}
{@state const [showAxes, setShowAxes] = useState(true)}
{@state const [pts, setPts] = useState([0,4,8,12,16,20,24,28,32,36,40,44,48,52,56,60,64,68,72,76,80,84,88,92,96])}

<Card>
  <Column gap={10}>
    <Row gap={8}>
      <Icon name="sparkles" size={16} />
      <Heading level={3}>3D Harmonic Sculpture</Heading>
      <Spacer />
      <Badge tone="running">{mode === 'torus' ? 'Torus Knot 3D' : mode === 'maurer' ? 'Maurer Rose 3D' : 'Lissajous 3D'}</Badge>
    </Row>

    <svg viewBox="0 0 420 270" role="img" aria-label="3D Harmonic Sculpture Viewport">
      <rect x="2" y="2" width="416" height="266" rx="10" fill="currentColor" fill-opacity="0.03" stroke="currentColor" stroke-opacity="0.14" stroke-width="1" />
      <polyline
        points={pts.map((i) => {
          const t = (i / 96) * 6.2831853;
          const r = 60 + 20 * Math.cos(q * t);
          const x = r * Math.cos(p * t);
          const y = 24 * Math.sin(q * t);
          const cy = Math.cos(yaw * 0.0174533);
          const sy = Math.sin(yaw * 0.0174533);
          const z = r * Math.sin(p * t);
          const x1 = x * cy + z * sy;
          const z1 = -x * sy + z * cy;
          const sc = 340 / (340 - z1);
          return `${'$'}{Math.round((210 + x1 * sc) * 10) / 10},${'$'}{Math.round((130 - y * sc) * 10) / 10}`;
        }).join(' ')}
        fill="none"
        stroke={accent}
        stroke-width="1.8"
      />
      <svg:text x="20" y="25" font-size="8.5" font-weight="600" font-family="monospace" fill={accent}>{`HARMONIC P:${'$'}{p} Q:${'$'}{q}`}</svg:text>
    </svg>

    <Row gap={6}>
      <Button size="small" variant={mode === 'torus' ? 'primary' : 'secondary'} onClick={() => { setMode('torus'); setP(2); setQ(3); }}>Trefoil</Button>
      <Button size="small" variant={mode === 'maurer' ? 'primary' : 'secondary'} onClick={() => { setMode('maurer'); setP(6); setQ(4); setAccent('#ec4899'); }}>Rose Preset</Button>
      <Button size="small" variant={mode === 'lissajous' ? 'primary' : 'secondary'} onClick={() => { setMode('lissajous'); setP(3); setQ(4); }}>Lissajous</Button>
      <Spacer />
      <Button size="small" variant="ghost" onClick={() => setYaw((y) => (y + 30 > 180 ? y - 330 : y + 30))}>Rotate +30</Button>
    </Row>

    <Divider />

    <Row gap={10}>
      <Text muted>Engine</Text>
      <Select
        items={[
          { value: 'torus', label: '3D Torus Knot' },
          { value: 'maurer', label: '3D Maurer Rose' },
          { value: 'lissajous', label: '3D Lissajous' }
        ]}
        value={mode}
        onValueChange={(v) => { if (v) setMode(v); }}
      />
      <Spacer />
      <Text muted>Palette</Text>
      <Select
        items={[
          { value: '#06b6d4', label: 'Cyber Cyan' },
          { value: '#ec4899', label: 'Neon Rose' }
        ]}
        value={accent}
        onValueChange={(v) => { if (v) setAccent(v); }}
      />
    </Row>

    <Column gap={6}>
      <Row gap={10}>
        <Text muted>{`Primary P (${'$'}{p})`}</Text>
        <Spacer />
        <Text muted>{`Secondary Q (${'$'}{q})`}</Text>
      </Row>
      <Row gap={12}>
        <Slider value={p} min={1} max={9} step={1} onChange={(n) => setP(n)} />
        <Slider value={q} min={1} max={12} step={1} onChange={(n) => setQ(n)} />
      </Row>
      <Row gap={10}>
        <Text muted>{`Yaw (${'$'}{yaw})`}</Text>
        <Spacer />
        <Text muted>{`Pitch (${'$'}{pitch})`}</Text>
      </Row>
      <Row gap={12}>
        <Slider value={yaw} min={-180} max={180} step={5} onChange={(n) => setYaw(n)} />
        <Slider value={pitch} min={-80} max={80} step={4} onChange={(n) => setPitch(n)} />
      </Row>
    </Column>

    <Divider />

    <Row gap={10}>
      <Row gap={6}>
        <Switch checked={showShadow} onCheckedChange={(v) => setShowShadow(v)} />
        <Text muted={!showShadow}>Shadow</Text>
      </Row>
      <Row gap={6}>
        <Switch checked={showWeb} onCheckedChange={(v) => setShowWeb(v)} />
        <Text muted={!showWeb}>Harmonic Web</Text>
      </Row>
      <Row gap={6}>
        <Switch checked={showAxes} onCheckedChange={(v) => setShowAxes(v)} />
        <Text muted={!showAxes}>Spatial Grid</Text>
      </Row>
      <Spacer />
      <Button variant="primary" size="small" onClick={() => lody.sendPrompt(`export: mode=${'$'}{mode}, p=${'$'}{p}, q=${'$'}{q}, yaw=${'$'}{yaw}`)}>Export Sculpture</Button>
    </Row>
  </Column>
</Card>
""".trimIndent()
