package app.lody.android.runtime.rust

import android.app.Application
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.e2ee.AndroidKeystoreKekCustody
import app.lody.android.e2ee.E2eeCommandFailure
import app.lody.android.e2ee.E2eeCreateVaultRequest
import app.lody.android.e2ee.E2eePendingInvite
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.E2eeWorkspaceStateKind
import app.lody.android.e2ee.join.E2eeInviteJoinController
import app.lody.android.e2ee.join.E2eeInviteJoinStep
import app.lody.android.e2ee.join.E2eeInviteLinks
import app.lody.android.e2ee.settings.E2eeMachineSharingPolicyUpdate
import app.lody.android.e2ee.settings.MachineSharingAccessMode
import app.lody.android.e2ee.settings.MachineSharingRule
import app.lody.android.e2ee.settings.SafetyNumberFormatter
import app.lody.android.e2ee.settings.SecuritySettingsStateHolder
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class RustCloudRuntimeExtendedTest {
    @get:Rule
    val recoveryBackup = RecoveryBackupRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun unavailableRecoveryBackupSendsNoVaultOrCreateCommandButStillOpensTheWorkspace() = runTest {
        recoveryBackup.useShippedDefault()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pins = WorkspaceModePins(File(tempFolder.root, "pins-no-backup.json"))
        pins.observe("ws-enc", WorkspaceContentMode.E2EE, "aa".repeat(32))
        val e2eeStore = E2eeSessionStore(pins)
        val custody = AndroidKeystoreKekCustody(
            storageDir = tempFolder.newFolder("custody-no-backup"),
            storageSuffix = "",
            isUserUnlocked = { true },
            keyBackend = InMemoryKeyBackend(),
        )
        val fakeNative = FakeExtendedNativeClient()
        val runtime = RustCloudRuntime(
            scope = RuntimeScope("acct-1", "ws-enc"),
            rustDataDir = tempFolder.newFolder("rust-no-backup"),
            workspaceModePins = pins,
            e2eeStore = e2eeStore,
            kekCustody = custody,
            passkeyBridge = null,
            activityTracker = null,
            authTokenProvider = { "tok" },
            clientFactory = NativeLodyClientFactory { fakeNative },
            ioDispatcher = dispatcher,
        )

        // The workspace this device already belongs to still opens.
        runtime.start()
        assertTrue(e2eeStore.isReady("ws-enc"))

        val password = "very-strong-passphrase".toCharArray()
        val prf = ByteArray(32) { 0x33 }
        val actions = listOf<Pair<String, suspend () -> Unit>>(
            "create vault with password" to { runtime.createRecoveryVault(E2eeCreateVaultRequest("ws-enc", password = password)) },
            "create vault with file" to { runtime.createRecoveryVault(E2eeCreateVaultRequest("ws-enc")) },
            "export file" to { runtime.exportRecoveryFile("ws-enc") },
            "add passkey" to { runtime.addRecoveryPasskey("ws-enc", "Work Key", "cred-2", prf) },
            "remove passkey" to { runtime.removeRecoveryPasskey("ws-enc", "cred-1") },
            "unlock with file" to { runtime.unlockWithRecoveryFile("ws-enc", byteArrayOf(1)) },
            "unlock with password" to { runtime.unlockWithPassword("ws-enc", "secret".toCharArray()) },
            "unlock with passkey" to { runtime.unlockWithPasskey("ws-enc", "cred-1", null, ByteArray(32)) },
            "create encrypted workspace" to { runtime.createEncryptedWorkspace("Secret Team") },
        )
        for ((name, action) in actions) {
            val error = runCatching { action() }.exceptionOrNull()
            assertEquals(name, RecoveryBackupSupport.UNAVAILABLE_CODE, (error as? E2eeCommandFailure)?.code)
        }
        assertTrue(password.all { it == '\u0000' })
        assertTrue(prf.all { it == 0.toByte() })
        val sent = fakeNative.seenPayloads.map { it.first }
        assertTrue("Unexpected commands: $sent", sent.none { it.startsWith("vault_") || it == "create_group" })
        assertTrue(runtime.listSecurityEvents("ws-enc").none { it.kind == "vault_unlocked" || it.kind == "group_created" })
        runtime.stop()
    }

    @Test
    fun extendedE2eeGatewayActionsEncodeDecodeAndZeroSecrets() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val rustDir = tempFolder.newFolder("rust-repo")
        val custodyDir = tempFolder.newFolder("custody")
        val pins = WorkspaceModePins(File(tempFolder.root, "pins.json"))
        pins.observe("ws-enc", WorkspaceContentMode.E2EE, "aa".repeat(32))
        val e2eeStore = E2eeSessionStore(pins)
        val custody = AndroidKeystoreKekCustody(
            storageDir = custodyDir,
            storageSuffix = "",
            isUserUnlocked = { true },
            keyBackend = InMemoryKeyBackend(),
        )
        val fakeNative = FakeExtendedNativeClient()
        val runtime = RustCloudRuntime(
            scope = RuntimeScope("acct-1", "ws-enc"),
            rustDataDir = rustDir,
            workspaceModePins = pins,
            e2eeStore = e2eeStore,
            kekCustody = custody,
            passkeyBridge = null,
            activityTracker = null,
            authTokenProvider = { "tok" },
            clientFactory = NativeLodyClientFactory { fakeNative },
            ioDispatcher = dispatcher,
        )

        runtime.start()

        val passkeys = runtime.listRecoveryPasskeys("ws-enc")
        assertEquals(1, passkeys.size)
        assertEquals("cred-1", passkeys.single().credentialId)

        val prfCopy = ByteArray(32) { 0x33 }
        runtime.addRecoveryPasskey("ws-enc", "Work Key", "cred-2", prfCopy)
        assertTrue("PRF array must be zeroed after addRecoveryPasskey", prfCopy.all { it == 0.toByte() })

        runtime.removeRecoveryPasskey("ws-enc", "cred-2")
        val exported = runtime.exportRecoveryFile("ws-enc")
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), exported)

        val events = runtime.listSecurityEvents("ws-enc")
        assertTrue(events.any { it.kind == "vault_created" || it.kind == "recovery_file_exported" })

        val createdInvite = runtime.createInviteLink("ws-enc", "member")
        assertEquals("tok-9", createdInvite.inviteId)
        assertFalse(createdInvite.toString().contains("cbor-1"))
        val inviteUrl = createdInvite.copyUrlString()
        assertTrue(inviteUrl.startsWith("lody://e2ee/join#s="))
        val parsedInvite = E2eeInviteLinks.parse(inviteUrl)
        assertNotNull(parsedInvite)
        assertEquals("ws-enc", parsedInvite!!.workspaceId)
        assertEquals("tok-9", parsedInvite.inviteId)
        val acceptedWs = runtime.acceptInvite(parsedInvite.toPendingInvite())
        assertEquals("ws-enc", acceptedWs)
        createdInvite.close()
        assertTrue(createdInvite.isCleared)

        assertEquals(1, runtime.listPendingInvites("ws-enc").size)
        runtime.revokeInvite("ws-enc", "tok-9")
        val digest = "ad".repeat(32)
        val ledger = "lody-ledger:1:7:${"bc".repeat(32)}:$digest"
        fakeNative.securityCode = ledger
        val local = requireNotNull(runtime.syncWorkspaceState("ws-enc").safetyNumber)
        val holder = SecuritySettingsStateHolder(e2eeStore, "ws-enc") { runtime }
        val rows = SafetyNumberFormatter.formatGroupedRows(local)
        holder.markSafetyNumberVerified(SafetyNumberFormatter.formatGroupedString(rows))
        assertTrue(holder.safetyNumberVerified)
        assertTrue(fakeNative.seenPayloads.last().second.optString("scannedCode") == digest)
        holder.markSafetyNumberVerified(ledger)
        assertTrue(holder.safetyNumberVerified)
        assertTrue(fakeNative.seenPayloads.last().second.optString("scannedCode") == ledger)

        fakeNative.securityCode = ledger.replace(":7:", ":8:")
        runtime.syncWorkspaceState("ws-enc")
        assertFalse(holder.safetyNumberVerified)
        fakeNative.securityCode = ledger
        runtime.syncWorkspaceState("ws-enc")

        val beforeMismatch = fakeNative.seenPayloads.size
        holder.markSafetyNumberVerified(ledger.replace(":7:", ":8:"))
        assertFalse(holder.safetyNumberVerified)
        assertEquals(beforeMismatch, fakeNative.seenPayloads.size)
        for (kind in listOf("theirs-older", "theirs-newer", "mismatch", "unknown")) {
            fakeNative.comparison = JSONObject().put("kind", kind).put("prefixConfirmed", true)
            holder.markSafetyNumberVerified(digest)
            assertFalse(holder.safetyNumberVerified)
            assertEquals("safety_number_mismatch", holder.errorCode)
        }

        // Locked Rust SDK without request-bound offers/pendingApprovals fails explicitly (never fabricates fingerprint).
        var offerPreviewUnavailable = false
        try {
            runtime.submitMachineOfferCode("ws-enc", "MOFF-123")
        } catch (ex: E2eeCommandFailure) {
            offerPreviewUnavailable = ex.code == "e2ee_machine_offer_preview_unavailable"
        }
        assertTrue(offerPreviewUnavailable)

        // When runtime returns a matching offer with a real request-bound fingerprint, preview succeeds without pair_approve.
        fakeNative.offersJson = JSONArray().put(
            JSONObject()
                .put("machineId", "dev-9")
                .put("name", "Mac")
                .put("offerCode", "MOFF-123")
                .put("status", "pending")
                .put("fingerprint", "AB12-CD34-EF56"),
        )
        val offer = runtime.submitMachineOfferCode("ws-enc", "MOFF-123")
        assertEquals("dev-9", offer.machineId)
        assertEquals("pending", offer.status)
        assertEquals("AB12-CD34-EF56", offer.fingerprint)
        var offerApproveUnavailable = false
        try {
            runtime.decideMachineOffer("ws-enc", offer.machineId, approve = true)
        } catch (ex: E2eeCommandFailure) {
            offerApproveUnavailable = ex.code == "e2ee_machine_offer_unavailable"
        }
        assertTrue("decideMachineOffer(approve=true) must fail closed", offerApproveUnavailable)
        assertFalse("decideMachineOffer must never call pair_approve", "pair_approve" in fakeNative.seenActions)

        // listMachineOffers from activeDevices must preserve machineId and name without swapping.
        fakeNative.offersJson = null
        fakeNative.activeDevicesJson = JSONArray().put(
            JSONObject()
                .put("deviceId", "dev-mac-1")
                .put("machineId", "machine-1")
                .put("name", "Studio Mac"),
        )
        // Already-authorized machines are devices, never pending offers with a Reject action.
        val listedOffers = runtime.listMachineOffers("ws-enc")
        assertTrue(listedOffers.none { it.machineId == "machine-1" })

        val policy = runtime.getMachineSharingPolicy("ws-enc")
        assertEquals(4, policy.version)
        assertEquals(MachineSharingAccessMode.PRIVATE, policy.defaultAccess)

        val updated = runtime.updateMachineSharingPolicy(
            "ws-enc",
            E2eeMachineSharingPolicyUpdate(
                version = 4,
                defaultAccess = MachineSharingAccessMode.SELECTED_MACHINES,
                autoShareNewMachines = true,
                allowMemberMachineCreation = false,
                machineRules = listOf(MachineSharingRule("dev-9", "Mac", sharedWithWorkspace = true)),
            ),
        )
        assertEquals(4, updated.version)
        assertEquals(MachineSharingAccessMode.SELECTED_MACHINES, updated.defaultAccess)
        assertTrue(updated.autoShareNewMachines)

        runtime.stop()
    }

    @Test
    fun acceptInviteFailureDoesNotSwallowErrorOrWriteWrongWorkspacePin() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val rustDir = tempFolder.newFolder("rust-repo-fail")
        val custodyDir = tempFolder.newFolder("custody-fail")
        val pins = WorkspaceModePins(File(tempFolder.root, "pins-fail.json"))
        pins.observe("ws-enc", WorkspaceContentMode.E2EE, "aa".repeat(32))
        val e2eeStore = E2eeSessionStore(pins)
        val custody = AndroidKeystoreKekCustody(
            storageDir = custodyDir,
            storageSuffix = "",
            isUserUnlocked = { true },
            keyBackend = InMemoryKeyBackend(),
        )
        val failingNative = FakeExtendedNativeClient(failOnAction = "sync_envelopes")
        val runtime = RustCloudRuntime(
            scope = RuntimeScope("acct-1", "ws-enc"),
            rustDataDir = rustDir,
            workspaceModePins = pins,
            e2eeStore = e2eeStore,
            kekCustody = custody,
            passkeyBridge = null,
            activityTracker = null,
            authTokenProvider = { "tok" },
            clientFactory = NativeLodyClientFactory { failingNative },
            ioDispatcher = dispatcher,
        )

        runtime.start()
        val inviteLink = E2eeInviteLinks.buildBundleJoinLink(
            workspaceId = "ws-target",
            genesisHash = "bb".repeat(32),
            inviteId = "tok-fail",
            offerCborB64 = "cbor-fail",
            signatureB64 = "sig-fail",
        )
        val pending = E2eeInviteLinks.parse(inviteLink)!!.toPendingInvite()

        val controller = E2eeInviteJoinController(
            store = e2eeStore,
            initialInvite = pending,
            workspaceLabel = "Target Org",
        )
        controller.submitJoinRequest()

        assertTrue(controller.step.value is E2eeInviteJoinStep.Failed)
        assertEquals("invite_sync_rejected", (controller.step.value as E2eeInviteJoinStep.Failed).code)
        // Must NOT pin ws-target as E2EE when acceptInvite fails.
        assertEquals(WorkspaceContentMode.UNKNOWN, pins.mode("ws-target"))

        try {
            runtime.acceptInvite(pending)
            fail("Expected E2eeCommandFailure when sync_envelopes fails")
        } catch (err: E2eeCommandFailure) {
            assertEquals("invite_sync_rejected", err.code)
        }
        assertEquals(WorkspaceContentMode.UNKNOWN, pins.mode("ws-target"))
        assertFalse(e2eeStore.state("ws-target")?.kind == E2eeWorkspaceStateKind.READY)

        runtime.stop()
    }

    @Test
    fun acceptInviteNeverCallsPairApproveOrAdmitMemberAndRequiresWorkspace() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val rustDir = tempFolder.newFolder("rust-repo-invite-sec")
        val custodyDir = tempFolder.newFolder("custody-invite-sec")
        val pins = WorkspaceModePins(File(tempFolder.root, "pins-invite-sec.json"))
        pins.observe("ws-enc", WorkspaceContentMode.E2EE, "aa".repeat(32))
        val e2eeStore = E2eeSessionStore(pins)
        val custody = AndroidKeystoreKekCustody(
            storageDir = custodyDir,
            storageSuffix = "",
            isUserUnlocked = { true },
            keyBackend = InMemoryKeyBackend(),
        )
        val fakeNative = FakeExtendedNativeClient()
        val runtime = RustCloudRuntime(
            scope = RuntimeScope("acct-1", "ws-enc"),
            rustDataDir = rustDir,
            workspaceModePins = pins,
            e2eeStore = e2eeStore,
            kekCustody = custody,
            passkeyBridge = null,
            activityTracker = null,
            authTokenProvider = { "tok" },
            clientFactory = NativeLodyClientFactory { fakeNative },
            ioDispatcher = dispatcher,
        )

        runtime.start()
        fakeNative.seenActions.clear()

        // Missing workspace in both invite and offer must fail closed (never fall back to scope.workspaceId).
        try {
            runtime.acceptInvite(
                E2eePendingInvite(
                    workspaceId = null,
                    inviteId = "inv-missing-ws",
                    offerJson = """{"pairingCode":"CODE-1"}""",
                    secret = null,
                ),
            )
            fail("Expected E2eeCommandFailure(invalid_invite_workspace)")
        } catch (ex: E2eeCommandFailure) {
            assertEquals("invalid_invite_workspace", ex.code)
        }
        assertTrue(fakeNative.seenActions.isEmpty())

        // Offer carrying pairingCode must never invoke pair_approve or admit_member.
        runtime.acceptInvite(
            E2eePendingInvite(
                workspaceId = "ws-invite-1",
                inviteId = "inv-pair",
                offerJson = """{"workspaceId":"ws-invite-1","genesisHash":"${"aa".repeat(32)}","pairingCode":"CODE-1"}""",
                secret = null,
            ),
        )
        assertFalse("pair_approve" in fakeNative.seenActions)
        assertFalse("admit_member" in fakeNative.seenActions)

        fakeNative.seenActions.clear()

        // Offer carrying evidenceCborB64 and keyBundle must never invoke pair_approve or admit_member.
        runtime.acceptInvite(
            E2eePendingInvite(
                workspaceId = "ws-invite-2",
                inviteId = "inv-admit",
                offerJson = """{"workspaceId":"ws-invite-2","genesisHash":"${"bb".repeat(32)}","evidenceCborB64":"ZXZp","keyBundle":{"controlPublicKeyB64":"AA=="}}""",
                secret = null,
            ),
        )
        assertFalse("pair_approve" in fakeNative.seenActions)
        assertFalse("admit_member" in fakeNative.seenActions)

        runtime.stop()
    }

    @Test
    fun decideApprovalRejectPropagatesDeclineFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val rustDir = tempFolder.newFolder("rust-repo-reject")
        val custodyDir = tempFolder.newFolder("custody-reject")
        val pins = WorkspaceModePins(File(tempFolder.root, "pins-reject.json"))
        pins.observe("ws-enc", WorkspaceContentMode.E2EE, "aa".repeat(32))
        val e2eeStore = E2eeSessionStore(pins)
        val custody = AndroidKeystoreKekCustody(
            storageDir = custodyDir,
            storageSuffix = "",
            isUserUnlocked = { true },
            keyBackend = InMemoryKeyBackend(),
        )
        val failingNative = FakeExtendedNativeClient(failOnAction = "pair_decline")
        val runtime = RustCloudRuntime(
            scope = RuntimeScope("acct-1", "ws-enc"),
            rustDataDir = rustDir,
            workspaceModePins = pins,
            e2eeStore = e2eeStore,
            kekCustody = custody,
            passkeyBridge = null,
            activityTracker = null,
            authTokenProvider = { "tok" },
            clientFactory = NativeLodyClientFactory { failingNative },
            ioDispatcher = dispatcher,
        )

        runtime.start()
        try {
            runtime.decideApproval("ws-enc", "req-99", approve = false, verified = false)
            fail("Expected E2eeCommandFailure when pair_decline fails")
        } catch (ex: E2eeCommandFailure) {
            assertEquals("invite_sync_rejected", ex.code)
        }
        val events = runtime.listSecurityEvents("ws-enc")
        assertFalse("device_rejected must not be recorded when pair_decline fails", events.any { it.kind == "device_rejected" })
        assertEquals(listOf("pair_decline"), failingNative.seenActions.filter { it == "pair_decline" || it == "revoke_device" })
        runtime.stop()
    }

    @Test
    fun machineOfferDeclineUsesOfferIdsAndFailsClosedWithoutThem() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pins = WorkspaceModePins(File(tempFolder.root, "pins-machine.json"))
        pins.observe("ws-enc", WorkspaceContentMode.E2EE, "aa".repeat(32))
        val e2eeStore = E2eeSessionStore(pins)
        val custody = AndroidKeystoreKekCustody(
            storageDir = tempFolder.newFolder("custody-machine"),
            storageSuffix = "",
            isUserUnlocked = { true },
            keyBackend = InMemoryKeyBackend(),
        )
        val fakeNative = FakeExtendedNativeClient()
        val runtime = RustCloudRuntime(
            scope = RuntimeScope("acct-1", "ws-enc"),
            rustDataDir = tempFolder.newFolder("rust-repo-machine"),
            workspaceModePins = pins,
            e2eeStore = e2eeStore,
            kekCustody = custody,
            passkeyBridge = null,
            activityTracker = null,
            authTokenProvider = { "tok" },
            clientFactory = NativeLodyClientFactory { fakeNative },
            ioDispatcher = dispatcher,
        )
        runtime.start()
        val ledgerDeviceId = "ab".repeat(32)
        fakeNative.activeDevicesJson = JSONArray().put(
            JSONObject().put("deviceId", "cd".repeat(32)).put("machineId", "machine-authorized").put("name", "Old Mac"),
        )
        fakeNative.offersJson = JSONArray()
            .put(JSONObject().put("machineId", "machine-req").put("requestId", "req-m1").put("status", "pending"))
            .put(JSONObject().put("machineId", "machine-dev").put("deviceId", ledgerDeviceId).put("status", "pending"))
            .put(JSONObject().put("machineId", "machine-bare").put("status", "pending"))
            .put(JSONObject().put("machineId", "machine-authorized").put("requestId", "req-old").put("status", "pending"))
        val offers = runtime.listMachineOffers("ws-enc")
        assertEquals(listOf("machine-req", "machine-dev", "machine-bare"), offers.map { it.machineId })
        assertEquals("req-m1", offers[0].requestId)
        assertEquals(ledgerDeviceId, offers[1].deviceId)

        fakeNative.seenPayloads.clear()
        runtime.decideMachineOffer("ws-enc", "machine-req", approve = false)
        assertEquals("pair_decline", fakeNative.seenPayloads.last().first)
        assertEquals("req-m1", fakeNative.seenPayloads.last().second.optString("requestId"))

        runtime.decideMachineOffer("ws-enc", "machine-dev", approve = false)
        assertEquals("revoke_device", fakeNative.seenPayloads.last().first)
        assertEquals(ledgerDeviceId, fakeNative.seenPayloads.last().second.optString("targetDeviceId"))

        val before = fakeNative.seenPayloads.size
        try {
            runtime.decideMachineOffer("ws-enc", "machine-bare", approve = false)
            fail("Expected E2eeCommandFailure(e2ee_machine_offer_id_missing)")
        } catch (ex: E2eeCommandFailure) {
            assertEquals("e2ee_machine_offer_id_missing", ex.code)
        }
        assertEquals("No command may run without a request or device id", before, fakeNative.seenPayloads.size)
        assertTrue(fakeNative.seenPayloads.none { it.second.optString("targetDeviceId") == "machine-bare" })
        runtime.stop()
    }

    private class FakeExtendedNativeClient(
        private val failOnAction: String? = null,
    ) : NativeLodyClient {
        var securityCode: String? = null
        var comparison = JSONObject().put("kind", "match").put("version", 7)
        var offersJson: JSONArray? = null
        var activeDevicesJson: JSONArray? = null
        val seenActions = mutableListOf<String>()
        val seenPayloads = mutableListOf<Pair<String, JSONObject>>()
        override fun start(
            authBridge: MobileAuthBridge,
            kekCustody: MobileKekCustodyBridge?,
            passkeyBridge: MobilePasskeyBridge?,
            eventListener: MobileEventListener,
        ) = Unit
        override fun setActive(active: Boolean) = Unit
        override fun suspend(drainTimeoutMs: Long) = Unit
        override fun resume() = Unit
        override fun trimMemory() = Unit
        override fun stop() = Unit
        override fun openExternalDoc(workspaceId: String, docId: String) = error("unused")
        override fun applyExternalDocUpdate(handleId: String, updateBytes: ByteArray) = Unit
        override fun closeExternalDoc(handleId: String) = Unit
        override fun status(): MobileClientStatus = MobileClientStatus.Ready("ws-enc")
        override fun isActive() = true
        override fun verifyPlaintextWorkspace(workspaceId: String) = Unit

        override fun executeJson(commandJson: String): String {
            val cmd = JSONObject(commandJson).getJSONObject("command")
            val action = cmd.getString("action")
            seenActions.add(action)
            if (action == failOnAction) {
                throw MobileClientException("invite_sync_rejected", "Simulated invite failure")
            }
            val payload = cmd.optJSONObject("payload") ?: JSONObject()
            if (action != "get_state") seenPayloads.add(action to payload)
            val data = when (action) {
                "sync_ledger" -> JSONObject().put("workspaceId", "ws-enc").put("genesisHash", "aa".repeat(32))
                    .put("state", JSONObject().put("workspaceId", "ws-enc").put("phase", "unlocked"))
                "unlock", "get_state" -> JSONObject()
                    .put("workspaceId", "ws-enc")
                    .put("phase", "unlocked")
                    .put("initialized", true)
                    .put("locked", false)
                    .put("genesisHash", "aa".repeat(32))
                    .put(
                        "passkeys",
                        JSONArray().put(JSONObject().put("credentialId", "cred-1").put("label", "Pixel")),
                    )
                    .put(
                        "events",
                        JSONArray().put(
                            JSONObject()
                                .put("id", "e1")
                                .put("kind", "vault_created")
                                .put("summary", "Created vault")
                                .put("timestampMs", 1000L),
                        ),
                    )
                    .put("version", 4)
                    .put("defaultAccess", "private")
                    .apply {
                        securityCode?.let { put("securityCode", JSONObject().put("payload", it)) }
                        offersJson?.let { put("offers", it) }
                        activeDevicesJson?.let { put("activeDevices", it) }
                    }
                "vault_create" -> {
                    if (payload.optString("kind") == "file") {
                        JSONObject().put("vaultId", "v-1").put("recoveryFileB64", "AQIDBA==")
                    } else {
                        JSONObject().put("vaultId", "v-1")
                    }
                }
                "invite_member" -> JSONObject()
                    .put("tokenHex", "tok-9")
                    .put("genesisHash", "aa".repeat(32))
                    .put("offerCborB64", "cbor-1")
                    .put("signatureB64", "sig-1")
                    .put("expiresAtMs", 9_999L)
                "rotate_epoch" -> JSONObject().put("epoch", 2)
                "security_code" -> JSONObject().put("comparison", comparison)
                "pair_approve" -> JSONObject()
                    .put("approvedDeviceId", "dev-9")
                    .put("name", "Mac")
                else -> JSONObject()
            }
            return JSONObject().put("schemaVersion", 1).put("reply", JSONObject().put("data", data)).toString()
        }
    }

    private class InMemoryKeyBackend : AndroidKeystoreKekCustody.CustodyKeyBackend {
        private val keys = linkedMapOf<String, SecretKey>()
        override fun containsAlias(alias: String) = alias in keys
        override fun getKey(alias: String) = keys[alias]
        override fun generateAes256GcmKey(alias: String): AndroidKeystoreKekCustody.GeneratedKey {
            val key = SecretKeySpec(ByteArray(32) { 1 }, "AES")
            keys[alias] = key
            return AndroidKeystoreKekCustody.GeneratedKey(key, strongBoxBacked = false)
        }
        override fun isInsideStrongBox(key: SecretKey) = false
        override fun deleteEntry(alias: String) { keys.remove(alias) }
    }
}
