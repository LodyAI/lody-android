package app.lody.android.home

import android.app.Application
import android.content.res.Configuration
import android.os.LocaleList
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.*
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
class AgentSettingsLayoutTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val scope = RuntimeScope("demo-user", "demo-workspace")
    private val machine = ProviderMachine("machine-1", "MacBook Pro", "darwin", readOnly = false, online = true, supportsSetup = true, supportsCodexProfiles = true)
    private val providers = listOf(
        AgentProvider("antigravity", machine.id, "Antigravity", "", "builtin", "antigravity", "", emptyList(), false),
        AgentProvider("claude", machine.id, "Claude", "", "builtin", "claude", "", emptyList(), false),
        AgentProvider("codex", machine.id, "Codex", "", "builtin", "codex", "", emptyList(), false),
        AgentProvider("deepseek", machine.id, "DeepSeek Harness", "", "builtin", "deepseek", "", emptyList(), false),
        AgentProvider("grok", machine.id, "Grok", "", "builtin", "grok", "", emptyList(), false),
        AgentProvider("kimi", machine.id, "Kimi Code", "", "builtin", "kimi", "", emptyList(), false),
    )
    private val catalog = listOf(
        ProviderCatalogEntry("antigravity", "antigravity", "builtin", "antigravity"),
        ProviderCatalogEntry("claude", "Claude Code", "builtin", "claude"),
        ProviderCatalogEntry("codex", "Codex", "builtin", "codex"),
        ProviderCatalogEntry("deepseek", "DeepSeek Harness", "builtin", "deepseek"),
        ProviderCatalogEntry("grok", "Grok", "builtin", "grok"),
        ProviderCatalogEntry("kimi", "Kimi Code", "builtin", "kimi"),
    )
    private val usage = mapOf(
        machine.id to ProviderUsage(
            configs = listOf(
                ProviderUsageConfig("antigravity", "antigravity", eligible = true, rateLimitsAvailable = true),
                ProviderUsageConfig("codex", "codex", eligible = true, rateLimitsAvailable = true),
                ProviderUsageConfig("kimi", "kimi", eligible = true, rateLimitsAvailable = true),
            ),
            quotas = listOf(
                ProviderQuota(
                    provider = "antigravity",
                    agentConfigId = "antigravity",
                    quota = UsageQuota(
                        name = null,
                        windows = listOf(
                            UsageWindow(null, usedPercent = 3.0, duration = 18_000.0, resetsAt = null),
                            UsageWindow(null, usedPercent = 8.0, duration = 604_800.0, resetsAt = null),
                            UsageWindow(null, usedPercent = 1.0, duration = 86_400.0, resetsAt = null),
                            UsageWindow(null, usedPercent = 0.0, duration = 2_592_000.0, resetsAt = null),
                        ),
                    ),
                ),
                ProviderQuota(
                    provider = "codex",
                    agentConfigId = "codex",
                    quota = UsageQuota(
                        name = null,
                        windows = listOf(
                            UsageWindow(null, usedPercent = 93.0, duration = 604_800.0, resetsAt = null),
                            UsageWindow(null, usedPercent = 23.0, duration = 18_000.0, resetsAt = null),
                        ),
                    ),
                ),
                ProviderQuota(
                    provider = "kimi",
                    agentConfigId = "kimi",
                    quota = UsageQuota(
                        name = null,
                        windows = listOf(
                            UsageWindow(null, usedPercent = 100.0, duration = 18_000.0, resetsAt = null),
                            UsageWindow(null, usedPercent = 89.0, duration = 604_800.0, resetsAt = null),
                            UsageWindow(null, usedPercent = 15.0, duration = 86_400.0, resetsAt = null),
                        ),
                    ),
                ),
            ),
        ),
    )

    private val service = object : AgentProviderService {
        override suspend fun perform(scope: RuntimeScope, action: ProviderAction): AgentProviders =
            AgentProviders(listOf(machine), providers, emptyList(), catalog)
    }

    @Test fun quotaStripsStaySingleLineAlignedAndNonOverlappingInChinesePhoneLayout() {
        var density = 1f
        renderAgentSettings(width = 360.dp, locale = Locale.SIMPLIFIED_CHINESE) { density = it }
        assertQuotaLayout(density = density, expectedQuotaDescription = "查看用量", expectTwoWindows = true)
    }

    @Test fun quotaStripsDegradeCleanlyOnNarrowWidthWithoutBreakingPercentages() {
        var density = 1f
        renderAgentSettings(width = 240.dp, locale = Locale.US) { density = it }
        assertQuotaLayout(density = density, expectedQuotaDescription = "Show usage", expectTwoWindows = false)
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun codexAccountChoicesShareOneHeightWhenMachineDefaultWraps() {
        renderAgentSettings(width = 360.dp, locale = Locale.US) {}
        composeRule.onNodeWithContentDescription("Add provider").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Codex").performClick()
        composeRule.waitForIdle()

        fun assertAligned() {
            val choices = listOf("Machine default", "ChatGPT", "Custom API").map {
                composeRule.onNodeWithText(it).fetchSemanticsNode().boundsInRoot
            }
            assertTrue("Account options must share their top and bottom edges: $choices",
                choices.all { it.height > 0 && it.top == choices.first().top && it.bottom == choices.first().bottom })
        }
        assertAligned()
        composeRule.onNodeWithText("Machine default").performClick()
        assertAligned()
    }

    @Test fun tappingQuotaStripOpensUsageSheet() {
        renderAgentSettings(width = 360.dp, locale = Locale.US) {}
        composeRule.onNodeWithText("97%", useUnmergedTree = true).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Antigravity usage").assertExists()
    }

    @Test fun providerRowOmitsTrailingMoreButtonAndExposesDeleteOnLongPress() {
        renderAgentSettings(width = 360.dp, locale = Locale.US) {}
        assertTrue(
            "Provider rows should not show a trailing overflow button",
            composeRule.onAllNodesWithContentDescription("Provider actions").fetchSemanticsNodes().isEmpty(),
        )
        composeRule.onNodeWithText("Codex", useUnmergedTree = true).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Delete").assertExists()
    }

    private fun renderAgentSettings(width: Dp, locale: Locale, onDensity: (Float) -> Unit) {
        composeRule.setContent {
            onDensity(LocalDensity.current.density)
            val baseConfig = LocalConfiguration.current
            val localizedConfig = Configuration(baseConfig).apply {
                setLocales(LocaleList(locale))
            }
            val localizedContext = LocalContext.current.createConfigurationContext(localizedConfig)
            CompositionLocalProvider(
                LocalConfiguration provides localizedConfig,
                LocalContext provides localizedContext,
            ) {
                LodyTheme {
                    Box(Modifier.width(width).fillMaxHeight()) {
                        AgentSettingsScreen(
                            home = ChatListUiState(
                                workspaceName = "Demo",
                                initial = "D",
                                sync = HomeSyncState.Live,
                                accountName = "Demo",
                                snapshot = CatalogSnapshot(1, emptyList(), emptyList(), listOf(machine.id), agentUsage = usage),
                                userId = scope.accountId,
                                placeholder = "",
                                workspaces = emptyList(),
                                workspaceId = scope.workspaceId,
                            ),
                            service = service,
                            scope = scope,
                            onBack = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertQuotaLayout(density: Float, expectedQuotaDescription: String, expectTwoWindows: Boolean) {
        val maxSingleLineHeightPx = 24f * density
        val tokens = if (expectTwoWindows) {
            listOf("97%", "92%", "+2", "7%", "77%", "0%", "11%", "+1")
        } else {
            listOf("92%", "+3", "7%", "+1", "0%", "+2")
        }
        val bounds = tokens.map { token ->
            val rect = composeRule.onNodeWithText(token, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("Expected '$token' to have positive width: $rect", rect.width > 0f)
            assertTrue(
                "Expected '$token' to stay single-line (height=${rect.height}px <= ${maxSingleLineHeightPx}px): $rect",
                rect.height <= maxSingleLineHeightPx,
            )
            token to rect
        }
        for (i in bounds.indices) {
            for (j in i + 1 until bounds.size) {
                val (aName, aRect) = bounds[i]
                val (bName, bRect) = bounds[j]
                assertFalse("Quota tokens '$aName' ($aRect) and '$bName' ($bRect) must not overlap", aRect.overlaps(bRect))
            }
        }

        // Verify quota strips sit below their provider titles and align with the title's start edge.
        val rows = listOf(
            "Antigravity" to "92%",
            "Codex" to "7%",
            "Kimi Code" to "0%",
        )
        val alignmentTolerancePx = 3f * density
        for ((title, tightestPercent) in rows) {
            val titleRect = composeRule.onNodeWithText(title, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val percentNode = composeRule.onNodeWithText(tightestPercent, useUnmergedTree = true).fetchSemanticsNode()
            val stripRect: Rect = generateSequence(percentNode) { it.parent }
                .first {
                    it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { null }
                        ?.contains(expectedQuotaDescription) == true
                }
                .boundsInRoot
            assertTrue(
                "Expected '$title' quota strip ($stripRect) below title ($titleRect)",
                stripRect.top >= titleRect.bottom,
            )
            assertTrue(
                "Expected '$title' quota strip left (${stripRect.left}) aligned with title left (${titleRect.left})",
                abs(stripRect.left - titleRect.left) <= alignmentTolerancePx,
            )
        }
    }
}
