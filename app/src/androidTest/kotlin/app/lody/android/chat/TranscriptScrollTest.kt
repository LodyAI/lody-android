package app.lody.android.chat

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.os.SystemClock
import app.lody.android.designsystem.LodyTheme
import app.lody.android.diagnostics.CreateSessionProbeActivity
import app.lody.android.runtime.ProposalCard
import app.lody.android.runtime.ScheduleRule
import app.lody.android.runtime.TurnItem
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranscriptScrollTest {
    @Test fun delayedTranscriptStartsAtEndAndFollowsViewportChanges() {
        val entries = mutableStateOf(emptyList<ChatEntry>())
        val height = mutableStateOf(600)
        val jump = mutableStateOf(0)
        lateinit var list: LazyListState
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    list = remember { LazyListState() }
                    LodyTheme {
                        Box(Modifier.fillMaxWidth().height(height.value.dp)) {
                            ChatTranscript(entries.value, state = list, scrollToLatest = jump.value)
                        }
                    }
                }
            }
            SystemClock.sleep(300)
            scenario.onActivity {
                entries.value = (0 until 100).map { ChatEntry.User("row-$it", "Message $it\n".repeat(5), TurnIdentity("Fixture"), Delivery.Sent) }
            }
            fun assertAtEnd(label: String) {
                val deadline = SystemClock.uptimeMillis() + 5_000
                var more = true
                while (SystemClock.uptimeMillis() < deadline) {
                    scenario.onActivity { more = list.layoutInfo.totalItemsCount == 0 || list.canScrollBackward }
                    if (!more) break
                    SystemClock.sleep(50)
                }
                assertFalse(label, more)
            }
            assertAtEnd("First asynchronous transcript must open at its end")
            scenario.onActivity { height.value = 280 }
            SystemClock.sleep(200)
            assertAtEnd("Keyboard/composer resize must retain the bottom anchor")
            scenario.onActivity { entries.value = entries.value + ChatEntry.User("tail", "New message\n".repeat(15), TurnIdentity("Fixture"), Delivery.Sent) }
            SystemClock.sleep(200)
            assertAtEnd("A new tall tail must remain fully visible")
            // A genuine touch drag pauses following. Neither new content nor a viewport
            // resize may pull a reader away from older messages; the explicit jump resumes it.
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
                "input swipe 500 220 500 540 400",
            ).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
            SystemClock.sleep(500)
            scenario.onActivity { assertTrue("Drag must leave the tail", list.canScrollBackward) }
            scenario.onActivity {
                entries.value = entries.value + ChatEntry.User("later", "Later message", TurnIdentity("Fixture"), Delivery.Sent)
                height.value = 220
            }
            SystemClock.sleep(500)
            scenario.onActivity { assertTrue("Reading position must survive content and viewport changes", list.canScrollBackward) }
            scenario.onActivity { jump.value++ }
            SystemClock.sleep(200)
            assertAtEnd("Explicit jump resumes following")
        }
    }

    @Test fun bottomContentPaddingGrowthRetainsEndWhileFollowingAndPreservesOffsetAfterDrag() {
        val entries = mutableStateOf((0 until 100).map { ChatEntry.User("row-$it", "Message $it\n".repeat(5), TurnIdentity("Fixture"), Delivery.Sent) })
        val bottomPadding = mutableStateOf(0)
        val jump = mutableStateOf(0)
        // Created before the composition so the first assertion cannot race the first frame;
        // `remember` inside `setContent` is only assigned once the activity draws.
        val list = LazyListState()
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        Box(Modifier.fillMaxWidth().height(600.dp)) {
                            ChatTranscript(
                                entries.value,
                                contentPadding = PaddingValues(bottom = bottomPadding.value.dp),
                                state = list,
                                scrollToLatest = jump.value,
                            )
                        }
                    }
                }
            }
            fun assertAtEnd(label: String) {
                val deadline = SystemClock.uptimeMillis() + 5_000
                var more = true
                while (SystemClock.uptimeMillis() < deadline) {
                    scenario.onActivity { more = list.layoutInfo.totalItemsCount == 0 || list.canScrollBackward }
                    if (!more) break
                    SystemClock.sleep(50)
                }
                assertFalse(label, more)
            }
            assertAtEnd("Transcript starts at end before bottom dock measurement")
            scenario.onActivity { bottomPadding.value = 180 }
            SystemClock.sleep(200)
            assertAtEnd("Bottom padding growth must keep following at the end")
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
                "input swipe 500 220 500 540 400",
            ).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
            SystemClock.sleep(500)
            var anchorKey: Any? = null
            var anchorOffset = -1
            scenario.onActivity {
                assertTrue("Drag must leave the tail", list.canScrollBackward)
                anchorKey = list.layoutInfo.visibleItemsInfo.firstOrNull()?.key
                anchorOffset = list.firstVisibleItemScrollOffset
            }
            assertTrue("Expected a visible anchor item after drag", anchorKey != null)
            scenario.onActivity {
                bottomPadding.value = 240
                entries.value = entries.value + ChatEntry.User("later", "Later message", TurnIdentity("Fixture"), Delivery.Sent)
            }
            SystemClock.sleep(500)
            scenario.onActivity {
                assertTrue("Reading position stays away from tail when bottom padding changes", list.canScrollBackward)
                assertEquals("First visible item stays anchored", anchorKey, list.layoutInfo.visibleItemsInfo.firstOrNull()?.key)
                assertEquals("Scroll offset stays anchored", anchorOffset, list.firstVisibleItemScrollOffset)
            }
            scenario.onActivity { jump.value++ }
            SystemClock.sleep(200)
            assertAtEnd("Explicit jump resumes following with bottom padding")
        }
    }

    @Test fun fastScrollMarkdownTranscriptNeverOverlapsAndMeasuresSynchronously() {
        val sampleBlockMarkdown = """
            ## Architecture summary

            Refreshing fails when `AuthSession.refresh()` throws on `401` instead of distinguishing network failures from expired credentials. See [design](https://example.com/design).

            | Component | Change | Risk |
            | --- | --- | --- |
            | `AuthSession.kt` | Separate `401` from network error | Low |
            | `CatalogRepository.kt` | Disconnect on expiry | Medium |

            ```kotlin
            suspend fun refresh(): String {
                return "ok"
            }
            ```

            1. First step with `inlineCode()` and **bold** text
            2. Second step with *italic* text
            3. Third step
        """.trimIndent()
        val blocks = MarkdownBlockSplitter.split(sampleBlockMarkdown)
        val entries = mutableStateOf(
            (0 until 12).flatMap { turn ->
                listOf(
                    ChatEntry.User("u-$turn", "Question $turn", TurnIdentity("User"), Delivery.Sent),
                    ChatEntry.Assistant.prose("a-$turn", MarkdownBlocks(blocks, streaming = false), TurnIdentity("Agent")),
                )
            },
        )
        val list = LazyListState()
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        Box(Modifier.fillMaxWidth().height(700.dp)) {
                            ChatTranscript(entries.value, state = list)
                        }
                    }
                }
            }
            SystemClock.sleep(400)
            fun assertNoOverlap(phase: String) {
                scenario.onActivity {
                    val visible = list.layoutInfo.visibleItemsInfo
                    assertTrue("$phase: expected visible items", visible.isNotEmpty())
                    for (i in 0 until visible.lastIndex) {
                        val current = visible[i]
                        val next = visible[i + 1]
                        assertTrue("$phase: item ${current.key} measured 0 height", current.size > 0)
                        assertTrue(
                            "$phase: item ${current.key} (${current.offset}+${current.size}) overlapped ${next.key} (${next.offset})",
                            current.offset + current.size <= next.offset,
                        )
                    }
                }
            }
            assertNoOverlap("initial-bottom")
            repeat(3) { step ->
                InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
                    "input swipe 500 400 500 1500 80",
                ).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
                SystemClock.sleep(150)
                assertNoOverlap("fling-up-$step")
            }
            repeat(2) { step ->
                InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
                    "input swipe 500 1500 500 400 80",
                ).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
                SystemClock.sleep(150)
                assertNoOverlap("fling-down-$step")
            }
        }
    }

    @Test fun historyPrependPreservesAnchorWithoutJumpingToTop() {
        val initial = (20 until 50).map {
            ChatEntry.User("msg-$it", "Message $it\n".repeat(4), TurnIdentity("Fixture"), Delivery.Sent)
        }
        val entries = mutableStateOf(initial)
        val list = LazyListState()
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        Box(Modifier.fillMaxWidth().height(600.dp)) {
                            ChatTranscript(entries.value, state = list)
                        }
                    }
                }
            }
            SystemClock.sleep(400)
            // Drag up away from tail so the reader is inspecting mid-history.
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
                "input swipe 500 400 500 1100 300",
            ).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
            SystemClock.sleep(600)

            var anchorKey: Any? = null
            var anchorOffset = 0
            scenario.onActivity {
                val first = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key != "history-earlier" }
                anchorKey = first?.key
                anchorOffset = first?.offset ?: 0
            }
            assertTrue("Expected a visible anchor row before prepend", anchorKey != null)

            // Prepend 15 older turns ahead of the existing transcript.
            val older = (5 until 20).map {
                ChatEntry.User("msg-$it", "Earlier message $it\n".repeat(4), TurnIdentity("Fixture"), Delivery.Sent)
            }
            scenario.onActivity { entries.value = older + entries.value }
            SystemClock.sleep(400)

            scenario.onActivity {
                val restored = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == anchorKey }
                assertTrue("Anchor row $anchorKey must remain visible after history prepend", restored != null)
                val drift = kotlin.math.abs((restored?.offset ?: Int.MAX_VALUE) - anchorOffset)
                assertTrue("Anchor offset drifted by ${drift}px (expected <= 4px)", drift <= 4)
            }
        }
    }

    @Test fun streamingProseAboveTrailingProposalCardKeepsCardPinnedWithoutJitter() {
        val proposal = ProposalCard(
            entryId = "sys",
            itemId = "prop-1",
            kind = "schedule",
            action = "create",
            title = "Every minute hello",
            prompt = "Reply only with hello.",
            destination = "current",
            rule = ScheduleRule(kind = "minutes", every = 1),
        )
        val systemCard = ChatEntry.Operations("sys", emptyList(), proposals = listOf(proposal))
        fun streamingEntries(paragraphs: List<String>): List<ChatEntry> = listOf(
            ChatEntry.User("u-0", "Create a schedule and write a long story.", TurnIdentity("User"), Delivery.Sent),
            ChatEntry.Assistant.prose("a-0", MarkdownBlocks(paragraphs, streaming = true), TurnIdentity("Agent"), working = true),
            systemCard,
        )
        val initialParagraphs = (1..12).map { "Initial paragraph $it with enough text to overflow the viewport cleanly." }
        val entries = mutableStateOf(streamingEntries(initialParagraphs))
        val list = LazyListState()
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        Box(Modifier.fillMaxWidth().height(640.dp)) {
                            ChatTranscript(
                                entries.value,
                                contentPadding = PaddingValues(bottom = 84.dp),
                                state = list,
                                meId = "me",
                                decideProposal = { _, _ -> },
                            )
                        }
                    }
                }
            }
            SystemClock.sleep(300)
            var restingCardOffset = -1
            scenario.onActivity {
                assertFalse("Should start at tail", list.canScrollBackward)
                val card = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "sys#proposals" }
                assertTrue("Trailing proposal card must be visible", card != null)
                restingCardOffset = card!!.offset
            }
            val grown = initialParagraphs.toMutableList()
            repeat(10) { burst ->
                grown += "Streaming burst $burst line one with dramatic dialogue."
                grown += "Streaming burst $burst second paragraph added in the same tick."
                scenario.onActivity { entries.value = streamingEntries(grown.toList()) }
                SystemClock.sleep(50)
                scenario.onActivity {
                    assertFalse("Burst $burst must stay pinned to the bottom", list.canScrollBackward)
                    val card = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "sys#proposals" }
                    assertTrue("Burst $burst must keep proposal card visible", card != null)
                    assertEquals(
                        "Burst $burst must not shift the proposal card vertically",
                        restingCardOffset,
                        card!!.offset,
                    )
                }
            }
        }
    }

    @Test fun disclosureToggleKeepsRowAnchoredAcrossExpandAndCollapse() {
        val tools = (1..12).map { i ->
            TurnItem.Tool(
                id = "tool-$i",
                kind = "execute",
                title = "echo step $i",
                status = "completed",
            )
        }
        val items = listOf(TurnItem.Text("intro", "Investigating the failure across multiple files.")) +
            tools +
            listOf(TurnItem.Text("answer", "Final answer after running all commands.\n".repeat(4)))
        val assistant = ChatEntry.Assistant(
            id = "a-target",
            layout = TurnLayout.build("a-target", items, finished = true),
            prose = mapOf(
                "intro" to MarkdownBlocks(listOf("Investigating the failure across multiple files."), streaming = false),
                "answer" to MarkdownBlocks(listOf("Final answer after running all commands.\n".repeat(4)), streaming = false),
            ),
            who = TurnIdentity("Agent"),
            worked = "Worked for 12s",
            working = false,
        )
        val history = (0 until 8).map { i ->
            ChatEntry.User("u-$i", "Earlier message $i\n".repeat(3), TurnIdentity("User"), Delivery.Sent)
        } + listOf(
            ChatEntry.User("u-target", "Run the diagnostic commands.", TurnIdentity("User"), Delivery.Sent),
            assistant,
        )
        val entries = mutableStateOf<List<ChatEntry>>(history)
        val list = LazyListState()
        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            var tapX = 0
            var tapY = 0
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        Box(Modifier.fillMaxWidth().height(640.dp)) {
                            ChatTranscript(entries.value, state = list)
                        }
                    }
                }
            }
            SystemClock.sleep(400)
            var initialTopEdge = -1
            scenario.onActivity { activity ->
                val layout = list.layoutInfo
                val worked = layout.visibleItemsInfo.firstOrNull { it.key == "a-target#worked" }
                assertTrue("Worked disclosure must be visible", worked != null)
                initialTopEdge = worked!!.offset + worked.size
                val visibleHeight = layout.viewportEndOffset - layout.afterContentPadding
                val centerYFromTop = visibleHeight - (worked.offset + worked.size / 2)
                val loc = IntArray(2)
                activity.window.decorView.findViewById<android.view.View>(android.R.id.content).getLocationOnScreen(loc)
                tapX = loc[0] + 180
                tapY = loc[1] + centerYFromTop
            }
            // Tap to expand "Worked for 12s": row must keep its top edge anchored.
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
                "input tap $tapX $tapY",
            ).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
            SystemClock.sleep(300)
            scenario.onActivity {
                val worked = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "a-target#worked" }
                assertTrue("Worked disclosure must stay visible after expand", worked != null)
                val drift = kotlin.math.abs((worked!!.offset + worked.size) - initialTopEdge)
                assertTrue("Worked disclosure drifted by ${drift}px on expand (expected <= 2px)", drift <= 2)
            }
            // Tap again to collapse: row must keep its top edge anchored.
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
                "input tap $tapX $tapY",
            ).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
            SystemClock.sleep(300)
            scenario.onActivity {
                val worked = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "a-target#worked" }
                assertTrue("Worked disclosure must stay visible after collapse", worked != null)
                val drift = kotlin.math.abs((worked!!.offset + worked.size) - initialTopEdge)
                assertTrue("Worked disclosure drifted by ${drift}px on collapse (expected <= 2px)", drift <= 2)
            }
        }
    }

    @Test fun plainAndBlankTapsDismissKeyboardWithoutStealingSelectableTextInteractiveRowsOrSwipes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val tools = (1..12).map { i ->
            TurnItem.Tool(
                id = "tool-$i",
                kind = "execute",
                title = "echo step $i",
                status = "completed",
            )
        }
        val items = listOf(TurnItem.Text("intro", "Investigating the issue.")) +
            tools +
            listOf(TurnItem.Text("answer", "Final answer text."))
        val assistant = ChatEntry.Assistant(
            id = "a-tap",
            layout = TurnLayout.build("a-tap", items, finished = true),
            prose = mapOf(
                "intro" to MarkdownBlocks(listOf("Investigating the issue."), streaming = false),
                "answer" to MarkdownBlocks(listOf("Final answer text."), streaming = false),
            ),
            who = TurnIdentity("Agent"),
            worked = "Worked for 12s",
            working = false,
        )
        val history = (0 until 6).map { i ->
            ChatEntry.User("u-$i", "Earlier message $i\n".repeat(3), TurnIdentity("User"), Delivery.Sent)
        } + listOf(
            ChatEntry.User("u-tap", "Short prompt", TurnIdentity("User"), Delivery.Sent),
            assistant,
        )
        val list = LazyListState()
        val blankDismissCount = AtomicInteger(0)
        val bubbleDismissCount = AtomicInteger(0)

        fun findNodeBounds(label: String): Rect {
            val deadline = SystemClock.uptimeMillis() + 5_000
            while (SystemClock.uptimeMillis() < deadline) {
                var found: Rect? = null
                fun visit(node: AccessibilityNodeInfo) {
                    if (found != null) return
                    val t = node.text?.toString().orEmpty()
                    val d = node.contentDescription?.toString().orEmpty()
                    if (t.contains(label) || d.contains(label)) {
                        found = Rect().also { node.getBoundsInScreen(it) }
                        return
                    }
                    for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
                }
                automation.windows.mapNotNull { it.root }.forEach(::visit)
                found?.let { return it }
                SystemClock.sleep(50)
                instrumentation.waitForIdleSync()
            }
            throw AssertionError("Missing accessibility node containing: $label")
        }

        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            var contentRect = Rect()
            scenario.onActivity { activity ->
                activity.setContent {
                    CompositionLocalProvider(LocalMessageQuoter provides {}) {
                        LodyTheme {
                            Box(Modifier.fillMaxWidth().height(640.dp)) {
                                ChatTranscript(
                                    history,
                                    state = list,
                                    onPlainTap = { bubbleDismissCount.incrementAndGet() },
                                    onBlankTap = { blankDismissCount.incrementAndGet() },
                                )
                            }
                        }
                    }
                }
            }
            SystemClock.sleep(400)
            scenario.onActivity { activity ->
                val contentView = activity.window.decorView.findViewById<android.view.View>(android.R.id.content)
                val loc = IntArray(2)
                contentView.getLocationOnScreen(loc)
                contentRect = Rect(loc[0], loc[1], loc[0] + contentView.width, loc[1] + contentView.height)
            }
            fun tap(x: Int, y: Int) {
                automation.executeShellCommand(
                    "input tap $x $y",
                ).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
                SystemClock.sleep(250)
            }

            val userBounds = findNodeBounds("Short prompt")
            val proseBounds = findNodeBounds("Final answer text.")

            val blankX = contentRect.left + (userBounds.left - contentRect.left) / 3
            tap(blankX, userBounds.centerY())
            assertEquals("Tapping blank transcript margin must invoke onBlankTap", 1, blankDismissCount.get())
            assertEquals("Tapping blank margin must not invoke onPlainTap", 0, bubbleDismissCount.get())

            tap(userBounds.centerX(), userBounds.centerY())
            assertEquals("Tapping plain user bubble must invoke onPlainTap", 1, bubbleDismissCount.get())
            assertEquals("Tapping plain user bubble must not double-fire onBlankTap", 1, blankDismissCount.get())

            tap(proseBounds.centerX(), proseBounds.centerY())
            assertEquals("Tapping selectable assistant prose must not fire onBlankTap (iOS parity)", 1, blankDismissCount.get())
            assertEquals("Tapping selectable assistant prose must not fire onPlainTap", 1, bubbleDismissCount.get())

            val workedBounds = findNodeBounds("Worked for 12s")
            var beforeRows = 0
            scenario.onActivity { beforeRows = list.layoutInfo.totalItemsCount }
            tap(workedBounds.centerX(), workedBounds.centerY())
            // The folded intro and activity group become lazy rows once the row toggles. Waiting on the
            // list's own layout (not the accessibility tree) keeps the assertion independent of how long
            // this slow emulator takes to publish the new semantics and draw the frame.
            var afterRows = beforeRows
            val expandDeadline = SystemClock.uptimeMillis() + 10_000
            while (SystemClock.uptimeMillis() < expandDeadline) {
                scenario.onActivity { afterRows = list.layoutInfo.totalItemsCount }
                if (afterRows > beforeRows) break
                SystemClock.sleep(50)
            }
            assertTrue("Tapping actionable disclosure row must expand it", afterRows > beforeRows)
            assertEquals("Tapping actionable disclosure row must not fire onBlankTap", 1, blankDismissCount.get())
            assertEquals("Tapping actionable disclosure row must not fire onPlainTap", 1, bubbleDismissCount.get())

            // Start the drag on the blank left margin: a drag that begins on a clickable user bubble can
            // be read as a tap if a move event is dropped under emulator load.
            val swipeX = contentRect.left + 20
            val swipeStartY = contentRect.top + (contentRect.height() * 0.35f).toInt()
            val swipeEndY = contentRect.top + (contentRect.height() * 0.75f).toInt()
            automation.executeShellCommand(
                "input swipe $swipeX $swipeStartY $swipeX $swipeEndY 300",
            ).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
            SystemClock.sleep(300)
            scenario.onActivity { assertTrue("Swipe must scroll the transcript", list.canScrollBackward) }
            assertEquals("Dragging the transcript must not trigger onBlankTap", 1, blankDismissCount.get())
            assertEquals("Dragging the transcript must not trigger onPlainTap", 1, bubbleDismissCount.get())
        }
    }
}
