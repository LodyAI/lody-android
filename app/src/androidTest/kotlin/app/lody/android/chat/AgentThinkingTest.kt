package app.lody.android.chat

import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lody.android.designsystem.LodyDarkColors
import app.lody.android.designsystem.LodyLightColors
import app.lody.android.designsystem.LodyTheme
import app.lody.android.diagnostics.CreateSessionProbeActivity
import app.lody.android.runtime.TurnItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AgentThinkingTest {
    private fun nodes(): List<AccessibilityNodeInfo> {
        val found = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) {
            found += node
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
        }
        InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow?.let(::visit)
        return found
    }

    private fun waitForNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            nodes().firstOrNull(predicate)?.let { return it }
            SystemClock.sleep(100)
        }
        return null
    }

    private fun hasClickableAncestor(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isClickable) return true
            current = current.parent
        }
        return false
    }

    private fun clickNode(node: AccessibilityNodeInfo) {
        var current: AccessibilityNodeInfo? = node
        while (current != null && !current.isClickable) current = current.parent
        assertNotNull("Expected clickable ancestor", current)
        assertTrue(current!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        SystemClock.sleep(350)
    }

    @Test
    fun streamingThoughtsExpandInPlaceMergeWithToolsFoldOnFinishAndKeepCopyAnswerOnly() {
        fun assistantEntry(items: List<TurnItem>, finished: Boolean, worked: String = ""): ChatEntry.Assistant {
            val prose = items.mapNotNull { item ->
                when (item) {
                    is TurnItem.Thought -> item.id to MarkdownBlocks(listOf(item.text), streaming = !finished)
                    is TurnItem.Text -> item.id to MarkdownBlocks(listOf(item.text), streaming = !finished)
                    else -> null
                }
            }.toMap()
            return ChatEntry.Assistant(
                id = "turn-thinking",
                layout = TurnLayout.build("turn-thinking", items, finished = finished),
                prose = prose,
                who = TurnIdentity("Claude"),
                worked = worked,
                working = !finished,
                startedAtMs = if (!finished) System.currentTimeMillis() - 2_000L else null,
            )
        }

        val thought1Initial = TurnItem.Thought("th-1", "Checking the layout pipeline.")
        val thought1Updated = TurnItem.Thought("th-1", "Checking the layout pipeline and streaming deltas.")
        val readTool = TurnItem.Tool("tc-1", "read", "Read TurnLayout.kt", "completed", "TurnLayout.kt")
        val thought2 = TurnItem.Thought("th-2", "Adjacent thoughts and tools should share one group.")
        val answer = TurnItem.Text("ans-1", "Thinking is now visible in expandable groups.")

        val entries = mutableStateOf<List<ChatEntry>>(listOf(assistantEntry(listOf(thought1Initial), finished = false)))
        val darkTheme = mutableStateOf(false)

        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme(darkTheme = darkTheme.value) {
                        ChatTranscript(entries.value)
                    }
                }
            }

            // 1. Streaming thought starts collapsed as "Thinking…".
            val thinkingHeader = waitForNode { it.text?.toString() == "Thinking…" && hasClickableAncestor(it) }
            assertNotNull("Thought-only live disclosure should read Thinking…", thinkingHeader)
            assertFalse("Thought text must stay hidden until expanded", nodes().any { it.text?.toString()?.contains("Checking the layout pipeline") == true })

            // 2. Tapping expands and shows the thinking text.
            clickNode(thinkingHeader!!)
            assertNotNull(
                "Expanded thinking text must appear",
                waitForNode { it.text?.toString()?.contains("Checking the layout pipeline.") == true },
            )

            // 3. Streaming delta updates the open thinking block in place.
            scenario.onActivity {
                entries.value = listOf(assistantEntry(listOf(thought1Updated), finished = false))
            }
            assertNotNull(
                "Updated thinking delta must render while expanded",
                waitForNode { it.text?.toString()?.contains("and streaming deltas.") == true },
            )

            // 4. Appending a tool and another thought merges into the SAME group and keeps it open.
            scenario.onActivity {
                entries.value = listOf(assistantEntry(listOf(thought1Updated, readTool, thought2), finished = false))
            }
            assertNotNull(
                "Merged group header should summarize tools",
                waitForNode { it.text?.toString()?.contains("Read 1 file") == true },
            )
            assertNotNull(
                "First thought remains visible when group stays open",
                waitForNode { it.text?.toString()?.contains("and streaming deltas.") == true },
            )
            assertNotNull(
                "Tool row renders alongside thoughts inside the shared group",
                waitForNode { it.text?.toString()?.contains("TurnLayout.kt") == true },
            )
            assertNotNull(
                "Trailing thought renders in chronological order",
                waitForNode { it.text?.toString()?.contains("should share one group.") == true },
            )

            // 5. Completing the turn with an answer folds earlier work under "Worked for 8s"
            // while keeping the final answer visible and answer-only copy intact.
            scenario.onActivity {
                entries.value = listOf(
                    assistantEntry(
                        listOf(thought1Updated, readTool, thought2, answer),
                        finished = true,
                        worked = "Worked for 8s",
                    ),
                )
            }
            val workedHeader = waitForNode { it.text?.toString() == "Worked for 8s" }
            assertNotNull("Finished turn should fold work under Worked for 8s", workedHeader)
            assertNotNull(
                "Final answer remains visible outside the fold",
                waitForNode { it.text?.toString()?.contains("Thinking is now visible") == true },
            )
            assertFalse(
                "Folded thoughts are hidden until Worked for 8s is opened",
                nodes().any { it.text?.toString()?.contains("should share one group.") == true },
            )

            val copyButton = waitForNode { it.contentDescription?.toString() == "Copy message" }
            assertNotNull("Copy button should be visible on finished turn", copyButton)
            clickNode(copyButton!!)
            scenario.onActivity { activity ->
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                assertEquals(
                    "Copy must copy only final answer prose, never thinking",
                    "Thinking is now visible in expandable groups.",
                    clipboard.primaryClip?.getItemAt(0)?.text?.toString(),
                )
            }

            // 6. Opening Worked for 8s restores the group (still honoring explicit open toggle).
            clickNode(workedHeader!!)
            assertNotNull(
                "Expanded work restores the merged thought+tool group",
                waitForNode { it.text?.toString()?.contains("should share one group.") == true },
            )

            // 7. Reopening a finished turn with no prior toggle starts collapsed and expands on tap
            // in dark theme as well.
            scenario.onActivity {
                darkTheme.value = true
                entries.value = listOf(
                    ChatEntry.Assistant(
                        id = "reopened-turn",
                        layout = TurnLayout.build(
                            "reopened-turn",
                            listOf(TurnItem.Thought("r-th", "Reopened history thought."), TurnItem.Text("r-ans", "Reopened answer.")),
                            finished = true,
                        ),
                        prose = mapOf(
                            "r-th" to MarkdownBlocks(listOf("Reopened history thought."), streaming = false),
                            "r-ans" to MarkdownBlocks(listOf("Reopened answer."), streaming = false),
                        ),
                        who = TurnIdentity("Codex"),
                        worked = "Worked for 3s",
                        working = false,
                    ),
                )
            }
            val reopenedWorked = waitForNode { it.text?.toString() == "Worked for 3s" }
            assertNotNull(reopenedWorked)
            assertFalse(nodes().any { it.text?.toString()?.contains("Reopened history thought.") == true })
            clickNode(reopenedWorked!!)
            val reopenedThoughtHeader = waitForNode { it.text?.toString() == "Thought" }
            assertNotNull("Thought-only group inside reopened history reads Thought", reopenedThoughtHeader)
            assertFalse(nodes().any { it.text?.toString()?.contains("Reopened history thought.") == true })
            clickNode(reopenedThoughtHeader!!)
            assertNotNull(
                "Reopened thought renders after expanding Thought disclosure",
                waitForNode { it.text?.toString()?.contains("Reopened history thought.") == true },
            )

            // 8. Legacy turn without thinking renders cleanly with no Thought / Worked row.
            scenario.onActivity {
                entries.value = listOf(
                    ChatEntry.Assistant(
                        id = "legacy-turn",
                        layout = TurnLayout.build("legacy-turn", listOf(TurnItem.Text("l-ans", "Legacy answer only.")), finished = true),
                        prose = mapOf("l-ans" to MarkdownBlocks(listOf("Legacy answer only."), streaming = false)),
                        who = TurnIdentity("Codex"),
                        working = false,
                    ),
                )
            }
            assertNotNull(waitForNode { it.text?.toString()?.contains("Legacy answer only.") == true })
            assertFalse(nodes().any { it.text?.toString() == "Thought" || it.text?.toString() == "Thinking…" })
        }
    }

    @Test
    fun thoughtSecondaryMarkdownUsesLowEmphasisThemeTokensInLightAndDarkThemes() {
        var lightPrimary: Color? = null
        var lightSecondary: Color? = null
        var darkPrimary: Color? = null
        var darkSecondary: Color? = null

        ActivityScenario.launch(CreateSessionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme(darkTheme = false) {
                        lightPrimary = rememberLodyMarkdownStyleBundle(secondary = false).colors.text
                        lightSecondary = rememberLodyMarkdownStyleBundle(secondary = true).colors.text
                    }
                    LodyTheme(darkTheme = true) {
                        darkPrimary = rememberLodyMarkdownStyleBundle(secondary = false).colors.text
                        darkSecondary = rememberLodyMarkdownStyleBundle(secondary = true).colors.text
                    }
                }
            }
            SystemClock.sleep(250)
            assertEquals(LodyLightColors.textPrimary, lightPrimary)
            assertEquals(LodyLightColors.textSecondary, lightSecondary)
            assertNotEquals(lightPrimary, lightSecondary)
            assertEquals(LodyDarkColors.textPrimary, darkPrimary)
            assertEquals(LodyDarkColors.textSecondary, darkSecondary)
            assertNotEquals(darkPrimary, darkSecondary)
        }
    }
}
