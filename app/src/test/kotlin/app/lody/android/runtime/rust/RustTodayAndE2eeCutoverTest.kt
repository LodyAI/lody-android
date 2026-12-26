package app.lody.android.runtime.rust

import android.app.Application
import android.content.Context
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.e2ee.AndroidKeystoreKekCustody
import app.lody.android.e2ee.E2eeCommandFailure
import app.lody.android.e2ee.E2eeCreateVaultRequest
import app.lody.android.e2ee.E2eePendingInvite
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.E2eeWorkspaceStateKind
import app.lody.android.e2ee.join.E2eeCheckpointReplaceController
import app.lody.android.e2ee.join.E2eeCheckpointReplaceStep
import app.lody.android.runtime.RoostPreferences
import app.lody.android.runtime.RuntimeCommand
import app.lody.android.runtime.RuntimeErrorCategory
import app.lody.android.runtime.RuntimeEvent
import app.lody.android.runtime.RuntimeException as LodyRuntimeException
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import app.lody.android.today.TodayCommandInput
import app.lody.android.today.TodayMentionRef
import app.lody.android.today.TodayPasteKind
import app.lody.android.today.TodaySyncStatus
import app.lody.android.today.TodayTodo
import app.lody.android.today.todayTableOf
import app.lody.android.today.TodayTableAlign
import app.lody.android.today.TodayGfmTable
import app.lody.android.today.TodayImageTransport
import app.lody.android.today.TodayNodeKind
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class RustTodayAndE2eeCutoverTest {
    @get:Rule
    val recoveryBackup = RecoveryBackupRule()

    @get:Rule
    val tmp = TemporaryFolder()

    @After
    fun tearDown() {
        UniFfiMobileClientFactory.resetProbeForTests()
        RustRuntimePreferences.resetForTests()
        val app = RuntimeEnvironment.getApplication()
        RoostPreferences.setDeveloper(app, false)
        RustRuntimePreferences.setRustExposureEnabled(app, false)
        app.getSharedPreferences("lody.beta", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun `exposure guardrail blocks Rust cutover by default even when native library is packaged`() {
        val app: Application = RuntimeEnvironment.getApplication()
        // Default state: exposure guardrail is OFF, so transitional builds with .so NEVER cut over production traffic.
        assertFalse(RustRuntimePreferences.isExposureGateOpen(app))
        assertFalse(RustRuntimePreferences.shouldUseRust(app, nativeAvailable = false))
        assertFalse(RustRuntimePreferences.shouldUseRust(app, nativeAvailable = true))

        // Enabling Developer mode alone still keeps the guardrail closed until explicit opt-in.
        RoostPreferences.setDeveloper(app, true)
        assertFalse(RustRuntimePreferences.shouldUseRust(app, nativeAvailable = true))

        // Explicit opt-in + nativeAvailable enables Rust runtime.
        RustRuntimePreferences.setRustExposureEnabled(app, true)
        assertTrue(RustRuntimePreferences.shouldUseRust(app, nativeAvailable = true))
        assertFalse(RustRuntimePreferences.shouldUseRust(app, nativeAvailable = false))

        // The Rust switch alone decides: a WebView fallback choice left by an older build is ignored.
        app.getSharedPreferences("lody.beta", Context.MODE_PRIVATE).edit()
            .putBoolean("rustWebViewFallback", true).commit()
        assertTrue(RustRuntimePreferences.shouldUseRust(app, nativeAvailable = true))

        // Turning Developer mode OFF closes the guardrail immediately.
        RoostPreferences.setDeveloper(app, false)
        assertFalse(RustRuntimePreferences.shouldUseRust(app, nativeAvailable = true))

        // Unit tests can also explicitly open the guardrail via override.
        RustRuntimePreferences.exposureEnabledOverride = true
        assertTrue(RustRuntimePreferences.shouldUseRust(app, nativeAvailable = true))
        assertFalse(RustRuntimePreferences.shouldUseRust(app, nativeAvailable = false))
    }

    @Test
    fun `native Today 8 commands and 2 events run with zero WebView and stay plaintext-pinned`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pins = WorkspaceModePins(File(tmp.root, "pins-today.json"))
        pins.observe("ws-plain", WorkspaceContentMode.PLAINTEXT)
        val e2eeStore = E2eeSessionStore(pins)
        val custody = AndroidKeystoreKekCustody(
            storageDir = tmp.newFolder(),
            storageSuffix = "",
            isUserUnlocked = { true },
            keyBackend = InMemoryKeyBackend(),
        )
        val fakeNative = FakeFullRustNativeClient()

        val runtime = RustCloudRuntime(
            scope = RuntimeScope("acct-1", "ws-plain"),
            rustDataDir = tmp.newFolder("rust-today"),
            workspaceModePins = pins,
            e2eeStore = e2eeStore,
            kekCustody = custody,
            passkeyBridge = null,
            activityTracker = null,
            authTokenProvider = { "tok-plain" },
            clientFactory = NativeLodyClientFactory { fakeNative },
            ioDispatcher = dispatcher,
        )

        runtime.start()
        assertTrue(fakeNative.todayListener != null)

        // 1. today_list_dates
        val datesRes = runtime.execute(RuntimeCommand.TodayListDates("acct-1")) as RuntimeResult.TodayDates
        assertEquals(listOf("2026-12-11"), datesRes.dates)

        // 2. today_open_page
        val opened = (runtime.execute(RuntimeCommand.TodayOpenPage("acct-1", "2026-12-11")) as RuntimeResult.TodayPage).value
        assertEquals("2026-12-11", opened.date)
        assertEquals(TodaySyncStatus.Live, opened.syncState)
        assertEquals(1, opened.visible.size)
        assertEquals(TodayTodo.Todo, opened.visible.first().todo)

        // 3. today_get_subtree
        val subtree = (runtime.execute(RuntimeCommand.TodayGetSubtree("acct-1", "2026-12-11", "n1")) as RuntimeResult.TodaySubtree).value
        assertTrue(subtree.exists)
        assertEquals("n1", subtree.rootId)

        // 4. today_command (EditText, Split, Indent, Outdent, MoveUp, CycleTodo, DeleteNodes, Undo/Redo)
        val editOutcome = (runtime.execute(
            RuntimeCommand.TodayCommandCall(
                userId = "acct-1",
                date = "2026-12-11",
                command = TodayCommandInput.EditText(
                    nodeId = "n1",
                    text = "Updated \uFFFC",
                    mentions = listOf(TodayMentionRef(start = 8, kind = "session", id = "sess-1")),
                    caretOffset = 9,
                ),
            ),
        ) as RuntimeResult.TodayCommandOutcome).value
        assertTrue(editOutcome.changed)
        assertTrue(fakeNative.lastTodayCommand is MobileTodayCommand.EditText)

        runtime.execute(RuntimeCommand.TodayCommandCall("acct-1", "2026-12-11", TodayCommandInput.CycleTodo(listOf("n1"))))
        runtime.execute(RuntimeCommand.TodayCommandCall("acct-1", "2026-12-11", TodayCommandInput.Indent(listOf("n1"))))
        runtime.execute(RuntimeCommand.TodayCommandCall("acct-1", "2026-12-11", TodayCommandInput.Outdent(listOf("n1"), null)))
        runtime.execute(RuntimeCommand.TodayCommandCall("acct-1", "2026-12-11", TodayCommandInput.MoveUp(listOf("n1"))))
        runtime.execute(
            RuntimeCommand.TodayCommandCall(
                "acct-1",
                "2026-12-11",
                TodayCommandInput.PasteText(TodayPasteKind.PageEnd, null, null, "pasted line"),
            ),
        )
        runtime.execute(RuntimeCommand.TodayCommandCall("acct-1", "2026-12-11", TodayCommandInput.DeleteNodes(listOf("n1"), null)))
        runtime.execute(RuntimeCommand.TodayCommandCall("acct-1", "2026-12-11", TodayCommandInput.Undo))

        // 5. today_extract
        val extracted = (runtime.execute(
            RuntimeCommand.TodayExtract("acct-1", "2026-12-11", listOf("n1"), includeAncestors = true),
        ) as RuntimeResult.TodayExtracted).value
        assertEquals("[{\"text\":\"Updated\"}]", extracted.fragmentsJson)
        assertEquals("- Updated", extracted.markdown)

        // 6. today_append_session
        val appended = (runtime.execute(
            RuntimeCommand.TodayAppendSession("acct-1", "2026-12-11", "sess-9", null),
        ) as RuntimeResult.TodayAppended).value
        assertEquals("n-appended", appended.nodeId)

        // 7-8. today_close_page + today_close_all
        runtime.execute(RuntimeCommand.TodayClosePage("acct-1", "2026-12-11"))
        runtime.execute(RuntimeCommand.TodayCloseAll)
        assertEquals(listOf("2026-12-11"), fakeNative.closedPages)
        assertEquals(1, fakeNative.closeAllCalls)

        // Live event 1: TodayPageUpdated
        val pageEventDeferred = async(dispatcher) {
            runtime.events.first { it.event is RuntimeEvent.TodayPageUpdated }.event as RuntimeEvent.TodayPageUpdated
        }
        testScheduler.advanceUntilIdle()
        fakeNative.todayListener!!.onTodayEvent(
            MobileTodayEvent.TodayPageUpdated(fakeNative.sampleSnapshot(revision = 42L)),
        )
        val pageEvent = pageEventDeferred.await()
        assertEquals(42, pageEvent.page.revision)

        // Live event 2: TodayDatesChanged fetches dates and emits RuntimeEvent.TodayDatesChanged
        val datesEventDeferred = async(dispatcher) {
            runtime.events.first { it.event is RuntimeEvent.TodayDatesChanged }.event as RuntimeEvent.TodayDatesChanged
        }
        testScheduler.advanceUntilIdle()
        fakeNative.todayListener!!.onTodayEvent(
            MobileTodayEvent.TodayDatesChanged(MobileTodayDatesChangedEvent("ws-plain", "acct-1")),
        )
        testScheduler.advanceUntilIdle()
        val datesEvent = datesEventDeferred.await()
        assertEquals(listOf("2026-12-11"), datesEvent.dates)

        runtime.stop()
    }

    @Test
    fun `rich Today rows keep their kind, language and image, and images resolve through the native cache`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pins = WorkspaceModePins(File(tmp.root, "pins-rich.json"))
        pins.observe("ws-plain", WorkspaceContentMode.PLAINTEXT)
        val image = MobileTodayImage(
            assetId = "ta_01J0000000000000000000000",
            transport = MobileTodayImageTransport.CLOUD,
            machineId = null,
            mime = "image/png",
            bytes = 2048,
            width = 1200,
            height = 12000,
            displayWidth = 600.0,
            displayHeight = null,
            alt = "screenshot",
            encrypted = false,
            thumbhash = "1QcSHQRnh493V4dIh4eXh1h4kJUI",
        )
        val grid = MobileTodayTable(
            header = listOf("Name", "Pipe | cell"),
            align = listOf(null, MobileTodayTableAlign.RIGHT),
            rows = listOf(listOf("a", "b\nc"), listOf("d")),
        )
        fun row(
            id: String,
            kind: MobileTodayNodeKind,
            lang: String?,
            image: MobileTodayImage?,
            table: MobileTodayTable? = null,
        ) = MobileTodayRow(
            id = id, parentId = null, depth = 0, text = "a\nb", mentions = emptyList(), collapsed = false,
            hasChildren = false, descendantCount = 0, todo = null, kind = kind, lang = lang, image = image, table = table,
        )
        val fakeNative = FakeFullRustNativeClient(
            extraRows = listOf(
                row("2@1", MobileTodayNodeKind.CODE, "kotlin", null),
                row("3@1", MobileTodayNodeKind.TABLE, null, null, table = grid),
                row("4@1", MobileTodayNodeKind.TEXT, null, image),
            ),
        )
        val runtime = RustCloudRuntime(
            scope = RuntimeScope("acct-1", "ws-plain"),
            rustDataDir = tmp.newFolder("rust-rich"),
            workspaceModePins = pins,
            e2eeStore = E2eeSessionStore(pins),
            kekCustody = AndroidKeystoreKekCustody(
                storageDir = tmp.newFolder(),
                storageSuffix = "",
                isUserUnlocked = { true },
                keyBackend = InMemoryKeyBackend(),
            ),
            passkeyBridge = null,
            activityTracker = null,
            authTokenProvider = { "tok-plain" },
            clientFactory = NativeLodyClientFactory { fakeNative },
            ioDispatcher = dispatcher,
        )
        runtime.start()

        val rows = (runtime.execute(RuntimeCommand.TodayOpenPage("acct-1", "2026-12-11")) as RuntimeResult.TodayPage).value.visible
        assertEquals(TodayNodeKind.Text, rows[0].kind)
        assertEquals(TodayNodeKind.Code to "kotlin", rows[1].kind to rows[1].lang)
        assertEquals(TodayNodeKind.Table, rows[2].kind)
        // The structured grid wins over the row text (which here is not even a table); ragged rows are padded.
        assertEquals(
            TodayGfmTable(
                header = listOf("Name", "Pipe | cell"),
                alignments = listOf(TodayTableAlign.Start, TodayTableAlign.End),
                rows = listOf(listOf("a", "b\nc"), listOf("d", "")),
            ),
            todayTableOf(rows[2]),
        )
        val mapped = rows[3].image!!
        assertEquals(image.assetId, mapped.assetId)
        assertEquals(TodayImageTransport.Cloud, mapped.transport)
        assertEquals(1200L to 12000L, mapped.width to mapped.height)
        assertEquals(600.0, mapped.displayWidth!!, 0.0)
        assertEquals("1QcSHQRnh493V4dIh4eXh1h4kJUI", mapped.thumbhash)
        assertNull(mapped.unavailableReason)
        assertFalse(rows[3].isEmptyLeaf)

        val file = runtime.execute(RuntimeCommand.TodayResolveImage("acct-1", "2026-12-11", "4@1")) as RuntimeResult.TodayImageFile
        assertEquals("/data/today-assets/ws-plain/ta_image", file.path)
        assertEquals(listOf(listOf("ws-plain", "acct-1", "2026-12-11", "4@1")), fakeNative.resolvedImages)
        runtime.stop()
    }

    @Test
    fun `Today commands fail closed on E2EE workspaces preserving TodayE2eeLockScreen invariant`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pins = WorkspaceModePins(File(tmp.root, "pins-e2ee-block.json"))
        pins.observe("ws-enc", WorkspaceContentMode.E2EE, "aa".repeat(32))
        val e2eeStore = E2eeSessionStore(pins)
        val custody = AndroidKeystoreKekCustody(
            storageDir = tmp.newFolder(),
            storageSuffix = "",
            isUserUnlocked = { true },
            keyBackend = InMemoryKeyBackend(),
        )
        val fakeNative = FakeFullRustNativeClient()

        val runtime = RustCloudRuntime(
            scope = RuntimeScope("acct-1", "ws-enc"),
            rustDataDir = tmp.newFolder("rust-e2ee-block"),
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

        val err = runCatching { runtime.execute(RuntimeCommand.TodayOpenPage("acct-1", "2026-12-11")) }.exceptionOrNull()
        assertTrue(err is LodyRuntimeException)
        assertEquals(RuntimeErrorCategory.UNSUPPORTED, (err as LodyRuntimeException).fault.category)
        runtime.stop()
    }

    @Test
    fun `all 22 E2EE commands, all MobileE2eeState reasons, and E2eeSessionStore extendedGateway work end-to-end`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pins = WorkspaceModePins(File(tmp.root, "pins-22.json"))
        pins.observe("ws-enc", WorkspaceContentMode.E2EE, "aa".repeat(32))
        val e2eeStore = E2eeSessionStore(pins)
        val custody = AndroidKeystoreKekCustody(
            storageDir = tmp.newFolder(),
            storageSuffix = "",
            isUserUnlocked = { true },
            keyBackend = InMemoryKeyBackend(),
        )
        val fakeNative = FakeFullRustNativeClient()

        val runtime = RustCloudRuntime(
            scope = RuntimeScope("acct-1", "ws-enc"),
            rustDataDir = tmp.newFolder("rust-22"),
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
        assertEquals(runtime, e2eeStore.commandGateway)

        // Create encrypted group + pin E2EE mode
        val createdWs = runtime.createEncryptedWorkspace("Secret Team")
        assertEquals("ws-enc", createdWs)
        assertEquals(WorkspaceContentMode.E2EE, pins.mode("ws-enc"))

        // Sync ledger, sync envelopes, unlock, get_state
        runtime.syncLedger("ws-enc", "aa".repeat(32))
        runtime.syncEnvelopes("ws-enc")
        runtime.unlockWorkspace("ws-enc")
        assertEquals(E2eeWorkspaceStateKind.READY, runtime.syncWorkspaceState("ws-enc").kind)

        // Pairing initiate -> locked SDK preview fails explicitly (no pair_approve, no fake data)
        val pairStart = runtime.startPairing("ws-enc")
        assertEquals("PAIR-1234", pairStart.code)
        assertTrue(runtime.pollPairing("ws-enc", requireNotNull(pairStart.lookupId)))
        var previewUnavailable = false
        try {
            runtime.submitPairingCode("PAIR-1234")
        } catch (ex: E2eeCommandFailure) {
            previewUnavailable = ex.code == "e2ee_pairing_preview_unavailable"
        }
        assertTrue("submitPairingCode must fail explicitly when get_state lacks pendingApprovals", previewUnavailable)
        assertFalse("submitPairingCode must never call pair_approve", "pair_approve" in fakeNative.seenE2eeActions)

        // When runtime DOES return request-bound pendingApprovals with safetyNumber, preview succeeds without pair_approve.
        fakeNative.pendingApprovalsJson = JSONArray().put(
            JSONObject()
                .put("requestId", "req-pair-1")
                .put("deviceId", "dev-2")
                .put("deviceName", "Pixel 9")
                .put("pairingCode", "PAIR-1234")
                .put("safetyNumber", "123456789012345"),
        )
        val pairPreview = runtime.submitPairingCode("PAIR-1234")
        assertFalse(pairPreview.completed)
        assertEquals("req-pair-1", pairPreview.requestId)
        assertEquals("123456789012345", pairPreview.safetyNumber)
        assertFalse("preview with request-bound safetyNumber must not call pair_approve", "pair_approve" in fakeNative.seenE2eeActions)
        var unverifiedRejected = false
        try {
            runtime.decideApproval("ws-enc", "req-pair-1", approve = true, verified = false)
        } catch (ex: E2eeCommandFailure) {
            unverifiedRejected = ex.code == "safety_number_not_verified"
        }
        assertTrue("approve=true with verified=false must be rejected", unverifiedRejected)
        assertFalse("unverified approve must not call pair_approve", "pair_approve" in fakeNative.seenE2eeActions)
        // Locked SDK `pair_list_pending` summaries carry no pairing code: approving by requestId fails closed.
        fakeNative.pairListPendingJson = JSONArray().put(
            JSONObject()
                .put("requestId", "req-pair-1")
                .put("status", "pending")
                .put("deviceName", "Pixel 9")
                .put("requestedAt", 1_000L)
                .put("expiresAt", 2_000L),
        )
        val listedPending = runtime.listPendingApprovals("ws-enc")
        assertEquals(listOf("req-pair-1"), listedPending.map { it.requestId })
        assertEquals(1_000L, listedPending.single().createdAtMs)
        assertTrue("pending approvals come from pair_list_pending", "pair_list_pending" in fakeNative.seenE2eeActions)
        var approveWithoutCode: String? = null
        try {
            runtime.decideApproval("ws-enc", "req-pair-1", approve = true, verified = true)
        } catch (ex: E2eeCommandFailure) {
            approveWithoutCode = ex.code
        }
        assertEquals("e2ee_pairing_preview_unavailable", approveWithoutCode)
        assertFalse("requestId must never be passed to pair_approve", "pair_approve" in fakeNative.seenE2eeActions)

        // When the SDK supplies a real pairingCode, pair_approve receives exactly `{ pairingCode }`.
        fakeNative.pairListPendingJson = JSONArray().put(
            JSONObject()
                .put("requestId", "req-pair-1")
                .put("status", "pending")
                .put("deviceName", "Pixel 9")
                .put("pairingCode", "PAIR-1234"),
        )
        runtime.listPendingApprovals("ws-enc")
        runtime.decideApproval("ws-enc", "req-pair-1", approve = true, verified = true)
        val approvePayload = fakeNative.seenE2eePayloads.last { it.first == "pair_approve" }.second
        assertEquals("PAIR-1234", approvePayload.optString("pairingCode"))
        assertFalse("pair_approve must not carry requestId", approvePayload.has("requestId"))

        // Decline uses pair_decline(requestId), never revoke_device.
        val revokeCountBeforeDecline = fakeNative.seenE2eePayloads.count { it.first == "revoke_device" }
        runtime.decideApproval("ws-enc", "req-pair-2", approve = false, verified = false)
        val declinePayload = fakeNative.seenE2eePayloads.last { it.first == "pair_decline" }.second
        assertEquals("req-pair-2", declinePayload.optString("requestId"))
        assertEquals(revokeCountBeforeDecline, fakeNative.seenE2eePayloads.count { it.first == "revoke_device" })
        val pairDone = runtime.completePairing("ws-enc")
        assertEquals(E2eeWorkspaceStateKind.READY, pairDone.kind)

        // Invite -> admit -> rotate -> resume -> revoke -> remove -> rewrap -> security_code
        val invite = runtime.createInviteLink("ws-enc", "member")
        invite.close()
        runtime.admitMember("ws-enc", "m1", "u1", "req1", "ZXZp", JSONObject().put("controlPublicKeyB64", "AA=="))
        assertEquals(3, runtime.rotateEpochKey("ws-enc"))
        assertEquals(listOf(3), runtime.resumePendingRotations("ws-enc"))
        runtime.revokeDevice("ws-enc", "dev-2")
        runtime.removeSecurityMember("ws-enc", "m1")
        runtime.rewrapKek("ws-enc", "kek-v2")
        assertTrue(e2eeStore.extendedGateway.verifySafetyNumber("ws-enc", null, "dev-1", "a".repeat(64)))

        // Vault create (password) -> add passkey slot -> remove passkey slot -> vault unlock (password, passkey, file)
        val pw = charArrayOf('s', 't', 'r', 'o', 'n', 'g', '!', '9', '9')
        val createdVault = runtime.createRecoveryVault(E2eeCreateVaultRequest("ws-enc", password = pw))
        assertEquals("vault-1", createdVault.vaultId)
        assertTrue(pw.all { it == '\u0000' })
        e2eeStore.extendedGateway.addRecoveryPasskey("ws-enc", "Key", "cred-x", ByteArray(32) { 1 })
        e2eeStore.extendedGateway.removeRecoveryPasskey("ws-enc", "cred-x")
        val unlockPw = charArrayOf('s', 't', 'r', 'o', 'n', 'g', '!', '9', '9')
        runtime.unlockWithPassword("ws-enc", unlockPw)
        runtime.unlockWithRecoveryFile("ws-enc", byteArrayOf(9, 8, 7))
        runtime.unlockWithPasskey("ws-enc", "cred-x", userHandle = null, prfFirst = ByteArray(32) { 2 })

        // Accept invite + lock + complete_pending_wipe
        val pairApproveCountBeforeInvite = fakeNative.seenE2eePayloads.count { it.first == "pair_approve" }
        runtime.acceptInvite(E2eePendingInvite("ws-enc", "inv-1", """{"workspaceId":"ws-enc","genesisHash":"${"aa".repeat(32)}","pairingCode":"CODE-1"}""", null))
        assertEquals(
            "acceptInvite must never call pair_approve from link inputs",
            pairApproveCountBeforeInvite,
            fakeNative.seenE2eePayloads.count { it.first == "pair_approve" },
        )
        runtime.lockWorkspace("ws-enc", "manual")
        runtime.completePendingWipe("ws-enc")

        val expected22 = setOf(
            "get_state",
            "create_group",
            "sync_ledger",
            "sync_envelopes",
            "pair_approve",
            "pair_complete",
            "invite_member",
            "admit_member",
            "rotate_epoch",
            "resume_pending_rotations",
            "revoke_device",
            "remove_member",
            "vault_create",
            "vault_unlock",
            "vault_add_slot",
            "vault_remove_slot",
            "rewrap_kek",
            "lock",
            "unlock",
            "complete_pending_wipe",
            "security_code",
        )
        assertTrue(
            "Missing actions: ${expected22 - fakeNative.seenE2eeActions}",
            fakeNative.seenE2eeActions.containsAll(expected22),
        )

        // All MobileE2eeState reason prefix variants map accurately in E2eeSessionStore
        var seq = 10L
        fun pushReason(reason: String) {
            fakeNative.eventListener!!.onClientEvent(
                MobileClientEvent(seq++, 1_000L, MobileClientEventKind.E2ee(MobileE2eeState.PinRejected("ws-enc", reason))),
            )
        }
        pushReason("upgrade_required:pos=2")
        assertEquals(E2eeWorkspaceStateKind.UPGRADE_REQUIRED, e2eeStore.state("ws-enc")?.kind)
        pushReason("sealing_held:epoch=4")
        assertEquals(E2eeWorkspaceStateKind.AWAITING_KEYS, e2eeStore.state("ws-enc")?.kind)
        assertTrue(e2eeStore.state("ws-enc")?.sealingHeld == true)
        pushReason("pairing:chan-9")
        assertEquals(E2eeWorkspaceStateKind.AWAITING_APPROVAL, e2eeStore.state("ws-enc")?.kind)
        assertEquals("chan-9", e2eeStore.state("ws-enc")?.lookupId)
        pushReason("awaiting_approval:req-7")
        assertEquals(E2eeWorkspaceStateKind.AWAITING_APPROVAL, e2eeStore.state("ws-enc")?.kind)
        assertEquals("req-7", e2eeStore.state("ws-enc")?.requestId)
        pushReason("awaiting_keys:epoch=5")
        assertEquals(E2eeWorkspaceStateKind.AWAITING_KEYS, e2eeStore.state("ws-enc")?.kind)
        pushReason("pending_wipe:device_revoked")
        assertEquals(E2eeWorkspaceStateKind.REVOKED, e2eeStore.state("ws-enc")?.kind)
        assertTrue(e2eeStore.state("ws-enc")?.pendingWipe == true)
        testScheduler.advanceUntilIdle()

        runtime.stop()
    }

    @Test
    fun revokedStartupRetainsGatewayAndRequiresDurableResetReceipt() = runTest {
        val pins = WorkspaceModePins(File(tmp.root, "pins-reset.json"))
        val genesis = "aa".repeat(32)
        pins.observe("ws-enc", WorkspaceContentMode.E2EE, genesis)
        val store = E2eeSessionStore(pins)
        val revoked = JSONObject().put("workspaceId", "ws-enc").put("genesisHash", genesis)
            .put("phase", "revoked").put("wipeReason", "member_removed")
            .put("pendingWipe", false).put("revoked", true).put("persistedRevision", 8)
        val native = FakeFullRustNativeClient().apply { revokedState = revoked }
        val runtime = RustCloudRuntime(
            scope = RuntimeScope("acct-1", "ws-enc"),
            rustDataDir = tmp.newFolder(),
            workspaceModePins = pins,
            e2eeStore = store,
            kekCustody = AndroidKeystoreKekCustody(
                storageDir = tmp.newFolder(), storageSuffix = "", isUserUnlocked = { true },
                keyBackend = InMemoryKeyBackend(),
            ),
            passkeyBridge = null, activityTracker = null, authTokenProvider = { "tok" },
            clientFactory = NativeLodyClientFactory { native },
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        runtime.start()
        val controller = E2eeCheckpointReplaceController(store, "ws-enc")
        controller.replaceCheckpoint()
        assertEquals(E2eeCheckpointReplaceStep.Failed("revoked_reset_unsupported"), controller.step.value)
        assertEquals("member_removed", store.state("ws-enc")?.reason)
        revoked.put("supportsRevokedReset", true)
        controller.resetToConfirm()
        controller.replaceCheckpoint()
        assertEquals(E2eeCheckpointReplaceStep.Failed("invalid_reply"), controller.step.value)
        assertEquals(E2eeWorkspaceStateKind.REVOKED, store.state("ws-enc")?.kind)
        native.resetReply = JSONObject().put("identityReset", true).put(
            "state", JSONObject(revoked.toString()).put("phase", "locked").put("revoked", false)
                .put("persistedRevision", 9).put("wipeReason", JSONObject.NULL),
        )
        controller.resetToConfirm()
        controller.replaceCheckpoint()
        assertEquals(E2eeCheckpointReplaceStep.Replaced, controller.step.value)
        assertEquals(E2eeWorkspaceStateKind.LOCKED, store.state("ws-enc")?.kind)
        assertFalse(store.isReady("ws-enc"))
        assertEquals("PAIR-1234", runtime.startPairing("ws-enc").code)
        runtime.stop()
    }

    private class FakeFullRustNativeClient(
        private val extraRows: List<MobileTodayRow> = emptyList(),
    ) : NativeLodyClient {
        val resolvedImages = mutableListOf<List<String>>()
        var eventListener: MobileEventListener? = null
        var todayListener: MobileTodayEventListener? = null
        val closedPages = mutableListOf<String>()
        var closeAllCalls = 0
        var lastTodayCommand: MobileTodayCommand? = null
        val seenE2eeActions = linkedSetOf<String>()
        val seenE2eePayloads = mutableListOf<Pair<String, JSONObject>>()
        var pendingApprovalsJson: JSONArray? = null
        var pairListPendingJson: JSONArray? = null

        fun sampleSnapshot(revision: Long = 1L) = MobileTodayPageSnapshotPayload(
            workspaceId = "ws-plain",
            userId = "acct-1",
            date = "2026-12-11",
            visible = listOf(
                MobileTodayRow(
                    id = "n1",
                    parentId = null,
                    depth = 0,
                    text = "Ship PR4",
                    mentions = emptyList(),
                    collapsed = false,
                    hasChildren = false,
                    descendantCount = 0,
                    todo = MobileTodayTodoState.TODO,
                ),
            ) + extraRows,
            isEmpty = false,
            canUndo = false,
            canRedo = false,
            syncState = MobileTodaySyncState.LIVE,
            revision = revision,
            focusIntent = MobileTodayFocusIntent.Caret("n1", 0, false),
            snapshotBase64 = "c25hcA==",
        )

        override fun start(
            authBridge: MobileAuthBridge,
            kekCustody: MobileKekCustodyBridge?,
            passkeyBridge: MobilePasskeyBridge?,
            eventListener: MobileEventListener,
        ) {
            this.eventListener = eventListener
        }

        override fun setActive(active: Boolean) = Unit
        override fun suspend(drainTimeoutMs: Long) = Unit
        override fun resume() = Unit
        override fun trimMemory() = Unit
        override fun stop() = Unit
        override fun openExternalDoc(workspaceId: String, docId: String) = error("unused")
        override fun applyExternalDocUpdate(handleId: String, updateBytes: ByteArray) = Unit
        override fun closeExternalDoc(handleId: String) = Unit
        override fun status(): MobileClientStatus = MobileClientStatus.Ready("ws-plain")
        override fun isActive() = true
        override fun verifyPlaintextWorkspace(workspaceId: String) = Unit

        override fun setTodayEventListener(listener: MobileTodayEventListener?) {
            todayListener = listener
        }

        override fun todayResolveImage(workspaceId: String, userId: String, date: String, nodeId: String): String {
            resolvedImages += listOf(workspaceId, userId, date, nodeId)
            return "/data/today-assets/$workspaceId/ta_image"
        }

        override fun todayListDates(workspaceId: String, userId: String) =
            MobileTodayListDatesResult(workspaceId, userId, listOf("2026-12-11"))

        override fun todayOpenPage(
            workspaceId: String,
            userId: String,
            date: String,
            cachedSnapshotBase64: String?,
        ) = sampleSnapshot()

        override fun todayClosePage(workspaceId: String, userId: String, date: String) {
            closedPages.add(date)
        }

        override fun todayCloseAll() {
            closeAllCalls++
        }

        override fun todayGetSubtree(workspaceId: String, userId: String, date: String, rootId: String) =
            MobileTodaySubtreePayload(
                workspaceId = workspaceId,
                userId = userId,
                date = date,
                rootId = rootId,
                exists = true,
                root = sampleSnapshot().visible.first(),
                breadcrumbs = emptyList(),
                visible = sampleSnapshot().visible,
                isEmpty = false,
                canUndo = false,
                canRedo = false,
                syncState = MobileTodaySyncState.LIVE,
                revision = 2L,
            )

        override fun todayCommand(
            workspaceId: String,
            userId: String,
            date: String,
            command: MobileTodayCommand,
        ): MobileTodayCommandResult {
            lastTodayCommand = command
            return MobileTodayCommandResult(changed = true, page = sampleSnapshot(revision = 3L), otherPage = null)
        }

        override fun todayExtract(
            workspaceId: String,
            userId: String,
            date: String,
            ids: List<String>,
            includeAncestors: Boolean,
        ) = MobileTodayExtractResult(
            fragmentsJson = "[{\"text\":\"Updated\"}]",
            markdown = "- Updated",
            markdownWithAncestors = "- Updated",
        )

        override fun todayAppendSession(
            workspaceId: String,
            userId: String,
            date: String,
            sessionId: String,
            cachedSnapshotBase64: String?,
        ) = MobileTodayAppendSessionResult("n-appended", "c25hcDI=")

        override fun runtimeCall(method: String, paramsJson: String): String {
            val params = JSONObject(paramsJson)
            check(params.getString("workspaceId") == "ws-enc")
            return when (method) {
                "e2eePairStart" -> {
                    check(params.getString("mode") == "requester")
                    """{"pairingCode":"PAIR-1234","pairingSessionId":"chan-1","status":"pending"}"""
                }
                "e2eePairPoll" -> {
                    check(params.getString("pairingSessionId") == "chan-1")
                    """{"pairingSessionId":"chan-1","status":"completed","completedWorkspaceId":"ws-enc"}"""
                }
                else -> error(method)
            }
        }

        var revokedState: JSONObject? = null
        var resetReply: JSONObject? = null

        override fun executeJson(commandJson: String): String {
            val cmd = JSONObject(commandJson).getJSONObject("command")
            val action = cmd.getString("action")
            seenE2eeActions.add(action)
            seenE2eePayloads.add(action to (cmd.optJSONObject("payload") ?: JSONObject()))
            if (action == "unlock" && revokedState != null) throw MobileClientException("forbidden", "pending_wipe:member_removed")
            val data = when (action) {
                "reset_revoked_identity" -> {
                    val payload = cmd.getJSONObject("payload")
                    check(payload.getBoolean("confirm") && payload.getLong("expectedRevision") == 8L)
                    check(payload.getString("genesisHash") == revokedState?.getString("genesisHash"))
                    resetReply ?: JSONObject()
                }
                "create_group" -> JSONObject().put("genesisHash", "aa".repeat(32)).put("epoch", 0)
                "pair_approve" -> JSONObject().put("approvedDeviceId", "dev-2")
                "pair_list_pending" -> JSONObject().put("pending", pairListPendingJson ?: JSONArray())
                "pair_decline" -> JSONObject().put("requestId", cmd.getJSONObject("payload").optString("requestId")).put("status", "declined")
                "invite_member" -> JSONObject().put("tokenHex", "tok-1").put("genesisHash", "aa".repeat(32))
                "rotate_epoch" -> JSONObject().put("epoch", 3)
                "resume_pending_rotations" -> JSONObject().put("completedEpochs", JSONArray().put(3))
                "vault_create" -> JSONObject().put("vaultId", "vault-1").put("recoveryFileB64", "AQIDBA==")
                "security_code" -> JSONObject().put("comparison", JSONObject().put("kind", "match").put("version", 7))
                "sync_ledger" -> JSONObject().put("workspaceId", "ws-enc").put("genesisHash", "aa".repeat(32))
                    .put("state", JSONObject().put("workspaceId", "ws-enc").put("phase", "unlocked"))
                "get_state", "pair_complete", "unlock" -> revokedState ?: JSONObject()
                    .put("workspaceId", "ws-enc")
                    .put("phase", "unlocked")
                    .put("initialized", true)
                    .put("locked", false)
                    .put("genesisHash", "aa".repeat(32))
                    .apply {
                        if (action == "get_state") {
                            pendingApprovalsJson?.let { put("pendingApprovals", it) }
                        }
                    }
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
            val gen = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            keys[alias] = gen
            return AndroidKeystoreKekCustody.GeneratedKey(gen, strongBoxBacked = false)
        }
        override fun isInsideStrongBox(key: SecretKey) = false
        override fun deleteEntry(alias: String) { keys.remove(alias) }
    }
}
