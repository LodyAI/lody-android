package app.lody.android.runtime.rust

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.lody.android.BackendEnvironment
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.e2ee.AndroidKeystoreKekCustody
import app.lody.android.e2ee.CustodyError
import app.lody.android.e2ee.CustodyException
import app.lody.android.e2ee.CustodyStatus
import app.lody.android.e2ee.E2eeCommandFailure
import app.lody.android.e2ee.E2eePendingInvite
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.E2eeWorkspaceStateKind
import app.lody.android.notifications.SealedNotificationKeys
import app.lody.android.runtime.RuntimeCommand
import app.lody.android.runtime.RuntimeErrorCategory
import app.lody.android.runtime.RuntimeException as LodyRuntimeException
import app.lody.android.runtime.RuntimePhase
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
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
class RustCloudRuntimeTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun rustDataDirIsIsolatedUnderNoBackupFilesDir() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dir = RustCloudRuntime.rustRepoDirectory(app)
        assertEquals(File(app.noBackupFilesDir, "rust-repo${BackendEnvironment.storageSuffix}"), dir)
    }

    @Test
    fun missingNativeLibraryFailsGracefullyWithUnsupportedFaultAndExplicitE2eeError() = runTest {
        assertFalse(UniFfiMobileClientFactory.isNativeLibraryAvailable())
        try {
            UniFfiMobileClientFactory.create(MobileClientConfig("", "/tmp/rust-repo"))
            fail("Expected rust_native_unavailable")
        } catch (ex: LodyRuntimeException) {
            assertEquals("rust_native_unavailable", ex.fault.code)
            assertEquals(RuntimeErrorCategory.UNSUPPORTED, ex.fault.category)
        }

        // Opening an encrypted workspace via RustCloudRuntime without .so surfaces clear diagnostic error.
        val pins = WorkspaceModePins(File(tempFolder.root, "pins-missing-so.json"))
        pins.observe("ws-enc", WorkspaceContentMode.E2EE, "genesis-1")
        val e2eeStore = E2eeSessionStore(pins)
        val custody = AndroidKeystoreKekCustody(
            storageDir = tempFolder.newFolder("custody-missing-so"),
            storageSuffix = "",
            isUserUnlocked = { true },
            keyBackend = InMemoryCustodyKeyBackend(),
        )
        val runtime = RustCloudRuntime(
            scope = RuntimeScope("acct-1", "ws-enc"),
            rustDataDir = tempFolder.newFolder("rust-missing-so"),
            workspaceModePins = pins,
            e2eeStore = e2eeStore,
            kekCustody = custody,
            passkeyBridge = null,
            activityTracker = null,
            authTokenProvider = { "tok" },
            clientFactory = UniFfiMobileClientFactory,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        try {
            runtime.start()
            fail("Expected rust_native_unavailable on start")
        } catch (ex: LodyRuntimeException) {
            assertEquals(UniFfiMobileClientFactory.RUST_NATIVE_UNAVAILABLE_CODE, ex.fault.code)
        }
        assertEquals(RuntimePhase.FAILED, runtime.state.value.phase)
        assertEquals(UniFfiMobileClientFactory.RUST_NATIVE_UNAVAILABLE_CODE, runtime.state.value.failure)
        assertEquals(E2eeWorkspaceStateKind.ERROR, e2eeStore.state("ws-enc")?.kind)
        assertEquals(UniFfiMobileClientFactory.RUST_NATIVE_UNAVAILABLE_MESSAGE, e2eeStore.state("ws-enc")?.reason)

        try {
            runtime.acceptInvite(E2eePendingInvite("ws-new", "inv-1", """{"workspaceId":"ws-new"}""", "sec"))
            fail("Expected E2eeCommandFailure(rust_native_unavailable)")
        } catch (ex: E2eeCommandFailure) {
            assertEquals(UniFfiMobileClientFactory.RUST_NATIVE_UNAVAILABLE_CODE, ex.code)
            assertEquals(WorkspaceContentMode.UNKNOWN, pins.mode("ws-new"))
        }
    }

    @Test
    fun lifecycleCustodyAuthAndRevocationEventsWireThroughBridge() = runTest {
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
            keyBackend = InMemoryCustodyKeyBackend(),
        )
        val fakeNative = FakeNativeClient()
        val removedNotificationGenesis = mutableListOf<String>()
        val fakeSealedKeys = object : SealedNotificationKeys {
            override fun candidates(epoch: Long) = emptyList<Pair<String, ByteArray>>()
            override fun put(genesisHex: String, epoch: Long, key: ByteArray) = Unit
            override fun replace(genesisHex: String, keys: Map<Long, ByteArray>) = Unit
            override fun remove(genesisHex: String) {
                removedNotificationGenesis.add(genesisHex)
            }
            override fun clear() = Unit
        }
        val runtime = RustCloudRuntime(
            scope = RuntimeScope("acct-1", "ws-enc"),
            rustDataDir = rustDir,
            workspaceModePins = pins,
            e2eeStore = e2eeStore,
            kekCustody = custody,
            passkeyBridge = null,
            activityTracker = null,
            authTokenProvider = { "bearer-tok-1" },
            clientFactory = NativeLodyClientFactory { fakeNative },
            ioDispatcher = dispatcher,
            sealedNotificationKeys = fakeSealedKeys,
        )

        runtime.start()
        assertEquals(RuntimePhase.READY, runtime.state.value.phase)
        assertEquals("bearer-tok-1", fakeNative.authBridge?.currentAuthToken("lody-cloud"))
        assertNotNull(e2eeStore.commandGateway)

        // HostKekCustodyBridge delegates wrap/unwrap/deleteKek scoped by (namespace, keyId) without wiping other keys.
        val kekBridge = fakeNative.kekBridge!!
        val wrappedOld = kekBridge.wrapKek("ws-A", "old-key", byteArrayOf(10, 20, 30, 40))
        val wrappedNew = kekBridge.wrapKek("ws-A", "new-key", byteArrayOf(50, 60, 70, 80))
        val wrappedOtherWs = kekBridge.wrapKek("ws-B", "key-b", byteArrayOf(1, 2, 3, 4))
        assertEquals(0x01.toByte(), wrappedOld[0])
        assertArrayEquals(byteArrayOf(10, 20, 30, 40), kekBridge.unwrapKek("ws-A", "old-key", wrappedOld))
        assertTrue(custody.status("acct-1") is CustodyStatus.Available)
        val installId = custody.installationId("acct-1")
        kekBridge.deleteKek("ws-A", "old-key")
        assertArrayEquals(byteArrayOf(50, 60, 70, 80), kekBridge.unwrapKek("ws-A", "new-key", wrappedNew))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), kekBridge.unwrapKek("ws-B", "key-b", wrappedOtherWs))
        assertEquals(installId, custody.installationId("acct-1"))

        // E2EE unlocked event maps to READY state in E2eeSessionStore.
        fakeNative.listener?.onClientEvent(
            MobileClientEvent(
                seq = 1L,
                timestampMs = 100L,
                kind = MobileClientEventKind.E2ee(MobileE2eeState.Unlocked("ws-enc", "genesis-1")),
            ),
        )
        assertEquals(E2eeWorkspaceStateKind.READY, e2eeStore.state("ws-enc")?.kind)

        // Suspend / resume / trimMemory forward cleanly.
        runtime.suspendRuntime(4_000L)
        assertEquals(listOf(4_000L), fakeNative.suspendTimeouts)
        assertEquals(RuntimePhase.SUSPENDED, runtime.state.value.phase)

        runtime.resumeRuntime()
        assertEquals(1, fakeNative.resumeCalls)
        assertEquals(RuntimePhase.READY, runtime.state.value.phase)

        runtime.trimMemory(8L * 1024 * 1024, 4)
        assertEquals(1, fakeNative.trimCalls)

        // D3=3A: initial get_state + lockE2ee dispatches real `e2ee:lock` JSON command and marks workspace locked.
        runtime.lockE2ee("ws-enc", "user_locked")
        assertEquals(listOf("get_state" to "ws-enc", "lock" to "ws-enc"), fakeNative.e2eeActions.map { it.first to it.second })
        assertEquals(E2eeWorkspaceStateKind.LOCKED, e2eeStore.state("ws-enc")?.kind)

        // execute() serializes schemaVersion=1 envelope and parses reply.
        val pong = runtime.execute(RuntimeCommand.Ping) as RuntimeResult.Pong
        assertTrue(pong.healthy)

        val sent = runtime.execute(
            RuntimeCommand.SendText(
                app.lody.android.runtime.SendTextRequest(
                    sessionId = "s1",
                    turnId = "t1",
                    text = "hello",
                    machineId = "m1",
                    cliType = "claude",
                    agentType = "claude",
                ),
            ),
        ) as RuntimeResult.Sent
        assertEquals("sent", sent.state)
        assertTrue(fakeNative.lastCommandJson!!.contains(""""schemaVersion":1"""))

        // REVOKED event removes sealed notification keys using the pinned genesis hash.
        fakeNative.listener?.onClientEvent(
            MobileClientEvent(
                seq = 2L,
                timestampMs = 200L,
                kind = MobileClientEventKind.E2ee(MobileE2eeState.PinRejected("ws-enc", "revoked:device_revoked")),
            ),
        )
        assertEquals(E2eeWorkspaceStateKind.REVOKED, e2eeStore.state("ws-enc")?.kind)
        assertEquals(listOf("genesis-1"), removedNotificationGenesis)

        runtime.stop()
        assertEquals(RuntimePhase.STOPPED, runtime.state.value.phase)
    }

    private class FakeNativeClient : NativeLodyClient {
        var authBridge: MobileAuthBridge? = null
        var kekBridge: MobileKekCustodyBridge? = null
        var listener: MobileEventListener? = null
        var currentStatus: MobileClientStatus = MobileClientStatus.Stopped
        var activeFlag = false
        val suspendTimeouts = mutableListOf<Long>()
        var resumeCalls = 0
        var trimCalls = 0
        val e2eeActions = mutableListOf<Triple<String, String, JSONObject>>()
        var lastCommandJson: String? = null

        override fun start(
            authBridge: MobileAuthBridge,
            kekCustody: MobileKekCustodyBridge?,
            passkeyBridge: MobilePasskeyBridge?,
            eventListener: MobileEventListener,
        ) {
            this.authBridge = authBridge
            this.kekBridge = kekCustody
            this.listener = eventListener
            activeFlag = true
            currentStatus = MobileClientStatus.Ready("ws-enc")
        }

        override fun setActive(active: Boolean) { this.activeFlag = active }
        override fun suspend(drainTimeoutMs: Long) {
            suspendTimeouts.add(drainTimeoutMs)
            activeFlag = false
            currentStatus = MobileClientStatus.Suspended
        }
        override fun resume() {
            resumeCalls++
            activeFlag = true
            currentStatus = MobileClientStatus.Ready("ws-enc")
        }
        override fun trimMemory() { trimCalls++ }
        override fun stop() { activeFlag = false; currentStatus = MobileClientStatus.Stopped }
        override fun executeJson(commandJson: String): String {
            lastCommandJson = commandJson
            val cmd = org.json.JSONObject(commandJson).getJSONObject("command")
            if (cmd.optString("domain") == "e2ee") {
                val action = cmd.getString("action")
                val wsId = cmd.optString("workspace_id")
                val payload = cmd.optJSONObject("payload") ?: org.json.JSONObject()
                e2eeActions.add(Triple(action, wsId, payload))
                if (action == "lock") {
                    return """{"schemaVersion":1,"reply":{"data":{"workspaceId":"$wsId","locked":true,"state":{"workspaceId":"$wsId","phase":"locked"}}}}"""
                }
            }
            return """{"schemaVersion":1,"reply":{"data":{"state":"sent"}}}"""
        }
        override fun openExternalDoc(workspaceId: String, docId: String) = error("unused")
        override fun applyExternalDocUpdate(handleId: String, updateBytes: ByteArray) = Unit
        override fun closeExternalDoc(handleId: String) = Unit
        override fun status() = currentStatus
        override fun isActive() = activeFlag
        override fun verifyPlaintextWorkspace(workspaceId: String) = Unit
    }

    private class InMemoryCustodyKeyBackend : AndroidKeystoreKekCustody.CustodyKeyBackend {
        private val keys = linkedMapOf<String, SecretKey>()
        override fun containsAlias(alias: String) = alias in keys
        override fun getKey(alias: String) = keys[alias]
        override fun generateAes256GcmKey(alias: String): AndroidKeystoreKekCustody.GeneratedKey {
            val key = SecretKeySpec(ByteArray(32) { (it + 3).toByte() }, "AES")
            keys[alias] = key
            return AndroidKeystoreKekCustody.GeneratedKey(key, strongBoxBacked = false)
        }
        override fun isInsideStrongBox(key: SecretKey) = false
        override fun deleteEntry(alias: String) { keys.remove(alias) }
    }
}
