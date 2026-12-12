package app.lody.android.notifications

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lody.android.home.AgentLogoDrawables
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveBadgeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun generatedMarksInflateWithTheFrameworkVectorParser() {
        for ((name, drawable) in AgentLogoDrawables) {
            assertNotNull(name, context.getDrawable(drawable))
        }
    }

    @Test fun liveBadgesUseTheVectorRegardlessOfFallbackText() {
        for (kind in listOf("codex", "kimi-code", "deepseek", "grok-build", "glm-acp-agent", "minimax-code", "gemini")) {
            val badge = renderAgentBadgeBitmap(context, kind, "AA")
            assertTrue(kind, badge.sameAs(renderAgentBadgeBitmap(context, kind, "ZZ")))
        }
    }
}
