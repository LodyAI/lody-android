package app.lody.android.home

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.lody.android.R
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem as DropdownMenuItem
import app.lody.android.designsystem.LodyElevations
import app.lody.android.designsystem.LodyFormActionRow
import app.lody.android.designsystem.LodyFormDivider
import app.lody.android.designsystem.LodyFormSection
import app.lody.android.designsystem.LodyGlassButtonRole
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodyGlassPageHeader
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyBackdropSource
import app.lody.android.designsystem.lodyFloatingSurface
import app.lody.android.designsystem.rememberLodyBackdrop
import app.lody.android.diagnostics.CopyDiagnosticsResult
import app.lody.android.diagnostics.Diagnostics
import app.lody.android.diagnostics.DiagnosticsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Platform service port backing [DiagnosticsScreen], matching iOS `DiagnosticsService`. */
internal interface DiagnosticsService {
    suspend fun count(windowSeconds: Int): Int
    suspend fun copy(windowSeconds: Int): CopyDiagnosticsResult
    suspend fun share(windowSeconds: Int)
    suspend fun clear()
}

internal class LiveDiagnosticsService(
    private val context: Context,
) : DiagnosticsService {
    override suspend fun count(windowSeconds: Int): Int = withContext(Dispatchers.IO) {
        val store = Diagnostics.store ?: throw IOException("Diagnostics store unavailable")
        store.count(windowSeconds)
    }

    override suspend fun copy(windowSeconds: Int): CopyDiagnosticsResult {
        val result = withContext(Dispatchers.IO) { Diagnostics.buildCopyText(windowSeconds) }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: throw IOException("Clipboard unavailable")
        clipboard.setPrimaryClip(ClipData.newPlainText("Lody Diagnostics", result.text))
        return result
    }

    override suspend fun share(windowSeconds: Int) {
        val file = withContext(Dispatchers.IO) { Diagnostics.buildExportFile(context, windowSeconds) }
        Diagnostics.shareFile(context, file)
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        val store = Diagnostics.store ?: throw IOException("Diagnostics store unavailable")
        store.clear()
    }
}

private sealed interface DiagnosticsFeedback {
    data object ReadFailed : DiagnosticsFeedback
    data object CopyFailed : DiagnosticsFeedback
    data object ExportFailed : DiagnosticsFeedback
    data object ClearFailed : DiagnosticsFeedback
    data object Cleared : DiagnosticsFeedback
    data object Copied : DiagnosticsFeedback
    data class CopiedTruncated(val included: Int, val total: Int) : DiagnosticsFeedback
}

/**
 * Settings › Diagnostics (mirrors iOS `DiagnosticsController.swift`): select a time range, view
 * local event counts, copy diagnostics directly to clipboard or export `diagnostics.txt` via the
 * system share sheet, inspect privacy boundaries, and clear local records.
 */
