package app.lody.android.home

import android.app.Application
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.StatusTier
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class RowGestureTest {
    @get:Rule val compose = createComposeRule()

    @Test fun releasingALiftedPinnedRowOpensTheMenu() {
        val row = ChatItem("pin", "Release notes", null, pinned = true, tier = StatusTier.Pinned,
            canManage = true, canPrefer = true)
        val sections = listOf(HomeSection("pins", HomeSection.Header.Pinned(), listOf(row)))
        val controls = StatusListControls(
            actions = StatusActions({}, { _, _ -> }),
            run = { _, _ -> error("No write expected") },
            manageSections = false, onNewSection = {}, onRenameSection = { _, _ -> }, onDeleteSection = { _, _ -> },
        )
        compose.setContent {
            LodyTheme {
                HomeList(sections, emptySet(), PaddingValues(0.dp), empty = null, status = controls, onOpenChat = {})
            }
        }
        val title = compose.onNodeWithText(row.title)
        title.performTouchInput { down(center) }
        // Let the lift recompose before releasing the pointer, as a real press does.
        compose.mainClock.advanceTimeBy(900)
        title.performTouchInput { up() }
        compose.onNodeWithText("Settle").assertIsDisplayed()
    }
}
