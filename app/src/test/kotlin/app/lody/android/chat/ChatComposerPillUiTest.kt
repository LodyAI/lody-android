package app.lody.android.chat

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.MentionCandidate
import org.junit.Assert.assertFalse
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
class ChatComposerPillUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun longPromptWithMentionsClampsExpandedHeightAndCollapsesCleanlyToSingleLinePreview() {
        val longLines = (1..16).joinToString("\n") { i -> "Line $i referencing @src/File$i.kt" }
        var prompt by mutableStateOf(TextFieldValue(longLines))
        var focused by mutableStateOf(false)
        var clearFocusAction: (() -> Unit)? = null
        val focusRequester = FocusRequester()
        val items = (1..16).map { i ->
            MentionCandidate("src/File$i.kt", "File$i.kt", "file", insertText = "@src/File$i.kt")
        }

        compose.setContent {
            LodyTheme(darkTheme = false) {
                val focusManager = LocalFocusManager.current
                clearFocusAction = { focusManager.clearFocus() }
                Box(Modifier.width(360.dp)) {
                    ChatComposer(
                        prompt = prompt,
                        onPromptChange = { prompt = it },
                        onFocusChange = { focused = it },
                        focusRequester = focusRequester,
                        referencePresentation = MentionPresentation(items, Color.Blue, Color.Cyan),
                        enabled = true,
                        agentCliType = "claude",
                        agentType = "claude",
                        roleEmoji = null,
                        roleName = null,
                        agentName = "Claude",
                        face = listOf("Sonnet"),
                        mode = null,
                        modeLabel = null,
                        plan = false,
                        fast = false,
                        onRunConfig = {},
                        stoppable = false,
                        stopping = false,
                        attachments = emptyList(),
                        onPickPhotos = {},
                        onPickFiles = {},
                        onRemoveAttachment = {},
                        onSend = {},
                        onStop = {},
                    )
                }
            }
        }

        val fieldNode = compose.onNodeWithContentDescription("Work with Claude")
        val collapsedBounds = fieldNode.getBoundsInRoot()
        compose.onNodeWithTag("composer-collapsed-preview", useUnmergedTree = true).assertIsDisplayed()

        // Tap to expand: BasicTextField grows > 10 lines internally while outer scroll container clamps viewport.
        fieldNode.performClick()
        compose.waitForIdle()
        assertTrue(focused)
        fieldNode.assertIsFocused()

        val expandedVisibleBounds = fieldNode.getBoundsInRoot()
        val expandedUnclippedBounds = fieldNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expanded visible height (${expandedVisibleBounds.height}) should exceed collapsed (${collapsedBounds.height})",
            expandedVisibleBounds.height > collapsedBounds.height,
        )
        assertTrue(
            "Expanded visible height (${expandedVisibleBounds.height}) should be clamped to ~10 lines",
            expandedVisibleBounds.height < 260.dp,
        )
        assertTrue(
            "Inner BasicTextField unclipped height (${expandedUnclippedBounds.height}) should grow past 10 lines for scroll sync",
            expandedUnclippedBounds.height > expandedVisibleBounds.height,
        )

        // Collapse again: returns to single-line height and shows collapsed preview.
        compose.runOnUiThread { clearFocusAction?.invoke() }
        compose.waitForIdle()
        assertFalse(focused)
        val reCollapsedBounds = fieldNode.getBoundsInRoot()
        assertTrue(
            "Re-collapsed height (${reCollapsedBounds.height}) should match single-line collapsed height (${collapsedBounds.height})",
            reCollapsedBounds.height <= collapsedBounds.height + 2.dp,
        )
        compose.onNodeWithTag("composer-collapsed-preview", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun collapsedPreviewContainerDoesNotClipBottomOfSingleLinePill() {
        val draft = "中文混排 \$lody-update 降部 p y ]\n第二行"
        val items = listOf(
            MentionCandidate("lody-update", "lody-update", "skill", insertText = "\$lody-update"),
        )
        compose.setContent {
            LodyTheme(darkTheme = false) {
                Box(Modifier.width(360.dp)) {
                    ChatComposer(
                        prompt = TextFieldValue(draft),
                        onPromptChange = {},
                        onFocusChange = {},
                        referencePresentation = MentionPresentation(items, Color.Blue, Color.Cyan),
                        enabled = true,
                        agentCliType = "claude",
                        agentType = "claude",
                        roleEmoji = null,
                        roleName = null,
                        agentName = "Claude",
                        face = listOf("Sonnet"),
                        mode = null,
                        modeLabel = null,
                        plan = false,
                        fast = false,
                        onRunConfig = {},
                        stoppable = false,
                        stopping = false,
                        attachments = emptyList(),
                        onPickPhotos = {},
                        onPickFiles = {},
                        onRemoveAttachment = {},
                        onSend = {},
                        onStop = {},
                    )
                }
            }
        }
        compose.waitForIdle()

        val fieldNode = compose.onNodeWithContentDescription("Work with Claude")
        val previewNode = compose.onNodeWithTag("composer-collapsed-preview", useUnmergedTree = true)
        previewNode.assertIsDisplayed()

        val containerBounds = fieldNode.getBoundsInRoot()
        val previewVisibleBounds = previewNode.getBoundsInRoot()
        val previewUnclippedBounds = previewNode.getUnclippedBoundsInRoot()

        // Container must accommodate the full measured single-line preview height without clipping its bottom.
        assertTrue(
            "Collapsed preview visible height (${previewVisibleBounds.height}) must not be clipped below unclipped height (${previewUnclippedBounds.height})",
            previewVisibleBounds.height >= previewUnclippedBounds.height - 0.5.dp,
        )
        assertTrue(
            "Collapsed container height (${containerBounds.height}) must stay single-line (< 40.dp)",
            containerBounds.height < 40.dp,
        )
    }
}
