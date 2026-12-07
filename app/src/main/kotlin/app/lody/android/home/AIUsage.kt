package app.lody.android.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.lody.android.BackendEnvironment
import app.lody.android.auth.AccountController
import app.lody.android.chat.GitHubHttp
import app.lody.android.chat.GitHubHttpClient
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Currency
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

enum class UsageRange(val wire: String) {
    Day("day"),
    Week("week"),
    Month("month"),
    Total("total"),
}

enum class UsageSource {
    Summary,
    Timeline,
}

enum class UsageBreakdownField(val wire: String) {
    Input("inputTokens"),
    Output("outputTokens"),
    CacheRead("cacheReadInputTokens"),
    CacheWrite("cacheCreationInputTokens"),
    Reasoning("reasoningOutputTokens"),
}

data class UsageBreakdown(
    val inputTokens: Double? = null,
    val outputTokens: Double? = null,
    val cacheReadInputTokens: Double? = null,
    val cacheCreationInputTokens: Double? = null,
    val reasoningOutputTokens: Double? = null,
) {
    operator fun get(field: UsageBreakdownField): Double? = when (field) {
        UsageBreakdownField.Input -> inputTokens
        UsageBreakdownField.Output -> outputTokens
        UsageBreakdownField.CacheRead -> cacheReadInputTokens
        UsageBreakdownField.CacheWrite -> cacheCreationInputTokens
        UsageBreakdownField.Reasoning -> reasoningOutputTokens
    }

    fun entries(): List<Pair<UsageBreakdownField, Double?>> =
        UsageBreakdownField.entries.map { it to this[it] }
}

data class UsageTotals(
    val tokens: Double,
    val costUSD: Double? = null,
    val breakdown: UsageBreakdown? = null,
)

data class UsageBucket(
    val bucketStartMs: Double,
    val tokens: Double,
    val costUSD: Double? = null,
)

data class UsageSummary(val totals: UsageTotals)

data class UsageTimeline(
    val totals: UsageTotals,
    val startMs: Double,
    val endMs: Double,
    val bucketSizeMs: Double,
    val buckets: List<UsageBucket>,
)

data class UsageSnapshot(
    val workspaceId: String,
    val range: UsageRange,
    val retrievedAt: Long,
    val summary: UsageSummary?,
    val timeline: UsageTimeline?,
    val errors: Set<UsageSource> = emptySet(),
) {
    val aggregate: UsageTotals? get() = timeline?.totals ?: summary?.totals
    val hasData: Boolean get() = summary != null || timeline != null

    fun isValid(): Boolean {
        if (workspaceId.isEmpty()) return false
        val currentTimeline = timeline
        if (currentTimeline != null) {
            if (currentTimeline.buckets.size > MAX_BUCKETS) return false
            if (currentTimeline.endMs < currentTimeline.startMs || currentTimeline.bucketSizeMs <= 0.0) return false
        }
        val totalsList = listOfNotNull(summary?.totals, currentTimeline?.totals)
        val counts = buildList {
            totalsList.forEach { total ->
                add(total.tokens)
                total.breakdown?.entries()?.forEach { (_, value) -> if (value != null) add(value) }
            }
            if (currentTimeline != null) {
                add(currentTimeline.bucketSizeMs)
                currentTimeline.buckets.forEach { add(it.tokens) }
            }
        }
        val dates = buildList {
            add(retrievedAt.toDouble())
            if (currentTimeline != null) {
                add(currentTimeline.startMs)
                add(currentTimeline.endMs)
                currentTimeline.buckets.forEach { add(it.bucketStartMs) }
            }
        }
        val fees = buildList {
            totalsList.forEach { it.costUSD?.let(::add) }
            currentTimeline?.buckets?.forEach { it.costUSD?.let(::add) }
        }
        return counts.all(::isValidCount) &&
            dates.all { isValidCount(it) && it <= MAX_DATE_MS } &&
            fees.all { it.isFinite() && it >= 0.0 }
    }

    companion object {
        internal const val MAX_SAFE_INTEGER = 9_007_199_254_740_991.0
        internal const val MAX_DATE_MS = 8_640_000_000_000_000.0
        internal const val MAX_BUCKETS = 10_000

        internal fun isValidCount(value: Double): Boolean =
            value.isFinite() && value >= 0.0 && value <= MAX_SAFE_INTEGER && floor(value) == value
    }
}

class UsageFailure(val code: String) : Exception(code)

interface UsageService {
    suspend fun fetch(scope: RuntimeScope, range: UsageRange): UsageSnapshot
}

