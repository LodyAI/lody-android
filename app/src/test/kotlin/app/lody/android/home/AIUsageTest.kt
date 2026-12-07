package app.lody.android.home

import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.Locale

class AIUsageTest {
    private val scope = RuntimeScope("account", "workspace")

    @Before
    fun setUp() {
        AIUsageState.clearCache()
    }

    @After
    fun tearDown() {
        AIUsageState.clearCache()
    }

    private fun summaryJson(
        workspace: String = "workspace",
        range: String = "day",
        tokens: Long = 1_500_000L,
        costUSD: Double? = 4.25,
    ): JSONObject = JSONObject()
        .put("workspaceId", workspace)
        .put("range", range)
        .put(
            "totals",
            JSONObject()
                .put("tokens", tokens)
                .apply { if (costUSD != null) put("costUSD", costUSD) }
                .put(
                    "breakdown",
                    JSONObject()
                        .put("inputTokens", 500_000L)
                        .put("outputTokens", 200_000L)
                        .put("cacheReadInputTokens", 600_000L)
                        .put("cacheCreationInputTokens", 150_000L)
                        .put("reasoningOutputTokens", 50_000L),
                ),
        )

    private fun timelineJson(
        workspace: String = "workspace",
        range: String = "day",
        startMs: Long = 1_700_000_000_000L,
        bucketSizeMs: Long = 3_600_000L,
        bucketCount: Int = 3,
    ): JSONObject {
        val buckets = JSONArray()
        for (i in 0 until bucketCount) {
            buckets.put(
                JSONObject()
                    .put("bucketStartMs", startMs + i * bucketSizeMs)
                    .put("tokens", (i + 1) * 100_000L)
                    .put("costUSD", (i + 1) * 0.5)
                    .put("byUser", JSONArray().put(JSONObject().put("userId", "u1").put("email", "secret@example.com"))),
            )
        }
        return JSONObject()
            .put("workspaceId", workspace)
            .put("range", range)
            .put("startMs", startMs)
            .put("endMs", startMs + bucketCount * bucketSizeMs)
            .put("bucketSizeMs", bucketSizeMs)
            .put("totals", summaryJson(workspace, range).getJSONObject("totals"))
            .put("users", JSONObject().put("u1", JSONObject().put("email", "secret@example.com")))
            .put("buckets", buckets)
    }

    @Test
    fun cloudReadsSummaryAndTimelineAndPreservesPartialResults() = runTest {
        val full = WorkspaceUsageCloud.run("workspace", UsageRange.Day, call = { kind, path, args ->
            assertEquals("query", kind)
            assertEquals("workspace", args.getString("workspaceId"))
            assertEquals("day", args.getString("range"))
            when (path) {
                "usage:getWorkspaceUsageSummary" -> summaryJson()
                "usage:getWorkspaceUsageTimeline" -> timelineJson()
                else -> error("unexpected $path")
            }
        }, now = { 1_700_000_000_000L })

        assertTrue(full.isValid())
        assertTrue(full.errors.isEmpty())
        assertEquals(1_500_000.0, full.aggregate!!.tokens, 0.0)
        assertEquals(3, full.timeline!!.buckets.size)

        val partial = WorkspaceUsageCloud.run("workspace", UsageRange.Week, call = { _, path, _ ->
            when (path) {
                "usage:getWorkspaceUsageSummary" -> summaryJson(range = "week")
                "usage:getWorkspaceUsageTimeline" -> throw IllegalStateException("timeline offline")
                else -> error("unexpected $path")
            }
        }, now = { 1_700_000_000_000L })

        assertTrue(partial.hasData)
        assertTrue(partial.isValid())
        assertEquals(setOf(UsageSource.Timeline), partial.errors)
        assertNotNull(partial.summary)
        assertNull(partial.timeline)
    }

    @Test
    fun cloudRejectsMalformedBoundsAndDuplicateBucketTimestamps() = runTest {
        val duplicateBuckets = timelineJson().apply {
            val buckets = getJSONArray("buckets")
            buckets.put(JSONObject().put("bucketStartMs", buckets.getJSONObject(0).getLong("bucketStartMs")).put("tokens", 10L))
        }
        val wrongWorkspace = summaryJson(workspace = "other")
        val booleanToken = summaryJson().apply { getJSONObject("totals").put("tokens", true) }
        val negativeToken = summaryJson().apply { getJSONObject("totals").put("tokens", -5) }

        val bad = WorkspaceUsageCloud.run("workspace", UsageRange.Day, call = { _, path, _ ->
            when (path) {
                "usage:getWorkspaceUsageSummary" -> wrongWorkspace
                "usage:getWorkspaceUsageTimeline" -> duplicateBuckets
                else -> error("unexpected $path")
            }
        }, now = { 1_700_000_000_000L })

        assertFalse(bad.hasData)
        assertEquals(setOf(UsageSource.Summary, UsageSource.Timeline), bad.errors)

        assertThrows(UsageFailure::class.java) { WorkspaceUsageCloud.parseSummary(booleanToken, "workspace", UsageRange.Day) }
        assertThrows(UsageFailure::class.java) { WorkspaceUsageCloud.parseSummary(negativeToken, "workspace", UsageRange.Day) }
    }

