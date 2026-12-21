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
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.lody.android.chat.genui.GenuiBridge
import app.lody.android.chat.genui.GenuiBlock
import app.lody.android.chat.genui.LocalGenuiBridge
import app.lody.android.chat.genui.LocalGenuiSendPrompt
import app.lody.android.chat.genui.parseSvgPath
import app.lody.android.designsystem.LodyTheme
import java.io.File
import org.junit.Assert.assertEquals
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
}
