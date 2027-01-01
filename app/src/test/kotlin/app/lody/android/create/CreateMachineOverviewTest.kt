package app.lody.android.create

import app.lody.android.runtime.MachinePresenceInfo
import app.lody.android.runtime.MachineResources
import app.lody.android.runtime.ProviderQuota
import app.lody.android.runtime.ProviderUsage
import app.lody.android.runtime.ProviderUsageConfig
import app.lody.android.runtime.UsageQuota
import app.lody.android.runtime.UsageWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CreateMachineOverviewTest {
    @Test
    fun telemetryMetricsFormatCpuMemoryDiskUsedPercentAndThresholds() {
        val normal = CreateMachineOverviewModel.telemetryMetrics(
            MachineResources(cp = 384, cc = 16, mu = 392, mt = 640, df = 1420, dt = 5000),
        )
        assertEquals(listOf(TelemetryKind.CPU, TelemetryKind.MEMORY, TelemetryKind.DISK), normal.map { it.kind })
        assertEquals("24%", normal[0].value)
        assertEquals(MachineOverviewTone.NORMAL, normal[0].tone)
        assertEquals("61%", normal[1].value)
        assertEquals(MachineOverviewTone.NORMAL, normal[1].tone)
        assertEquals("72%", normal[2].value)
        assertEquals(MachineOverviewTone.NORMAL, normal[2].tone)

        val stressed = CreateMachineOverviewModel.telemetryMetrics(
            MachineResources(cp = 720, cc = 8, mu = 155, mt = 160, df = 40, dt = 1000),
        )
        assertEquals("90%", stressed[0].value)
        assertEquals(MachineOverviewTone.WARNING, stressed[0].tone)
        assertEquals("97%", stressed[1].value)
        assertEquals(MachineOverviewTone.CRITICAL, stressed[1].tone)
        assertEquals("96%", stressed[2].value)
        assertEquals(MachineOverviewTone.CRITICAL, stressed[2].tone)
    }

    @Test
    fun machineThatReportedNothingYetShowsNoOverview() {
        for (online in listOf(setOf("mac"), emptySet())) {
            fun overview(os: String?) = CreateMachineOverviewModel.build(
                machineId = "mac", machineName = "Office Mac", os = os,
                presence = MachinePresenceInfo(live = true, onlineMachineIds = online),
                onlineMachineIdsFallback = null, agentUsage = null, activeAgentConfigId = null,
            )
            assertNull(overview(os = null))
            assertEquals("macOS", overview(os = "darwin")?.osLabel)
        }
    }

    @Test
    fun offlineMachineHidesStaleResourcesButKeepsStatusAndUsedQuotas() {
        val presence = MachinePresenceInfo(
            live = true,
            onlineMachineIds = emptySet(),
            machineResources = mapOf("mac" to MachineResources(cp = 400, cc = 8, mu = 120, mt = 320)),
        )
        val usage = ProviderUsage(
            configs = listOf(ProviderUsageConfig(id = "c1", provider = "claude", eligible = true, rateLimitsAvailable = true, name = "Claude")),
            quotas = listOf(ProviderQuota(provider = "claude", agentConfigId = "c1", quota = UsageQuota(name = null, windows = listOf(UsageWindow(label = null, usedPercent = 30.0, duration = 18_000.0, resetsAt = null))), id = "claude")),
        )
        val overview = CreateMachineOverviewModel.build(
            machineId = "mac",
            machineName = "lz's mac studio",
            os = "darwin",
            presence = presence,
            onlineMachineIdsFallback = null,
            agentUsage = usage,
            activeAgentConfigId = "c1",
        )
        assertEquals(MachineOverviewStatus.OFFLINE, overview?.status)
        assertEquals("macOS", overview?.osLabel)
        assertTrue(overview?.metrics?.isEmpty() == true)
        assertNull(overview?.hardwareSpec)
        assertEquals(1, overview?.agentQuotas?.size)
        assertEquals(30, overview?.agentQuotas?.first()?.primaryWindows?.first()?.usedPercent)
    }

    @Test
    fun antigravityPrioritizesGeminiModelsWindowsOverOtherModelGroups() {
        val usage = ProviderUsage(
            configs = listOf(ProviderUsageConfig(id = "ag-1", provider = "antigravity", eligible = true, rateLimitsAvailable = true, name = "Antigravity")),
            quotas = listOf(
                ProviderQuota(
                    provider = "antigravity",
                    agentConfigId = "ag-1",
                    id = "antigravity-acp",
                    quota = UsageQuota(
                        name = null,
                        windows = listOf(
                            UsageWindow(label = "Gemini Models", usedPercent = 3.0, duration = 604_800.0, resetsAt = 6_000.0),
                            UsageWindow(label = "Gemini Models", usedPercent = 13.0, duration = 18_000.0, resetsAt = 2_000.0),
                            UsageWindow(label = "Claude and GPT models", usedPercent = 50.0, duration = 604_800.0, resetsAt = 5_000.0),
                            UsageWindow(label = "Claude and GPT models", usedPercent = 0.0, duration = 18_000.0, resetsAt = null),
                        ),
                    ),
                ),
            ),
        )
        val items = CreateMachineOverviewModel.agentQuotaItems(usage, activeAgentConfigId = "ag-1")
        assertEquals(1, items.size)
        assertEquals(listOf("5h", "7d"), items[0].primaryWindows.map { it.shortLabel })
        assertEquals(listOf(13, 3), items[0].primaryWindows.map { it.usedPercent })
        assertEquals(listOf("Gemini Models", "Gemini Models"), items[0].primaryWindows.map { it.rawLabel })
        assertEquals(2, items[0].extraWindowCount)
        assertEquals(4, items[0].allWindows.size)
    }

    @Test
    fun agentQuotasFilterIneligibleAndSelectTwoHighestUsedOrderedByDuration() {
        val usage = ProviderUsage(
            configs = listOf(
                ProviderUsageConfig(id = "a1", provider = "codex", eligible = true, rateLimitsAvailable = true, name = "Work Codex"),
                ProviderUsageConfig(id = "a2", provider = "codex", eligible = true, rateLimitsAvailable = true, name = "Personal Codex"),
                ProviderUsageConfig(id = "a3", provider = "claude", eligible = false, rateLimitsAvailable = true, name = "API Key"),
                ProviderUsageConfig(id = "a4", provider = "grok", eligible = true, rateLimitsAvailable = false, name = "No Limit"),
            ),
            quotas = listOf(
                ProviderQuota(
                    provider = "codex",
                    agentConfigId = "a1",
                    id = "codex",
                    quota = UsageQuota(
                        name = null,
                        windows = listOf(
                            UsageWindow(label = null, usedPercent = 85.0, duration = 18_000.0, resetsAt = 1_000.0),
                            UsageWindow(label = null, usedPercent = 40.0, duration = 604_800.0, resetsAt = 2_000.0),
                        ),
                    ),
                ),
                ProviderQuota(
                    provider = "codex",
                    agentConfigId = "a1",
                    id = "codex_bengalfox",
                    quota = UsageQuota(
                        name = "Codex Spark",
                        windows = listOf(UsageWindow(label = null, usedPercent = 10.0, duration = 18_000.0, resetsAt = 3_000.0)),
                    ),
                ),
                ProviderQuota(
                    provider = "codex",
                    agentConfigId = "a2",
                    id = "codex",
                    quota = UsageQuota(
                        name = null,
                        windows = listOf(UsageWindow(label = null, usedPercent = 96.0, duration = 18_000.0, resetsAt = 4_000.0)),
                    ),
                ),
                ProviderQuota(
                    provider = "claude",
                    agentConfigId = "a3",
                    id = "claude",
                    quota = UsageQuota(
                        name = null,
                        windows = listOf(UsageWindow(label = null, usedPercent = 20.0, duration = 18_000.0, resetsAt = null)),
                    ),
                ),
            ),
        )
        val items = CreateMachineOverviewModel.agentQuotaItems(usage, activeAgentConfigId = "a1")
        assertEquals(listOf("a2", "a1"), items.map { it.id })
        assertEquals("Personal Codex", items[0].disambiguator)
        assertEquals(MachineOverviewTone.CRITICAL, items[0].primaryWindows.first().tone)
        assertEquals(96, items[0].primaryWindows.first().usedPercent)
        assertFalse(items[0].active)

        assertEquals("Work Codex", items[1].disambiguator)
        assertTrue(items[1].active)
        assertEquals(listOf("5h", "7d"), items[1].primaryWindows.map { it.shortLabel })
        assertEquals(listOf(85, 40), items[1].primaryWindows.map { it.usedPercent })
        assertEquals(MachineOverviewTone.WARNING, items[1].primaryWindows[0].tone)
        assertEquals(1, items[1].extraWindowCount)
    }
}
