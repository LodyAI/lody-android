package app.lody.android.runtime.rust

import android.app.Application
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.e2ee.AndroidKeystoreKekCustody
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.settings.E2eeMachineSharingPolicyUpdate
import app.lody.android.e2ee.settings.MachineSharingAccessMode
import app.lody.android.e2ee.settings.MachineSharingRule
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    val tempFolder = TemporaryFolder()

    @Test
    fun extendedE2eeGatewayActionsEncodeDecodeAndZeroSecrets() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val rustDir = tempFolder.newFolder("rust-repo")
        val custodyDir = tempFolder.newFolder("custody")
        val pins = WorkspaceModePins(File(tempFolder.root, "pins.json"))
        pins.observe("ws-enc", WorkspaceContentMode.E2EE, "genesis-1")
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
        assertTrue(createdInvite.copyUrlString().startsWith("lody://e2ee/join#s="))
        createdInvite.close()
        assertTrue(createdInvite.isCleared)

        assertEquals(1, runtime.listPendingInvites("ws-enc").size)
        runtime.revokeInvite("ws-enc", "tok-9")
        assertTrue(runtime.verifySafetyNumber("ws-enc", null, "dev-1", "a".repeat(64)))

        val offer = runtime.submitMachineOfferCode("ws-enc", "MOFF-123")
        assertEquals("dev-9", offer.machineId)
        assertTrue(offer.fingerprint != null)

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

    private class FakeExtendedNativeClient : NativeLodyClient {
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
            val payload = cmd.optJSONObject("payload") ?: JSONObject()
            val data = when (action) {
                "get_state" -> JSONObject()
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
                "security_code" -> JSONObject().put(
                    "comparison",
                    JSONObject().put("matches", true),
                )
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
