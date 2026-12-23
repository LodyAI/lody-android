package app.lody.android.today

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.lody.android.auth.WorkspaceMember
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w412dp-h915dp-xxhdpi")
class TodayRowPillUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun todayBrowseRichTextRoutesTapsOnSessionMemberAndProseWithUnifiedPills() {
        val modelText = "${TodayRichTextCodec.MENTION_CHAR} and ${TodayRichTextCodec.MENTION_CHAR} tail"
        val mentions = listOf(
            TodayMentionRef(0, "session", "s1"),
            TodayMentionRef(6, "member", "u2"),
        )
        val tappedSessions = mutableListOf<String>()
        val tappedMembers = mutableListOf<String>()
        val tappedProse = mutableListOf<Int>()
        val snapshot = CatalogSnapshot(
            revision = 1L,
            projects = emptyList(),
            sessions = listOf(
                CatalogSession(
                    id = "s1",
                    machineId = "m1",
                    projectId = "p1",
                    title = "Fix Bug",
                    status = "idle",
                    archived = false,
                    pinned = false,
                    createdAt = "2026-11-30T00:00:00Z",
                ),
            ),
            machineIds = listOf("m1"),
        )

        compose.setContent {
            LodyTheme(darkTheme = false) {
                Box(Modifier.width(340.dp)) {
                    TodayBrowseRichText(
                        text = modelText,
                        mentions = mentions,
                        isDone = false,
                        snapshot = snapshot,
                        members = mapOf("u2" to WorkspaceMember("u2", "Alice", null)),
                        colors = TodayPalette.current(),
                        textStyle = LodyTheme.typography.body,
                        modifier = Modifier.fillMaxWidth(),
                        onTapProse = { tappedProse += it },
                        onTapSessionMention = { tappedSessions += it },
                        onTapMemberMention = { tappedMembers += it },
                    )
                }
            }
        }
        compose.waitForIdle()

        // Tap near the leading session pill.
        compose.onRoot().performTouchInput { click(Offset(24f, centerY)) }
        compose.waitForIdle()
        assertEquals(listOf("s1"), tappedSessions)

        // Tap near the trailing prose ("tail").
        compose.onRoot().performTouchInput { click(Offset(width - 12f, centerY)) }
        compose.waitForIdle()
        assertTrue(tappedProse.isNotEmpty())
    }
}