internal typealias UsageCloudCall = suspend (kind: String, path: String, args: JSONObject) -> Any?

/**
 * Mirrors iOS `WorkspaceUsage`: queries `usage:getWorkspaceUsageSummary` and
 * `usage:getWorkspaceUsageTimeline` over Convex, validates every numeric/date bound, and drops
 * member names, emails, or per-member details so the UI receives workspace aggregates only.
 */
internal object WorkspaceUsageCloud {
    private fun metric(value: Any?): Double {
        if (value !is Number || value is Boolean) throw UsageFailure("invalid")
        val number = value.toDouble()
        if (!UsageSnapshot.isValidCount(number)) throw UsageFailure("invalid")
        return number
    }

    private fun cost(value: Any?): Double? {
        if (value !is Number || value is Boolean) return null
        val number = value.toDouble()
        return if (number.isFinite() && number >= 0.0) number else null
    }

    private fun parseTotals(raw: Any?): UsageTotals {
        val obj = raw as? JSONObject ?: throw UsageFailure("invalid")
        val tokens = metric(obj.opt("tokens"))
        val costUSD = cost(obj.opt("costUSD"))
        val breakdownObj = obj.opt("breakdown") as? JSONObject
        val breakdown = breakdownObj?.let { fields ->
            UsageBreakdown(
                inputTokens = runCatching { metric(fields.opt("inputTokens")) }.getOrNull(),
                outputTokens = runCatching { metric(fields.opt("outputTokens")) }.getOrNull(),
                cacheReadInputTokens = runCatching { metric(fields.opt("cacheReadInputTokens")) }.getOrNull(),
                cacheCreationInputTokens = runCatching { metric(fields.opt("cacheCreationInputTokens")) }.getOrNull(),
                reasoningOutputTokens = runCatching { metric(fields.opt("reasoningOutputTokens")) }.getOrNull(),
            )
        }
        return UsageTotals(tokens = tokens, costUSD = costUSD, breakdown = breakdown)
    }

    internal fun parseSummary(raw: Any?, workspace: String, range: UsageRange): UsageSummary {
        val obj = raw as? JSONObject ?: throw UsageFailure("invalid")
        if (obj.optString("workspaceId") != workspace || obj.optString("range") != range.wire) {
            throw UsageFailure("invalid")
        }
        return UsageSummary(totals = parseTotals(obj.opt("totals")))
    }

    internal fun parseTimeline(raw: Any?, workspace: String, range: UsageRange): UsageTimeline {
        val obj = raw as? JSONObject ?: throw UsageFailure("invalid")
        if (obj.optString("workspaceId") != workspace || obj.optString("range") != range.wire) {
            throw UsageFailure("invalid")
        }
        val totals = parseTotals(obj.opt("totals"))
        val startMs = metric(obj.opt("startMs"))
        val endMs = metric(obj.opt("endMs"))
        val bucketSizeMs = metric(obj.opt("bucketSizeMs"))
        if (endMs < startMs || endMs > UsageSnapshot.MAX_DATE_MS || bucketSizeMs <= 0.0) {
            throw UsageFailure("invalid")
        }
        val rows = obj.opt("buckets") as? JSONArray ?: throw UsageFailure("invalid")
        if (rows.length() > UsageSnapshot.MAX_BUCKETS) throw UsageFailure("invalid")
        val seen = HashSet<Double>(rows.length())
        val buckets = ArrayList<UsageBucket>(rows.length())
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: throw UsageFailure("invalid")
            val bucketStart = metric(row.opt("bucketStartMs"))
            if (bucketStart < startMs || bucketStart > endMs || !seen.add(bucketStart)) {
                throw UsageFailure("invalid")
            }
            buckets += UsageBucket(
                bucketStartMs = bucketStart,
                tokens = metric(row.opt("tokens")),
                costUSD = cost(row.opt("costUSD")),
            )
        }
        return UsageTimeline(
            totals = totals,
            startMs = startMs,
            endMs = endMs,
            bucketSizeMs = bucketSizeMs,
            buckets = buckets,
        )
    }

    suspend fun run(
        workspace: String,
        range: UsageRange,
        now: () -> Long = System::currentTimeMillis,
        call: UsageCloudCall,
    ): UsageSnapshot {
        val args = { JSONObject().put("workspaceId", workspace).put("range", range.wire) }
        val errors = mutableSetOf<UsageSource>()
        val summary = try {
            parseSummary(call("query", "usage:getWorkspaceUsageSummary", args()), workspace, range)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            errors += UsageSource.Summary
            null
        }
        val timeline = try {
            parseTimeline(call("query", "usage:getWorkspaceUsageTimeline", args()), workspace, range)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            errors += UsageSource.Timeline
            null
        }
        return UsageSnapshot(
            workspaceId = workspace,
            range = range,
            retrievedAt = now(),
            summary = summary,
            timeline = timeline,
            errors = errors,
        )
    }
}

