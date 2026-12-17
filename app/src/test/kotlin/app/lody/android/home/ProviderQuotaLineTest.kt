package app.lody.android.home

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.lody.android.R
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.AgentProvider
import app.lody.android.runtime.UsageQuota
import app.lody.android.runtime.UsageWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class ProviderQuotaLineTest {
    @get:Rule val compose = createComposeRule()

    private val context: Application
        get() = ApplicationProvider.getApplicationContext()

    @Test fun singleWindowRendersLabelPercentWithoutMoreBadgeAndPreservesSemantics() {
        var clicks = 0
        val quotas = listOf(
            UsageQuota(
                name = null,
                windows = listOf(UsageWindow(label = null, usedPercent = 18.0, duration = 604800.0, resetsAt = null)),
            ),
        )
        val openDesc = context.getString(R.string.settings_agent_quota_open)
        val sevenDays = context.getString(R.string.usage_days, "7")

        compose.setContent {
            LodyTheme {
                Box(Modifier.width(320.dp)) {
                    ProviderQuotaLine(quotas = quotas, onClick = { clicks++ })
                }
            }
        }

        compose.onNodeWithText(sevenDays).assertIsDisplayed()
        compose.onNodeWithText("82%").assertIsDisplayed()
        compose.onNodeWithText("+1").assertDoesNotExist()

        val node = compose.onNodeWithContentDescription(openDesc)
        val config = node.fetchSemanticsNode().config
        assertEquals(Role.Button, config.getOrNull(SemanticsProperties.Role))
        assertNull(config.getOrNull(SemanticsProperties.ProgressBarRangeInfo))

        node.performClick()
        assertEquals(1, clicks)
    }

    @Test fun twoWindowsRenderSideBySideWithoutMoreBadge() {
        val quotas = listOf(
            UsageQuota(
                name = null,
                windows = listOf(
                    UsageWindow(label = null, usedPercent = 50.0, duration = 604800.0, resetsAt = null),
                    UsageWindow(label = null, usedPercent = 6.0, duration = 18000.0, resetsAt = null),
                ),
            ),
        )
        val sevenDays = context.getString(R.string.usage_days, "7")
        val fiveHours = context.getString(R.string.usage_hours, "5")

        compose.setContent {
            LodyTheme {
                Box(Modifier.width(320.dp)) {
                    ProviderQuotaLine(quotas = quotas, onClick = {})
                }
            }
        }

        compose.onNodeWithText(sevenDays).assertIsDisplayed()
        compose.onNodeWithText("50%").assertIsDisplayed()
        compose.onNodeWithText(fiveHours).assertIsDisplayed()
        compose.onNodeWithText("94%").assertIsDisplayed()
        compose.onNodeWithText("+1").assertDoesNotExist()
    }

    @Test fun moreThanTwoWindowsShowMoreBadgeAndLowRemainingWarningInk() {
        val quotas = listOf(
            UsageQuota(
                name = null,
                windows = listOf(
                    UsageWindow(label = null, usedPercent = 85.0, duration = 18000.0, resetsAt = null), // 15% left (warning)
                    UsageWindow(label = null, usedPercent = 60.0, duration = 604800.0, resetsAt = null), // 40% left
                    UsageWindow(label = "Pro", usedPercent = 20.0, duration = null, resetsAt = null),
                    UsageWindow(label = "Flash", usedPercent = 10.0, duration = null, resetsAt = null),
                ),
            ),
        )
        val fiveHours = context.getString(R.string.usage_hours, "5")
        val sevenDays = context.getString(R.string.usage_days, "7")
        val moreTwo = context.getString(R.string.settings_agent_quota_more, 2)

        compose.setContent {
            LodyTheme {
                Box(Modifier.width(320.dp)) {
                    ProviderQuotaLine(quotas = quotas, onClick = {})
                }
            }
        }

        compose.onNodeWithText(fiveHours).assertIsDisplayed()
        compose.onNodeWithText("15%").assertIsDisplayed()
        compose.onNodeWithText(sevenDays).assertIsDisplayed()
        compose.onNodeWithText("40%").assertIsDisplayed()
        compose.onNodeWithText(moreTwo).assertIsDisplayed()
        compose.onNodeWithText("Pro").assertDoesNotExist()
    }

    @Test fun narrowWidthDegradesToSingleWindowAndMoreBadgeWithoutWrapping() {
        val quotas = listOf(
            UsageQuota(
                name = null,
                windows = listOf(
                    UsageWindow(label = null, usedPercent = 85.0, duration = 18000.0, resetsAt = null),
                    UsageWindow(label = null, usedPercent = 60.0, duration = 604800.0, resetsAt = null),
                    UsageWindow(label = "Pro", usedPercent = 20.0, duration = null, resetsAt = null),
                ),
            ),
        )
        val fiveHours = context.getString(R.string.usage_hours, "5")
        val sevenDays = context.getString(R.string.usage_days, "7")
        val moreTwo = context.getString(R.string.settings_agent_quota_more, 2)

        compose.setContent {
            LodyTheme {
                Box(Modifier.width(160.dp)) {
                    ProviderQuotaLine(quotas = quotas, onClick = {})
                }
            }
        }

        compose.onNodeWithText(fiveHours).assertIsDisplayed()
        compose.onNodeWithText("15%").assertIsDisplayed()
        compose.onNodeWithText(moreTwo).assertIsDisplayed()
        compose.onNodeWithText(sevenDays).assertDoesNotExist()
    }

    @Test fun providerRowSeparatesMainEditTapFromQuotaStripTap() {
        var editClicks = 0
        var usageClicks = 0
        val provider = AgentProvider(
            id = "p1",
            machineId = "m1",
            name = "Antigravity",
            prompt = "",
            cliType = "antigravity",
            agentType = "antigravity",
            command = "",
            args = emptyList(),
            readOnly = false,
        )
        val quotas = listOf(
            UsageQuota(
                name = null,
                windows = listOf(UsageWindow(label = null, usedPercent = 50.0, duration = 604800.0, resetsAt = null)),
            ),
        )
        val openDesc = context.getString(R.string.settings_agent_quota_open)

        compose.setContent {
            LodyTheme {
                Box(Modifier.width(390.dp)) {
                    ProviderRow(
                        provider = provider,
                        catalog = emptyList(),
                        quotas = quotas,
                        subtitle = null,
                        actions = ProviderRowActions(
                            refreshVisible = true,
                            refreshEnabled = true,
                            refreshing = false,
                            menuVisible = true,
                            menuEnabled = true,
                        ),
                        onEdit = { editClicks++ },
                        onUsage = { usageClicks++ },
                        onRefresh = {},
                        onDelete = {},
                    )
                }
            }
        }

        compose.onNodeWithText("Antigravity").performClick()
        assertEquals(1, editClicks)
        assertEquals(0, usageClicks)

        compose.onNodeWithContentDescription(openDesc).performClick()
        assertEquals(1, editClicks)
        assertEquals(1, usageClicks)
    }
}