    @Test
    fun mergedBucketsCapsChartAtNinetyAndPropagatesNullCosts() {
        val raw = (0 until 180).map { i ->
            UsageBucket(
                bucketStartMs = i * 3_600_000.0,
                tokens = 100.0,
                costUSD = if (i == 1) null else 0.25,
            )
        }
        val merged = AIUsageModel.mergedBuckets(raw)
        assertEquals(90, merged.size)
        assertEquals(200.0, merged[0].tokens, 0.0)
        assertNull("any missing cost in merged pair keeps group cost unknown", merged[0].costUSD)
        assertEquals(0.5, merged[1].costUSD!!, 0.0001)
    }

    @Test
    fun barsAndMixModelsProjectPeaksPatternsAndFormatting() {
        val timeline = UsageTimeline(
            totals = UsageTotals(
                tokens = 1_000.0,
                costUSD = 0.004,
                breakdown = UsageBreakdown(
                    inputTokens = 600.0,
                    outputTokens = 400.0,
                    cacheReadInputTokens = null,
                    cacheCreationInputTokens = 0.0,
                    reasoningOutputTokens = 0.0,
                ),
            ),
            startMs = 0.0,
            endMs = 7_200_000.0,
            bucketSizeMs = 3_600_000.0,
            buckets = listOf(
                UsageBucket(3_600_000.0, tokens = 700.0, costUSD = 0.003),
                UsageBucket(0.0, tokens = 300.0, costUSD = 0.001),
            ),
        )
        val bars = AIUsageModel.buildBars(timeline, Locale.US)!!
        assertEquals(listOf("00:00", "01:00"), bars.items.map { it.timeLabel })
        assertEquals("01:00", bars.tokenPeak.timeLabel)
        assertTrue(bars.hasCostMetric)
        assertEquals("01:00", bars.costPeak!!.timeLabel)
        assertEquals("<$0.01", AIUsageFormat.compactCost(0.004))
        assertEquals("<$0.000001", AIUsageFormat.fullCost(0.0000001, "Unavailable"))
        assertEquals("1.5M", AIUsageFormat.compactNumber(1_500_000.0, Locale.US))

        val mix = AIUsageModel.buildMix(timeline.totals.breakdown!!)
        assertEquals("60%", mix.first { it.field == UsageBreakdownField.Input }.percent)
        assertEquals("40%", mix.first { it.field == UsageBreakdownField.Output }.percent)
        assertEquals("—", mix.first { it.field == UsageBreakdownField.CacheRead }.percent)
    }

    @Test
    fun stateFencesStaleRangeRepliesAndKeepsLastSnapshotOnRefreshFailure() = runTest {
        val dayGate = CompletableDeferred<UsageSnapshot>()
        val weekGate = CompletableDeferred<UsageSnapshot>()
        var failNext = false
        val service = object : UsageService {
            override suspend fun fetch(scope: RuntimeScope, range: UsageRange): UsageSnapshot {
                if (failNext) throw IllegalStateException("offline")
                return when (range) {
                    UsageRange.Day -> dayGate.await()
                    UsageRange.Week -> weekGate.await()
                    else -> error("unexpected $range")
                }
            }
        }
        val state = AIUsageState(service, scope)
        val first = async { state.refresh() }
        testScheduler.runCurrent()
        assertTrue(state.loading)

        val switchToWeek = async { state.selectRange(UsageRange.Week) }
        testScheduler.runCurrent()
        assertEquals(UsageRange.Week, state.range)

        val weekSnapshot = UsageSnapshot("workspace", UsageRange.Week, 2_000L, UsageSummary(UsageTotals(900.0)), null)
        weekGate.complete(weekSnapshot)
        switchToWeek.await()
        assertEquals(weekSnapshot, state.current)
        assertFalse(state.loading)

        // Late Day reply must be discarded because range switched to Week.
        dayGate.complete(UsageSnapshot("workspace", UsageRange.Day, 1_000L, UsageSummary(UsageTotals(100.0)), null))
        first.await()
        assertEquals(UsageRange.Week, state.range)
        assertEquals(weekSnapshot, state.current)
        assertNull(state.snapshots[UsageRange.Day])

        // Failed refresh keeps the existing snapshot visible while setting failed=true.
        failNext = true
        state.refresh()
        assertTrue(state.failed)
        assertEquals(weekSnapshot, state.current)
    }
}
