package app.lody.android.diagnostics

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import app.lody.android.chat.ChatEntry
import app.lody.android.chat.ChatFindBar
import app.lody.android.chat.ChatFindController
import app.lody.android.chat.ChatHeader
import app.lody.android.chat.ChatMarkdownStore
import app.lody.android.chat.ChatTranscript
import app.lody.android.chat.MarkdownBlocks
import app.lody.android.chat.MoreActions
import app.lody.android.chat.TurnIdentity
import app.lody.android.chat.TurnLayout
import app.lody.android.chat.rememberTranscriptListState
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyBackdropSource
import app.lody.android.designsystem.rememberLodyBackdrop
import app.lody.android.runtime.TurnItem

/**
 * Offline debug probe for in-conversation full-text Find ([ChatHeader] + [ChatFindBar] +
 * [ChatTranscript] over [LocalLodyBackdrop]), without requiring login or touching account data.
 *
 * adb shell am start -n ai.lody.android/app.lody.android.diagnostics.ChatFindProbeActivity \
 *   --es query "cache" --ez partial true --ez dark false --ei steps 0
 */
class ChatFindProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val initialQuery = intent.getStringExtra("query") ?: "cache"
        val partial = intent.getBooleanExtra("partial", true)
        val dark = intent.getBooleanExtra("dark", false)
        val steps = intent.getIntExtra("steps", 0)
        val barStyle = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        super.onCreate(savedInstanceState)
        val entries = buildFixtureEntries()

        setContent {
            LodyTheme(darkTheme = dark) {
                val colors = LodyTheme.colors
                val density = LocalDensity.current
                val backdrop = rememberLodyBackdrop(colors.bgBase)
                val listState = rememberTranscriptListState()
                val findController = remember(initialQuery) { ChatFindController(initialQuery) }
                var findBarHeightPx by remember { mutableIntStateOf(0) }
                val headerHeight = LodySize.controlLg + LodySpacing.md

                LaunchedEffect(findController.totalMatches, steps) {
                    if (steps != 0 && findController.totalMatches > 0) {
                        val direction = if (steps > 0) 1 else -1
                        repeat(kotlin.math.abs(steps)) { findController.move(direction) }
                    }
                }

                CompositionLocalProvider(LocalLodyBackdrop provides backdrop) {
                    Scaffold(
                        containerColor = colors.bgBase,
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    ) { innerPadding ->
                        val headerRoom = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding() + headerHeight
                        val findBarRoom = if (findController.open) with(density) { findBarHeightPx.toDp() } else LodySpacing.none
                        Box(Modifier.fillMaxSize().padding(innerPadding)) {
                            Box(Modifier.fillMaxSize().lodyBackdropSource(backdrop)) {
                                ChatTranscript(
                                    entries = entries,
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(
                                        top = headerRoom + findBarRoom,
                                        bottom = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding() + LodySpacing.xl,
                                    ),
                                    state = listState,
                                    historyHasMore = partial,
                                    findController = findController,
                                )
                            }
                            ChatHeader(
                                title = "Cache Architecture Review",
                                tabs = emptyList(),
                                closedTabs = emptyList(),
                                currentId = "probe-session",
                                creating = false,
                                busy = null,
                                onBack = { finish() },
                                onSelectTab = {},
                                onNewTab = {},
                                onChangeTab = { _, _ -> },
                                machine = "Mac Studio",
                                machineOnline = true,
                                actions = MoreActions(
                                    onFind = { findController.openFind(initialQuery = "", keyboard = true) },
                                ),
                            )
                            if (findController.open) {
                                ChatFindBar(
                                    controller = findController,
                                    onDismiss = { findController.close() },
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(top = headerRoom)
                                        .onSizeChanged { findBarHeightPx = it.height },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun md(vararg blocks: String): MarkdownBlocks = MarkdownBlocks(
        blocks = blocks.toList(),
        streaming = false,
        parsedBlocks = blocks.map { ChatMarkdownStore.parseBlock(it) },
    )

    private fun buildFixtureEntries(): List<ChatEntry> {
        val user = TurnIdentity(name = "Leon", time = "18:42")
        val assistant = TurnIdentity(name = "Assistant", time = "18:43")
        val u1 = ChatEntry.User(
            id = "u1",
            text = "Can you check why our markdown cache invalidates on theme change and how the disk cache handles cold boots?",
            who = user,
        )
        val a1Answer = TurnItem.Text("t1", "summary")
        val a1Plan = TurnItem.ProposedPlan(
            id = "p1",
            markdown = "## Cache Plan\n\nKeep the **LRU cache** bounded at 512 blocks and clear stale cache keys on sign-out.",
            streaming = false,
        )
        val a1 = ChatEntry.Assistant(
            id = "a1",
            layout = TurnLayout.build("a1", listOf(a1Answer, a1Plan), finished = true),
            prose = mapOf(
                "t1" to md(
                    "The transcript uses a two-layer **cache**: an in-memory block cache for parsed AST nodes and an annotated text cache keyed by theme signature.",
                    "```kotlin\nobject ChatMarkdownStore {\n    private val cache = BoundedLruCache<String, ParsedMarkdownBlock>(512)\n    fun getOrParse(text: String) = cache.getOrPut(text) { parseBlock(text) }\n}\n```",
                    "| Layer | Scope | Eviction |\n| --- | --- | --- |\n| AST cache | Process | 512 entries / 8 MiB |\n| Code cache | Process | 256 entries / 4 MiB |\n| Disk cache | Account | Pruned on logout |",
                ),
                "p1" to md(
                    "## Cache Plan",
                    "Keep the **LRU cache** bounded at 512 blocks and clear stale cache keys on sign-out.",
                ),
            ),
            who = assistant,
        )
        val u2 = ChatEntry.User(
            id = "u2",
            text = "Looks solid! Does in-conversation search mutate the cache or highlight directly on layout?",
            who = user.copy(time = "18:44"),
        )
        val a2Answer = TurnItem.Text("t2", "answer")
        val a2 = ChatEntry.Assistant(
            id = "a2",
            layout = TurnLayout.build("a2", listOf(a2Answer), finished = true),
            prose = mapOf(
                "t2" to md(
                    "In-conversation Find draws highlights directly on `TextLayoutResult` geometry without touching the Markdown cache, syntax colors, or text selection.",
                ),
            ),
            who = assistant.copy(time = "18:44"),
        )
        return listOf(u1, a1, u2, a2)
    }
}
