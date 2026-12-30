package app.lody.android.chat

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.lody.android.chat.genui.GenuiBridge
import app.lody.android.chat.genui.GenuiBlock
import app.lody.android.chat.genui.GenuiDiagnostic
import app.lody.android.chat.genui.GenuiErrorView
import app.lody.android.chat.genui.GenuiHtmlActiveRegistry
import app.lody.android.chat.genui.GenuiHtmlBlock
import app.lody.android.chat.genui.LocalGenuiBridge
import app.lody.android.chat.genui.LocalGenuiSendPrompt
import app.lody.android.chat.genui.parseSvgPath
import app.lody.android.designsystem.LodyTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w412dp-h915dp-xxhdpi")
class GenuiSurfaceUiTest {
    @get:Rule val compose = createComposeRule()

    private val bundle = File(checkNotNull(System.getProperty("genui.bundle")) { "genui.bundle not set" })

    @Test
    fun renders3dHarmonicSculptureAtPhoneWidthWithoutCollapseAndHandlesInteractions() {
        val bridge = GenuiBridge { bundle.readText() }
        val sentPrompts = mutableListOf<String>()

        try {
            compose.setContent {
                LodyTheme(darkTheme = false) {
                    CompositionLocalProvider(
                        LocalGenuiBridge provides bridge,
                        LocalGenuiSendPrompt provides { sentPrompts += it },
                    ) {
                        SelectionContainer {
                            Box(
                                Modifier
                                    .width(360.dp)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                GenuiBlock(
                                    surfaceId = "ui-sculpt#genui.0",
                                    source = SyntheticHarmonicSculptureGenui,
                                    streaming = false,
                                ) {
                                    androidx.compose.material3.Text("FALLBACK")
                                }
                            }
                        }
                    }
                }
            }

            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("3D Harmonic Sculpture")).fetchSemanticsNodes().isNotEmpty()
            }

            // Surface and SVG viewport render with healthy non-collapsed dimensions inside 360 dp.
            val surfaceBounds = compose.onNodeWithTag("genui-surface").getUnclippedBoundsInRoot()
            assertTrue("Expected full surface width, got ${surfaceBounds.right - surfaceBounds.left}", surfaceBounds.right - surfaceBounds.left >= 340.dp)
            assertTrue("Expected full surface height, got ${surfaceBounds.bottom - surfaceBounds.top}", surfaceBounds.bottom - surfaceBounds.top >= 420.dp)

            val svgBounds = compose.onNodeWithContentDescription("3D Harmonic Sculpture Viewport").getUnclippedBoundsInRoot()
            assertTrue("Expected wide SVG viewport, got ${svgBounds.right - svgBounds.left}", svgBounds.right - svgBounds.left >= 300.dp)
            assertTrue("Expected proportional SVG height, got ${svgBounds.bottom - svgBounds.top}", svgBounds.bottom - svgBounds.top >= 180.dp)

            // Every control group stays strictly inside the 360 dp host width without clipping or collapse.
            for (label in listOf("3D Harmonic Sculpture", "Torus Knot 3D", "Rose Preset", "3D Torus Knot", "Shadow", "Harmonic Web", "Spatial Grid", "Export Sculpture")) {
                val bounds = compose.onNodeWithText(label).getUnclippedBoundsInRoot()
                assertTrue("Expected positive width for $label", bounds.right - bounds.left > 16.dp)
                assertTrue("Expected $label left >= 0, got ${bounds.left}", bounds.left >= 0.dp)
                assertTrue("Expected $label right <= 360.dp, got ${bounds.right}", bounds.right <= 362.dp)
            }

            // Clicking a preset button updates live state and badge text inside SelectionContainer.
            compose.onNodeWithText("Rose Preset").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("Maurer Rose 3D")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Maurer Rose 3D").assertIsDisplayed()

            // Clicking Export sends the prompt through LocalGenuiSendPrompt.
            compose.onNodeWithText("Export Sculpture").performClick()
            compose.waitUntil(5_000) { sentPrompts.isNotEmpty() }
            assertEquals(1, sentPrompts.size)
            assertTrue(sentPrompts.single().contains("mode=maurer, p=6, q=4"))

