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
import org.junit.Assert.assertFalse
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
    fun webMemberOfferInviteGoesStraightToWebHandoffAndNeverSubmitsNatively() = runTest {
        val store = E2eeSessionStore(WorkspaceModePins())
        val gateway = FakeJoinGateway(store)
        store.commandGateway = gateway
        val web = "https://lody.ai/join/tok_70#e2ee=offer70&s=secret70"
        val controller = E2eeInviteJoinController(store, E2eeInviteLinks.parse(web)!!.toPendingInvite())

        val step = controller.step.value as E2eeInviteJoinStep.WebJoinRequired
        assertEquals(web, step.webUrl)
        assertFalse(step.toString().contains("secret70"))
        controller.submitJoinRequest()
        assertEquals(0, gateway.acceptedInvites.size)
        assertTrue(controller.step.value is E2eeInviteJoinStep.WebJoinRequired)
    }

    @Test
    fun failedOrUnavailableHttpsInviteOffersWebInsteadOfDeadRetry() = runTest {
        val store = E2eeSessionStore(WorkspaceModePins())
        val web = "https://lody.ai/join/tok_71#s=secret71"
        // Default build: no E2EE runtime gateway.
        val unavailable = E2eeInviteJoinController(store, E2eeInviteLinks.parse(web)!!.toPendingInvite())
        unavailable.submitJoinRequest()
        assertEquals(web, (unavailable.step.value as E2eeInviteJoinStep.WebJoinRequired).webUrl)

        // Runtime present but the join fails (no native member-join path).
        store.commandGateway = FakeJoinGateway(store, failWith = E2eeCommandFailure("invite_accept_failed"))
        val failed = E2eeInviteJoinController(store, E2eeInviteLinks.parse(web)!!.toPendingInvite())
        failed.submitJoinRequest()
        assertEquals(web, (failed.step.value as E2eeInviteJoinStep.WebJoinRequired).webUrl)

        // Without an HTTPS URL to hand off, the plain failure stays.
        val custom = E2eeInviteJoinController(store, E2eePendingInvite("ws-1", "inv-1", null, "s"))
        custom.submitJoinRequest()
        assertTrue(custom.step.value is E2eeInviteJoinStep.Failed)
    }

    @Test
    fun webHandoffUiExplainsAndOpensThePreservedUrl() {
        val store = E2eeSessionStore(WorkspaceModePins())
        val web = "https://lody.ai/join/tok_72#e2ee=offer72&s=secret72"
        val opened = mutableListOf<String>()
        composeRule.setContent {
            LodyTheme {
                E2eeInviteJoinScreen(
                    store = store,
                    invite = E2eeInviteLinks.parse(web)!!.toPendingInvite(),
                    onClose = {},
                    onOpenInWeb = { opened += it; true },
                )
            }
        }
        composeRule.onNodeWithTag("e2ee-invite-web-required").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").assertDoesNotExist()
        composeRule.onNodeWithTag("e2ee-invite-submit-button").assertDoesNotExist()
        composeRule.onNodeWithTag("e2ee-invite-open-web").performScrollTo().performClick()
        assertEquals(listOf(web), opened)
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

        val controller = E2eeCheckpointReplaceController(store, "ws-rev")
        store.commandGateway = FakeJoinGateway(store, E2eeCommandFailure("keyring_clear_failed"))
        controller.replaceCheckpoint()
        assertTrue(controller.step.value is E2eeCheckpointReplaceStep.Failed)
        assertEquals("dev-old", store.state("ws-rev")?.deviceId)
        assertEquals(E2eeWorkspaceStateKind.REVOKED, store.state("ws-rev")?.kind)

        store.commandGateway = gateway
        controller.resetToConfirm()
        controller.replaceCheckpoint()
        assertEquals(E2eeCheckpointReplaceStep.Replaced, controller.step.value)
        assertEquals(E2eeWorkspaceStateKind.LOCKED, store.state("ws-rev")?.kind)
        assertEquals(null, store.state("ws-rev")?.deviceId)
        controller.replaceCheckpoint()
        assertTrue(controller.step.value is E2eeCheckpointReplaceStep.Failed)
        // Pin MUST remain E2EE with original genesisHash intact!
        assertEquals(WorkspaceContentMode.E2EE, WorkspaceModePins(pinFile).mode("ws-rev"))
        assertEquals("genesis-abc", WorkspaceModePins(pinFile).genesisHash("ws-rev"))
    }

    @Test
    fun checkpointReplaceUiTransitionsToPairingWithoutRecoveryWhileBackupIsUnavailable() {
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
        composeRule.onNodeWithTag("e2ee-checkpoint-recovery-action").assertDoesNotExist()
        composeRule.onNodeWithText("recover", substring = true, ignoreCase = true).assertDoesNotExist()
        composeRule.onNodeWithTag("e2ee-checkpoint-pair-action").performScrollTo().performClick()
        assertTrue(pairingOpened)
    }

    private class FakeJoinGateway(private val store: E2eeSessionStore, private val failWith: Throwable? = null) : E2eeCommandGateway {
        val acceptedInvites = mutableListOf<E2eePendingInvite>()
        override suspend fun resetRevokedIdentity(workspaceId: String): E2eeWorkspaceState {
            failWith?.let { throw it }
            return E2eeWorkspaceState(workspaceId, E2eeWorkspaceStateKind.LOCKED, "genesis-abc")
        }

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
        override suspend fun lockWorkspace(workspaceId: String, reason: String) = Unit
        override suspend fun lockAll(reason: String) = Unit
        override suspend fun acceptInvite(invite: E2eePendingInvite): String {
            acceptedInvites += invite
            failWith?.let { throw it }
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
        override suspend fun refreshAttachmentToken(workspaceId: String, forceRefresh: Boolean): String? = null
    }
}
