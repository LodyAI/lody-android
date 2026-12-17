package app.lody.android.chat

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.lody.android.R
import app.lody.android.designsystem.LodyTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class SessionUsageViewTest {
    @get:Rule val compose = createComposeRule()

    @Test fun resetTimeTogglesRelativeAbsoluteAndAlignsButtonTextFlushRight() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val showAbsolute = context.getString(R.string.usage_absolute)
        val showRelative = context.getString(R.string.usage_relative)
        val futureEpochSeconds = (System.currentTimeMillis() + 3_600_000L) / 1000.0

        compose.setContent {
            LodyTheme {
                Box(Modifier.width(320.dp).testTag("container")) {
                    ResetTime(epochSeconds = futureEpochSeconds)
                }
            }
        }

        val containerRight = compose.onNodeWithTag("container").fetchSemanticsNode().boundsInRoot.right
        val toggleNode = compose.onNodeWithText(showAbsolute)
        toggleNode.assertIsDisplayed()
        assertEquals(Role.Button, toggleNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
        val toggleRight = toggleNode.fetchSemanticsNode().boundsInRoot.right
        assertEquals(containerRight, toggleRight, 1f)

        toggleNode.performClick()
        compose.onNodeWithText(showRelative).assertIsDisplayed()
        val toggledRight = compose.onNodeWithText(showRelative).fetchSemanticsNode().boundsInRoot.right
        assertEquals(containerRight, toggledRight, 1f)
    }
}