@Composable
internal fun DiagnosticsScreen(
    onBack: () -> Unit,
    service: DiagnosticsService? = null,
) {
    val context = LocalContext.current
    val resolvedService = remember(service, context) { service ?: LiveDiagnosticsService(context) }
    val colors = LodyTheme.colors
    val pageColor = colors.bgGrouped
    val backdrop = rememberLodyBackdrop(pageColor)
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    var selectedRange by remember { mutableIntStateOf(3600) }
    var eventCount by remember { mutableStateOf<Int?>(null) }
    var working by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<DiagnosticsFeedback?>(null) }
    var requestId by remember { mutableIntStateOf(0) }
    var rangeMenuExpanded by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }

    fun loadCount(clearFeedback: Boolean = false) {
        if (clearFeedback) feedback = null
        val id = ++requestId
        eventCount = null
        scope.launch {
            try {
                val next = resolvedService.count(selectedRange)
                if (requestId != id) return@launch
                eventCount = next
                if (feedback == DiagnosticsFeedback.ReadFailed) feedback = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                if (requestId != id) return@launch
                feedback = DiagnosticsFeedback.ReadFailed
            }
        }
    }

    LaunchedEffect(resolvedService, selectedRange) {
        loadCount(clearFeedback = true)
    }

    DisposableEffect(lifecycleOwner, resolvedService) {
        var startedOnce = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (startedOnce) loadCount(clearFeedback = false)
                startedOnce = true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun runAction(block: suspend () -> Unit) {
        if (working) return
        working = true
        feedback = null
        scope.launch {
            try {
                block()
            } finally {
                working = false
            }
        }
    }

    val busyLabel = stringResource(R.string.diagnostics_working)
    val countLabel = when {
        eventCount != null -> pluralStringResource(R.plurals.diagnostics_events, eventCount!!, eventCount!!)
        feedback == DiagnosticsFeedback.ReadFailed -> "—"
        else -> stringResource(R.string.diagnostics_reading)
    }

    CompositionLocalProvider(LocalLodyBackdrop provides backdrop, LocalLodyGlassPage provides pageColor) {
        Column(Modifier.fillMaxSize().background(pageColor)) {
            LodyGlassPageHeader(
                title = stringResource(R.string.diagnostics_title),
                backLabel = stringResource(R.string.settings_agent_back),
                onBack = onBack,
                pageColor = pageColor,
            )

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("diagnostics-list")
                    .lodyBackdropSource(backdrop),
                contentPadding = PaddingValues(
                    start = LodyLayout.screenPaddingX,
                    end = LodyLayout.screenPaddingX,
                    top = LodySpacing.md,
                    bottom = LodySpacing.xxl,
                ),
                verticalArrangement = Arrangement.spacedBy(LodyLayout.sectionGap),
            ) {
                item(key = "export") {
                    LodyFormSection(footer = stringResource(R.string.diagnostics_export_hint)) {
                        Box(Modifier.fillMaxWidth()) {
                            DiagnosticsRangeRow(
                                label = stringResource(R.string.diagnostics_range_title),
                                value = diagnosticsRangeLabel(selectedRange),
                                enabled = !working,
                                onClick = { rangeMenuExpanded = true },
                            )
                            DropdownMenu(
                                expanded = rangeMenuExpanded,
                                onDismissRequest = { rangeMenuExpanded = false },
                            ) {
                                DiagnosticsStore.VALID_RANGES.forEach { range ->
                                    val selected = range == selectedRange
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                diagnosticsRangeLabel(range),
                                                style = LodyTheme.typography.body,
                                                color = colors.textPrimary,
                                            )
                                        },
                                        trailingIcon = if (selected) {
                                            {
                                                Icon(
                                                    LodyIcons.Check,
                                                    contentDescription = null,
                                                    tint = colors.accentDefault,
                                                    modifier = Modifier.size(LodyIconSize.sm),
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                        onClick = {
                                            rangeMenuExpanded = false
                                            if (range != selectedRange) {
                                                selectedRange = range
                                            }
                                        },
                                    )
                                }
                            }
                        }

                        LodyFormDivider()

                        DiagnosticsInfoRow(
                            title = countLabel,
                            icon = LodyIcons.Clock,
                            iconTint = colors.textSecondary,
                            modifier = Modifier.testTag("diagnostics-count"),
                        )

                        LodyFormDivider()

                        LodyFormActionRow(
                            title = if (working) busyLabel else stringResource(R.string.diagnostics_copy),
                            icon = LodyIcons.Copy,
                            tint = colors.accentDefault,
                            enabled = eventCount != null && !working,
                            modifier = Modifier.testTag("diagnostics-copy"),
                            onClick = {
                                runAction {
                                    try {
                                        val result = resolvedService.copy(selectedRange)
                                        feedback = if (result.truncated) {
                                            DiagnosticsFeedback.CopiedTruncated(result.includedRecords, result.totalRecords)
                                        } else {
                                            DiagnosticsFeedback.Copied
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Throwable) {
                                        feedback = DiagnosticsFeedback.CopyFailed
                                    }
                                }
                            },
                        )

                        LodyFormDivider()

                        LodyFormActionRow(
                            title = if (working) busyLabel else stringResource(R.string.diagnostics_export),
                            icon = LodyIcons.Share,
                            tint = colors.accentDefault,
                            enabled = eventCount != null && !working,
                            modifier = Modifier.testTag("diagnostics-export"),
                            onClick = {
                                runAction {
                                    try {
                                        resolvedService.share(selectedRange)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Throwable) {
                                        feedback = DiagnosticsFeedback.ExportFailed
                                    }
                                }
                            },
                        )
                    }
                }

                val topFeedback = feedback?.takeIf {
                    it != DiagnosticsFeedback.Cleared && it != DiagnosticsFeedback.ClearFailed
                }
                if (topFeedback != null) {
                    item(key = "feedback") {
                        LodyFormSection {
                            val isError = topFeedback is DiagnosticsFeedback.ReadFailed ||
                                topFeedback is DiagnosticsFeedback.CopyFailed ||
                                topFeedback is DiagnosticsFeedback.ExportFailed
                            val messageText = when (topFeedback) {
                                DiagnosticsFeedback.ReadFailed -> stringResource(R.string.diagnostics_read_failed)
                                DiagnosticsFeedback.CopyFailed -> stringResource(R.string.diagnostics_copy_failed)
                                DiagnosticsFeedback.ExportFailed -> stringResource(R.string.diagnostics_export_failed)
                                DiagnosticsFeedback.Copied -> stringResource(R.string.diagnostics_copied)
                                is DiagnosticsFeedback.CopiedTruncated -> stringResource(
                                    R.string.diagnostics_copied_truncated,
                                    topFeedback.included,
                                    topFeedback.total,
                                )
                                DiagnosticsFeedback.Cleared, DiagnosticsFeedback.ClearFailed -> ""
                            }
                            DiagnosticsInfoRow(
                                title = messageText,
                                icon = if (isError) LodyIcons.Alert else LodyIcons.Check,
                                iconTint = if (isError) colors.dangerDefault else colors.accentDefault,
                                textColor = if (isError) colors.dangerDefault else colors.textPrimary,
                                modifier = Modifier.testTag("diagnostics-feedback"),
                            )
                            if (topFeedback == DiagnosticsFeedback.ReadFailed && eventCount == null) {
                                LodyFormDivider()
                                LodyFormActionRow(
                                    title = stringResource(R.string.diagnostics_retry),
                                    icon = LodyIcons.Refresh,
                                    tint = colors.accentDefault,
                                    enabled = !working,
                                    modifier = Modifier.testTag("diagnostics-retry"),
                                    onClick = { loadCount(clearFeedback = true) },
                                )
                            }
                        }
                    }
                }

                item(key = "included") {
                    LodyFormSection(header = stringResource(R.string.diagnostics_included)) {
                        DiagnosticsInfoRow(
                            title = stringResource(R.string.diagnostics_versions),
                            icon = LodyIcons.Check,
                            iconTint = colors.accentDefault,
                        )
                        LodyFormDivider()
                        DiagnosticsInfoRow(
                            title = stringResource(R.string.diagnostics_event_info),
                            icon = LodyIcons.Check,
                            iconTint = colors.accentDefault,
                        )
                        LodyFormDivider()
                        DiagnosticsInfoRow(
                            title = stringResource(R.string.diagnostics_correlations),
                            icon = LodyIcons.Check,
                            iconTint = colors.accentDefault,
                        )
                    }
                }

                item(key = "excluded") {
                    LodyFormSection(header = stringResource(R.string.diagnostics_excluded)) {
                        DiagnosticsInfoRow(
                            title = stringResource(R.string.diagnostics_content),
                            icon = LodyIcons.Ban,
                            iconTint = colors.textSecondary,
                        )
                        LodyFormDivider()
                        DiagnosticsInfoRow(
                            title = stringResource(R.string.diagnostics_credentials),
                            icon = LodyIcons.Ban,
                            iconTint = colors.textSecondary,
                        )
                    }
                }

                item(key = "clear") {
                    val clearFeedback = feedback?.takeIf {
                        it == DiagnosticsFeedback.Cleared || it == DiagnosticsFeedback.ClearFailed
                    }
                    LodyFormSection(
                        modifier = Modifier.navigationBarsPadding(),
                        footer = stringResource(R.string.diagnostics_retention),
                    ) {
                        LodyFormActionRow(
                            title = if (working) busyLabel else stringResource(R.string.diagnostics_clear),
                            icon = LodyIcons.Trash,
                            tint = colors.dangerDefault,
                            enabled = !working,
                            modifier = Modifier.testTag("diagnostics-clear"),
                            onClick = { showClearConfirm = true },
                        )
                        if (clearFeedback != null) {
                            LodyFormDivider()
                            val failed = clearFeedback == DiagnosticsFeedback.ClearFailed
                            DiagnosticsInfoRow(
                                title = stringResource(
                                    if (failed) R.string.diagnostics_clear_failed else R.string.diagnostics_cleared,
                                ),
                                icon = if (failed) LodyIcons.Alert else LodyIcons.Check,
                                iconTint = if (failed) colors.dangerDefault else colors.textSecondary,
                                textColor = if (failed) colors.dangerDefault else colors.textSecondary,
                                modifier = Modifier.testTag("diagnostics-clear-feedback"),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showClearConfirm) {
        DiagnosticsClearDialog(
            onDismiss = { if (!working) showClearConfirm = false },
            onConfirm = {
                showClearConfirm = false
                runAction {
                    try {
                        resolvedService.clear()
                        feedback = DiagnosticsFeedback.Cleared
                        loadCount(clearFeedback = false)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        feedback = DiagnosticsFeedback.ClearFailed
                    }
                }
            },
        )
    }
}

@Composable
private fun diagnosticsRangeLabel(windowSeconds: Int): String = when (windowSeconds) {
    900 -> stringResource(R.string.diagnostics_range_quarter_hour)
    3600 -> stringResource(R.string.diagnostics_range_hour)
    86400 -> stringResource(R.string.diagnostics_range_day)
    604800 -> stringResource(R.string.diagnostics_range_week)
    else -> stringResource(R.string.diagnostics_range_hour)
}

@Composable
private fun DiagnosticsRangeRow(
    label: String,
    value: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlLg)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .testTag("diagnostics-range")
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = LodyTheme.typography.body,
            color = if (enabled) colors.textPrimary else colors.textDisabled,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            style = LodyTheme.typography.body,
            color = if (enabled) colors.textSecondary else colors.textDisabled,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(
            imageVector = LodyIcons.ChevronDown,
            contentDescription = null,
            tint = if (enabled) colors.iconTertiary else colors.iconDisabled,
            modifier = Modifier.size(LodyIconSize.sm),
        )
    }
}

@Composable
private fun DiagnosticsInfoRow(
    title: String,
    icon: ImageVector,
    iconTint: Color,
    modifier: Modifier = Modifier,
    textColor: Color = LodyTheme.colors.textPrimary,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlLg)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(LodyIconSize.md),
        )
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = LodyTheme.typography.body,
            color = textColor,
        )
    }
}

