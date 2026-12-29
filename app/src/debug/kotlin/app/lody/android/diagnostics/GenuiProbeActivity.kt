package app.lody.android.diagnostics

import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.core.view.WindowCompat
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lody.android.chat.MarkdownBlock
import app.lody.android.chat.MarkdownBlockSplitter
import app.lody.android.chat.genui.GenuiDiagnostic
import app.lody.android.chat.genui.GenuiErrorView
import app.lody.android.chat.genui.GenuiHostActions
import app.lody.android.chat.genui.GenuiHtmlBlock
import app.lody.android.chat.genui.LocalGenuiHostActions
import app.lody.android.chat.genui.LocalGenuiSendPrompt
import app.lody.android.chat.genui.copyTextToClipboard
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.home.LodyHomeLayout
import app.lody.android.home.LocalLodyWindowMetrics
import app.lody.android.home.rememberLodyWindowMetrics

private enum class ProbeTab(val key: String, val label: String) {
    Sculpture("sculpture", "3D SVG"),
    Interactive("interactive", "Live/lody.*"),
    Html("html", "genui-html"),
    Catalog("catalog", "Catalog"),
    Error("error", "Errors"),
}

private enum class PanePreviewMode(val key: String, val label: String) {
    Auto("auto", "Auto"),
    Split("split", "Split 320"),
    Full("full", "Full 680"),
}

/**
 * Debug-only interactive probe exercising GenUI surfaces (`genui`, `genui-html`, `useInterval`,
 * SVG pointer/hit interaction, `lody.*` host actions, `GenuiErrorView`, inline `<Progress>`),
 * light/dark themes, and foldable adaptive widths.
 *
 * adb shell am start -n <pkg>/app.lody.android.diagnostics.GenuiProbeActivity \
 *   --ez dark true --es tab html --es pane split
 */
class GenuiProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        when (intent.getStringExtra("orientation")?.lowercase()) {
            "landscape" -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            "portrait" -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        val initialDark = if (intent.hasExtra("dark")) intent.getBooleanExtra("dark", false) else null
        val initialTab = ProbeTab.entries.firstOrNull {
            it.key.equals(intent.getStringExtra("tab"), ignoreCase = true)
        } ?: ProbeTab.Sculpture
        val initialPane = PanePreviewMode.entries.firstOrNull {
            it.key.equals(intent.getStringExtra("pane"), ignoreCase = true)
        } ?: PanePreviewMode.Auto

        setContent {
            val metrics = rememberLodyWindowMetrics(this)
            val systemDark = isSystemInDarkTheme()
            var dark by remember { mutableStateOf(initialDark ?: systemDark) }
            val view = LocalView.current
            SideEffect {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
            }
            CompositionLocalProvider(LocalLodyWindowMetrics provides metrics) {
                LodyTheme(darkTheme = dark) {
                    GenuiProbeScreen(
                        isDark = dark,
                        onToggleDark = { dark = !dark },
                        initialTab = initialTab,
                        initialPane = initialPane,
                    )
                }
            }
        }
    }
}

