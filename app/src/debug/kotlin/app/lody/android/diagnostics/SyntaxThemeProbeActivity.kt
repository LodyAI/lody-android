package app.lody.android.diagnostics

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import app.lody.android.chat.LodyMarkdownCodeCard
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import dev.snipme.highlights.model.SyntaxTheme
import dev.snipme.highlights.model.SyntaxThemes

/**
 * Debug-only side-by-side of every syntax theme the highlights library ships, drawn through the
 * production code card so the comparison reflects the transcript exactly.
 *
 * adb shell am start -n ai.lody.android/app.lody.android.diagnostics.SyntaxThemeProbeActivity
 */
class SyntaxThemeProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { LodyTheme { SyntaxThemeProbeScreen() } }
    }
}

private const val SampleCode = """suspend fun refresh(): Token {
    // 401 means expired
    val res = api.refresh("session")
    return when (res.status) {
        200 -> store.save(res.token)
        401 -> throw AuthError.expired
        else -> throw NetworkError(res.status)
    }
}"""

@Composable
private fun SyntaxThemeProbeScreen() {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val isDark = colors.bgBase.luminance() < 0.5f
    val samples = listOf(
        "darcula" to SyntaxThemes.darcula(isDark),
        "monokai" to SyntaxThemes.monokai(isDark),
        "notepad" to SyntaxThemes.notepad(isDark),
        "matrix" to SyntaxThemes.matrix(isDark),
        "pastel" to SyntaxThemes.pastel(isDark),
        "atom one · 当前默认" to SyntaxThemes.atom(isDark),
    )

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
                text = "Syntax themes · ${if (isDark) "dark" else "light"}",
                style = type.headline,
                color = colors.textPrimary,
            )
            Text(
                text = "Same Kotlin sample through the production code card.",
                style = type.footnote,
                color = colors.textSecondary,
                modifier = Modifier.padding(top = LodySpacing.xxs),
            )
            samples.forEach { (label, theme: SyntaxTheme) ->
                Text(
                    text = label,
                    style = type.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.textPrimary,
                    modifier = Modifier.padding(top = LodySpacing.lg, bottom = LodySpacing.xs),
                )
                LodyMarkdownCodeCard(
                    code = SampleCode,
                    language = "kotlin",
                    style = type.code,
                    theme = theme,
                )
            }
        }
    }
}
