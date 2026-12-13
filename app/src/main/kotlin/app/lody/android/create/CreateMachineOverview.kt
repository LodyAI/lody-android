package app.lody.android.create

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lody.android.R
import app.lody.android.chat.ResetTime
import app.lody.android.chat.usageWindowName
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyMotion
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.home.AgentMark
import app.lody.android.runtime.MachinePresenceInfo
import app.lody.android.runtime.MachineResources
import app.lody.android.runtime.ProviderUsage
import app.lody.android.runtime.UsageQuota
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Graphic-first, restrained overview of the selected computer's hardware telemetry and
 * rate-limit-capable agents in the upper canvas of [CreateSessionScreen], matching iOS
 * `CreateMachineOverview`. Every ring/dial uses `used` semantics, matching the composer ring.
 */
internal enum class MachineOverviewTone { NORMAL, WARNING, CRITICAL }

internal enum class MachineOverviewStatus { ONLINE, OFFLINE, UNKNOWN }

internal enum class TelemetryKind { CPU, MEMORY, DISK }

internal data class MachineTelemetryMetric(
    val kind: TelemetryKind,
    val fraction: Float,
    val value: String,
    val accessibilityLabel: String,
    val tone: MachineOverviewTone,
)

internal data class MachineAgentQuotaWindow(
    val id: String,
    val rawLabel: String?,
    val quotaName: String?,
    val shortLabel: String,
    val usedPercent: Int,
    val usedFraction: Float,
    val duration: Double?,
    val resetsAt: Double?,
    val tone: MachineOverviewTone,
)

internal data class MachineAgentQuotaItem(
    val id: String,
    val provider: String,
    val name: String,
    val disambiguator: String?,
    val active: Boolean,
    val primaryWindows: List<MachineAgentQuotaWindow>,
    val extraWindowCount: Int,
    val allWindows: List<MachineAgentQuotaWindow>,
    val quotas: List<UsageQuota>,
)

internal data class CreateMachineOverviewState(
    val machineId: String,
    val machineKind: CreateSessionModel.MachineKind,
    val osLabel: String?,
    val status: MachineOverviewStatus,
    val hardwareSpec: String?,
    val metrics: List<MachineTelemetryMetric>,
    val agentQuotas: List<MachineAgentQuotaItem>,
) {
    val isEmpty: Boolean
        get() = metrics.isEmpty() && agentQuotas.isEmpty() && osLabel == null && status == MachineOverviewStatus.UNKNOWN

    val minimumHeightDp: Dp
        get() = when {
            metrics.isNotEmpty() && agentQuotas.isNotEmpty() -> 236.dp
            agentQuotas.isNotEmpty() -> 164.dp
            metrics.isNotEmpty() -> 132.dp
            else -> 64.dp
        }
}

internal object CreateMachineOverviewModel {
    private const val TIB_IN_TENTHS_GIB = 10_240.0

    fun build(
        machineId: String?,
        machineName: String,
        os: String?,
        presence: MachinePresenceInfo,
        onlineMachineIdsFallback: Set<String>?,
        agentUsage: ProviderUsage?,
        activeAgentConfigId: String?,
    ): CreateMachineOverviewState? {
        val id = machineId?.takeIf { it.isNotBlank() } ?: return null
        val status = when {
            presence.live -> if (id in presence.onlineMachineIds) MachineOverviewStatus.ONLINE else MachineOverviewStatus.OFFLINE
            onlineMachineIdsFallback != null -> if (id in onlineMachineIdsFallback) MachineOverviewStatus.ONLINE else MachineOverviewStatus.OFFLINE
            else -> MachineOverviewStatus.UNKNOWN
        }
        val osLabel = osLabel(os)
        val kind = CreateSessionModel.machineKind(os, machineName)
        val resources = if (status == MachineOverviewStatus.ONLINE && presence.live) presence.machineResources[id] else null
        val metrics = resources?.let(::telemetryMetrics).orEmpty()
        val hardwareSpec = resources?.let { "${it.cc}c · ${formatTenthsGiB(it.mt)}" }
        val quotas = agentQuotaItems(agentUsage, activeAgentConfigId)
        val state = CreateMachineOverviewState(
            machineId = id,
            machineKind = kind,
            osLabel = osLabel,
            status = status,
            hardwareSpec = hardwareSpec,
            metrics = metrics,
            agentQuotas = quotas,
        )
        return state.takeUnless { it.isEmpty }
    }

