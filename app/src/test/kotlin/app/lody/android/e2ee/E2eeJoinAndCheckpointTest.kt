package app.lody.android.e2ee

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.designsystem.LodyTheme
import app.lody.android.e2ee.join.E2eeCheckpointReplaceController
import app.lody.android.e2ee.join.E2eeCheckpointReplaceScreen
import app.lody.android.e2ee.join.E2eeCheckpointReplaceStep
import app.lody.android.e2ee.join.E2eeInviteJoinController
import app.lody.android.e2ee.join.E2eeInviteJoinScreen
import app.lody.android.e2ee.join.E2eeInviteJoinStep
import app.lody.android.e2ee.join.E2eeInviteLinks
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class E2eeJoinAndCheckpointTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun inviteJoinControllerRequiresExplicitSubmitAndEntersApprovalWaitState() = runTest {
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeJoinGateway(store)
        store.commandGateway = gateway

        val invite = E2eePendingInvite(
            workspaceId = "ws-invite",
            inviteId = "inv-101",
            offerJson = """{"v":1}""",
            secret = "top-secret-invite-key",
        )
        val controller = E2eeInviteJoinController(
            store = store,
            initialInvite = invite,
            workspaceLabel = "Acme Encrypted",
            inviterHint = "Bob",
        )

        // Must start in Preview (never silent auto-approval).
        assertTrue(controller.step.value is E2eeInviteJoinStep.Preview)
        assertEquals(0, gateway.acceptedInvites.size)

        controller.submitJoinRequest()
        assertEquals(1, gateway.acceptedInvites.size)
        val step = controller.step.value as E2eeInviteJoinStep.AwaitingApproval
        assertEquals("ws-invite", step.workspaceId)
        assertEquals("99999 88888", step.safetyNumber)
    }

    @Test
    fun slugOnlyInviteLinkNeverPassesSlugAsWorkspaceId() = runTest {
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeJoinGateway(store)
        store.commandGateway = gateway

        val parsed = E2eeInviteLinks.parse("https://lody.ai/acme-org/invite/inv_303#s=slug-secret")!!
        assertEquals("acme-org", parsed.workspaceSlug)
        val controller = E2eeInviteJoinController(
            store = store,
            initialInvite = parsed.toPendingInvite(),
            workspaceLabel = "Acme",
        )
        controller.submitJoinRequest()

        // The gateway receives no workspace id (so the runtime fails closed with
        // `invalid_invite_workspace`), never the untrusted slug.
        assertNull(gateway.acceptedInvites.single().workspaceId)
    }

    @Test
    fun inviteJoinUiShowsSummarySubmitsExplicitlyAndRendersApprovalWaitingWithSafetyNumber() {
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeJoinGateway(store)
        store.commandGateway = gateway

        val invite = E2eePendingInvite("ws-invite", "inv-202", null, "secret-xyz")

        composeRule.setContent {
            LodyTheme {
                E2eeInviteJoinScreen(
                    store = store,
                    invite = invite,
                    workspaceLabel = "Acme Encrypted",
                    inviterHint = "Alice",
                    onClose = {},
                )
            }
        }

        composeRule.onNodeWithText("Encrypted workspace").assertIsDisplayed()
        composeRule.onNodeWithText("ws-invite").assertIsDisplayed()
        composeRule.onNodeWithText("inv-202").assertIsDisplayed()
        composeRule.onNodeWithText("Acme Encrypted").assertDoesNotExist()
        composeRule.onNodeWithText("Alice").assertDoesNotExist()
        // Submit has NOT happened automatically.
        assertEquals(0, gateway.acceptedInvites.size)

        composeRule.onNodeWithTag("e2ee-invite-submit-button").performScrollTo().performClick()
        composeRule.waitUntil(3_000L) { gateway.acceptedInvites.size == 1 }
        composeRule.waitForIdle()

        assertEquals(1, gateway.acceptedInvites.size)
        composeRule.onNodeWithTag("e2ee-invite-waiting-title").assertIsDisplayed()
        composeRule.onNodeWithTag("e2ee-invite-safety-number").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("99999 88888").assertIsDisplayed()
    }

    @Test
    fun checkpointReplaceControllerClearsRevokedIdentityWhilePreservingE2eePin() = runTest {
        val pinFile = File(tempFolder.root, "pins.json")
        val pins = WorkspaceModePins(pinFile)
        pins.observe("ws-rev", WorkspaceContentMode.E2EE, "genesis-abc")
        val store = E2eeSessionStore(pins)
        val gateway = FakeJoinGateway(store)
        store.commandGateway = gateway

        store.applyState(
            E2eeWorkspaceState(
                workspaceId = "ws-rev",
                kind = E2eeWorkspaceStateKind.REVOKED,
                genesisHash = "genesis-abc",
                deviceId = "dev-old",
                reason = "device_revoked",
            ),
        )

        var identityResetCount = 0
        val controller = E2eeCheckpointReplaceController(
            store = store,
            workspaceId = "ws-rev",
            onIdentityReset = { identityResetCount++ },
        )

        assertEquals(E2eeCheckpointReplaceStep.Confirm, controller.step.value)
        controller.replaceCheckpoint()

        assertEquals(E2eeCheckpointReplaceStep.Replaced, controller.step.value)
        assertEquals(1, identityResetCount)
        assertEquals(listOf("ws-rev" to "checkpoint_replace"), gateway.lockedWorkspaces)
        assertEquals(E2eeWorkspaceStateKind.LOCKED, store.state("ws-rev")?.kind)
        assertEquals("checkpoint_replaced", store.state("ws-rev")?.reason)
        // Pin MUST remain E2EE with original genesisHash intact!
        assertEquals(WorkspaceContentMode.E2EE, WorkspaceModePins(pinFile).mode("ws-rev"))
        assertEquals("genesis-abc", WorkspaceModePins(pinFile).genesisHash("ws-rev"))
    }

    @Test
    fun checkpointReplaceUiTransitionsToPairingAndRecoveryActions() {
        val store = E2eeSessionStore(WorkspaceModePins())
        store.commandGateway = FakeJoinGateway(store)
        store.applyState(
            E2eeWorkspaceState(
                workspaceId = "ws-rev",
                kind = E2eeWorkspaceStateKind.REVOKED,
                deviceId = "dev-old",
                reason = "device_revoked",
            ),
        )
        var pairingOpened = false

        composeRule.setContent {
            LodyTheme {
                E2eeCheckpointReplaceScreen(
                    store = store,
                    workspaceId = "ws-rev",
                    workspaceName = "Revoked Org",
                    onBack = {},
                    onStartPairing = { pairingOpened = true },
                    onOpenRecovery = {},
                )
            }
        }

        composeRule.onNodeWithText("dev-old").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("e2ee-checkpoint-replace-button").performScrollTo().performClick()
        composeRule.waitUntil(3_000L) { store.state("ws-rev")?.kind == E2eeWorkspaceStateKind.LOCKED }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("e2ee-checkpoint-replaced-title").assertIsDisplayed()
        composeRule.onNodeWithTag("e2ee-checkpoint-pair-action").performScrollTo().performClick()
        assertTrue(pairingOpened)
    }

    private class FakeJoinGateway(private val store: E2eeSessionStore) : E2eeCommandGateway {
        val acceptedInvites = mutableListOf<E2eePendingInvite>()
        val lockedWorkspaces = mutableListOf<Pair<String, String>>()

        override suspend fun startPairing(workspaceId: String) = E2eePairingCodeResult("0123456789ABCDEFGHJKMNPQRSTV", null, null)
        override suspend fun submitPairingCode(code: String) = E2eePairingSubmitResult("ws-1", "req-1", null)
        override suspend fun cancelPairing(workspaceId: String) = Unit
        override suspend fun checkRecoveryVault(workspaceId: String?) = E2eeRecoveryVaultSummary(false, false, false, false)
        override suspend fun unlockWithPasskey(workspaceId: String?, credentialId: String, userHandle: ByteArray?, prfFirst: ByteArray) = Unit
        override suspend fun unlockWithRecoveryFile(workspaceId: String?, fileBytes: ByteArray) = Unit
        override suspend fun unlockWithPassword(workspaceId: String?, password: CharArray) = Unit
        override suspend fun createRecoveryVault(request: E2eeCreateVaultRequest) = E2eeCreateVaultResult("v", byteArrayOf())
        override suspend fun listPendingApprovals(workspaceId: String) = emptyList<E2eePendingJoinRequest>()
        override suspend fun decideApproval(workspaceId: String, requestId: String, approve: Boolean, verified: Boolean) = Unit
        override suspend fun listDevices(workspaceId: String) = emptyList<E2eeDeviceInfo>()
        override suspend fun revokeDevice(workspaceId: String, deviceId: String) = Unit
        override suspend fun listSecurityMembers(workspaceId: String) = emptyList<E2eeMemberSecurityInfo>()
        override suspend fun removeSecurityMember(workspaceId: String, userId: String) = Unit
        override suspend fun rotateEpochKey(workspaceId: String) = 1
        override suspend fun listMachineOffers(workspaceId: String) = emptyList<E2eeMachineOffer>()
        override suspend fun decideMachineOffer(workspaceId: String, machineId: String, approve: Boolean) = Unit
        override suspend fun lockWorkspace(workspaceId: String, reason: String) {
            lockedWorkspaces += workspaceId to reason
        }
        override suspend fun lockAll(reason: String) = Unit
        override suspend fun acceptInvite(invite: E2eePendingInvite): String {
            acceptedInvites += invite
            val wsId = invite.workspaceId ?: "ws-invite"
            store.applyState(
                E2eeWorkspaceState(
                    workspaceId = wsId,
                    kind = E2eeWorkspaceStateKind.AWAITING_APPROVAL,
                    safetyNumber = "9999988888",
                ),
            )
            return wsId
        }
        override suspend fun createEncryptedWorkspace(name: String) = "ws-new"
        override suspend fun refreshAttachmentToken(workspaceId: String): E2eeAttachmentToken? = null
    }
}
