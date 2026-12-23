package app.lody.android.e2ee.recovery

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.designsystem.LodyTheme
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.create.CreateEncryptedWorkspaceScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A page kept open across an update, or restored with Settings, must not offer or claim a backup. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w411dp-h3000dp")
class RecoveryBackupUnavailableScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun recoveryVaultPageShowsOnlyTheUnavailableNotice() {
        composeRule.setContent {
            LodyTheme {
                RecoveryVaultScreen(
                    e2eeStore = E2eeSessionStore(WorkspaceModePins()),
                    passkeyBridge = null,
                    workspaceId = "ws-1",
                    userId = "u-1",
                    userDisplayName = "Alice",
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithText("Recovery backup isn’t available on Android yet.", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Recovery Vault Active").assertDoesNotExist()
        composeRule.onNodeWithText("Security Events").assertDoesNotExist()
    }

    @Test
    fun createEncryptedWorkspacePageShowsOnlyTheUnavailableNotice() {
        composeRule.setContent {
            LodyTheme {
                CreateEncryptedWorkspaceScreen(
                    e2eeStore = E2eeSessionStore(WorkspaceModePins()),
                    passkeyBridge = null,
                    userId = "u-1",
                    userDisplayName = "Alice",
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithText("Creating encrypted workspaces isn’t available on Android yet.", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("create-encrypted-submit").assertDoesNotExist()
    }
}