    fun telemetryMetrics(resources: MachineResources): List<MachineTelemetryMetric> {
        val cores = resources.cc.coerceAtLeast(1)
        val cpuRatio = clamp01(resources.cp.coerceAtLeast(0).toDouble() / (cores * 100.0))
        val cpuPercent = (cpuRatio * 100.0).roundToInt()

        val memRatio = if (resources.mt > 0) clamp01(resources.mu.coerceAtLeast(0).toDouble() / resources.mt.toDouble()) else 0.0
        val memPercent = (memRatio * 100.0).roundToInt()
        val memPair = formatTenthsGiBPair(resources.mu, resources.mt)

        val result = mutableListOf(
            MachineTelemetryMetric(
                kind = TelemetryKind.CPU,
                fraction = cpuRatio.toFloat(),
                value = "$cpuPercent%",
                accessibilityLabel = "CPU $cpuPercent% (${cores}c)",
                tone = loadTone(cpuRatio),
            ),
            MachineTelemetryMetric(
                kind = TelemetryKind.MEMORY,
                fraction = memRatio.toFloat(),
                value = "$memPercent%",
                accessibilityLabel = "RAM $memPercent% ($memPair)",
                tone = loadTone(memRatio),
            ),
        )

        val df = resources.df
        val dt = resources.dt
        if (df != null && dt != null && dt > 0) {
            val freeRatio = clamp01(df.coerceAtLeast(0).toDouble() / dt.toDouble())
            val usedRatio = clamp01(1.0 - freeRatio)
            val diskUsedPercent = (usedRatio * 100.0).roundToInt()
            val freeText = formatTenthsGiB(df)
            val pairText = formatTenthsGiBPair(df, dt)
            result += MachineTelemetryMetric(
                kind = TelemetryKind.DISK,
                fraction = usedRatio.toFloat(),
                value = "$diskUsedPercent%",
                accessibilityLabel = "Disk $diskUsedPercent% used, $freeText free ($pairText)",
                tone = diskTone(df, dt),
            )
        }
        return result
    }

    fun agentQuotaItems(
        usage: ProviderUsage?,
        activeAgentConfigId: String?,
    ): List<MachineAgentQuotaItem> {
        if (usage == null) return emptyList()
        val eligibleConfigs = usage.configs.filter { it.eligible && it.rateLimitsAvailable }
        if (eligibleConfigs.isNotEmpty()) {
            val eligibleByProvider = eligibleConfigs.groupBy { it.provider }
            val matched = eligibleConfigs.mapNotNull { config ->
                var entries = usage.quotas.filter { it.provider == config.provider && it.agentConfigId == config.id }
                if (entries.isEmpty() && (eligibleByProvider[config.provider]?.size ?: 0) == 1) {
                    entries = usage.quotas.filter { it.provider == config.provider && it.agentConfigId.isNullOrBlank() }
                }
                val quotas = entries.map { it.quota }
                val windows = flattenWindows(entries.map { it.id to it.quota })
                if (windows.isEmpty()) return@mapNotNull null
                Triple(config, quotas, windows)
            }
            val providerCounts = matched.groupingBy { it.first.provider }.eachCount()
            return matched.map { (config, quotas, windows) ->
                val primary = pickPrimaryWindows(config.provider, windows)
                val title = config.name.trim().ifEmpty { providerDisplayName(config.provider) }
                val disambiguator = if ((providerCounts[config.provider] ?: 0) > 1) title else null
                MachineAgentQuotaItem(
                    id = config.id,
                    provider = config.provider,
                    name = title,
                    disambiguator = disambiguator,
                    active = activeAgentConfigId == config.id,
                    primaryWindows = primary,
                    extraWindowCount = (windows.size - primary.size).coerceAtLeast(0),
                    allWindows = windows,
                    quotas = quotas,
                )
            }.sortedWith(compareBy<MachineAgentQuotaItem>({ it.name.lowercase(Locale.ROOT) }, { it.id }))
        }

        return usage.quotas.filter { it.provider.isNotBlank() }.groupBy { it.provider }.toSortedMap().mapNotNull { (provider, entries) ->
            val windows = flattenWindows(entries.map { it.id to it.quota })
            if (windows.isEmpty()) return@mapNotNull null
            val primary = pickPrimaryWindows(provider, windows)
            MachineAgentQuotaItem(
                id = "legacy:$provider",
                provider = provider,
                name = providerDisplayName(provider),
                disambiguator = null,
                active = false,
                primaryWindows = primary,
                extraWindowCount = (windows.size - primary.size).coerceAtLeast(0),
                allWindows = windows,
                quotas = entries.map { it.quota },
            )
        }
    }