            // Verify Select label stays on the same line as its Select control when wrapping after Spacer.
            val paletteLabelBounds = compose.onNodeWithText("Palette").getUnclippedBoundsInRoot()
            val paletteSelectBounds = compose.onNodeWithText("Neon Rose").getUnclippedBoundsInRoot()
            val verticalDelta = kotlin.math.abs((paletteLabelBounds.top - paletteSelectBounds.top).value)
            assertTrue("Expected Palette label and Select on the same wrapped line, delta=$verticalDelta dp", verticalDelta < 16f)
        } finally {
            bridge.close()
        }
    }

    @Test
    fun preservesLeadingAndTrailingProseAroundInlineGenuiBadgeAndIcon() {
        compose.setContent {
            LodyTheme(darkTheme = false) {
                val colors = LodyTheme.colors
                val inlineMap = LinkedHashMap<String, androidx.compose.foundation.text.InlineTextContent>()
                val annotated = androidx.compose.ui.text.buildAnnotatedString {
                    app.lody.android.chat.genui.GenuiInlineMarkdown.appendTokenized(
                        builder = this,
                        text = """Status: <Badge tone="success">Ready</Badge> <Icon name="sparkles" size={16} color="accent" /> done.""",
                        colors = colors,
                        inlineContent = inlineMap,
                        idPrefix = "test-inline",
                    )
                }
                Box(Modifier.width(360.dp)) {
                    androidx.compose.material3.Text(text = annotated, inlineContent = inlineMap)
                }
            }
        }
        compose.onNodeWithText("Status:", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Ready", substring = true).assertIsDisplayed()
        compose.onNodeWithText("done.", substring = true).assertIsDisplayed()
    }

    @Test
    fun rendersVisualCatalogControlsAndFallsBackForInvalidSettledFence() {
        val bridge = GenuiBridge { bundle.readText() }
        val catalogSource = """
            {@state const [tab, setTab] = useState('overview')}
            {@state const [choice, setChoice] = useState('fast')}
            <Column gap={10}>
              <Grid cols={2} gap={8}>
                <Stat label="Latency" value="18 ms" tone="success" progress={82} />
                <Stat label="Errors" value="0" tone="neutral" caption="Last 24h" />
              </Grid>
              <Alert tone="warning" title="Heads up"><Text>Preview mode active</Text></Alert>
              <Tabs value={tab} onValueChange={(v) => setTab(v)}>
                <Tabs:Panel value="overview" label="Overview">
                  <BarChart
                    title="Throughput"
                    items={[{ label: 'Build', value: 78 }, { label: 'Test', value: 92 }]}
                    unit="%"
                  />
                </Tabs:Panel>
                <Tabs:Panel value="flow" label="Pipeline">
                  <Flow title="Release">
                    <Flow:Node title="Compile" />
                    <Flow:Arrow label="pass" />
                    <Flow:Node title="Deploy" tone="success" variant="tinted" />
                  </Flow>
                </Tabs:Panel>
              </Tabs>
              <Row gap={8}>
                <Select
                  items={[{ value: 'fast', label: 'Fast Mode' }, { value: 'deep', label: 'Deep Mode' }]}
                  value={choice}
                  onValueChange={(v) => setChoice(v)}
                />
                <Badge tone="running">{choice}</Badge>
              </Row>
              <Mock w={280}>
                <Mock:Row>
                  <Mock:Box label="Sidebar" w={80} />
                  <Mock:Box label="Canvas" sub="Preview" />
                </Mock:Row>
              </Mock>
              <UnknownWrapper><Text>Preserved child</Text></UnknownWrapper>
            </Column>
        """.trimIndent()

        try {
            compose.setContent {
                LodyTheme(darkTheme = true) {
                    CompositionLocalProvider(LocalGenuiBridge provides bridge) {
                        Box(Modifier.width(360.dp).verticalScroll(rememberScrollState())) {
                            androidx.compose.foundation.layout.Column {
                                GenuiBlock(
                                    surfaceId = "catalog#genui.0",
                                    source = catalogSource,
                                    streaming = false,
                                ) {
                                    androidx.compose.material3.Text("UNEXPECTED_FALLBACK")
                                }
                                GenuiBlock(
                                    surfaceId = "broken#genui.0",
                                    source = "not valid {{{",
                                    streaming = false,
                                ) {
                                    androidx.compose.material3.Text("SETTLED_CODE_FALLBACK")
                                }
                            }
                        }
                    }
                }
            }

            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("Latency")).fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodes(hasText("SETTLED_CODE_FALLBACK")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("18 ms").assertIsDisplayed()
            compose.onNodeWithText("Heads up").assertIsDisplayed()
            compose.onNodeWithText("Throughput").assertIsDisplayed()
            compose.onNodeWithText("Preserved child").assertIsDisplayed()
            compose.onNodeWithText("<UnknownWrapper>").assertIsDisplayed()
            compose.onNodeWithText("SETTLED_CODE_FALLBACK").assertIsDisplayed()

            // Switch tabs and verify Flow panel mounts.
            compose.onNodeWithText("Pipeline").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("Compile")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Deploy").assertIsDisplayed()
            org.junit.Assert.assertNotNull(parseSvgPath("M 10 10 L 40 10 A 15 15 0 0 1 55 25 Z"))
        } finally {
            bridge.close()
        }
    }

    @Test
    fun rendersFullWebCatalogParityComponentsLocalFunctionsAndUnifiedControls() {
        val bridge = GenuiBridge { bundle.readText() }
        val source = """
            const PLANS = [
              { value: 'starter', label: 'Starter', price: 24 },
              { value: 'pro', label: 'Pro', price: 68 },
            ]
            const [plan, setPlan] = useState('starter')
            const [seats, setSeats] = useState(4)
            const [annual, setAnnual] = useState(false)
            function PlanPill({ item }) {
              return <Badge tone={item.value === plan ? 'success' : 'neutral'}>{item.label}</Badge>
            }
            <Card title="Parity Workbench">
              <Column gap={10}>
                <Row gap={8}>
                  <SegmentedControl value={plan} onChange={setPlan} options={PLANS} />
                  {PLANS.map((p) => <PlanPill key={p.value} item={p} />)}
                </Row>
                <NumberField label="Seats" value={seats} min={1} max={20} onChange={setSeats} />
                <Switch checked={annual} onChange={setAnnual}>Annual billing</Switch>
                <RadioGroup
                  label="Tier"
                  value={plan}
                  onChange={setPlan}
                  options={PLANS}
                />
                <Chart
                  type="bar"
                  title="Cost Breakdown"
                  xKey="name"
                  series={[{ dataKey: 'cost', label: 'Cost', valuePrefix: '$' }]}
                  data={PLANS.map((p) => ({ name: p.label, cost: p.price * seats }))}
                />
                <Table compact caption="Pricing summary">
                  <Table:Row header>
                    <Table:Cell>Tier</Table:Cell>
                    <Table:Cell align="end">Total</Table:Cell>
                  </Table:Row>
                  {PLANS.map((p) => (
                    <Table:Row key={p.value} selected={p.value === plan} onClick={() => setPlan(p.value)}>
                      <Table:Cell><Text weight="medium">{p.label}</Text></Table:Cell>
                      <Table:Cell align="end"><Text tabular>{'$' + (p.price * seats)}</Text></Table:Cell>
                    </Table:Row>
                  ))}
                </Table>
                <Accordion defaultValue="faq">
                  <Accordion:Item value="faq" title="Details">
                    <List marker="number">
                      <List:Item><Text>Item <Span weight="semibold" tone="accent">one</Span></Text></List:Item>
                    </List>
                  </Accordion:Item>
                </Accordion>
                <CodeBlock language="ts" title="Snippet" code="const x = 1" />
                <Diff title="Draft" before="old value" after="new value" />
                <Link href="https://lody.ai">Docs</Link>
                <Textarea label="Notes" value="hello" placeholder="Write..." onChange={() => {}} />
                <svg viewBox="0 0 100 40" width="100" height="40">
                  <defs>
                    <linearGradient id="g1" x1="0%" y1="0%" x2="100%" y2="0%">
                      <stop offset="0%" stop-color="#3b82f6" />
                      <stop offset="100%" stop-color="#10b981" />
                    </linearGradient>
                  </defs>
                  <rect x="0" y="0" width="100" height="40" fill="url(#g1)" />
                </svg>
              </Column>
            </Card>
        """.trimIndent()

        try {
            compose.setContent {
                LodyTheme(darkTheme = false) {
                    CompositionLocalProvider(LocalGenuiBridge provides bridge) {
                        Box(Modifier.width(360.dp).verticalScroll(rememberScrollState())) {
                            GenuiBlock(
                                surfaceId = "parity#genui.0",
                                source = source,
                                streaming = false,
                            ) {
                                androidx.compose.material3.Text("UNEXPECTED_FALLBACK")
                            }
                        }
                    }
                }
            }

            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("Parity Workbench")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Cost Breakdown").assertIsDisplayed()
            compose.onNodeWithText("Pricing summary").assertIsDisplayed()
            compose.onNodeWithText("Details").assertIsDisplayed()
            compose.onNodeWithText("Snippet").assertIsDisplayed()
            compose.onNodeWithText("const x = 1").assertIsDisplayed()
            compose.onNodeWithText("Draft").assertIsDisplayed()
            compose.onNodeWithText("Docs").assertIsDisplayed()
            compose.onNodeWithText("Annual billing").assertIsDisplayed()
            // No unknown placeholder tags for any standard component or local component.
            for (tag in listOf("<PlanPill>", "<SegmentedControl>", "<Chart>", "<Table>", "<Accordion>", "<CodeBlock>", "<Diff>", "<Link>", "<NumberField>", "<Textarea>", "<RadioGroup>", "<List>", "<Span>")) {
                assertTrue("Unexpected unknown placeholder $tag", compose.onAllNodes(hasText(tag)).fetchSemanticsNodes().isEmpty())
            }

            // Clicking "+" on NumberField increments seats from 4 to 5 and updates derived table total ($24 * 5 = $120).
            compose.onNode(hasText("+") and hasClickAction()).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("$120")).fetchSemanticsNodes().isNotEmpty()
            }
        } finally {
            bridge.close()
        }
    }

    @Test
    fun rendersGenuiHtmlCardStatesErrorCardAndInlineProgress() {
        val registry = GenuiHtmlActiveRegistry(maxActive = 1)
        compose.setContent {
            LodyTheme(darkTheme = false) {
                val colors = LodyTheme.colors
                val inlineMap = LinkedHashMap<String, androidx.compose.foundation.text.InlineTextContent>()
                val annotated = androidx.compose.ui.text.buildAnnotatedString {
                    app.lody.android.chat.genui.GenuiInlineMarkdown.appendTokenized(
                        builder = this,
                        text = """Progress: <Progress value={60} max={100} tone="success" /> done.""",
                        colors = colors,
                        inlineContent = inlineMap,
                        idPrefix = "test-progress",
                    )
                }
                Box(Modifier.width(360.dp).verticalScroll(rememberScrollState())) {
                    androidx.compose.foundation.layout.Column {
                        androidx.compose.material3.Text(text = annotated, inlineContent = inlineMap)
                        GenuiHtmlBlock(
                            surfaceId = "html-stream#0",
                            source = "<title>Physics Lab</title>\n<canvas></canvas>",
                            streaming = true,
                            registry = registry,
                        ) {
                            androidx.compose.material3.Text("HTML_SOURCE_FALLBACK")
                        }
                        GenuiErrorView(
                            diagnostics = listOf(GenuiDiagnostic("eval", "lody.toast can only be called from an event handler")),
                        )
                    }
                }
            }
        }

        compose.onNodeWithText("Progress:", substring = true).assertIsDisplayed()
        compose.onNodeWithText("done.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Physics Lab").assertIsDisplayed()
        compose.onNodeWithTag("genui-html-streaming").assertIsDisplayed()
        compose.onNodeWithTag("genui-error-card").assertIsDisplayed()
        compose.onNodeWithText("eval: lody.toast can only be called from an event handler").assertIsDisplayed()

        // Toggling Source reveals the fallback code view and Preview switches back.
        compose.onNodeWithText("Source").performClick()
        compose.onNodeWithText("HTML_SOURCE_FALLBACK").assertIsDisplayed()
        compose.onNodeWithText("Preview").performClick()
        compose.onNodeWithTag("genui-html-streaming").assertIsDisplayed()
    }

    @Test
    fun runsTwoEqualPeriodIntervalsWithoutStarvationAndRespectsLifecyclePause() {
        val bridge = GenuiBridge { bundle.readText() }
        val source = """
            const [a, setA] = useState(0)
            const [b, setB] = useState(0)
            useInterval(() => setA((x) => x + 1), 100)
            useInterval(() => setB((x) => x + 1), 100)
            <Text>{`${'$'}{a}/${'$'}{b}`}</Text>
        """.trimIndent()
        val owner = object : androidx.lifecycle.LifecycleOwner {
            override val lifecycle = androidx.lifecycle.LifecycleRegistry(this)
        }
        owner.lifecycle.currentState = androidx.lifecycle.Lifecycle.State.STARTED
        val shown = androidx.compose.runtime.mutableStateOf(true)
        try {
            compose.setContent {
                LodyTheme(darkTheme = false) {
                    CompositionLocalProvider(
                        LocalGenuiBridge provides bridge,
                        androidx.lifecycle.compose.LocalLifecycleOwner provides owner,
                    ) {
                        if (shown.value) GenuiBlock("dual-ui#0", source, streaming = false)
                    }
                }
            }
            compose.waitUntil(10_000L) { bridge.cachedAny("dual-ui#0") != null }
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false

            fun readCounts(): Pair<Int, Int> {
                val text = bridge.cachedAny("dual-ui#0")?.nodes?.firstOrNull()?.plainText.orEmpty()
                val parts = text.split("/")
                return (parts.getOrNull(0)?.toIntOrNull() ?: 0) to (parts.getOrNull(1)?.toIntOrNull() ?: 0)
            }

            // Advance 4 periods while STARTED: both a and b must progress.
            repeat(4) {
                compose.mainClock.advanceTimeBy(110L)
                compose.mainClock.advanceTimeByFrame()
                compose.waitUntil(5_000L) {
                    val (a, b) = readCounts()
                    a > it && b > it
                }
            }
            val (aBeforePause, bBeforePause) = readCounts()
            assertTrue("Expected first interval to advance, got $aBeforePause/$bBeforePause", aBeforePause >= 4)
            assertTrue("Expected second interval to advance without starvation, got $aBeforePause/$bBeforePause", bBeforePause >= 4)

            // Moving lifecycle below STARTED pauses both intervals.
            compose.runOnIdle { owner.lifecycle.currentState = androidx.lifecycle.Lifecycle.State.CREATED }
            compose.mainClock.advanceTimeByFrame()
            val pausedSnapshot = readCounts()
            repeat(3) {
                compose.mainClock.advanceTimeBy(110L)
                compose.mainClock.advanceTimeByFrame()
            }
            assertEquals(pausedSnapshot, readCounts())

            // Returning to STARTED resumes both intervals.
            compose.runOnIdle { owner.lifecycle.currentState = androidx.lifecycle.Lifecycle.State.STARTED }
            compose.mainClock.advanceTimeBy(110L)
            compose.mainClock.advanceTimeByFrame()
            compose.waitUntil(5_000L) {
                val (a, b) = readCounts()
                a > pausedSnapshot.first && b > pausedSnapshot.second
            }
        } finally {
            shown.value = false
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            bridge.close()
        }
    }

    @Test
    fun genuiHtmlWebViewRecordsNativeTouchKeyAndAccessibilityActivation() {
        var now = 1_000L
        val gate = app.lody.android.chat.genui.GenuiHtmlBridgeGate(nowMs = { now })
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val webView = app.lody.android.chat.genui.GenuiHtmlWebView(context, onUserInteraction = gate::recordUserInteraction)
        try {
            assertFalse(gate.isUserActivationFresh(now))

            // Non-interactive accessibility focus and Back/Volume keys do not activate.
            webView.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            webView.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK))
            webView.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_UP))
            assertFalse(gate.isUserActivationFresh(now))

            // Touch ACTION_DOWN activates the card gate.
            val down = android.view.MotionEvent.obtain(0L, 0L, android.view.MotionEvent.ACTION_DOWN, 10f, 10f, 0)
            try {
                webView.dispatchTouchEvent(down)
            } finally {
                down.recycle()
            }
            assertTrue(gate.isUserActivationFresh(now))

            // Clearing (lifecycle pause) resets activation; accessibility ACTION_CLICK re-activates.
            gate.clearUserInteraction()
            assertFalse(gate.isUserActivationFresh(now))
            webView.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null)
            assertTrue(gate.isUserActivationFresh(now))

            // Clearing and dispatching interactive Enter key re-activates.
            gate.clearUserInteraction()
            assertFalse(gate.isUserActivationFresh(now))
            webView.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER))
            assertTrue(gate.isUserActivationFresh(now))
        } finally {
            webView.destroy()
        }
    }
}