internal class LiveUsageService(
    private val account: AccountController,
    private val reads: GitHubHttp = GitHubHttpClient(),
) : UsageService {
    override suspend fun fetch(scope: RuntimeScope, range: UsageRange): UsageSnapshot =
        account.withVerifiedAccount(scope) { credential ->
            val jwt = JSONObject(expect(reads.request("GET", "${BackendEnvironment.site}/api/auth/convex/token", credential.token, null)))
                .optString("token")
                .ifEmpty { throw UsageFailure("unauthorized") }
            WorkspaceUsageCloud.run(scope.workspaceId, range) { kind, path, args ->
                val response = JSONObject(expect(reads.request(
                    "POST",
                    "${BackendEnvironment.convex}/api/$kind",
                    jwt,
                    JSONObject()
                        .put("path", path)
                        .put("format", "convex_encoded_json")
                        .put("args", JSONArray().put(args)),
                )))
                if (response.optString("status") != "success") throw UsageFailure("request_failed")
                response.opt("value")
            }
        }

    private fun expect(response: Pair<Int, String>): String {
        val (status, body) = response
        if (status in 200..299) return body
        throw UsageFailure(if (status == 401) "unauthorized" else "request_failed")
    }
}

/** Formatting rules aligned with iOS `AIUsageFormat`. */
internal object AIUsageFormat {
    const val MISSING = "—"
    private val compactUnits = listOf(1e9 to "B", 1e6 to "M", 1e3 to "K")

    fun fullNumber(value: Double?, unavailable: String): String {
        if (value == null) return unavailable
        return decimal(value, Locale.US, minFraction = 0, maxFraction = 3)
    }

    fun compactNumber(value: Double?, locale: Locale = Locale.getDefault()): String {
        if (value == null) return MISSING
        val unit = compactUnits.firstOrNull { abs(value) >= it.first }
        return if (unit == null) {
            decimal(value, locale, minFraction = 0, maxFraction = 2)
        } else {
            decimal(value / unit.first, locale, minFraction = 0, maxFraction = 2) + unit.second
        }
    }

    fun fullCost(value: Double?, unavailable: String): String {
        if (value == null) return unavailable
        if (value > 0.0 && value < 0.000001) return "<$0.000001"
        return currency(value, minFraction = 2, maxFraction = 6)
    }

    fun compactCost(value: Double?): String {
        if (value == null) return MISSING
        if (value > 0.0 && value < 0.01) return "<$0.01"
        return currency(value, minFraction = 2, maxFraction = 2)
    }

    fun axisValue(value: Double, isCost: Boolean, locale: Locale = Locale.getDefault()): String {
        val compact = compactNumber(value, locale)
        return if (isCost) "$$compact" else compact
    }

    fun utc(epochMs: Double, pattern: String, locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofPattern(pattern, locale)
            .withZone(ZoneOffset.UTC)
            .format(Instant.ofEpochMilli(epochMs.toLong()))

    private fun decimal(value: Double, locale: Locale, minFraction: Int, maxFraction: Int): String =
        NumberFormat.getNumberInstance(locale).apply {
            roundingMode = RoundingMode.HALF_UP
            minimumFractionDigits = minFraction
            maximumFractionDigits = maxFraction
        }.format(value)

    private fun currency(value: Double, minFraction: Int, maxFraction: Int): String =
        NumberFormat.getCurrencyInstance(Locale.US).apply {
            currency = Currency.getInstance("USD")
            roundingMode = RoundingMode.HALF_UP
            minimumFractionDigits = minFraction
            maximumFractionDigits = maxFraction
        }.format(value)
}

internal data class UsageBarItem(
    val id: String,
    val timeLabel: String,
    val axisLabel: String?,
    val tokens: Double,
    val costUSD: Double?,
)

internal data class UsageBarsModel(
    val items: List<UsageBarItem>,
    val tokenPeak: UsageBarItem,
    val costPeak: UsageBarItem?,
) {
    val hasCostMetric: Boolean get() = costPeak != null
}

internal data class UsageMixItem(
    val field: UsageBreakdownField,
    val value: Double?,
    val fraction: Float,
    val percent: String,
)

/** Pure chart/breakdown projections aligned with iOS `AIUsageSections`. */
internal object AIUsageModel {
    private const val DAY_MS = 86_400_000.0
    const val CHART_LIMIT = 90