    private fun flattenWindows(quotas: List<Pair<String, UsageQuota>>): List<MachineAgentQuotaWindow> {
        val multiQuota = quotas.size > 1
        return quotas.flatMap { (quotaId, quota) ->
            val quotaName = if (multiQuota) quota.name?.trim()?.takeIf { it.isNotEmpty() } else null
            quota.windows.mapIndexedNotNull { index, window ->
                if (!window.usedPercent.isFinite()) return@mapIndexedNotNull null
                val clampedUsed = window.usedPercent.coerceIn(0.0, 100.0)
                val usedFraction = clamp01(clampedUsed / 100.0)
                val usedPercent = (usedFraction * 100.0).roundToInt()
                MachineAgentQuotaWindow(
                    id = "$quotaId:$index",
                    rawLabel = window.label?.trim()?.takeIf { it.isNotEmpty() },
                    quotaName = quotaName,
                    shortLabel = shortWindowLabel(window.duration, window.label),
                    usedPercent = usedPercent,
                    usedFraction = usedFraction.toFloat(),
                    duration = window.duration,
                    resetsAt = window.resetsAt,
                    tone = quotaTone(usedPercent),
                )
            }
        }
    }

    private fun pickPrimaryWindows(
        provider: String,
        windows: List<MachineAgentQuotaWindow>,
    ): List<MachineAgentQuotaWindow> {
        val normalizedProvider = provider.lowercase(Locale.ROOT)
        val isAntigravity = normalizedProvider == "antigravity" || normalizedProvider == "antigravity-acp"
        val pool = if (isAntigravity) {
            windows.filter { it.rawLabel?.lowercase(Locale.ROOT)?.contains("gemini") == true }
                .ifEmpty { windows }
        } else {
            windows
        }
        val picked = if (pool.size <= 2) {
            pool
        } else {
            pool.sortedWith(
                compareByDescending<MachineAgentQuotaWindow> { it.usedPercent }
                    .thenBy { it.duration ?: Double.MAX_VALUE },
            ).take(2)
        }
        return picked.sortedWith(
            compareBy<MachineAgentQuotaWindow> { it.duration ?: Double.MAX_VALUE }
                .thenByDescending { it.usedPercent },
        )
    }

    private fun shortWindowLabel(duration: Double?, label: String?): String {
        if (duration != null && duration.isFinite() && duration > 0) {
            if (duration % 86_400.0 == 0.0) return "${(duration / 86_400.0).toInt()}d"
            if (duration % 3_600.0 == 0.0) return "${(duration / 3_600.0).toInt()}h"
            return "${(duration / 60.0).roundToInt().coerceAtLeast(1)}m"
        }
        return label?.trim()?.takeIf { it.isNotEmpty() } ?: "—"
    }

