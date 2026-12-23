package app.lody.android.chat

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.extractInlinePillRanges
import app.lody.android.runtime.MentionCandidate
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
class ChatComposerPreviewTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun collapsedComposerPreview_keepsSingleLineTextAndEmpty() {
        assertEquals("", collapsedComposerPreview(AnnotatedString("")).text)
        val longPlain = "可以发送，现在是测试环境，这是一段很长很长的草稿文本用于验证从开头展示"
        val result = collapsedComposerPreview(AnnotatedString(longPlain))
        assertEquals(longPlain, result.text)
    }

    @Test
    fun collapsedComposerPreview_foldsLineBreaksAndLeadingConsecutiveNewlines() {
        assertEquals("a b", collapsedComposerPreview(AnnotatedString("a\nb")).text)
        assertEquals("a b", collapsedComposerPreview(AnnotatedString("a\r\nb")).text)
        assertEquals("a b", collapsedComposerPreview(AnnotatedString("a\rb")).text)
        assertEquals("a b", collapsedComposerPreview(AnnotatedString("a\n\nb")).text)
        assertEquals("a b", collapsedComposerPreview(AnnotatedString("a\r\n\r\nb")).text)
        assertEquals(" hello", collapsedComposerPreview(AnnotatedString("\nhello")).text)
        assertEquals(" hello", collapsedComposerPreview(AnnotatedString("\r\n\nhello")).text)
        assertEquals("hello ", collapsedComposerPreview(AnnotatedString("hello\r\n")).text)
        assertEquals(" ", collapsedComposerPreview(AnnotatedString("\r\n\n")).text)
    }

    @Test
    fun collapsedComposerPreview_remapsMentionSpansAcrossNewlines() {
        val input = "请看 @session:s1\n和 \$lint\r\n以及 #42\n\n🧪 Reviewer 帮忙"
        val presentation = MentionPresentation(
            items = listOf(
                MentionCandidate("s1", "Session One", "session", insertText = "@session:s1"),
                MentionCandidate("r1", "Reviewer", "role", insertText = "@role:r1", emoji = "🧪"),
            ),
            color = Color.Blue,
            background = Color.Cyan,
            roleLabels = listOf("🧪 Reviewer"),
        )
        val transformed = presentation.filter(AnnotatedString(input)).text
        val collapsed = collapsedComposerPreview(transformed)

        assertEquals("请看 @Session One 和 \$lint 以及 #42 🧪 Reviewer 帮忙", collapsed.text)
        assertTrue(collapsed.spanStyles.none { it.item.background != Color.Unspecified })
        val spanHighlighted = collapsed.spanStyles.map { collapsed.text.substring(it.start, it.end) }
        val pillHighlighted = extractInlinePillRanges(collapsed)
            .filter { it.style.fill == Color.Cyan }
            .map { collapsed.text.substring(it.start, it.end) }
        assertEquals(listOf("@Session One", "\$lint", "#42", "🧪 Reviewer"), spanHighlighted)
        assertEquals(listOf("@Session One", "\$lint", "#42", "🧪 Reviewer"), pillHighlighted)
    }

    @Test
    fun collapsedComposerPreview_handlesSpanCrossingNewlineAndEmptyRanges() {
        val style = SpanStyle(color = Color.Red)
        val source = buildAnnotatedString {
            withStyle(style) {
                append("foo\n\nbar")
            }
            addStyle(style, start = 4, end = 4) // empty range
            addStyle(style, start = 3, end = 4) // inside collapsed "\n\n"
        }
        val collapsed = collapsedComposerPreview(source)
        assertEquals("foo bar", collapsed.text)
        assertEquals(1, collapsed.spanStyles.size)
        assertEquals("foo bar", collapsed.text.substring(collapsed.spanStyles[0].start, collapsed.spanStyles[0].end))
    }

    @Test
    fun chatComposer_showsCollapsedPreviewFromStartAndExpandsOnTap() {
        val draft = "可以发送，现在是测试环境，请检查第一行开头是否正常显示\n第二行补充说明"
        compose.setContent {
            LodyTheme(darkTheme = false) {
                var prompt by remember {
                    mutableStateOf(TextFieldValue(draft, selection = TextRange(draft.length)))
                }
                Box(Modifier.width(320.dp)) {
                    ChatComposer(
                        prompt = prompt,
                        onPromptChange = { prompt = it },
                        onFocusChange = {},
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
                        onRunConfig = null,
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

        // Collapsed state shows the collapsed preview overlay without duplicating Text semantics.
        compose.onNodeWithTag("composer-collapsed-preview", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))

        // Tapping the composer text field focuses & expands it, hiding the collapsed preview
        // and keeping the same BasicTextField editable.
        compose.onNode(hasSetTextAction()).performClick()
        compose.waitForIdle()

        assertTrue(
            compose.onAllNodesWithTag("composer-collapsed-preview", useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isEmpty(),
        )
        compose.onNode(hasSetTextAction()).performTextInput("!")
        compose.waitForIdle()
        val edited = compose.onNode(hasSetTextAction()).fetchSemanticsNode()
            .config[SemanticsProperties.EditableText].text
        assertEquals(draft.length + 1, edited.length)
        assertTrue(edited.contains("!"))
    }
}
