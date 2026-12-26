package app.lody.android.e2ee

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.designsystem.LodyTheme
import app.lody.android.e2ee.pairing.CrockfordBase32
import app.lody.android.e2ee.pairing.E2eeApproverStep
import app.lody.android.e2ee.pairing.E2eePairingApproverController
import app.lody.android.e2ee.pairing.E2eePairingRole
import app.lody.android.e2ee.pairing.E2eePairingScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class E2eePairingFlowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val validCode = "0123456789ABCDEFGHJKMNPQRSTV"

    @Test
    fun approverControllerEnforcesSafetyVerificationAndMultiWorkspaceSelection() = runTest {
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakePairingGateway(validCode)
        store.commandGateway = gateway

        val workspaces = listOf(
            Workspace("ws-1", "Alpha E2EE", contentMode = WorkspaceContentMode.E2EE),
            Workspace("ws-2", "Beta E2EE", contentMode = WorkspaceContentMode.E2EE),
            Workspace("ws-plain", "Plaintext", contentMode = WorkspaceContentMode.PLAINTEXT),
        )

        val controller = E2eePairingApproverController(store)
        controller.applyDeepLinkCode(validCode)
        assertEquals(CrockfordBase32.formatGrouped(validCode), controller.codeInput.value)

        controller.submitPairingCode(controller.codeInput.value, workspaces, activeWorkspaceId = "ws-1")
        val review = controller.step.value as E2eeApproverStep.Review
        assertEquals("12345 67890 12345", review.safetyNumber)
        assertEquals(2, review.candidates.size)
        // Never auto-approved or pre-selected across unreviewed workspaces.
        assertFalse(review.safetyNumberVerified)
        assertFalse(review.canApprove)
        assertTrue(review.candidates.first { it.workspaceId == "ws-1" }.selected)
        assertFalse(review.candidates.first { it.workspaceId == "ws-2" }.selected)

        // Explicitly check ws-2 to include it in approval.
        controller.toggleWorkspaceSelection("ws-2")
        // Still cannot approve until safety number is explicitly confirmed!
        assertFalse((controller.step.value as E2eeApproverStep.Review).canApprove)

        // Confirm safety number -> Approve becomes enabled and submits for both selected workspaces.
        controller.setSafetyNumberVerified(true)
        assertTrue((controller.step.value as E2eeApproverStep.Review).canApprove)

        controller.decideSelected(approve = true)
        val completed = controller.step.value as E2eeApproverStep.Completed
        assertFalse(completed.rejected)
        assertEquals(listOf("ws-1", "ws-2"), completed.workspaceIds)
        assertEquals(
            listOf(
                DecisionRecord("ws-1", "req-1", approve = true, verified = true),
                DecisionRecord("ws-2", "req-2", approve = true, verified = true),
            ),
            gateway.decisions,
        )
        // Sensitive input cleared after completion.
        assertEquals("", controller.codeInput.value)
    }

    @Test
    fun toggleSelectionResetsConfirmationAndBlocksMissingSafetyOrMismatchedPrimary() = runTest {
        val store = E2eeSessionStore(WorkspaceModePins())
        val baseGateway = FakePairingGateway(validCode)
        val missingSafetyGateway = object : E2eeCommandGateway by baseGateway {
            val recorded = mutableListOf<DecisionRecord>()
            override suspend fun listPendingApprovals(workspaceId: String): List<E2eePendingJoinRequest> = when (workspaceId) {
                "ws-1" -> listOf(E2eePendingJoinRequest("req-1", "dev-new", "Pixel 9", "android", "123456789012345", 100L))
                "ws-2" -> listOf(E2eePendingJoinRequest("req-2", "dev-new", "Pixel 9", "android", null, 101L))
                else -> emptyList()
            }
            override suspend fun decideApproval(workspaceId: String, requestId: String, approve: Boolean, verified: Boolean) {
                recorded += DecisionRecord(workspaceId, requestId, approve, verified)
            }
        }
        store.commandGateway = missingSafetyGateway
        val workspaces = listOf(
            Workspace("ws-1", "Alpha E2EE", contentMode = WorkspaceContentMode.E2EE),
            Workspace("ws-2", "Beta E2EE", contentMode = WorkspaceContentMode.E2EE),
        )
        val controller = E2eePairingApproverController(store)
        controller.submitPairingCode(validCode, workspaces, activeWorkspaceId = "ws-1")

        // Confirm ws-1 first -> allowed.
        controller.setSafetyNumberVerified(true)
        assertTrue((controller.step.value as E2eeApproverStep.Review).canApprove)

        // Ticking ws-2 (which has NO safety number) must reset confirmation and block approval.
        controller.toggleWorkspaceSelection("ws-2")
        val afterToggle = controller.step.value as E2eeApproverStep.Review
        assertFalse(afterToggle.safetyNumberVerified)
        assertFalse(afterToggle.canVerifySafetyNumber)
        assertFalse(afterToggle.canApprove)
        controller.setSafetyNumberVerified(true)
        assertFalse((controller.step.value as E2eeApproverStep.Review).safetyNumberVerified)
        controller.decideSelected(approve = true)
        assertTrue(missingSafetyGateway.recorded.isEmpty())

        // Primary request mismatch must NOT fall back to an unrelated requests.firstOrNull().
        val mismatchGateway = object : E2eeCommandGateway by baseGateway {
            override suspend fun submitPairingCode(code: String) =
                E2eePairingSubmitResult(workspaceId = "ws-1", requestId = "req-expected", safetyNumber = null, completed = false)
            override suspend fun listPendingApprovals(workspaceId: String): List<E2eePendingJoinRequest> = when (workspaceId) {
                "ws-1" -> listOf(E2eePendingJoinRequest("req-unrelated", "dev-other", "Other", "ios", "9999999999", 50L))
                else -> emptyList()
            }
        }
        store.commandGateway = mismatchGateway
        val mismatchController = E2eePairingApproverController(store)
        mismatchController.submitPairingCode(validCode, workspaces, activeWorkspaceId = "ws-1")
        val mismatchReview = mismatchController.step.value as E2eeApproverStep.Review
        val ws1 = mismatchReview.candidates.first { it.workspaceId == "ws-1" }
        assertNull(ws1.pendingRequest)
        assertFalse(ws1.selected)
        assertFalse(mismatchReview.canApprove)
    }

    @Test
    fun requesterUiShowsFormattedCodeQrAndLiveDiscoveryStates() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        android.provider.Settings.Global.putFloat(
            app.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            0f,
        )
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakePairingGateway(validCode)
        store.commandGateway = gateway

        composeRule.setContent {
            LodyTheme {
                E2eePairingScreen(
                    store = store,
                    workspaceId = "ws-1",
                    workspaces = listOf(Workspace("ws-1", "Alpha E2EE", contentMode = WorkspaceContentMode.E2EE)),
                    initialRole = E2eePairingRole.Requester,
                    onBack = {},
                )
            }
        }

        composeRule.waitUntil(3_000L) {
            composeRule.onAllNodesWithTag("e2ee-pairing-requester-code").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("e2ee-pairing-qr-card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("e2ee-pairing-requester-code").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(CrockfordBase32.formatGrouped(validCode)).assertIsDisplayed()
        composeRule.onNodeWithTag("e2ee-pairing-discovery-status").performScrollTo().assertIsDisplayed()

        // Simulate automatic discovery moving workspace into AWAITING_APPROVAL with safety number.
        store.applyState(
            E2eeWorkspaceState(
                workspaceId = "ws-1",
                kind = E2eeWorkspaceStateKind.AWAITING_APPROVAL,
                safetyNumber = "5555566666",
            ),
        )
        composeRule.waitUntil(3_000L) {
            composeRule.onAllNodesWithText("55555 66666").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("55555 66666").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun approverUiSupportsManualFallbackCheckboxesAndSafetyVerification() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        android.provider.Settings.Global.putFloat(
            app.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            0f,
        )
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakePairingGateway(validCode)
        store.commandGateway = gateway

        val workspaces = listOf(
            Workspace("ws-1", "Alpha E2EE", contentMode = WorkspaceContentMode.E2EE),
            Workspace("ws-2", "Beta E2EE", contentMode = WorkspaceContentMode.E2EE),
        )

        composeRule.setContent {
            LodyTheme {
                E2eePairingScreen(
                    store = store,
                    workspaceId = "ws-1",
                    workspaces = workspaces,
                    initialRole = E2eePairingRole.Approver,
                    onBack = {},
                )
            }
        }

        // Switch cleanly to manual entry (mirrors denied-camera fallback).
        composeRule.onNodeWithTag("e2ee-pairing-entry-manual").performScrollTo().performClick()
        composeRule.onNodeWithTag("e2ee-pairing-manual-input").performScrollTo().performTextReplacement(validCode)
        composeRule.onNodeWithTag("e2ee-pairing-submit-button").performScrollTo().assertIsEnabled().performClick()
        composeRule.waitUntil(3_000L) {
            composeRule.onAllNodesWithTag("e2ee-pairing-approver-safety").fetchSemanticsNodes().isNotEmpty()
        }

        // Review step renders safety number and workspaces, Approve stays disabled until safety checked.
        composeRule.onNodeWithTag("e2ee-pairing-approver-safety").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("e2ee-pairing-workspace-ws-1").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("e2ee-pairing-workspace-ws-2").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("e2ee-pairing-approve-button").performScrollTo().assertIsNotEnabled()

        composeRule.onNodeWithTag("e2ee-pairing-confirm-safety-checkbox").performScrollTo().performClick()
        composeRule.onNodeWithTag("e2ee-pairing-approve-button").performScrollTo().assertIsEnabled().performClick()
        composeRule.waitUntil(3_000L) {
            composeRule.onAllNodesWithTag("e2ee-pairing-approver-completed").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("e2ee-pairing-approver-completed").performScrollTo().assertIsDisplayed()
        assertTrue(gateway.decisions.any { it.workspaceId == "ws-1" && it.approve && it.verified })
    }

    private data class DecisionRecord(
        val workspaceId: String,
        val requestId: String,
        val approve: Boolean,
        val verified: Boolean,
    )

    private class FakePairingGateway(private val code: String) : E2eeCommandGateway {
        val decisions = mutableListOf<DecisionRecord>()

        override suspend fun startPairing(workspaceId: String) =
            E2eePairingCodeResult(code = code, lookupId = "lk-1", expiresAtMs = System.currentTimeMillis() + 5_000L)

        override suspend fun submitPairingCode(code: String) =
            E2eePairingSubmitResult(workspaceId = "ws-1", requestId = "req-1", safetyNumber = "123456789012345", completed = false)

        override suspend fun cancelPairing(workspaceId: String) = Unit
        override suspend fun checkRecoveryVault(workspaceId: String?) = E2eeRecoveryVaultSummary(false, false, false, false)
        override suspend fun unlockWithPasskey(workspaceId: String?, credentialId: String, userHandle: ByteArray?, prfFirst: ByteArray) = Unit
        override suspend fun unlockWithRecoveryFile(workspaceId: String?, fileBytes: ByteArray) = Unit
        override suspend fun unlockWithPassword(workspaceId: String?, password: CharArray) = Unit
        override suspend fun createRecoveryVault(request: E2eeCreateVaultRequest) = E2eeCreateVaultResult("v", byteArrayOf())
        override suspend fun listPendingApprovals(workspaceId: String): List<E2eePendingJoinRequest> = when (workspaceId) {
            "ws-1" -> listOf(E2eePendingJoinRequest("req-1", "dev-new", "Pixel 9", "android", "123456789012345", 100L))
            "ws-2" -> listOf(E2eePendingJoinRequest("req-2", "dev-new", "Pixel 9", "android", "123456789012345", 101L))
            else -> emptyList()
        }

        override suspend fun decideApproval(workspaceId: String, requestId: String, approve: Boolean, verified: Boolean) {
            decisions += DecisionRecord(workspaceId, requestId, approve, verified)
        }

        override suspend fun listDevices(workspaceId: String) = emptyList<E2eeDeviceInfo>()
        override suspend fun revokeDevice(workspaceId: String, deviceId: String) = Unit
        override suspend fun listSecurityMembers(workspaceId: String) = emptyList<E2eeMemberSecurityInfo>()
        override suspend fun removeSecurityMember(workspaceId: String, userId: String) = Unit
        override suspend fun rotateEpochKey(workspaceId: String) = 1
        override suspend fun listMachineOffers(workspaceId: String) = emptyList<E2eeMachineOffer>()
        override suspend fun decideMachineOffer(workspaceId: String, machineId: String, approve: Boolean) = Unit
        override suspend fun lockWorkspace(workspaceId: String, reason: String) = Unit
        override suspend fun lockAll(reason: String) = Unit
        override suspend fun acceptInvite(invite: E2eePendingInvite) = invite.workspaceId ?: "ws-1"
        override suspend fun createEncryptedWorkspace(name: String) = "ws-new"
        override suspend fun refreshAttachmentToken(workspaceId: String, forceRefresh: Boolean): String? = null
    }
}