    private fun osLabel(os: String?): String? = when (os) {
        "darwin" -> "macOS"
        "win32" -> "Windows"
        "linux" -> "Linux"
        else -> null
    }

    private fun providerDisplayName(provider: String): String = when (provider.lowercase(Locale.ROOT)) {
        "antigravity", "antigravity-acp" -> "Antigravity"
        "claude", "claude-code", "claude-p" -> "Claude"
        "codex" -> "Codex"
        "grok", "grok-build" -> "Grok"
        "kimi", "kimi-code" -> "Kimi"
        else -> provider.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
    }

    private fun loadTone(ratio: Double): MachineOverviewTone = when {
        ratio >= 0.95 -> MachineOverviewTone.CRITICAL
        ratio >= 0.85 -> MachineOverviewTone.WARNING
        else -> MachineOverviewTone.NORMAL
    }

    private fun diskTone(freeTenthsGiB: Int, totalTenthsGiB: Int): MachineOverviewTone {
        if (totalTenthsGiB <= 0) return MachineOverviewTone.NORMAL
        val freeRatio = freeTenthsGiB.coerceAtLeast(0).toDouble() / totalTenthsGiB.toDouble()
        return when {
            freeRatio <= 0.05 || freeTenthsGiB < 50 -> MachineOverviewTone.CRITICAL
            freeRatio <= 0.10 || freeTenthsGiB < 150 -> MachineOverviewTone.WARNING
            else -> MachineOverviewTone.NORMAL
        }
    }

    private fun quotaTone(usedPercent: Int): MachineOverviewTone = when {
        usedPercent >= 95 -> MachineOverviewTone.CRITICAL
        usedPercent >= 80 -> MachineOverviewTone.WARNING
        else -> MachineOverviewTone.NORMAL
    }

    private fun clamp01(value: Double): Double = if (value.isFinite()) value.coerceIn(0.0, 1.0) else 0.0

    private fun formatCompact(value: Double): String {
        if (!value.isFinite() || value < 0) return "0"
        if (value >= 100) return value.roundToInt().toString()
        val rounded = (value * 10.0).roundToInt() / 10.0
        return if (rounded % 1.0 == 0.0) rounded.toInt().toString() else String.format(Locale.US, "%.1f", rounded)
    }

    private fun formatTenthsGiB(tenthsGiB: Int): String {
        val safe = tenthsGiB.coerceAtLeast(0).toDouble()
        return if (safe >= TIB_IN_TENTHS_GIB) "${formatCompact(safe / TIB_IN_TENTHS_GIB)}T"
        else "${formatCompact(safe / 10.0)}G"
    }

    private fun formatTenthsGiBPair(numeratorTenthsGiB: Int, totalTenthsGiB: Int): String {
        val safeNum = numeratorTenthsGiB.coerceAtLeast(0).toDouble()
        val safeTotal = totalTenthsGiB.coerceAtLeast(1).toDouble()
        val totalIsTiB = safeTotal >= TIB_IN_TENTHS_GIB
        val numIsTiB = safeNum >= TIB_IN_TENTHS_GIB
        if (safeNum == 0.0 || totalIsTiB == numIsTiB) {
            val divisor = if (totalIsTiB) TIB_IN_TENTHS_GIB else 10.0
            val suffix = if (totalIsTiB) "T" else "G"
            return "${formatCompact(safeNum / divisor)}/${formatCompact(safeTotal / divisor)}$suffix"
        }
        return "${formatTenthsGiB(numeratorTenthsGiB)}/${formatTenthsGiB(totalTenthsGiB)}"
    }
}

@Composable
internal fun CreateMachineOverview(
    overview: CreateMachineOverviewState,
    onInspectQuota: (MachineAgentQuotaItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        DeviceTelemetryCluster(overview)
        if (overview.agentQuotas.isNotEmpty()) {
            AgentQuotaCluster(overview.agentQuotas, onInspectQuota)
        }
    }
}

