package app.lody.android.home

import android.app.Application
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.lody.android.designsystem.LodyTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class RustRuntimeSettingsRowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val changes = mutableListOf<Boolean>()

    private fun render(nativeAvailable: Boolean, checked: Boolean) {
        composeRule.setContent {
            LodyTheme {
                RustRuntimeSettingsRow(nativeAvailable, checked) { changes += it }
            }
        }
    }

    @Test
    fun `a device that can load the library gets a working switch with the usual hint`() {
        render(nativeAvailable = true, checked = false)

        composeRule.onNodeWithText("Use the UniFFI Rust runtime", substring = true).assertExists()
        composeRule.onNode(isToggleable()).assertIsEnabled().assertIsOff().performClick()
        assertEquals(listOf(true), changes)
    }

    @Test
    fun `a device that cannot load the library sees a disabled off switch and why`() {
        // A stored opt-in must not read as active on a device where Rust cannot run.
        render(nativeAvailable = false, checked = true)

        composeRule.onNodeWithText("Not available on this device", substring = true).assertExists()
        composeRule.onNodeWithText("Use the UniFFI Rust runtime", substring = true).assertDoesNotExist()
        composeRule.onNode(isToggleable()).assertIsNotEnabled().assertIsOff().performClick()
        assertEquals(emptyList<Boolean>(), changes)
    }

    @Test
    fun `an enabled switch reflects the stored opt-in`() {
        render(nativeAvailable = true, checked = true)
        composeRule.onNode(isToggleable()).assertIsOn()
    }
}