@Composable
private fun GenuiProbeScreen(
    isDark: Boolean,
    onToggleDark: () -> Unit,
    initialTab: ProbeTab,
    initialPane: PanePreviewMode,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val metrics = LocalLodyWindowMetrics.current
    val context = androidx.compose.ui.platform.LocalContext.current

    var activeTab by remember { mutableStateOf(initialTab) }
    var paneMode by remember { mutableStateOf(initialPane) }
    var lastEvent by remember { mutableStateOf<String?>(null) }

    val hostActions = remember(context) {
        GenuiHostActions(
            sendPrompt = { text -> lastEvent = "sendPrompt: $text" },
            fillPrompt = { text -> lastEvent = "fillPrompt: $text" },
            copyText = { text ->
                val ok = copyTextToClipboard(context, text)
                lastEvent = if (ok) "copy: $text" else "copy failed"
                ok
            },
            openFile = { target -> lastEvent = "openFile: $target" },
            openSession = { link -> lastEvent = "openSession: ${link.sessionId}" },
            openToday = { target -> lastEvent = "openToday: $target" },
            downloadText = { filename, content, mime -> lastEvent = "downloadText: $filename ($mime, ${content.length} chars)" },
            showToast = { msg, tone -> lastEvent = "toast[${tone.name.lowercase()}]: $msg" },
        )
    }

    val layoutName = when (val l = metrics.layout) {
        LodyHomeLayout.Compact -> "Compact"
        is LodyHomeLayout.Regular.Wide -> "Wide(sb=${l.sidebarWidthDp.toInt()})"
        is LodyHomeLayout.Regular.Book -> "Book(${l.leadingWidthDp.toInt()}|${l.trailingWidthDp.toInt()})"
    }
    val showMockSidebar = when (paneMode) {
        PanePreviewMode.Split -> metrics.widthDp >= 600f
        PanePreviewMode.Full -> false
        PanePreviewMode.Auto -> metrics.layout is LodyHomeLayout.Regular
    }

    CompositionLocalProvider(
        LocalGenuiHostActions provides hostActions,
        LocalGenuiSendPrompt provides hostActions.sendPrompt,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.bgBase)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            if (showMockSidebar) {
                val sidebarDp = when (val l = metrics.layout) {
                    is LodyHomeLayout.Regular.Wide -> l.sidebarWidthDp.dp
                    is LodyHomeLayout.Regular.Book -> l.leadingWidthDp.dp
                    else -> LodyHomeLayout.PREFERRED_SIDEBAR_DP.dp
                }
                Column(
                    modifier = Modifier
                        .width(sidebarDp)
                        .fillMaxHeight()
                        .background(colors.bgGrouped)
                        .padding(LodySpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Text("Chats (Foldable Sidebar)", style = type.bodyEmphasis, color = colors.textPrimary)
                    Text(
                        "${metrics.widthDp.toInt()}×${metrics.heightDp.toInt()} dp · $layoutName",
                        style = type.footnote,
                        color = colors.textSecondary,
                    )
                    HorizontalDivider(color = colors.borderSubtle)
                    listOf("GenUI 3D Sculpture", "HTML Dashboard", "Foldable Adaptive Test").forEachIndexed { idx, row ->
                        val selected = idx == 0
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(LodyRadius.md))
                                .background(if (selected) colors.fillSelected else colors.bgRaised)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Text(row, style = type.bodySmall, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Box(Modifier.width(1.dp).fillMaxHeight().background(colors.borderSubtle))
            }

            Box(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = LodyLayout.readableMaxWidth)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "GenUI · ${if (isDark) "Dark" else "Light"}",
                                style = type.headline,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${metrics.widthDp.toInt()}×${metrics.heightDp.toInt()} dp · $layoutName",
                                style = type.footnote,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (metrics.widthDp >= 600f) {
                                ProbeChip(
                                    label = paneMode.label,
                                    selected = showMockSidebar,
                                    onClick = {
                                        val entries = PanePreviewMode.entries
                                        paneMode = entries[(paneMode.ordinal + 1) % entries.size]
                                    },
                                )
                            }
                            ProbeChip(
                                label = if (isDark) "Light" else "Dark",
                                selected = false,
                                onClick = onToggleDark,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (tab in ProbeTab.entries) {
                            ProbeChip(
                                label = tab.label,
                                selected = activeTab == tab,
                                onClick = { activeTab = tab },
                            )
                        }
                    }

                    lastEvent?.let { ev ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(LodyRadius.sm))
                                .background(colors.accentSubtle)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(text = ev, style = type.footnote, color = colors.accentOnSubtle)
                        }
                    }

                    when (activeTab) {
                        ProbeTab.Sculpture -> MarkdownBlocksList(GenuiProbeFixtures.sculptureMarkdown)
                        ProbeTab.Interactive -> MarkdownBlocksList(GenuiProbeFixtures.interactiveMarkdown)
                        ProbeTab.Html -> GenuiHtmlShowcase()
                        ProbeTab.Catalog -> MarkdownBlocksList(GenuiProbeFixtures.catalogMarkdown)
                        ProbeTab.Error -> GenuiErrorShowcase()
                    }
                }
            }
        }
    }
}

@Composable
private fun ProbeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val shape = RoundedCornerShape(LodyRadius.full)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (selected) colors.accentSolid else colors.fillSecondary)
            .border(1.dp, if (selected) colors.accentSolid else colors.borderSubtle, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            style = type.footnote.copy(fontWeight = FontWeight.Medium),
            color = if (selected) colors.textOnAccent else colors.textPrimary,
            maxLines = 1,
        )
    }
}

@Composable
private fun MarkdownBlocksList(markdown: String) {
    val blocks = remember(markdown) { MarkdownBlockSplitter.split(markdown) }
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
            blocks.forEachIndexed { idx, block ->
                MarkdownBlock(text = block, findBlockKey = "probe-$idx")
            }
        }
    }
}

@Composable
private fun GenuiHtmlShowcase() {
    Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
        GenuiHtmlBlock(
            surfaceId = "probe-html-1",
            source = GenuiProbeHtmlFixtures.htmlDashboardSource,
            streaming = false,
            fallback = { MarkdownBlock("```html\n${GenuiProbeHtmlFixtures.htmlDashboardSource}\n```") },
        )
        GenuiHtmlBlock(
            surfaceId = "probe-html-2",
            source = GenuiProbeHtmlFixtures.htmlCanvasSource,
            streaming = false,
            fallback = { MarkdownBlock("```html\n${GenuiProbeHtmlFixtures.htmlCanvasSource}\n```") },
        )
        GenuiHtmlBlock(
            surfaceId = "probe-html-3",
            source = GenuiProbeHtmlFixtures.htmlCompactSourceA,
            streaming = false,
            fallback = { MarkdownBlock("```html\n${GenuiProbeHtmlFixtures.htmlCompactSourceA}\n```") },
        )
        GenuiHtmlBlock(
            surfaceId = "probe-html-4",
            source = GenuiProbeHtmlFixtures.htmlCompactSourceB,
            streaming = false,
            fallback = { MarkdownBlock("```html\n${GenuiProbeHtmlFixtures.htmlCompactSourceB}\n```") },
        )
        GenuiHtmlBlock(
            surfaceId = "probe-html-streaming",
            source = "<html>\n<head><title>Streaming Widget</title></head>\n<body>\n<p>Loading...</p>",
            streaming = true,
            fallback = {},
        )
    }
}

@Composable
private fun GenuiErrorShowcase() {
    Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
        GenuiErrorView(
            diagnostics = listOf(
                GenuiDiagnostic("parse", "Unexpected token at line 4:12"),
                GenuiDiagnostic("eval", "lody.sendPrompt() can only be called inside an event handler"),
            ),
        )
        GenuiErrorView(diagnostics = emptyList())
    }
}
