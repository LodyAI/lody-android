package app.lody.android.diagnostics

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import app.lody.android.chat.ChatShareCard
import app.lody.android.chat.MarkdownBlock
import app.lody.android.chat.MarkdownBlockSplitter
import app.lody.android.chat.ShareCardBackdrop
import app.lody.android.chat.ShareCardDestination
import app.lody.android.chat.ShareCardMeta
import app.lody.android.chat.ShareCardTheme
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.ShareCardMessage

/**
 * Debug-only gallery of the common Markdown constructs the transcript renders — headings,
 * ordered and bullet lists, quotes, tables, links, inline code and code cards — followed by the
 * production share card, all statically rendered for side-by-side inspection without a session.
 *
 * adb shell am start -n ai.lody.android/app.lody.android.diagnostics.MarkdownStylesProbeActivity
 * add `--ez dark true` to force the dark palette on devices without a system dark theme.
 */
class MarkdownStylesProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val forceDark = intent.getBooleanExtra("dark", false)
        val fixture = assets.open("chat/fixture.md").bufferedReader().use { it.readText() }
        setContent {
            val dark = forceDark || isSystemInDarkTheme()
            LodyTheme(darkTheme = dark) { MarkdownStylesScreen(fixture, dark) }
        }
    }
}

@Composable
private fun MarkdownStylesScreen(fixture: String, isDark: Boolean) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val blocks = remember(fixture) { MarkdownBlockSplitter.split(fixture) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgBase)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        ) {
            Text(
                text = "Markdown styles · ${if (isDark) "dark" else "light"}",
                style = type.headline,
                color = colors.textPrimary,
            )
            Text(
                text = "Headings, ordered and bullet lists, quotes, tables, links, inline code and " +
                    "code cards through the transcript renderer.",
                style = type.footnote,
                color = colors.textSecondary,
                modifier = Modifier.padding(top = LodySpacing.xxs),
            )
            blocks.forEach { block ->
                MarkdownBlock(
                    text = block,
                    modifier = Modifier.padding(top = LodySpacing.sm, bottom = LodySpacing.xs),
                )
            }
            Text(
                text = "Share card · ${if (isDark) "dark" else "light"}",
                style = type.subhead.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
                modifier = Modifier.padding(top = LodySpacing.xxxl, bottom = LodySpacing.xs),
            )
            Text(
                text = "The same short-table sample through the production share card.",
                style = type.footnote,
                color = colors.textSecondary,
                modifier = Modifier.padding(bottom = LodySpacing.md),
            )
            ShareCardDemo(dark = isDark)
        }
    }
}

@Composable
private fun ShareCardDemo(dark: Boolean) {
    ChatShareCard(
        messages = listOf(
            ShareCardMessage(
                id = "reply-1",
                role = "assistant",
                text = ShareCardDemoSample,
            ),
        ),
        title = "Share card table width",
        destination = ShareCardDestination.Chat,
        mat = ShareCardDestination.Chat.defaultMat,
        theme = if (dark) ShareCardTheme.Dark else ShareCardTheme.Light,
        backdrop = ShareCardBackdrop.None,
        meta = ShareCardMeta(
            name = "Edger",
            cliType = "claude",
            agentType = null,
            params = emptyList(),
            date = "2026-12-01",
        ),
    )
}

private val ShareCardDemoSample = """
    A short table should span the card like the paragraph and code card below it.

    | Name | Status |
    | --- | --- |
    | Alpha | OK |

    This paragraph spans the full inner width, so the table card above it should line up with both
    edges instead of hugging its two short columns on the left.

    ```kotlin
    val widths = computeTableColumnWidths(natural, container, min, max, divider)
    ```
""".trimIndent()
