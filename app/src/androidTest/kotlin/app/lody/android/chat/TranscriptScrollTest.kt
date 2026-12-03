package app.lody.android.chat

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.os.SystemClock
import app.lody.android.designsystem.LodyTheme
import app.lody.android.diagnostics.CreateSessionProbeActivity
import androidx.test.platform.app.InstrumentationRegistry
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
                    scenario.onActivity { more = list.layoutInfo.totalItemsCount == 0 || list.canScrollForward }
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
            scenario.onActivity { assertTrue("Drag must leave the tail", list.canScrollForward) }
            scenario.onActivity {
                entries.value = entries.value + ChatEntry.User("later", "Later message", TurnIdentity("Fixture"), Delivery.Sent)
                height.value = 220
            }
            SystemClock.sleep(500)
            scenario.onActivity { assertTrue("Reading position must survive content and viewport changes", list.canScrollForward) }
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
                    scenario.onActivity { more = list.layoutInfo.totalItemsCount == 0 || list.canScrollForward }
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
            var anchorIndex = -1
            var anchorOffset = -1
            scenario.onActivity {
                assertTrue("Drag must leave the tail", list.canScrollForward)
                anchorIndex = list.firstVisibleItemIndex
                anchorOffset = list.firstVisibleItemScrollOffset
            }
            scenario.onActivity {
                bottomPadding.value = 240
                entries.value = entries.value + ChatEntry.User("later", "Later message", TurnIdentity("Fixture"), Delivery.Sent)
            }
            SystemClock.sleep(500)
            scenario.onActivity {
                assertTrue("Reading position stays away from tail when bottom padding changes", list.canScrollForward)
                assertEquals("First visible item stays anchored", anchorIndex, list.firstVisibleItemIndex)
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
}
