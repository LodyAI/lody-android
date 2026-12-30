package app.lody.android.runtime.rust

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.lody.android.BackendEnvironment
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.chat.PendingAttachment
import app.lody.android.chat.SessionAttachmentUploads
import app.lody.android.e2ee.AndroidKeystoreKekCustody
import app.lody.android.e2ee.CustodyError
import app.lody.android.e2ee.CustodyException
import app.lody.android.e2ee.CustodyStatus
import app.lody.android.e2ee.E2eeAttachmentException
import app.lody.android.e2ee.E2eeCommandFailure
import app.lody.android.e2ee.E2eePendingInvite
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.E2eeWorkspaceState
import app.lody.android.e2ee.E2eeWorkspaceStateKind
import app.lody.android.e2ee.EncryptedAttachmentHttp
import app.lody.android.notifications.SealedNotificationKeys
import app.lody.android.runtime.CreateRequest
import app.lody.android.runtime.RoostHistorySync
import app.lody.android.runtime.RuntimeCommand
import app.lody.android.runtime.RuntimeEvent
import app.lody.android.runtime.SendTextRequest
import app.lody.android.runtime.RuntimeErrorCategory
import app.lody.android.runtime.RuntimeException as LodyRuntimeException
import app.lody.android.runtime.RuntimePhase
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    // Default builds omit the optional SDK. Linked builds exercise the shipped Kotlin variants.
    data class PendingWipe(val workspaceId: String, val wipedReason: String)
    data class Wiped(val workspaceId: String, val wipedReason: String)

    private fun revocation(pending: Boolean): MobileE2eeState {
        val sdk = try { Class.forName("uniffi.lody_mobile_uniffi.MobileE2eeState") }
        catch (_: ClassNotFoundException) { null }
        val raw = if (sdk != null) {
            sdk.declaredClasses.single { it.simpleName == if (pending) "PendingWipe" else "Wiped" }
                .getConstructor(String::class.java, String::class.java).newInstance("ws-enc", "device_revoked")
        } else if (pending) PendingWipe("ws-enc", "device_revoked") else Wiped("ws-enc", "device_revoked")
        return ReflectionUniFfiClient.convertE2eeState(raw)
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
        assertEquals("uploaded", sent.state)
        val wire = JSONObject(fakeNative.lastCommandJson!!).getJSONObject("command")
        assertEquals("sendTurn", wire.getString("action"))
        assertEquals("t1", wire.getJSONObject("payload").getString("id"))
        assertEquals("ws-enc", wire.getJSONObject("payload").getString("workspaceId"))

        val reading = async(start = CoroutineStart.UNDISPATCHED) { runtime.events.first().event }
        fun session(seq: Long, workspace: String, anchor: String) {
            val payload = JSONObject().put("sessionId", "s1").put("historyAnchorId", anchor)
                .put("synced", true).put("session", """
                    {"v":1,"entries":[],"status":"live","historySync":{"source":"streams","phase":"ready"}}
                """.trimIndent())
            val envelope = JSONObject().put("v", 1).put("kind", "event").put("method", "session")
                .put("workspaceId", workspace).put("payload", payload)
            fakeNative.listener!!.onClientEvent(MobileClientEvent(seq, 1, MobileClientEventKind.Runtime(envelope.toString())))
        }
        session(20, "another-workspace", "foreign")
        session(21, "ws-enc", "frontier")
        val snapshot = (reading.await() as RuntimeEvent.SessionUpdated).snapshot
        assertEquals("frontier", snapshot.historyAnchorId)
        assertEquals(RoostHistorySync.Phase.Ready, snapshot.historySync?.phase)

        // Lock also fences the session RPC path even when a native status callback arrives late.
        runtime.lockE2ee("ws-enc", "user_locked")
        assertEquals("ws-enc", fakeNative.e2eeActions.last().second)
        assertEquals(E2eeWorkspaceStateKind.LOCKED, e2eeStore.state("ws-enc")?.kind)

        val blocked = runCatching { runtime.execute(RuntimeCommand.WatchSession("s1")) }.exceptionOrNull()
        assertEquals("workspace_locked", (blocked as LodyRuntimeException).fault.code)

        runtime.unlockWorkspace("ws-enc")
        assertTrue(e2eeStore.state("ws-enc")?.isReady == true)
        fakeNative.listener!!.onClientEvent(MobileClientEvent(22L, 200L, MobileClientEventKind.E2ee(revocation(true))))
        assertTrue(e2eeStore.state("ws-enc")?.pendingWipe == true)
        assertEquals(listOf("genesis-1"), removedNotificationGenesis)
        testScheduler.advanceUntilIdle()
        assertTrue(fakeNative.wiped)
        assertEquals(E2eeWorkspaceStateKind.REVOKED, e2eeStore.state("ws-enc")?.kind)
        assertFalse(e2eeStore.state("ws-enc")!!.pendingWipe)
        val revoked = runCatching { runtime.execute(RuntimeCommand.WatchSession("s1")) }.exceptionOrNull()
        assertEquals("workspace_locked", (revoked as LodyRuntimeException).fault.code)
        fakeNative.listener!!.onClientEvent(MobileClientEvent(23L, 201L, MobileClientEventKind.E2ee(revocation(false))))
        testScheduler.advanceUntilIdle()
        assertEquals(E2eeWorkspaceStateKind.REVOKED, e2eeStore.state("ws-enc")?.kind)
        assertEquals("device_revoked", e2eeStore.state("ws-enc")?.reason)

        runtime.stop()
        assertEquals(RuntimePhase.STOPPED, runtime.state.value.phase)
    }

    private fun attachmentRuntime(
        pins: WorkspaceModePins,
        store: E2eeSessionStore,
        native: FakeNativeClient,
        dispatcher: CoroutineDispatcher,
    ) = RustCloudRuntime(
        scope = RuntimeScope("acct-1", "ws-enc"),
        rustDataDir = tempFolder.newFolder("rust-repo"),
        workspaceModePins = pins,
        e2eeStore = store,
        kekCustody = AndroidKeystoreKekCustody(
            storageDir = tempFolder.newFolder("custody"), storageSuffix = "",
            isUserUnlocked = { true }, keyBackend = InMemoryCustodyKeyBackend(),
        ),
        passkeyBridge = null, activityTracker = null, authTokenProvider = { "account-only" },
        clientFactory = NativeLodyClientFactory { native },
        ioDispatcher = dispatcher,
    )

    @Test
    fun recoveryOnlyReachesAnSDKThatHonorsThePreparedBodyAndReadOnlyFlag() = runTest {
        val pins = WorkspaceModePins(File(tempFolder.root, "pins.json"))
        pins.observe("ws-enc", WorkspaceContentMode.E2EE, "genesis-1")
        val native = FakeNativeClient()
        val runtime = attachmentRuntime(pins, E2eeSessionStore(pins), native, StandardTestDispatcher(testScheduler))
        try {
            runtime.start()
            val revision = "qr1:" + "b".repeat(64)
            val probe = RuntimeCommand.RetryPendingInput(
                "s1", "t1", ownedRequest = "prepared", ownedRevision = revision, steerTarget = "target", readOnly = true,
            )
            val send = RuntimeCommand.SendText(
                app.lody.android.runtime.SendTextRequest(
                    sessionId = "s1", turnId = "t1", text = "guide", machineId = "m1",
                    cliType = "claude", agentType = "claude", guide = true,
                    ownedRequest = "prepared", ownedRevision = revision, steerTarget = "target",
                ),
            )
            val remove = RuntimeCommand.ManageMessageQueue(
                JSONObject().put("sessionId", "s1").put("action", "remove").put("itemId", revision),
            )
            val beforeProbe = native.lastCommandJson
            assertEquals(RuntimeResult.PendingInputRetried("pending"), runtime.execute(probe))
            val offer = RuntimeCommand.RetryPendingInput("s1", "t1", pendingOffer = true)
            assertEquals(RuntimeResult.PendingInputRetried("pending"), runtime.execute(offer))
            for (command in listOf(send, remove)) {
                val failure = runCatching { runtime.execute(command) }.exceptionOrNull()
                assertEquals("input_owner_unavailable", (failure as LodyRuntimeException).fault.code)
            }
            assertEquals(beforeProbe, native.lastCommandJson)
            native.capabilities = """{"sessionInputProtocol":1}"""
            assertEquals(RuntimeResult.PendingInputRetried("settled", revision), runtime.execute(probe))
            val request = JSONObject(native.lastCommandJson!!).getJSONObject("command").getJSONObject("payload")
            assertTrue(request.getBoolean("readOnly"))
            assertEquals("target", request.getString("steerTarget"))
            assertEquals("prepared", request.getString("ownedRequest"))
            assertEquals(revision, request.getString("ownedRevision"))
            val sent = runtime.execute(send) as RuntimeResult.Sent
            assertEquals("uploaded", sent.state)
            val dispatch = JSONObject(native.lastCommandJson!!).getJSONObject("command").getJSONObject("payload")
            assertEquals("prepared", dispatch.getString("ownedRequest"))
            assertEquals(revision, dispatch.getString("ownedRevision"))
            assertEquals("target", dispatch.getString("steerTarget"))
        } finally {
            runtime.stop()
        }
    }

    @Test
    fun detachingDuringRefreshDiscardsBothTheResultAndQueuedLookup() = runTest {
        val pins = WorkspaceModePins(File(tempFolder.root, "pins.json"))
        pins.observe("ws-enc", WorkspaceContentMode.E2EE, "genesis-1")
        val store = E2eeSessionStore(pins)
        val native = FakeNativeClient()
        val runtime = attachmentRuntime(pins, store, native, StandardTestDispatcher(testScheduler))
        try {
            runtime.start()
            native.attachmentGrant = {
                val detached = MobileClientEventKind.Catalog(MobileCatalogEvent.WorkspaceDetached("ws-enc"))
                native.listener!!.onClientEvent(MobileClientEvent(1, 1, detached))
                "stale"
            }
            val refreshing = async(start = CoroutineStart.UNDISPATCHED) {
                store.resolveAttachmentToken("ws-enc", forceRefresh = true)
            }
            val queued = async(start = CoroutineStart.UNDISPATCHED) { store.resolveAttachmentToken("ws-enc") }
            assertNull(refreshing.await())
            assertNull(queued.await())
            assertEquals(listOf("ws-enc" to true), native.grantRequests)
        } finally {
            runtime.stop()
        }
    }

    @Test
    fun encryptedFileRetryUsesNativeAttachmentGrantAndRefreshesAfterRejection() = runTest {
        val pins = WorkspaceModePins(File(tempFolder.root, "pins.json"))
        pins.observe("ws-enc", WorkspaceContentMode.E2EE, "genesis-1")
        val store = E2eeSessionStore(pins)
        val native = FakeNativeClient()
        val runtime = attachmentRuntime(pins, store, native, Dispatchers.IO)
        val server = MockWebServer()
        server.start()
        try {
            runtime.start()
            store.applyState(E2eeWorkspaceState("other", E2eeWorkspaceStateKind.READY, "genesis-2"))
            assertNull(store.resolveAttachmentToken("other"))
            val context = ApplicationProvider.getApplicationContext<Application>()
            val uploads = SessionAttachmentUploads(
                context.contentResolver, EncryptedAttachmentHttp(workerBase = server.url("/").toString()),
            )
            val file = tempFolder.newFile("qa78-safe.txt").apply { writeText("test".repeat(16)) }
            val item = PendingAttachment("a1", Uri.fromFile(file), file.name, "text/plain", file.length(), false)
            suspend fun upload() = uploads.uploadForWorkspace(
                WorkspaceContentMode.E2EE, "ws-enc", "s-1", listOf(item),
                plaintextTokenProvider = { error("Account bearer requested") },
                e2eeReady = { store.isReady("ws-enc") },
                pins = pins,
                attachmentTokenProvider = { force -> store.resolveAttachmentToken("ws-enc", force) },
            )

            // The state projection contains no token. A missing SDK grant must remain retryable.
            native.attachmentGrant = { "" }
            val failure = runCatching { upload() }.exceptionOrNull()
            assertEquals("e2ee_attachment_unavailable", (failure as E2eeAttachmentException).code)
            assertEquals(0, server.requestCount)

            native.attachmentGrant = { force -> if (force) "renewed" else "initial" }
            server.enqueue(MockResponse().setResponseCode(401))
            server.enqueue(MockResponse().setBody("""{"fileId":"part-enc-1"}"""))
            val block = upload().single()
            assertEquals("part-enc-1", block.getString("fileId"))
            assertNotNull(block.getJSONObject("encryption"))
            assertEquals(listOf("ws-enc" to false, "ws-enc" to false, "ws-enc" to true), native.grantRequests)
            assertEquals(2, server.requestCount)
            val first = server.takeRequest()
            val retry = server.takeRequest()
            assertEquals("POST", first.method)
            assertEquals("/api/workspaces/ws-enc/session-encrypted-files/upload", first.path)
            assertEquals(first.path, retry.path)
            assertEquals("Bearer initial", first.getHeader("Authorization"))
            assertEquals("Bearer renewed", retry.getHeader("Authorization"))
            assertEquals(80L, first.bodySize)
            assertArrayEquals(first.body.readByteArray(), retry.body.readByteArray())

            server.enqueue(MockResponse().setResponseCode(403))
            server.enqueue(MockResponse().setResponseCode(403))
            val rejected = runCatching { upload() }.exceptionOrNull()
            assertEquals("e2ee_attachment_http_403", (rejected as E2eeAttachmentException).code)
            assertEquals(4, server.requestCount)
            assertEquals(listOf("ws-enc" to false, "ws-enc" to true), native.grantRequests.takeLast(2))
        } finally {
            runtime.stop()
            server.shutdown()
        }
    }

    @Test
    fun aLedgerForADifferentWorkspaceCannotOpenSessionTraffic() = runTest {
        val pins = WorkspaceModePins(File(tempFolder.root, "pins.json"))
        pins.observe("ws-enc", WorkspaceContentMode.E2EE, "genesis-1")
        val store = E2eeSessionStore(pins)
        val native = FakeNativeClient(ledgerWorkspace = "other-workspace")
        val runtime = RustCloudRuntime(
            scope = RuntimeScope("acct-1", "ws-enc"),
            rustDataDir = tempFolder.newFolder("rust-repo"),
            workspaceModePins = pins,
            e2eeStore = store,
            kekCustody = AndroidKeystoreKekCustody(
                storageDir = tempFolder.newFolder("custody"), storageSuffix = "",
                isUserUnlocked = { true }, keyBackend = InMemoryCustodyKeyBackend(),
            ),
            passkeyBridge = null, activityTracker = null, authTokenProvider = { null },
            clientFactory = NativeLodyClientFactory { native },
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        try {
            val failure = runCatching { runtime.start() }.exceptionOrNull()
            assertEquals("workspace_ledger_unverified", (failure as E2eeCommandFailure).code)
            assertFalse(runtime.state.value.phase == RuntimePhase.READY)
            assertEquals(E2eeWorkspaceStateKind.LOCKED, store.state("ws-enc")?.kind)
            val read = runCatching { runtime.execute(RuntimeCommand.WatchSession("s1")) }.exceptionOrNull()
            assertEquals("workspace_locked", (read as LodyRuntimeException).fault.code)
        } finally {
            runtime.stop()
        }
    }

    @Test
    fun roostIsSelectedOnlyAtCreationAndMismatchedConfirmationsNeverAdvanceOutbox() {
        val scope = RuntimeScope("user", "ws")
        val request = CreateRequest(
            "s", "turn", "project", "machine", "agent", "first turn", "main", true, null, null, null,
        )
        val create = RuntimeCommand.CreateSession(request)
        fun wire(command: RuntimeCommand, prefer: Boolean) =
            JSONObject(encodeRustRuntimeCommand(scope, command, prefer)).getJSONObject("command")
        val enabled = wire(create, true)
        assertEquals("runtime", enabled.getString("namespace"))
        assertEquals("createSession", enabled.getString("action"))
        val args = enabled.getJSONObject("payload")
        assertTrue(args.getBoolean("preferRoost"))
        assertTrue(args.getBoolean("useWorktree"))
        assertEquals("user", args.getString("userId"))
        assertFalse(args.has("text") || args.has("prompt"))
        assertFalse(wire(create, false).getJSONObject("payload").getBoolean("preferRoost"))
        val tab = wire(RuntimeCommand.CreateTab("s", "tab", "Title"), true).getJSONObject("payload")
        assertEquals("s", tab.getString("parentSessionId"))
        assertTrue(tab.getBoolean("preferRoost"))
        val watch = wire(RuntimeCommand.WatchSession("s", historyAnchorId = "anchor"), false)
        assertEquals("openSession", watch.getString("action"))
        assertEquals("anchor", watch.getJSONObject("payload").getString("historyAnchorId"))
        assertFalse(watch.getJSONObject("payload").has("preferRoost"))
        fun result(command: RuntimeCommand, data: String) =
            decodeRustRuntimeResult(command, """{"schemaVersion":1,"reply":{"kind":"json","data":$data}}""")
        val accepted = result(create, """{"state":"created","session":{"id":"s","machineId":"machine"}}""") as RuntimeResult.Created
        assertEquals("machine", accepted.value.session?.machineId)
        val rejected = result(create, """{"state":"rejected","reason":"machine_not_ready"}""") as RuntimeResult.Created
        assertEquals("machine_not_ready", rejected.value.reason)
        val send = RuntimeCommand.SendText(SendTextRequest("s", "turn", "follow-up", "machine", "cli", "agent", guide = true))
        assertTrue(wire(send, false).getJSONObject("payload").getBoolean("guide"))
        for ((cmd, data) in listOf(
            create to """{"state":"created","session":{"id":"other"}}""",
            send to """{"state":"uploaded","id":"other-turn"}""",
            send to """{"state":"accepted"}""",
            send to "{}",
        )) {
            val error = runCatching { result(cmd, data) }.exceptionOrNull() as LodyRuntimeException
            assertEquals("invalid_session_reply", error.fault.code)
        }
    }

    private class FakeNativeClient(private val ledgerWorkspace: String = "ws-enc") : NativeLodyClient {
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
        val grantRequests = mutableListOf<Pair<String, Boolean>>()
        var attachmentGrant: (Boolean) -> String = { error("Unexpected attachment request") }
        override fun refreshE2eeAttachmentToken(workspaceId: String, forceRefresh: Boolean): String {
            grantRequests.add(workspaceId to forceRefresh)
            return attachmentGrant(forceRefresh)
        }

        var capabilities = """{"protocolVersion":1}"""
        override fun runtimeCall(method: String, paramsJson: String): String {
            check(method == "capabilities")
            return capabilities
        }

        var wiped = false
        override fun executeJson(commandJson: String): String {
            lastCommandJson = commandJson
            val cmd = org.json.JSONObject(commandJson).getJSONObject("command")
            if (cmd.optString("action") == "retryPendingInput") {
                val revision = "qr1:" + "b".repeat(64)
                return """{"schemaVersion":1,"reply":{"kind":"json","data":{"state":"settled","revisionId":"$revision"}}}"""
            }
            if (cmd.optString("domain") == "e2ee") {
                val action = cmd.getString("action")
                val wsId = cmd.optString("workspace_id")
                val payload = cmd.optJSONObject("payload") ?: org.json.JSONObject()
                e2eeActions.add(Triple(action, wsId, payload))
                if (action == "unlock" || action == "sync_ledger") {
                    val workspace = if (action == "sync_ledger") ledgerWorkspace else wsId
                    return """{"schemaVersion":1,"reply":{"kind":"json","data":{"workspaceId":"$workspace","genesisHash":"genesis-1","state":{"workspaceId":"$wsId","phase":"unlocked","genesisHash":"genesis-1"}}}}"""
                }
                if (action == "complete_pending_wipe") {
                    wiped = true
                    return """{"schemaVersion":1,"reply":{"data":{"state":{"workspaceId":"$wsId","phase":"revoked","wipeReason":"device_revoked"}}}}"""
                }
                if (action == "lock") {
                    return """{"schemaVersion":1,"reply":{"data":{"workspaceId":"$wsId","locked":true,"state":{"workspaceId":"$wsId","phase":"locked"}}}}"""
                }
            }
            return """{"schemaVersion":1,"reply":{"kind":"json","data":{"state":"uploaded","id":"t1"}}}"""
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
