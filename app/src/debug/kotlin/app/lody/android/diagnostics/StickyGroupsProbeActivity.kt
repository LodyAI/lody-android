package app.lody.android.diagnostics

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.lody.android.chat.ChatHeader
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodyTheme
import app.lody.android.home.ChatAttention
import app.lody.android.home.ChatItem
import app.lody.android.home.ChatRowDetail
import app.lody.android.home.HomeList
import app.lody.android.home.HomeSection
import app.lody.android.home.HomeSyncPill
import app.lody.android.home.HomeSyncShown

/** Offline production-list fixture; does not touch login, workspace, or preferences. */
class StickyGroupsProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val listReview = intent.getBooleanExtra("list-review", false)
        val sections = if (intent.getBooleanExtra("pins-review", false)) {
            app.lody.android.home.ChatListModel.home(app.lody.android.runtime.CatalogSnapshot(
                revision = 1, projects = emptyList(), machineIds = emptyList(), sessions = listOf(
                    app.lody.android.runtime.CatalogSession("pinned", "m", "p", "Pinned conversation", "running", false, true, "2026-11-07T00:00:00Z"),
                    app.lody.android.runtime.CatalogSession("regular", "m", "p", "Other conversation", "idle", false, false, "2026-11-07T00:00:00Z"),
                ),
            ), app.lody.android.home.HomeGrouping.Status)
        } else if (listReview) listOf(HomeSection("list-review", HomeSection.Header.Bucket(app.lody.android.home.TimeBucket.Today), listOf(
            ChatItem("list-review-unread", "Lody E2E improvements", ChatAttention.Unread, place = "Lody", prStatus = "merged", activityAt = System.currentTimeMillis() - 3_600_000),
            ChatItem("list-review-parent", "Local-first attachments", ChatAttention.Running, place = "Lody", prStatus = "open", prCi = "s", activityAt = System.currentTimeMillis() - 3_600_000, treeParent = true, childCount = 3, childAttention = ChatAttention.Waiting, childPreview = app.lody.android.home.FoldedChildPreview("Confirm storage changes", ChatAttention.Waiting, prStatus = "open", prCi = "s")),
            ChatItem("list-review-child-idle", "Review attachments PR", null, prStatus = "merged", activityAt = System.currentTimeMillis() - 3_600_000, nestedUnder = "list-review-parent", firstChild = true),
            ChatItem("list-review-child-waiting", "Confirm storage changes", ChatAttention.Waiting, place = "Loro", prStatus = "open", prCi = "s", activityAt = System.currentTimeMillis() - 3_600_000, nestedUnder = "list-review-parent"),
            ChatItem("list-review-child-failed", "Retry integration tests", ChatAttention.Failed, activityAt = System.currentTimeMillis() - 3_600_000, nestedUnder = "list-review-parent", lastChild = true),
            ChatItem("list-review-idle", "Native session synchronization", null, place = "Lody", prStatus = "queued", prCi = "s", activityAt = System.currentTimeMillis() - 3_600_000),
            ChatItem("list-review-plain", "A conversation without extra details", null, activityAt = System.currentTimeMillis() - 3_600_000),
        ))) else listOf("Alpha project", "Beta project", "Gamma project").mapIndexed { group, name ->
            HomeSection("group-$group", HomeSection.Header.Project(name), (1..18).map { row ->
                ChatItem("$group-$row", "Conversation ${group + 1}.$row", null)
            })
        }
        val dark = if (intent.hasExtra("dark")) intent.getBooleanExtra("dark", false) else null
        setContent {
            LodyTheme(darkTheme = dark ?: androidx.compose.foundation.isSystemInDarkTheme()) {
                Surface(color = LodyTheme.colors.bgBase) {
                    if (intent.getBooleanExtra("loading-review", false)) {
                        val colors = LodyTheme.colors
                        val type = LodyTheme.typography
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .navigationBarsPadding()
                                .verticalScroll(rememberScrollState())
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(24.dp),
                        ) {
                            Text("Jellyfish Loading · Size-Adaptive", style = type.headline, color = colors.textPrimary)

                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("HomeSyncPill (30 dp jellyfish · 20 dp check)", style = type.footnote, color = colors.textSecondary)
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    HomeSyncPill(HomeSyncShown.Syncing)
                                    HomeSyncPill(HomeSyncShown.Connecting)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    HomeSyncPill(HomeSyncShown.Recovered)
                                }
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Simulator Loading (48 dp · 2.5D Point Cloud)", style = type.footnote, color = colors.textSecondary)
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(210.dp)
                                        .clip(RoundedCornerShape(LodyRadius.xl))
                                        .background(colors.bgSunken),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        LodyLoadingIndicator(Modifier.size(LodySize.controlLg))
                                        Spacer(Modifier.height(12.dp))
                                        Text("Starting Android Emulator…", style = type.body, color = colors.textSecondary)
                                    }
                                }
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("Compact Inline Tier (< 24 dp)", style = type.footnote, color = colors.textSecondary)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.Bottom,
                                ) {
                                    listOf(12, 14, 16, 20).forEach { dpSize ->
                                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            LodyLoadingIndicator(Modifier.size(dpSize.dp))
                                            Text("${dpSize}dp", style = type.caption, color = colors.textTertiary)
                                        }
                                    }
                                }
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("Point-Cloud Tier (>= 24 dp)", style = type.footnote, color = colors.textSecondary)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.Bottom,
                                ) {
                                    listOf(24, 32, 40, 48, 64).forEach { dpSize ->
                                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            LodyLoadingIndicator(Modifier.size(dpSize.dp))
                                            Text("${dpSize}dp", style = type.caption, color = colors.textTertiary)
                                        }
                                    }
                                }
                            }
                        }
                    } else if (intent.getBooleanExtra("glass-review", false)) {
                        // Floating chrome over a scrolling list, as Home and the conversation draw it.
                        val page = LodyTheme.colors.bgBase
                        val backdrop = app.lody.android.designsystem.rememberLodyBackdrop(page)
                        androidx.compose.runtime.CompositionLocalProvider(app.lody.android.designsystem.LocalLodyBackdrop provides backdrop) {
                            Box(Modifier.fillMaxSize()) {
                                // HomeList marks the list as the page source itself; marking it here
                                // too would nest two sources on one backdrop.
                                HomeList(sections, setOf(ChatRowDetail.Project, ChatRowDetail.PullRequest), PaddingValues(top = 96.dp, bottom = 120.dp), empty = null, onOpenChat = {})
                                Box(Modifier.fillMaxSize()) { ChatHeader("Glass review", emptyList(), emptyList(), "current", false, null, {}, {}, {}, { _, _ -> }) }
                                Box(Modifier.align(Alignment.BottomCenter)) {
                                    var tab by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(app.lody.android.home.HomeTab.Chats) }
                                    app.lody.android.home.HomeBottomBar(tab, collapsed = false, onSelect = { tab = it }, onCreate = {})
                                }
                            }
                        }
                    } else if (intent.getBooleanExtra("pr-review", false)) {
                        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(28.dp)) {
                            Text("PR / CI · Web parity")
                            Text("None · Pass · Fail · Running · Expected")
                            listOf("open", "queued", "draft", "merged", "closed").forEach { status ->
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text(status)
                                    Row(horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                                        listOf("", "s", "f", "p", "x").forEach { ci ->
                                            app.lody.android.designsystem.LodyPullRequestIcon(status, ci, size = 24.dp)
                                        }
                                    }
                                }
                            }
                        }
                    } else if (intent.getBooleanExtra("context-review", false)) {
                        Box(Modifier.fillMaxSize().padding(16.dp)) {
                            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp)) {
                                app.lody.android.chat.ChatActionBar(
                                    app.lody.android.chat.SessionInfoBar("loro-dev/lody", "investigate-billing-cycle",
                                        app.lody.android.runtime.CatalogPullRequest("loro-dev/lody", 4223, "open"), 3338, 249,
                                        listOf(app.lody.android.chat.SessionInfoBar.Action.CommitAndPush)),
                                    {}, {},
                                )
                            }
                        }
                    } else if (intent.getBooleanExtra("tabs-review", false)) {
                        val tabs = listOf(
                            app.lody.android.runtime.CatalogSession("current", "machine", "project", "当前工作目录对话", "idle", false, false, "2026-11-06"),
                            app.lody.android.runtime.CatalogSession("other", "machine", "project", "检查附件上传", "running", false, false, "2026-11-06"),
                        )
                        Box(Modifier.fillMaxSize()) { ChatHeader(tabs[0].title, tabs, emptyList(), "current", false, null, {}, {}, {}, { _, _ -> }) }
                    } else HomeList(sections.map { it.copy(chats = it.chats.map { chat -> chat.copy(ownerId = "") }) }, if (listReview) setOf(ChatRowDetail.Project, ChatRowDetail.PullRequest) else emptySet(), PaddingValues(top = LodySize.controlLg), empty = null,
                        owners = if (intent.getBooleanExtra("owners", false)) mapOf("" to app.lody.android.auth.WorkspaceMember("", "Leon")) else null,
                        pinsLabels = !intent.getBooleanExtra("search", false), onOpenChat = {})
                }
            }
        }
    }
}
