package app.lody.android.diagnostics

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.lody.android.chat.ChatEntry
import app.lody.android.chat.ChatHeader
import app.lody.android.chat.ChatMarkdownStore
import app.lody.android.chat.ChatTranscript
import app.lody.android.chat.ConversationOutlineController
import app.lody.android.chat.MarkdownBlocks
import app.lody.android.chat.MoreActions
import app.lody.android.chat.ScopedConversationOutlineOverlay
import app.lody.android.chat.TurnIdentity
import app.lody.android.chat.TurnLayout
import app.lody.android.chat.rememberTranscriptListState
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LodyMenuIcons
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodyRoundGlassButton
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyBackdropSource
import app.lody.android.designsystem.lodyFloatingCapsule
import app.lody.android.designsystem.rememberLodyBackdrop
import app.lody.android.home.HingeGeometry
import app.lody.android.home.HingeOrientation
import app.lody.android.home.InspectorPaneHost
import app.lody.android.home.LocalLodyInspector
import app.lody.android.home.LocalLodyWindowMetrics
import app.lody.android.home.LodyHomeLayout
import app.lody.android.home.LodyInspectorController
import app.lody.android.home.LodyWindowMetrics
import app.lody.android.home.rememberLodyWindowMetrics
import app.lody.android.runtime.TurnItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Offline debug probe for the in-conversation outline rail, scrub preview card, and bottom
 * directory sheet ([ChatHeader] + [ChatTranscript] + [ScopedConversationOutlineOverlay]) over a
 * real [LocalLodyBackdrop], without requiring sign-in or touching account data.
 *
 * adb shell am start -n ai.lody.android/app.lody.android.diagnostics.ConversationOutlineProbeActivity \
 *   --ez dark false --ez openSheet false
 */
class ConversationOutlineProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = intent.getBooleanExtra("dark", false)
        val initialOpenSheet = intent.getBooleanExtra("openSheet", false)
        val simulateTabletop = intent.getBooleanExtra("tabletop", false)
        if (intent.getBooleanExtra("landscape", false)) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        val barStyle = if (dark) {
            SystemBarStyle.dark(Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        super.onCreate(savedInstanceState)

        setContent {
            LodyTheme(darkTheme = dark) {
                val colors = LodyTheme.colors
                val realMetrics = rememberLodyWindowMetrics(this@ConversationOutlineProbeActivity)
                val windowMetrics = if (simulateTabletop && realMetrics.tabletop == null) {
                    val half = realMetrics.heightDp * 0.52f
                    LodyWindowMetrics(
                        widthDp = realMetrics.widthDp,
                        heightDp = realMetrics.heightDp,
                        hinge = HingeGeometry(
                            orientation = HingeOrientation.Horizontal,
                            halfOpened = true,
                            isSeparating = true,
                            boundsLeftDp = 0f,
                            boundsTopDp = half,
                            boundsRightDp = realMetrics.widthDp,
                            boundsBottomDp = half + 12f,
                        ),
                    )
                } else {
                    realMetrics
                }
                val inspectorController = remember { LodyInspectorController() }
                val activeInspector = inspectorController.takeIf { windowMetrics.layout.showsInspectorColumn }
                val backdrop = rememberLodyBackdrop(colors.bgBase)
                val listState = rememberTranscriptListState()
                val outlineController = remember { ConversationOutlineController() }
                val scope = rememberCoroutineScope()
                var entries by remember { mutableStateOf(buildInitialRounds()) }
                var historyHasMore by remember { mutableStateOf(true) }
                var historyLoading by remember { mutableStateOf(false) }
                var loadedBatches by remember { mutableIntStateOf(0) }
                var scrollToLatest by remember { mutableIntStateOf(0) }
                var awayFromLatest by remember { mutableStateOf(false) }
                val headerHeight = LodySize.controlLg + LodySpacing.md
                val composerHeight = 64.dp
                val tabletop = windowMetrics.tabletop

                LaunchedEffect(initialOpenSheet, outlineController.available) {
                    if (initialOpenSheet && outlineController.available) {
                        outlineController.openSheet()
                    }
                }

                fun loadEarlier() {
                    if (historyLoading || !historyHasMore) return
                    historyLoading = true
                    scope.launch {
                        delay(350)
                        val batch = loadedBatches + 1
                        entries = buildEarlierRounds(batch) + entries
                        loadedBatches = batch
                        historyHasMore = batch < 2
                        historyLoading = false
                    }
                }

                CompositionLocalProvider(
                    LocalLodyBackdrop provides backdrop,
                    LocalLodyWindowMetrics provides windowMetrics,
                    LocalLodyInspector provides activeInspector,
                ) {
                    Scaffold(
                        containerColor = colors.bgBase,
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    ) { innerPadding ->
                        val safePadding = WindowInsets.safeDrawing.asPaddingValues()
                        val topRoom = safePadding.calculateTopPadding() + headerHeight
                        val bottomRoom = safePadding.calculateBottomPadding() + composerHeight + LodySpacing.md
                        val inspectorEntry = activeInspector?.activePanel
                        val inspectorWidthDp = when (val layout = windowMetrics.layout) {
                            is LodyHomeLayout.Regular.Wide -> layout.inspectorWidthDp.dp
                            is LodyHomeLayout.Regular.Book -> layout.trailingWidthDp.dp
                            LodyHomeLayout.Compact -> 0.dp
                        }
                        Row(Modifier.fillMaxSize().padding(innerPadding)) {
                            Box(Modifier.weight(1f).fillMaxHeight()) {
                                Box(
                                    Modifier
                                        .then(
                                            if (tabletop != null) Modifier.fillMaxWidth().height(tabletop.topHeightDp.dp)
                                            else Modifier.fillMaxSize(),
                                        )
                                        .lodyBackdropSource(backdrop),
                                ) {
                                    ChatTranscript(
                                        entries = entries,
                                        modifier = Modifier.fillMaxSize(),
                                        contentPadding = PaddingValues(
                                            top = topRoom,
                                            bottom = if (tabletop != null) LodySpacing.md else bottomRoom,
                                        ),
                                        state = listState,
                                        scrollToLatest = scrollToLatest,
                                        historyHasMore = historyHasMore,
                                        historyLoading = historyLoading,
                                        loadEarlier = { loadEarlier() },
                                        onAwayFromLatest = { awayFromLatest = it },
                                        outlineController = outlineController,
                                        outlineRailEnabled = true,
                                    )
                                }
                                ScopedConversationOutlineOverlay(
                                    controller = outlineController,
                                    listState = listState,
                                    enabled = true,
                                    topInset = topRoom,
                                    bottomInsetProvider = { bottomRoom },
                                    overlayCrowdedProvider = { false },
                                    historyHasMore = historyHasMore,
                                    historyLoading = historyLoading,
                                    tabletop = tabletop,
                                    onLoadEarlier = { loadEarlier() },
                                )
                                ChatHeader(
                                    title = "安卓端对话目录体验评审",
                                    tabs = emptyList(),
                                    closedTabs = emptyList(),
                                    currentId = "outline-probe",
                                    creating = false,
                                    busy = null,
                                    onBack = { finish() },
                                    onSelectTab = {},
                                    onNewTab = {},
                                    onChangeTab = { _, _ -> },
                                    machine = "Mac Studio",
                                    machineOnline = true,
                                    actions = MoreActions(
                                        onOutline = { outlineController.openSheet() },
                                        outlineAvailable = { outlineController.available },
                                    ),
                                )
                                if (awayFromLatest) {
                                    LodyRoundGlassButton(
                                        icon = LodyMenuIcons.ArrowDown,
                                        contentDescription = "Scroll to latest",
                                        onClick = { scrollToLatest++ },
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .windowInsetsPadding(WindowInsets.navigationBars)
                                            .padding(end = LodySpacing.lg, bottom = composerHeight + LodySpacing.md),
                                        visualSize = LodySize.controlSm,
                                        surfaceAlpha = LodyOpacity.floatingSurface,
                                    )
                                }
                                // Representative floating glass composer capsule at the bottom edge.
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .windowInsetsPadding(WindowInsets.navigationBars)
                                        .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm)
                                        .height(48.dp)
                                        .lodyFloatingCapsule(surfaceAlpha = LodyOpacity.floatingSurface)
                                        .padding(horizontal = LodySpacing.lg),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    Text(
                                        text = "Work with Lody",
                                        style = LodyTheme.typography.body,
                                        color = colors.textPlaceholder,
                                    )
                                }
                            }
                            if (inspectorEntry != null && inspectorWidthDp > 0.dp) {
                                InspectorPaneHost(
                                    entry = inspectorEntry,
                                    modifier = Modifier.width(inspectorWidthDp).fillMaxHeight(),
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

    private fun round(
        id: String,
        time: String,
        prompt: String,
        replyBlocks: List<String>,
        worked: String = "Worked for 6s",
    ): List<ChatEntry> {
        val user = TurnIdentity(name = "Xudong", time = time)
        val assistant = TurnIdentity(name = "Lody", time = time)
        val textId = "$id-t"
        val joined = replyBlocks.joinToString("\n\n")
        return listOf(
            ChatEntry.User(id = "$id-u", text = prompt, who = user),
            ChatEntry.Assistant(
                id = "$id-a",
                layout = TurnLayout.build("$id-a", listOf(TurnItem.Text(textId, joined)), finished = true),
                prose = mapOf(textId to md(*replyBlocks.toTypedArray())),
                who = assistant,
                worked = worked,
            ),
        )
    }

    private fun buildEarlierRounds(batch: Int): List<ChatEntry> = listOf(
        round(
            "early-$batch-1",
            "13:0$batch",
            "先帮我看一下安卓端 ChatTranscript 的底层滚动模型是正向还是反向？",
            listOf("安卓端 `ChatTranscript` 使用 `reverseLayout = true` 的底部锚定 `LazyColumn`，index 0 固定是 `transcript-end`，流式输出向上生长不会抖动。"),
        ),
        round(
            "early-$batch-2",
            "13:1$batch",
            "LodyGlass 浮层挂在哪个位置才不会触发 RenderNode 循环采样？",
            listOf("所有悬浮玻璃组件必须挂在 `.lodyBackdropSource(backdrop)` 子树之外，和 `ChatHeader`、`ScopedTranscriptBottomOverlay` 同级。"),
        ),
    ).flatten()

    private fun buildInitialRounds(): List<ChatEntry> = listOf(
        round(
            "r1",
            "13:20",
            "目前安卓端 Lody 的会话页有没有多轮对话快速切换功能？",
            listOf("目前没有全局多轮跳转轨道或大纲目录，仅支持一键回到底部、全文查找（Find）和引用回跳原文。"),
        ),
        round(
            "r2",
            "13:22",
            "去分析一下 Lody 上游桌面端是怎么实现 Conversation Outline 的",
            listOf(
                "上游桌面端在 `conversation-outline.ts` 和 `conversation-outline-rail.tsx` 实现了一套左侧刻度轨道：",
                "- 用户轮次达到 **4 轮**后自动挂载，agent 发起的首轮不计入阈值。\n- 每轮按正文总字数分为 4 档视觉权重（`<700 / 700 / 1500 / 3000`），忽略工具日志输出，避免所有代码修改轮都拉满。\n- 鼠标靠近时按高斯钟形曲线平滑放大刻度，并在右侧弹出单个复用的摘要预览卡，点击后通过 `scrollRowToTop` 精准跳到该轮顶部。",
                "桌面端依赖 `min-width: 928px` 容器查询和鼠标 hover 意图预测，因此移动端 Web 和 iOS 目前都没有开启。",
            ),
        ),
        round(
            "r3",
            "13:25",
            "手机竖屏左边缘有全屏右滑返回手势，把轨道放右侧怎么样？",
            listOf("非常合适！放右侧垂直居中不仅避开左边缘 `BackGesture`，而且刚好落在右手大拇指自然操作区。刻度改为右对齐、向左生长，预览卡浮在轨道左侧，整体和桌面端形成镜像对称。"),
        ),
        round(
            "r4",
            "13:28",
            "超长会话里如果有几十轮对话，刻度线会不会塞不下？",
            listOf(
                "轨道最大高度限制在安全阅读区的 **50%（上限 320 dp）**。当轮次超过可容纳刻度数时，视觉上按等距地标（Landmark）抽样渲染，同时保留首尾端点。",
                "手指在轨道上拖动时仍按完整连续比例映射到 `0..lastIndex`，所以即使 80 轮对话也能用大拇指无遗漏地扫到每一轮，并配合高亮指示条平滑插值移动。",
            ),
        ),
        round(
            "r5",
            "13:31",
            "如果只靠盲拖怕找不到具体哪一轮，怎么兼顾精准定位？",
            listOf(
                "支持两种零冲突手势：\n1. **按住拖动（Scrub）**：超过 160ms 或拖动超过 touchSlop 即刻进入滑选，左侧浮出 Liquid Glass 预览卡（显示 `#序号/总数`、用户提问与助手回复摘要），逐轮震动反馈，松手直跳。\n2. **轻点（Tap）**：短按轨道胶囊不拖动，直接弹出底部玻璃目录弹窗（`LodyGlassFormSheet`），可完整浏览全部已加载轮次。",
            ),
        ),
        round(
            "r6",
            "13:34",
            "流式输出的时候每秒几十个 token，大纲重算会不会拖慢列表帧率？",
            listOf(
                "不会。我们做了三层隔离来守住 120Hz 流畅度：",
                "1. **双缓冲引用缓存（IdentityHashMap）**：已完成的轮次 O(1) 命中指针缓存，只有当前正在吐字的那一轮截取前 960 字符清洗 Markdown。\n2. **数组引用复用**：当摘要和字数权重档位未变化时，直接返回旧列表引用，跳过 Compose 重组。\n3. **状态彻底隔离**：`ConversationOutlineController` 独立于 `ChatScreen`，滚动追踪与跳转绝不触发顶层 `ChatScreen`、顶栏或输入框重组。\n\n" +
                    "另外所有刻度线和活跃指示条都在单个 `Canvas` 里绘制，零逐行 Composable 开销，哪怕 100 轮对话的拖动也能稳跑满帧。",
            ),
        ),
        round(
            "r7",
            "13:37",
            "反向布局（reverseLayout = true）下怎么算当前正在看哪一轮？",
            listOf(
                "在底部锚定列表里，index 0 是最底部最新消息，index 越大越靠上越早。我们为每轮记录首行在 `KeyOrder` 中的反向索引，滚动时通过二分查找定位最后一个顶部已到达视口顶边（含 24px 容差）的轮次；当列表停在最底部时，直接强制高亮最后一轮，避免末尾短回复高亮卡在前一轮。",
            ),
        ),
        round(
            "r8",
            "13:40",
            "如果更早的历史消息还没加载进来，目录里怎么提示？",
            listOf("当 `historyHasMore == true` 时，底部目录 Sheet 顶部会展示一张「加载更早的消息」卡片并提示当前仅显示已加载轮次；点击后直接触发 `loadOlder`，新轮次回来后会立刻刷新目录列表，无需关闭重开。"),
        ),
        round(
            "r9",
            "13:43",
            "还有哪些界面状态需要自动隐藏右侧轨道避免遮挡？",
            listOf("当键盘弹起空间拥挤、会话内搜索栏（Find）展开、分享多选模式开启、横屏半折叠（tabletop）或会话退到后台时，轨道会立刻隐藏并取消悬停计时，防止和其它浮层重叠。另外轨道启用时会自动关闭右侧细滚动条，视觉更干净。"),
        ),
        round(
            "r10",
            "13:46",
            "最后确认一下，点击跳转后会不会又被自动拉回底部？",
            listOf("跳转时会同步取消未读锚点并通知 `TranscriptFollowState` 进入暂停跟随态，然后用 `BottomAnchoredTranscriptGeometry.alignTopScrollDeltaPx` 把目标用户气泡顶部精确贴齐在悬浮顶栏下方。只有当你跳到最底一轮且回复已在底边时，才会自然恢复跟随最新输出。"),
        ),
    ).flatten()
}