@Composable
private fun DiagnosticsClearDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = LodyTheme.colors
    val shape = RoundedCornerShape(LodyRadius.xl)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides colors.bgBase) {
            Box(
                Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    )
                    .padding(horizontal = LodySpacing.xxl),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    Modifier
                        .widthIn(max = 340.dp)
                        .fillMaxWidth()
                        .lodyFloatingSurface(
                            shape = shape,
                            elevation = LodyElevations.lg,
                            fillAlpha = LodyOpacity.glassControlFill,
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        )
                        .padding(LodySpacing.xl),
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
                ) {
                    Text(
                        text = stringResource(R.string.diagnostics_confirm_title),
                        style = LodyTheme.typography.headline,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = stringResource(R.string.diagnostics_confirm_hint),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                    )
                    Spacer(Modifier.height(LodySpacing.xs))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        LodyGlassCapsuleButton(
                            text = stringResource(R.string.settings_agent_cancel),
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f),
                        )
                        LodyGlassCapsuleButton(
                            text = stringResource(R.string.diagnostics_confirm),
                            onClick = onConfirm,
                            role = LodyGlassButtonRole.Destructive,
                            modifier = Modifier.weight(1f).testTag("diagnostics-confirm-clear"),
                        )
                    }
                }
            }
        }
    }
}