@Composable
private fun OverviewSectionLabel(
    title: String,
    metric: String,
) {
    val colors = LodyTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = LodyTheme.typography.caption.copy(fontSize = 11.sp),
            color = colors.textTertiary,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = metric,
            style = LodyTheme.typography.caption.copy(fontSize = 11.sp),
            color = colors.textTertiary,
        )
    }
}

@Composable
private fun DeviceTelemetryCluster(overview: CreateMachineOverviewState) {
    val colors = LodyTheme.colors
    val statusDescription = when (overview.status) {
        MachineOverviewStatus.ONLINE -> stringResource(R.string.settings_agent_online)
        MachineOverviewStatus.OFFLINE -> stringResource(R.string.settings_agent_offline)
        MachineOverviewStatus.UNKNOWN -> ""
    }
    val deviceDescription = listOfNotNull(overview.osLabel, overview.hardwareSpec, statusDescription.takeIf { it.isNotEmpty() }).joinToString(", ")

    if (overview.metrics.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            OverviewSectionLabel(
                title = stringResource(R.string.create_overview_device),
                metric = stringResource(R.string.create_overview_used),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(LodyRadius.xl))
                    .background(colors.fillTertiary)
                    .padding(horizontal = LodySpacing.lg, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(min = 62.dp)
                        .semantics(mergeDescendants = true) { contentDescription = deviceDescription },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(contentAlignment = Alignment.BottomEnd) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(colors.bgBase),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = machineIcon(overview.machineKind),
                                contentDescription = null,
                                tint = colors.iconPrimary,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                        MachineStatusDot(overview.status, size = 9.dp, modifier = Modifier.offset(x = 2.dp, y = 2.dp))
                    }
                    val spec = overview.hardwareSpec ?: overview.osLabel
                    if (spec != null) {
                        Text(
                            text = spec,
                            style = LodyTheme.typography.caption.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                fontFeatureSettings = "tnum",
                            ),
                            color = colors.textTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .width(0.5.dp)
                        .height(40.dp)
                        .background(colors.borderSubtle.copy(alpha = 0.6f)),
                )

                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    overview.metrics.forEach { metric ->
                        HardwareArcGauge(metric = metric, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    } else {
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(colors.fillTertiary)
                .semantics(mergeDescendants = true) { contentDescription = deviceDescription }
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            Box(contentAlignment = Alignment.BottomEnd) {
                Icon(
                    imageVector = machineIcon(overview.machineKind),
                    contentDescription = null,
                    tint = if (overview.status == MachineOverviewStatus.OFFLINE) colors.iconTertiary else colors.iconPrimary,
                    modifier = Modifier.size(16.dp),
                )
                MachineStatusDot(overview.status, size = 7.dp, modifier = Modifier.offset(x = 3.dp, y = 2.dp))
            }
            overview.osLabel?.let { os ->
                Text(
                    text = os,
                    style = LodyTheme.typography.caption.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                    color = colors.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun MachineStatusDot(
    status: MachineOverviewStatus,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val fill = when (status) {
        MachineOverviewStatus.ONLINE -> colors.successDefault
        MachineOverviewStatus.OFFLINE -> colors.iconTertiary
        MachineOverviewStatus.UNKNOWN -> colors.bgBase
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(fill)
            .border(
                width = 1.5.dp,
                color = if (status == MachineOverviewStatus.UNKNOWN) colors.iconTertiary else colors.bgBase,
                shape = CircleShape,
            ),
    )
}

@Composable
private fun HardwareArcGauge(
    metric: MachineTelemetryMetric,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val tint = when (metric.tone) {
        MachineOverviewTone.NORMAL -> colors.textPrimary
        MachineOverviewTone.WARNING -> colors.warningDefault
        MachineOverviewTone.CRITICAL -> colors.dangerDefault
    }
    val iconTint = when (metric.tone) {
        MachineOverviewTone.NORMAL -> colors.iconSecondary
        MachineOverviewTone.WARNING -> colors.warningDefault
        MachineOverviewTone.CRITICAL -> colors.dangerDefault
    }
    val icon: ImageVector = when (metric.kind) {
        TelemetryKind.CPU -> LodyIcons.Cpu
        TelemetryKind.MEMORY -> LodyIcons.MemoryStick
        TelemetryKind.DISK -> LodyIcons.HardDrive
    }
    val animatedFraction by animateFloatAsState(
        targetValue = metric.fraction,
        animationSpec = tween(LodyMotion.baseMillis),
        label = "hardware-gauge",
    )

    Column(
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = metric.accessibilityLabel },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(modifier = Modifier.size(36.dp), contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.size(36.dp)) {
                val stroke = 3.dp.toPx()
                val inset = stroke / 2f
                val arcSize = Size(size.width - stroke, size.height - stroke)
                val topLeft = Offset(inset, inset)
                drawArc(
                    color = colors.fillSecondary,
                    startAngle = 150f,
                    sweepAngle = 240f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
                if (animatedFraction > 0f) {
                    drawArc(
                        color = tint,
                        startAngle = 150f,
                        sweepAngle = 240f * animatedFraction.coerceAtLeast(0.02f),
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                }
            }
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(13.dp),
            )
        }
        Text(
            text = metric.value,
            style = LodyTheme.typography.caption.copy(
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum",
            ),
            color = tint,
            maxLines = 1,
            modifier = Modifier.offset(y = (-2).dp),
        )
    }
}

@Composable
private fun AgentQuotaCluster(
    items: List<MachineAgentQuotaItem>,
    onInspectQuota: (MachineAgentQuotaItem) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        OverviewSectionLabel(
            title = stringResource(R.string.create_overview_quota),
            metric = stringResource(R.string.create_overview_used),
        )
        when {
            items.size == 1 -> {
                SingleAgentQuotaCard(item = items.first(), onClick = { onInspectQuota(items.first()) })
            }
            items.size <= 3 -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items.forEach { item ->
                        AgentQuotaRingTile(
                            item = item,
                            onClick = { onInspectQuota(item) },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                    }
                }
            }
            else -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Max)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items.forEach { item ->
                        AgentQuotaRingTile(
                            item = item,
                            onClick = { onInspectQuota(item) },
                            modifier = Modifier
                                .width(108.dp)
                                .fillMaxHeight(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentQuotaRings(
    provider: String,
    windows: List<MachineAgentQuotaWindow>,
    outerDiameter: Dp = 46.dp,
) {
    val colors = LodyTheme.colors
    val outer = windows.firstOrNull()
    val inner = windows.getOrNull(1)
    val hasInner = inner != null

    val outerAnimated by animateFloatAsState(
        targetValue = outer?.usedFraction ?: 0f,
        animationSpec = tween(LodyMotion.baseMillis),
        label = "quota-outer",
    )
    val innerAnimated by animateFloatAsState(
        targetValue = inner?.usedFraction ?: 0f,
        animationSpec = tween(LodyMotion.baseMillis),
        label = "quota-inner",
    )

    val outerColor = outer?.let { quotaRingColor(it.tone, isInner = false) } ?: colors.textPrimary
    val innerColor = inner?.let { quotaRingColor(it.tone, isInner = true) } ?: colors.textSecondary
    val markSize = if (hasInner) 16.dp else 19.dp

    Box(modifier = Modifier.size(outerDiameter + 4.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(outerDiameter)) {
            val outerStroke = (if (hasInner) 3.2.dp else 3.6.dp).toPx()
            val innerStroke = 2.6.dp.toPx()
            val gap = 2.25.dp.toPx()

            if (outer != null) {
                val inset = outerStroke / 2f
                val arcSize = Size(size.width - outerStroke, size.height - outerStroke)
                drawArc(
                    color = colors.fillSecondary,
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = outerStroke),
                )
                if (outerAnimated > 0f) {
                    drawArc(
                        color = outerColor,
                        startAngle = -90f,
                        sweepAngle = 360f * outerAnimated.coerceAtLeast(0.02f),
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = outerStroke, cap = StrokeCap.Round),
                    )
                }
            }

            if (inner != null) {
                val innerInset = outerStroke + gap + innerStroke / 2f
                val innerDim = (size.width - innerInset * 2f).coerceAtLeast(1f)
                val innerSize = Size(innerDim, innerDim)
                drawArc(
                    color = colors.fillSecondary.copy(alpha = 0.85f),
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(innerInset, innerInset),
                    size = innerSize,
                    style = Stroke(width = innerStroke),
                )
                if (innerAnimated > 0f) {
                    drawArc(
                        color = innerColor,
                        startAngle = -90f,
                        sweepAngle = 360f * innerAnimated.coerceAtLeast(0.02f),
                        useCenter = false,
                        topLeft = Offset(innerInset, innerInset),
                        size = innerSize,
                        style = Stroke(width = innerStroke, cap = StrokeCap.Round),
                    )
                }
            }
        }
        AgentMark("builtin", provider, colors.iconPrimary, Modifier.size(markSize))
    }
}

@Composable
private fun AgentQuotaRingTile(
    item: MachineAgentQuotaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val shape = RoundedCornerShape(16.dp)
    val usedLabel = stringResource(R.string.create_overview_used)
    val description = buildString {
        append(item.name)
        append(", ")
        append(usedLabel)
        append(' ')
        append(item.primaryWindows.joinToString(", ") { "${it.shortLabel} ${it.usedPercent}%" })
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(colors.fillTertiary)
            .then(if (item.active) Modifier.border(1.dp, colors.borderStrong, shape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AgentQuotaRings(provider = item.provider, windows = item.primaryWindows, outerDiameter = 46.dp)

            item.disambiguator?.let { label ->
                Text(
                    text = label,
                    style = LodyTheme.typography.caption.copy(fontSize = 10.sp, fontWeight = FontWeight.Medium),
                    color = colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                item.primaryWindows.forEachIndexed { index, window ->
                    QuotaWindowMicroRow(window = window, isSecondary = index > 0)
                }
            }
        }

        if (item.extraWindowCount > 0) {
            Text(
                text = "+${item.extraWindowCount}",
                style = LodyTheme.typography.caption.copy(
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
                color = colors.textTertiary,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 7.dp, end = 8.dp),
            )
        }
    }
}

@Composable
private fun SingleAgentQuotaCard(
    item: MachineAgentQuotaItem,
    onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    val shape = RoundedCornerShape(LodyRadius.xl)
    val usedLabel = stringResource(R.string.create_overview_used)
    val description = buildString {
        append(item.name)
        append(", ")
        append(usedLabel)
        append(' ')
        append(item.primaryWindows.joinToString(", ") { "${it.shortLabel} ${it.usedPercent}%" })
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.fillTertiary)
            .then(if (item.active) Modifier.border(1.dp, colors.borderStrong, shape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .padding(horizontal = LodySpacing.lg, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        AgentQuotaRings(provider = item.provider, windows = item.primaryWindows, outerDiameter = 46.dp)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item.primaryWindows.forEachIndexed { index, window ->
                val fillColor = quotaRingColor(window.tone, isInner = index > 0)
                val animatedFraction by animateFloatAsState(
                    targetValue = window.usedFraction,
                    animationSpec = tween(LodyMotion.baseMillis),
                    label = "single-quota-bar",
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Text(
                        text = window.shortLabel,
                        style = LodyTheme.typography.caption.copy(
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        ),
                        color = colors.textTertiary,
                        modifier = Modifier.widthIn(min = 24.dp),
                        maxLines = 1,
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(5.dp)
                            .clip(CircleShape)
                            .background(colors.fillSecondary),
                    ) {
                        if (animatedFraction > 0f) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(animatedFraction.coerceIn(0.02f, 1f))
                                    .clip(CircleShape)
                                    .background(fillColor),
                            )
                        }
                    }
                    Text(
                        text = "${window.usedPercent}%",
                        style = LodyTheme.typography.caption.copy(
                            fontSize = 12.sp,
                            fontWeight = if (index > 0) FontWeight.Normal else FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        ),
                        color = fillColor,
                        modifier = Modifier.widthIn(min = 34.dp),
                    )
                }
            }
        }
        if (item.extraWindowCount > 0) {
            Text(
                text = "+${item.extraWindowCount}",
                style = LodyTheme.typography.caption.copy(
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
                color = colors.textTertiary,
            )
        }
    }
}

@Composable
private fun QuotaWindowMicroRow(
    window: MachineAgentQuotaWindow,
    isSecondary: Boolean,
) {
    val colors = LodyTheme.colors
    val dotColor = quotaRingColor(window.tone, isInner = isSecondary)
    val valueColor = when (window.tone) {
        MachineOverviewTone.CRITICAL -> colors.dangerDefault
        MachineOverviewTone.WARNING -> colors.warningDefault
        MachineOverviewTone.NORMAL -> if (isSecondary) colors.textSecondary else colors.textPrimary
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(4.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Text(
            text = window.shortLabel,
            style = LodyTheme.typography.caption.copy(fontSize = 10.5.sp, fontFeatureSettings = "tnum"),
            color = colors.textTertiary,
            maxLines = 1,
        )
        Text(
            text = "${window.usedPercent}%",
            style = LodyTheme.typography.caption.copy(
                fontSize = 11.sp,
                fontWeight = if (isSecondary) FontWeight.Normal else FontWeight.Medium,
                fontFeatureSettings = "tnum",
            ),
            color = valueColor,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CreateQuotaDetailSheet(
    item: MachineAgentQuotaItem,
    onDismiss: () -> Unit,
) {
    val colors = LodyTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.bgBase,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = LodyLayout.screenPaddingX)
                .padding(bottom = LodySpacing.xxl),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                AgentMark("builtin", item.provider, colors.iconPrimary, Modifier.size(LodyIconSize.md))
                Text(
                    text = item.name,
                    style = LodyTheme.typography.headline,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(R.string.create_overview_used),
                    style = LodyTheme.typography.caption,
                    color = colors.textTertiary,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
                item.allWindows.forEach { window ->
                    val barColor = quotaRingColor(window.tone, isInner = false)
                    val durationName = usageWindowName(window.duration)
                    val fullTitle = listOfNotNull(
                        window.quotaName,
                        durationName,
                        window.rawLabel?.takeUnless { it.equals(window.quotaName, ignoreCase = true) },
                    ).joinToString(" · ")
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = fullTitle,
                                style = LodyTheme.typography.body,
                                color = colors.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${window.usedPercent}%",
                                style = LodyTheme.typography.footnote.copy(
                                    fontWeight = FontWeight.Medium,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = barColor,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(CircleShape)
                                .background(colors.fillSecondary),
                        ) {
                            if (window.usedFraction > 0f) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .fillMaxWidth(window.usedFraction.coerceIn(0.02f, 1f))
                                        .clip(CircleShape)
                                        .background(barColor),
                                )
                            }
                        }
                        window.resetsAt?.takeIf { it.isFinite() && it > 0.0 }?.let { ResetTime(it) }
                    }
                }
            }
        }
    }
}

@Composable
private fun quotaRingColor(tone: MachineOverviewTone, isInner: Boolean): Color {
    val colors = LodyTheme.colors
    return when (tone) {
        MachineOverviewTone.CRITICAL -> colors.dangerDefault
        MachineOverviewTone.WARNING -> colors.warningDefault
        MachineOverviewTone.NORMAL -> if (isInner) colors.textSecondary.copy(alpha = 0.75f) else colors.textPrimary
    }
}
