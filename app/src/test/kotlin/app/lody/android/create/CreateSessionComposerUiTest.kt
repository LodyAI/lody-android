package app.lody.android.create

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import app.lody.android.chat.MentionPresentation
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.MentionCandidate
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
class CreateSessionComposerUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun createComposerClampsLongPromptViewportForUnifiedPillScrollSync() {
        val longLines = (1..16).joinToString("\n") { i -> "Line $i with @src/Item$i.kt" }
        var prompt by mutableStateOf(TextFieldValue(longLines))
        var focused by mutableStateOf(false)
        val items = (1..16).map { i ->
            MentionCandidate("src/Item$i.kt", "Item$i.kt", "file", insertText = "@src/Item$i.kt")
        }

        compose.setContent {
            LodyTheme(darkTheme = false) {
                Box(Modifier.width(360.dp)) {
                    Composer(
                        prompt = prompt,
                        onPromptChange = { prompt = it },
                        onFocusChange = { focused = it },
                        referencePresentation = MentionPresentation(items, Color.Blue, Color.Cyan),
                        attachments = emptyList(),
                        onRemoveAttachment = {},
                        busy = false,
                        onAttach = {},
                        onRunConfig = {},
                        onSend = {},
                        enabled = true,
                        agentReady = true,
                        agentCliType = "claude",
                        agentType = "claude",
                        roleEmoji = null,
                        roleName = null,
                        agentName = "Claude",
                        face = listOf("Sonnet"),
                        mode = null,
                        modeLabel = null,
                        waiting = "",
                    )
                }
            }
        }

        val fieldNode = compose.onNodeWithContentDescription("Work with Claude")
        fieldNode.performClick()
        compose.waitForIdle()
        assertTrue(focused)
        fieldNode.assertIsFocused()

        val visibleBounds = fieldNode.getBoundsInRoot()
        val unclippedBounds = fieldNode.getUnclippedBoundsInRoot()
        assertTrue("Visible height (${visibleBounds.height}) should be clamped to ~10 lines", visibleBounds.height < 260.dp)
        assertTrue("Unclipped height (${unclippedBounds.height}) should exceed visible viewport", unclippedBounds.height > visibleBounds.height)
    }
}
