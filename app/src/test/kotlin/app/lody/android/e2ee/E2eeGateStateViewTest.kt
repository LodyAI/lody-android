package app.lody.android.e2ee

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.lody.android.designsystem.LodyTheme
import app.lody.android.e2ee.gate.E2eeGateAction
import app.lody.android.e2ee.gate.E2eeGateMapper
import app.lody.android.e2ee.gate.E2eeGateReason
import app.lody.android.e2ee.gate.E2eeGateStateView
import app.lody.android.e2ee.gate.E2eeGateTone
import app.lody.android.runtime.rust.RecoveryBackupRule
import app.lody.android.today.TodayE2eeLockScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class E2eeGateStateViewTest {
    @get:Rule
    val recoveryBackup = RecoveryBackupRule()

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun mapperCoversAllEightKindsWithExpectedActionsAndRedaction() {
        val kinds = E2eeWorkspaceStateKind.entries
        assertEquals(8, kinds.size)

        val locked = E2eeGateMapper.map(E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.LOCKED))
        assertEquals(E2eeGateAction.UnlockWithRecovery, locked.primaryAction)
        assertTrue(E2eeGateAction.PairDevice in locked.secondaryActions)
        assertFalse(locked.allowsContent)

        val awaitingApproval = E2eeGateMapper.map(
            E2eeWorkspaceState(
                workspaceId = "ws-1",
                kind = E2eeWorkspaceStateKind.AWAITING_APPROVAL,
                safetyNumber = "123456789012345",
            ),
        )
        assertTrue(awaitingApproval.showSafetyNumber)
        assertEquals("12345 67890 12345", awaitingApproval.safetyNumberFormatted)
        assertEquals(E2eeGateAction.PairDevice, awaitingApproval.primaryAction)
        assertTrue(E2eeGateAction.Retry in awaitingApproval.secondaryActions)
        assertFalse(awaitingApproval.toString().contains("12345"))

        val awaitingKeys = E2eeGateMapper.map(E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.AWAITING_KEYS))
        assertEquals(E2eeGateAction.Retry, awaitingKeys.primaryAction)
        assertTrue(E2eeGateAction.UnlockWithRecovery in awaitingKeys.secondaryActions)

        val revoked = E2eeGateMapper.map(
            E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.REVOKED, reason = "device_revoked"),
        )
        assertEquals(E2eeGateTone.Danger, revoked.tone)
        assertEquals(E2eeGateReason.DEVICE_REVOKED, revoked.reasonCode)
        assertEquals(E2eeGateAction.ReplaceCheckpoint, revoked.primaryAction)

        val upgrade = E2eeGateMapper.map(
            E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.UPGRADE_REQUIRED, requiredAtMs = 1_760_000_000_000L),
        )
        assertEquals(E2eeGateTone.Warning, upgrade.tone)
        assertEquals(E2eeGateAction.OpenStore, upgrade.primaryAction)

        val error = E2eeGateMapper.map(
            E2eeWorkspaceState(
                "ws-1",
                E2eeWorkspaceStateKind.ERROR,
                reason = "failed for lody://invite/i1#s=topsecretvalue123",
            ),
        )
        assertEquals(E2eeGateTone.Danger, error.tone)
        assertEquals(E2eeGateReason.UNKNOWN, error.reasonCode)
        assertEquals(null, error.sanitizedReason)
        assertEquals(E2eeGateAction.Retry, error.primaryAction)
        assertFalse(error.sanitizedReason.orEmpty().contains("topsecretvalue123"))

        val networkError = E2eeGateMapper.map(
            E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.ERROR, reason = "network_error"),
        )
        assertEquals(E2eeGateReason.NETWORK_ERROR, networkError.reasonCode)

        val ready = E2eeGateMapper.map(E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.READY))
        assertTrue(ready.allowsContent)
        assertEquals(E2eeGateTone.Success, ready.tone)

        val readyToday = E2eeGateMapper.map(
            E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.READY),
            todayContext = true,
        )
        assertFalse(readyToday.allowsContent)

        val plaintext = E2eeGateMapper.map(E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.PLAINTEXT))
        assertTrue(plaintext.allowsContent)
    }

    @Test
    fun gateRendersAllEightKindsAndDispatchesActions() {
        var currentState = E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.LOCKED)
        var unlockClicks = 0
        var pairClicks = 0
        var replaceClicks = 0
        var openStoreClicks = 0
        var retryClicks = 0

        val stateHolder = androidx.compose.runtime.mutableStateOf(currentState)

        composeRule.setContent {
            LodyTheme {
                E2eeGateStateView(
                    state = stateHolder.value,
                    workspaceName = "Acme Vault",
                    onUnlockWithRecovery = { unlockClicks++ },
                    onPairDevice = { pairClicks++ },
                    onReplaceCheckpoint = { replaceClicks++ },
                    onOpenStore = { openStoreClicks++ },
                    onRetry = { retryClicks++ },
                )
            }
        }

        // 1. LOCKED
        composeRule.onNodeWithTag("e2ee-gate-locked").assertIsDisplayed()
        composeRule.onNodeWithTag("e2ee-gate-action-UnlockWithRecovery").performClick()
        composeRule.onNodeWithTag("e2ee-gate-action-PairDevice").performClick()
        assertEquals(1, unlockClicks)
        assertEquals(1, pairClicks)

        // 2. AWAITING_APPROVAL with safety number
        stateHolder.value = E2eeWorkspaceState(
            workspaceId = "ws-1",
            kind = E2eeWorkspaceStateKind.AWAITING_APPROVAL,
            safetyNumber = "11111 22222 33333",
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("e2ee-gate-awaiting_approval").assertIsDisplayed()
        composeRule.onNodeWithTag("e2ee-gate-safety-number").assertIsDisplayed()
        composeRule.onNodeWithText("11111 22222 33333").assertIsDisplayed()
        composeRule.onNodeWithTag("e2ee-gate-action-PairDevice").performClick()
        composeRule.onNodeWithTag("e2ee-gate-action-Retry").performClick()
        assertEquals(2, pairClicks)
        assertEquals(1, retryClicks)

        // 3. AWAITING_KEYS
        stateHolder.value = E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.AWAITING_KEYS)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("e2ee-gate-awaiting_keys").assertIsDisplayed()

        // 4. REVOKED
        stateHolder.value = E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.REVOKED, reason = "device_revoked")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("e2ee-gate-revoked").assertIsDisplayed()
        composeRule.onNodeWithTag("e2ee-gate-action-ReplaceCheckpoint").performClick()
        assertEquals(1, replaceClicks)

        // 5. UPGRADE_REQUIRED
        stateHolder.value = E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.UPGRADE_REQUIRED, requiredAtMs = 1_760_000_000_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("e2ee-gate-upgrade_required").assertIsDisplayed()
        composeRule.onNodeWithTag("e2ee-gate-action-OpenStore").performClick()
        assertEquals(1, openStoreClicks)

        // 6. ERROR
        stateHolder.value = E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.ERROR, reason = "network_error")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("e2ee-gate-error").assertIsDisplayed()
        composeRule.onNodeWithTag("e2ee-gate-reason").assertIsDisplayed()

        // 7. READY
        stateHolder.value = E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.READY)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("e2ee-gate-ready").assertIsDisplayed()

        // 8. PLAINTEXT
        stateHolder.value = E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.PLAINTEXT)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("e2ee-gate-plaintext").assertIsDisplayed()
    }

    @Test
    fun unavailableRecoveryBackupHidesRecoveryButKeepsReopeningAndPairing() {
        recoveryBackup.useShippedDefault()
        for (kind in E2eeWorkspaceStateKind.entries) {
            val model = E2eeGateMapper.map(E2eeWorkspaceState("ws-1", kind))
            assertFalse(kind.name, E2eeGateAction.UnlockWithRecovery in model.secondaryActions + listOfNotNull(model.primaryAction))
        }
        val keys = E2eeGateMapper.map(E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.AWAITING_KEYS))
        assertEquals(E2eeGateAction.Retry, keys.primaryAction)
        assertEquals(listOf(E2eeGateAction.PairDevice), keys.secondaryActions)

        var pairClicks = 0
        var retryClicks = 0
        composeRule.setContent {
            LodyTheme {
                E2eeGateStateView(
                    state = E2eeWorkspaceState("ws-1", E2eeWorkspaceStateKind.LOCKED),
                    onPairDevice = { pairClicks++ },
                    onRetry = { retryClicks++ },
                )
            }
        }
        composeRule.onNodeWithTag("e2ee-gate-action-UnlockWithRecovery").assertDoesNotExist()
        composeRule.onNodeWithText("recover", substring = true, ignoreCase = true).assertDoesNotExist()
        composeRule.onNodeWithTag("e2ee-gate-action-PairDevice").performClick()
        // Retry reconnects the workspace, which opens it with the keys this device already holds.
        composeRule.onNodeWithTag("e2ee-gate-action-Retry").performClick()
        assertEquals(1, pairClicks)
        assertEquals(1, retryClicks)
    }

    @Test
    fun todayLockScreenIntegratesGateForBlockedAndReadyStates() {
        val stateHolder = androidx.compose.runtime.mutableStateOf(
            E2eeWorkspaceState("ws-today", E2eeWorkspaceStateKind.REVOKED),
        )
        var replaceTapped = false

        composeRule.setContent {
            LodyTheme {
                TodayE2eeLockScreen(
                    e2eeState = stateHolder.value,
                    workspaceName = "Secret Org",
                    onReplaceCheckpoint = { replaceTapped = true },
                )
            }
        }

        composeRule.onNodeWithTag("e2ee-gate-revoked").assertIsDisplayed()
        composeRule.onNodeWithTag("e2ee-gate-action-ReplaceCheckpoint").performClick()
        assertTrue(replaceTapped)

        stateHolder.value = E2eeWorkspaceState("ws-today", E2eeWorkspaceStateKind.READY)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("e2ee-gate-ready").assertIsDisplayed()
    }
}