    fun bucketPattern(bucketSizeMs: Double, spanMs: Double): String = when {
        bucketSizeMs < DAY_MS && spanMs <= DAY_MS -> "HH:mm"
        bucketSizeMs < DAY_MS -> "MMM d HH"
        else -> "MMM d"
    }

    fun mergedBuckets(buckets: List<UsageBucket>): List<UsageBucket> {
        val groupSize = ceil(buckets.size.toDouble() / CHART_LIMIT.toDouble()).toInt()
        if (groupSize <= 1) return buckets
        return buckets.chunked(groupSize).map { group ->
            val hasNullCost = group.any { it.costUSD == null }
            UsageBucket(
                bucketStartMs = group.first().bucketStartMs,
                tokens = group.sumOf { it.tokens },
                costUSD = if (hasNullCost) null else group.sumOf { it.costUSD ?: 0.0 },
            )
        }
    }

    fun buildBars(timeline: UsageTimeline, locale: Locale = Locale.getDefault()): UsageBarsModel? {
        val sorted = timeline.buckets.sortedBy { it.bucketStartMs }
        if (sorted.isEmpty()) return null
        val merged = mergedBuckets(sorted)
        val span = sorted.last().bucketStartMs - sorted.first().bucketStartMs
        val pattern = bucketPattern(timeline.bucketSizeMs, span)
        val step = max(1, ceil(merged.size.toDouble() / 4.0).toInt())
        val items = merged.mapIndexed { index, bucket ->
            val label = AIUsageFormat.utc(bucket.bucketStartMs, pattern, locale)
            UsageBarItem(
                id = "bucket:${bucket.bucketStartMs.toLong()}",
                timeLabel = label,
                axisLabel = if (index % step == 0) label else null,
                tokens = bucket.tokens,
                costUSD = bucket.costUSD,
            )
        }
        val tokenPeak = items.drop(1).fold(items.first()) { best, item ->
            if (item.tokens > best.tokens) item else best
        }
        val priced = items.filter { it.costUSD != null }
        val costPeak = priced.firstOrNull()?.let { first ->
            priced.drop(1).fold(first) { best, item ->
                if ((item.costUSD ?: 0.0) > (best.costUSD ?: 0.0)) item else best
            }
        }
        return UsageBarsModel(items = items, tokenPeak = tokenPeak, costPeak = costPeak)
    }

    fun buildMix(breakdown: UsageBreakdown): List<UsageMixItem> {
        val entries = breakdown.entries()
        val total = entries.sumOf { it.second ?: 0.0 }
        return entries.map { (field, value) ->
            val fraction = if (value != null && total > 0.0) (value / total).toFloat().coerceIn(0f, 1f) else 0f
            val percent = if (value == null || total == 0.0) AIUsageFormat.MISSING else "${(fraction * 100f).roundToInt()}%"
            UsageMixItem(field = field, value = value, fraction = fraction, percent = percent)
        }
    }
}

/**
 * State holder for Settings › AI Usage (iOS `AIUsageController`): caches the last accepted snapshot
 * per range for the active scope in process memory, fences stale replies with a monotonic version,
 * and keeps existing data visible if a refresh fails.
 */
internal class AIUsageState(
    private val service: UsageService,
    val scope: RuntimeScope,
) {
    var range by mutableStateOf(UsageRange.Day); private set
    var snapshots by mutableStateOf(
        remembered?.takeIf { it.first == scope }?.second.orEmpty()
    ); private set
    var loading by mutableStateOf(false); private set
    var failed by mutableStateOf(false); private set
    private var version = 0

    val current: UsageSnapshot? get() = snapshots[range]

    suspend fun selectRange(next: UsageRange) {
        if (next == range) return
        range = next
        refresh()
    }

    suspend fun refresh() {
        val targetRange = range
        val id = ++version
        loading = true
        failed = false
        try {
            val next = service.fetch(scope, targetRange)
            val scoped = next.workspaceId == scope.workspaceId && next.range == targetRange
            val accepted = next.hasData && next.isValid() && scoped
            if (id != version) return
            if (accepted) {
                val updated = snapshots + (targetRange to next)
                snapshots = updated
                remembered = scope to updated
            } else {
                failed = true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (id == version) failed = true
        } finally {
            if (id == version) loading = false
        }
    }

    companion object {
        @Volatile
        private var remembered: Pair<RuntimeScope, Map<UsageRange, UsageSnapshot>>? = null

        internal fun clearCache() {
            remembered = null
        }
    }
}
